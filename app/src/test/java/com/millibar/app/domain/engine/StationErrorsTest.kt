package com.millibar.app.domain.engine

import com.millibar.app.domain.WeatherFusionEngine
import com.millibar.app.domain.model.LiveStationKind
import com.millibar.app.domain.model.LiveStationReading
import com.millibar.app.domain.model.ModelId
import com.millibar.app.domain.model.RawHourlyPoint
import com.millibar.app.domain.model.RawModelForecast
import com.millibar.app.domain.model.RegionTag
import com.millibar.app.domain.model.SavedLocation
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs

class StationErrorsTest {
    private val now = 1_780_002_000L
    private fun st(id: String, km: Double, kind: LiveStationKind = LiveStationKind.DWD_SYNOP, age: Long = 1200, lat: Double = 49.4 + km / 111.0, elev: Double? = 110.0) =
        LiveStationReading(id, id, kind, lat, 8.69, elev, km, now - age, temperatureC = 5.0)

    @Test
    fun onlyFreshOfficialStationsWithAHeightAndNoTwinAirport() {
        val c = StationErrors.candidates(
            listOf(
                st("a", 5.0), st("b", 12.0), st("old", 8.0, age = 4 * 3600), st("far", 70.0), st("street", 3.0, LiveStationKind.CITIZEN_CLUSTER),
                st("noheight", 9.0, elev = null), st("airport", 5.5, LiveStationKind.AIRPORT_METAR, lat = 49.4 + 5.0 / 111.0 + 0.01),
                st("otherAirport", 30.0, LiveStationKind.AIRPORT_METAR), st("a", 5.0),
            ),
            now,
        )
        assertEquals(listOf("a", "b", "otherAirport"), c.map { it.id })
    }

    @Test
    fun theBlendAtAStationUsesShippedWeightsAndInterpolates() {
        val h = 1_780_000_200L / 3600L * 3600L
        val per = mapOf(
            ModelId.ICON_D2 to mapOf(h to 4.0, h + 3600 to 6.0),
            ModelId.GFS to mapOf(h to 8.0, h + 3600 to 8.0),
            ModelId.ICON_CH1 to mapOf(h to 5.0, h + 3600 to 5.0),
            ModelId.ICON_CH2 to mapOf(h to 50.0, h + 3600 to 50.0),
        )
        val mid = StationErrors.blendAt(per, h + 1800)!!
        // ICON-D2 at half past is 5.0; CH1 stands for the CH pair (CH2's absurd value is ignored); GFS weighs little.
        assertTrue("$mid", mid in 5.0..6.0)
        assertNull(StationErrors.blendAt(mapOf(ModelId.ICON_D2 to mapOf(h to 4.0)), h))
    }

    @Test
    fun theFusionShiftsNowAndFadesTheShiftOverTwelveHours() {
        val base = 1_780_002_000L / 3600L * 3600L
        val loc = SavedLocation(1, "Heidelberg", "", "DE", 49.41, 8.69, 114.0, RegionTag.DE_NORTH)
        fun m(id: ModelId) = RawModelForecast(id, base, points = (0..30).map { RawHourlyPoint(base + it * 3600L, temperature2m = 10.0) })
        val models = listOf(m(ModelId.ICON_D2), m(ModelId.ECMWF_IFS), m(ModelId.GFS), m(ModelId.AROME))
        // Six stations around all measure 2° less than the models said for them, 20 minutes ago.
        val samples = (0 until 6).map { CurrentAdjustment.Sample(Site("s$it", 49.41 + (it - 3) * 0.08, 8.69 + (it % 2) * 0.1, 120.0), 8.0, 10.0, base - 1200) }
        val plain = WeatherFusionEngine.fuse(loc, base, models)
        val shifted = WeatherFusionEngine.fuse(loc, base, models, currentSamples = samples)
        val d0 = shifted.hourly[0].tempC - plain.hourly[0].tempC
        val d6 = shifted.hourly[6].tempC - plain.hourly[6].tempC
        val d13 = shifted.hourly[13].tempC - plain.hourly[13].tempC
        assertTrue("$d0", d0 < -0.8 && d0 > -2.0)
        assertTrue("$d6", d6 > d0 && d6 < 0)
        assertEquals(0.0, d13, 1e-9)
        // The range moves with the value.
        assertEquals(shifted.hourly[0].tempP90C - shifted.hourly[0].tempC, plain.hourly[0].tempP90C - plain.hourly[0].tempC, 1e-9)
        // Fewer than five stations: no shift.
        assertTrue(abs(WeatherFusionEngine.fuse(loc, base, models, currentSamples = samples.take(4)).hourly[0].tempC - plain.hourly[0].tempC) < 1e-9)
    }
}

class StationChecksTest {
    private val now = 1_780_002_000L
    private fun st(id: String, lat: Double, t: Double, kind: LiveStationKind = LiveStationKind.ITALIAN_ARPA, elev: Double = 200.0) =
        LiveStationReading(id, id, kind, lat, 10.0, elev, (lat - 45.0) * 111.0, now - 900, temperatureC = t)

    @Test
    fun aReadingFarFromItsNeighboursIsDropped() {
        val ok = (0 until 6).map { st("s$it", 45.0 + it * 0.05, 8.0 + it * 0.2) }
        val broken = st("broken", 45.12, 25.0)
        val kept = StationErrors.dropGrossErrors(ok + broken).map { it.id }
        assertEquals(ok.map { it.id }, kept)
        // With fewer than five neighbours nothing can be judged.
        assertEquals(4, StationErrors.dropGrossErrors(ok.take(3) + broken).size)
    }

    @Test
    fun theSameStationFromTwoNetworksCountsOnce() {
        val arpa = st("arpa", 45.10, 8.0)
        val copy = st("mh_copy", 45.1005, 8.1)
        val c = StationErrors.candidates(listOf(arpa, copy, st("other", 45.3, 7.0)), now)
        assertEquals(listOf("arpa", "other"), c.map { it.id })
    }

    @Test
    fun meteoHubFixtureGivesOfficialStationsWithHeights() {
        val body = javaClass.getResource("/fixtures/meteohub_box.json")!!.readText()
        val r = com.millibar.app.data.remote.MeteoHubClient.parseLatest(body, kotlinx.serialization.json.Json { ignoreUnknownKeys = true }, 45.92, 10.22)
        assertTrue(r.isNotEmpty())
        assertTrue(r.none { it.id.startsWith("mh_mnw") })
        assertTrue(r.all { it.temperatureC!! in -40.0..45.0 && it.elevationM != null })
    }
}
