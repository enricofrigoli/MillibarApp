package com.millibar.app.domain.engine

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.double
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Ported from the dev app's EngineTest: compares with the Python analysis (analysis/phase0/crosscheck.py) on real data. */
class PoolingTest {
    private val ref = Json.parseToJsonElement(javaClass.getResource("/fixtures/phase0_crosscheck.json")!!.readText()).jsonObject
    private fun doubles(k: String) = ref.getValue(k).jsonArray.map { it.jsonPrimitive.double }
    private val sites = ref.getValue("stations").jsonArray.mapIndexed { i, e ->
        e.jsonObject.let { Site("$i", it.getValue("lat").jsonPrimitive.double, it.getValue("lon").jsonPrimitive.double, it.getValue("h").jsonPrimitive.double) }
    }
    private val target = ref.getValue("target").jsonPrimitive.int
    private val errors = ref.getValue("errors").jsonArray.map { r -> r.jsonArray.map { it.jsonPrimitive.double }.toDoubleArray() }

    @Test
    fun anchorWeightsMatchPython() {
        val t = sites[target]
        // The Python reference used every station, so the reach limit is lifted for this comparison only.
        val a = Anchoring.anchor(t, sites - t, AnchorSettings(reachKm = 200.0))
        // Python used a flat-earth distance, so allow for the small difference.
        doubles("gp").zip(a.weights.toList()).forEach { (x, y) -> assertEquals(x, y, 0.003) }
    }

    @Test
    fun modelWeightsMatchPython() {
        val w = ModelWeights.minimumVariance(errors)!!
        doubles("minvar").zip(w.toList()).forEach { (x, y) -> assertEquals(x, y, 1e-6) }
        assertEquals(1.0, w.sum(), 1e-9)
        assertTrue(w.all { it >= 0 })
    }

    @Test
    fun fewStationsMeanNoAnchor() {
        val t = sites[target]
        assertEquals(0.0, Anchoring.anchor(t, sites.take(2)).strength, 0.0)
        assertEquals(0.0, Anchoring.anchor(t, emptyList()).strength, 0.0)
    }

    @Test
    fun strengthFadesAndEndsWhereItWasTested() {
        val s = listOf(48.05, 48.2, 48.35, 52.0).map { Anchoring.anchor(Site("p", it, 8.1, 400.0), sites).strength }
        assertEquals("$s", s.sortedDescending(), s)
        assertEquals(0.0, s.last(), 0.0)
    }

    @Test
    fun safetyCheckRefusesUselessPooling() {
        val e = sites.associateWith { DoubleArray(50) { 0.1 } }
        assertFalse(Anchoring.poolingHelps(sites, e, sites.associateWith { DoubleArray(50) { -3.0 } }))
        assertTrue(Anchoring.poolingHelps(sites, e, sites.associateWith { DoubleArray(50) { 0.1 } }))
    }

    @Test
    fun tooLittleDataGivesNoWeights() = assertNull(ModelWeights.minimumVariance(errors.take(50)))

    @Test
    fun currentErrorsFadeWithAgeAndNeedFiveStations() {
        assertEquals(0.93, CurrentAdjustment.share(0.5), 1e-9)
        assertEquals(0.67, CurrentAdjustment.share(3.0), 1e-9)
        assertEquals(0.0, CurrentAdjustment.share(13.0), 1e-9)
        val t = sites[target]
        val now = 1_780_000_000L
        // Every neighbour measures 1° colder than the models said: the place's modelled value moves down, less as errors age.
        val samples = (sites - t).map { CurrentAdjustment.Sample(it, measured = 10.0, modelled = 11.0, epochSec = now) }
        val fresh = CurrentAdjustment.shift(t, samples, now)
        val later = CurrentAdjustment.shift(t, samples, now + 6 * 3600)
        assertEquals((sites - t).count { Anchoring.km(t, it) <= 60.0 }, fresh.stations)
        assertTrue("${fresh.shift}", fresh.shift < -0.3 && fresh.shift > -1.0)
        assertTrue(later.shift > fresh.shift && later.shift < 0)
        assertEquals(0, CurrentAdjustment.shift(t, samples.take(3), now).stations)
    }

    @Test
    fun learnedFiguresSurviveTheirJson() {
        val l = Learned(1, 2, listOf("a"), listOf("ifs", "gfs"), mapOf(1 to LearnedLead(arrayOf(doubleArrayOf(1.0, Double.NaN), doubleArrayOf(Double.NaN, 2.0)), arrayOf(intArrayOf(3, 0), intArrayOf(0, 3)), SpreadModel(1.0, 2.0, 0.5, 1.0), mapOf("ifs" to DoubleArray(24) { 0.5 }), mapOf("ifs" to Score(1.0, 0.1, 10)), null, null, 0.8)))
        val back = Learned.parse(l.toJson())!!
        assertEquals(l.models, back.models)
        assertEquals(0.5, back.leads.getValue(1).bias!!.getValue("ifs")[3], 0.0)
        assertTrue(back.leads.getValue(1).covariance[0][1].isNaN())
        assertNull(Learned.parse("{\"version\": 2}"))
    }
}
