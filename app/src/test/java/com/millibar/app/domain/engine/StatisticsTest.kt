package com.millibar.app.domain.engine

import com.millibar.app.domain.model.WeatherVariable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.double
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Random
import kotlin.math.abs
import kotlin.math.sqrt

/** Ported from the dev app's StatisticsTest and SpreadTest: the port must give the Python analysis' numbers. */
class StatisticsTest {
    private val s = Statistics.shipped
    private val ref = Json.parseToJsonElement(javaClass.getResource("/fixtures/statistics_weights.json")!!.readText()).jsonObject

    @Test
    fun weightsMatchThePythonAnalysis() {
        for ((name, o) in ref) {
            val w = o.jsonObject.getValue("weights").jsonObject
            val got = s.weights(WeatherVariable.TEMPERATURE, w.keys.toList(), o.jsonObject.getValue("lead").jsonPrimitive.double)!!
            w.forEach { (m, x) -> assertEquals("$name $m", x.jsonPrimitive.double, got.getValue(m), 2e-3) }
        }
    }

    @Test
    fun weightsSumToOneAreNeverNegativeAndIgnoreUnknownModels() {
        for (lead in listOf(0.1, 1.5, 2.2, 4.0, 6.5, 9.0)) {
            val w = s.weights(WeatherVariable.TEMPERATURE, listOf("icon-d2", "icon", "ifs", "aifs", "gfs", "aicon", "unknown"), lead)!!
            assertEquals(1.0, w.values.sum(), 1e-9)
            assertTrue(w.values.all { it >= 0 })
            assertFalse("aicon" in w || "unknown" in w)
        }
    }

    @Test
    fun aShortRangeModelKeepsItsShareWithoutJumps() {
        val w = (0..25).map { s.weights(WeatherVariable.TEMPERATURE, listOf("icon-d2", "icon", "ifs", "aifs", "gfs", "gem"), 1 + it / 10.0)!!.getValue("icon-d2") }
        assertTrue("$w", w.all { it > 0.05 })
        w.zipWithNext().forEach { (a, b) -> assertTrue("$w", abs(a - b) < 0.06) }
    }

    @Test
    fun tooFewKnownModelsOrAnotherVariableMeansEqualWeights() {
        assertNull(s.weights(WeatherVariable.TEMPERATURE, listOf("aicon", "gfs"), 1.0))
        assertNull(s.weights(WeatherVariable.PRECIPITATION, listOf("gfs", "gem", "ifs"), 1.0))
    }

    @Test
    fun spreadGrowsWithLeadTimeAndKnowsItsArea() {
        assertEquals("DE", s.area(49.41, 8.69))
        assertEquals("IT", s.area(42.66, 13.70))
        assertEquals("IT", s.area(45.92, 10.22))
        val d = listOf(1.0, 3.0, 5.0, 7.0).map { s.spread(WeatherVariable.TEMPERATURE, 49.41, 8.69, it)!!.eightOfTen(1.0) }
        assertEquals(d.sorted(), d)
        assertTrue("$d", d[0] in 1.3..1.8)
        assertTrue("$d", d[3] in 2.8..3.6)
        assertFalse(s.measured(WeatherVariable.TEMPERATURE, 8.0))
        assertTrue(s.measured(WeatherVariable.TEMPERATURE, 7.0))
    }

    @Test
    fun dewPointHasWeightsAndCalibratedRanges() {
        assertNotNull(s.weights(WeatherVariable.DEW_POINT, listOf("icon-d2", "icon", "ifs", "aifs", "gfs", "gem"), 1.0))
        val d = listOf(1.0, 3.0, 5.0).map { s.spread(WeatherVariable.DEW_POINT, 49.41, 8.69, it)!!.eightOfTen(1.0) }
        assertEquals(d.sorted(), d)
        assertTrue("$d", d[0] in 1.0..1.6)
        assertTrue(s.spread(WeatherVariable.DEW_POINT, 42.66, 13.70, 1.0)!!.eightOfTen(1.0) > d[0])
        val v = s.spread(WeatherVariable.DEW_POINT, 48.21, 16.37, 1.0)!!.eightOfTen(1.0)
        assertTrue("$v", v in 1.2..1.8)
    }

    @Test
    fun rainChanceRisesWithShareAndAmountAndIsMarkedBeyondFiveDays() {
        val dry = s.rainChance(0.0, 0.0, 1.0)!!
        val some = s.rainChance(0.5, 2.0, 1.0)!!
        val wet = s.rainChance(1.0, 8.0, 1.0)!!
        assertTrue(dry.p < 0.05 && dry.p < some.p && some.p < wet.p && wet.p > 0.9)
        assertEquals(1.0, wet.eventMm, 0.0)
        assertTrue(s.rainChance(0.5, 2.0, 5.0)!!.checked)
        assertFalse(s.rainChance(0.5, 2.0, 6.0)!!.checked)
    }
}

class SpreadModelTest {
    private val r = Random(7)
    private val spreads = DoubleArray(4000) { 0.2 + 1.5 * r.nextDouble() }

    /** Truth: variance 0.5 + 2 x spread². */
    private val errors = DoubleArray(4000) { r.nextGaussian() * sqrt(0.5 + 2 * spreads[it] * spreads[it]) }

    @Test
    fun recoversAKnownRelationAndCoversEightOfTen() {
        val m = SpreadModel.fit(errors, spreads)!!
        assertEquals(0.5, m.a, 0.2)
        assertEquals(2.0, m.b, 0.25)
        assertEquals(0.80, SpreadModel.coverage(m, errors, spreads)!!, 0.02)
        assertTrue(SpreadModel.coverage(SpreadModel(0.0, 1.0, 0.0, 0.0), errors, spreads)!! < 0.65)
    }

    @Test
    fun thirdsGiveTheLabel() {
        val m = SpreadModel.fit(errors, spreads)!!
        assertEquals(listOf(SpreadLabel.LOW, SpreadLabel.MODERATE, SpreadLabel.HIGH), listOf(0.3, 0.95, 1.6).map(m::label))
    }

    @Test
    fun misleadingSpreadIsIgnored() {
        val m = SpreadModel.fit(DoubleArray(4000) { r.nextGaussian() * (2.5 - spreads[it]) }, spreads)!!
        assertEquals(0.0, m.b, 0.0)
        assertTrue(m.a > 0)
    }

    @Test
    fun tooLittleDataGivesNoRange() {
        assertNull(SpreadModel.fit(DoubleArray(100), DoubleArray(100)))
        assertNull(SpreadModel.spread(doubleArrayOf(1.0, Double.NaN, 2.0)))
    }
}
