package com.millibar.app.domain

import com.millibar.app.domain.model.CurrentObservation
import com.millibar.app.domain.model.ModelId
import com.millibar.app.domain.model.RawHourlyPoint
import com.millibar.app.domain.model.RawModelForecast
import com.millibar.app.domain.model.RegionTag
import com.millibar.app.domain.model.SavedLocation
import com.millibar.app.domain.model.WeatherVariable
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs

class WeatherFusionEngineTest {

    private val milan = SavedLocation(
        id = 1,
        name = "Milan",
        adminRegion = "Lombardy",
        countryCode = "IT",
        lat = 45.4642,
        lon = 9.1900,
        elevationM = 122.0,
        regionTag = RegionTag.IT_NORTH,
    )

    private val baseHour = 1_763_798_400L // 489944 * 3600, aligned to exact UTC hour

    @Test
    fun circularWindDirectionHandlesNorthWraparoundAndOpposingWinds() {
        val m1 = RawModelForecast(
            modelId = ModelId.ICON_2I,
            fetchedAtEpochSec = baseHour,
            points = listOf(
                RawHourlyPoint(baseHour, temperature2m = 15.0, windSpeed10mKmh = 20.0, windDirection10mDeg = 350.0),
                RawHourlyPoint(baseHour + 3600, temperature2m = 15.0, windSpeed10mKmh = 20.0, windDirection10mDeg = 90.0),
            ),
        )
        val m2 = RawModelForecast(
            modelId = ModelId.AROME,
            fetchedAtEpochSec = baseHour,
            points = listOf(
                RawHourlyPoint(baseHour, temperature2m = 15.0, windSpeed10mKmh = 20.0, windDirection10mDeg = 10.0),
                RawHourlyPoint(baseHour + 3600, temperature2m = 15.0, windSpeed10mKmh = 20.0, windDirection10mDeg = 270.0),
            ),
        )

        val fused = WeatherFusionEngine.fuse(milan, baseHour, listOf(m1, m2))
        val h0 = fused.hourly[0]
        val h1 = fused.hourly[1]

        // 350 deg and 10 deg must average near 0/360 deg (North), never 180 deg!
        val distToNorth = minOf(abs(h0.windDirectionDeg!! - 0.0), abs(h0.windDirectionDeg!! - 360.0))
        assertTrue("Expected direction near North, got ${h0.windDirectionDeg}", distToNorth < 5.0)
        assertFalse(h0.windDirectionVariable)

        // 90 deg vs 270 deg must flag Variable wind direction
        assertTrue(h1.windDirectionVariable)
    }

    @Test
    fun precipitationDoesNotSmearConvectivePeak() {
        // Two models predict a sharp 10 mm storm 1 hour apart (timing jitter)
        val m1 = RawModelForecast(
            modelId = ModelId.ICON_2I,
            fetchedAtEpochSec = baseHour,
            points = listOf(
                RawHourlyPoint(baseHour, temperature2m = 22.0, precipitationMm = 10.0),
                RawHourlyPoint(baseHour + 3600, temperature2m = 22.0, precipitationMm = 0.0),
            ),
        )
        val m2 = RawModelForecast(
            modelId = ModelId.AROME,
            fetchedAtEpochSec = baseHour,
            points = listOf(
                RawHourlyPoint(baseHour, temperature2m = 22.0, precipitationMm = 0.0),
                RawHourlyPoint(baseHour + 3600, temperature2m = 22.0, precipitationMm = 10.0),
            ),
        )

        val fused = WeatherFusionEngine.fuse(milan, baseHour, listOf(m1, m2))
        val h0 = fused.hourly[0]
        // Hourly chance = share of the models wet in that hour (1 of 2)
        assertEquals(50, h0.precipProbPct)
        // Conditional median of wet models is 10.0 mm (NOT smeared to 5.0 mm!)
        assertEquals(10.0, h0.precipConditionalMm, 0.01)
    }

    @Test
    fun bimodalCloudCoverFlagsPoValleyFogUncertaintyInsteadOfFiftyPercent() {
        val highRes = RawModelForecast(
            modelId = ModelId.ICON_CH1, // 1 km
            fetchedAtEpochSec = baseHour,
            points = listOf(RawHourlyPoint(baseHour, temperature2m = 4.0, dewPoint2m = 3.5, cloudCoverPct = 98.0, windSpeed10mKmh = 3.0)),
        )
        val coarse = RawModelForecast(
            modelId = ModelId.ECMWF_IFS, // 9 km
            fetchedAtEpochSec = baseHour,
            points = listOf(RawHourlyPoint(baseHour, temperature2m = 6.0, dewPoint2m = 4.0, cloudCoverPct = 5.0, windSpeed10mKmh = 4.0)),
        )
        val third = RawModelForecast(
            modelId = ModelId.ICON_2I,
            fetchedAtEpochSec = baseHour,
            points = listOf(RawHourlyPoint(baseHour, temperature2m = 4.5, dewPoint2m = 3.8, cloudCoverPct = 95.0, windSpeed10mKmh = 3.0)),
        )
        val fused = WeatherFusionEngine.fuse(milan, baseHour, listOf(highRes, coarse, third))
        val h0 = fused.hourly[0]
        // The split is flagged for the Models tab and the day note
        assertTrue(h0.cloudBimodalFogRisk)
        // The median follows the majority (95%) instead of averaging to a "partly cloudy" 66% (median: dev app 6f, replay)
        assertEquals(95.0, h0.cloudCoverPct, 0.1)
    }

    @Test
    fun dewPointMergePreservesThermodynamicHumidityConsistency() {
        val m1 = RawModelForecast(
            modelId = ModelId.ICON_2I,
            fetchedAtEpochSec = baseHour,
            points = listOf(RawHourlyPoint(baseHour, temperature2m = 20.0, dewPoint2m = 15.0)),
        )
        val m2 = RawModelForecast(
            modelId = ModelId.ECMWF_AIFS,
            fetchedAtEpochSec = baseHour,
            points = listOf(RawHourlyPoint(baseHour, temperature2m = 20.0, dewPoint2m = 15.0)),
        )
        val fused = WeatherFusionEngine.fuse(milan, baseHour, listOf(m1, m2))
        val h0 = fused.hourly[0]
        assertTrue(h0.dewPointC <= h0.tempC)
        // At T=20 C and Td=15 C, RH is ~73%
        assertEquals(73.0, h0.relativeHumidityPct, 1.5)
    }

    @Test
    fun aSingleStationAndItsBiasRecordNoLongerShiftTheBlend() {
        // Correcting from one nearby station made temperature worse in every test area (dev app Phase 0, 5 and 6d); the replayed
        // v0.1.1 self-calibration was worse at 17 of 23 stations (Dec 2026). Only pooled stations correct the blend now.
        val m1 = RawModelForecast(
            modelId = ModelId.ICON_2I,
            fetchedAtEpochSec = baseHour,
            points = listOf(
                RawHourlyPoint(baseHour, temperature2m = 20.0),
                RawHourlyPoint(baseHour + 5 * 3600, temperature2m = 22.0),
            ),
        )
        val obs = CurrentObservation(
            sourceLabel = "Test Station",
            stationName = "Test",
            stationDistanceKm = 1.0,
            stationElevationM = 122.0,
            observedAtEpochSec = baseHour,
            temperatureC = 18.0,
        )
        val warmBias = mapOf(
            (ModelId.ICON_2I to WeatherVariable.TEMPERATURE) to CalibrationEngine.CalibrationRecord(
                modelId = ModelId.ICON_2I,
                variable = WeatherVariable.TEMPERATURE,
                sampleCount = 12,
                ewmaBias = 2.0,
                ewmaMae = 2.0,
                ewmaRmseSq = 4.0,
            ),
        )
        val fused = WeatherFusionEngine.fuse(milan, baseHour, listOf(m1), currentObservation = obs, calibrationRecords = warmBias, applyCalibration = true)
        assertEquals(20.0, fused.hourly[0].tempC, 0.05)
        assertEquals(22.0, fused.hourly[1].tempC, 0.05)
        // The record is still shown in the Models tab
        assertEquals(2.0, fused.calibrationSummaries.first { it.modelId == ModelId.ICON_2I && it.variable == WeatherVariable.TEMPERATURE }.ewmaBias, 1e-9)

        // Station > 40 km away (48 km) must be ignored and stripped from bundle.currentObservation
        val farObs = obs.copy(stationDistanceKm = 48.0, temperatureC = 5.0)
        val withFarObs = WeatherFusionEngine.fuse(milan, baseHour, listOf(m1), currentObservation = farObs, applyCalibration = false)
        assertEquals(null, withFarObs.currentObservation)
        assertEquals(20.0, withFarObs.hourly[0].tempC, 0.05)
    }

    @Test
    fun temperatureUsesShippedWeightsAndACalibratedRange() {
        fun t(id: ModelId, x: Double) = RawModelForecast(id, baseHour, points = (0..30).map { RawHourlyPoint(baseHour + it * 3600L, temperature2m = x) })
        val fused = WeatherFusionEngine.fuse(milan, baseHour, listOf(t(ModelId.ICON_D2, 4.0), t(ModelId.GFS, 6.0), t(ModelId.ECMWF_IFS, 5.0), t(ModelId.GEM, 7.0)))
        val h = fused.hourly[24]
        // ICON-D2 has by far the smallest errors one day ahead, so the blend lies near it, not at the plain mean (5.5).
        assertTrue("${h.tempC}", h.tempC < 5.0)
        // An honest 80% range: wider than the models' own 10–90% spread.
        assertTrue(h.tempP10C < h.tempC && h.tempC < h.tempP90C)
        assertTrue(h.tempP90C - h.tempP10C > 7.0 * 0.8 - 4.0 * 1.2)
    }

    @Test
    fun noJumpWhereAModelEnds() {
        fun t(id: ModelId, x: Double, hours: Int) = RawModelForecast(id, baseHour, points = (0 until hours).map { RawHourlyPoint(baseHour + it * 3600L, temperature2m = x) })
        val fused = WeatherFusionEngine.fuse(milan, baseHour, listOf(t(ModelId.ICON_D2, 0.0, 48), t(ModelId.GFS, 6.0, 120), t(ModelId.ECMWF_IFS, 6.0, 120), t(ModelId.GEM, 6.0, 120)))
        val x = fused.hourly.map { it.tempC }
        x.zipWithNext().forEach { (a, b) -> assertTrue("$a -> $b", abs(b - a) < 1.0) }
    }

    @Test
    fun dailyRainChanceIsCalibratedAndTotalsUseFullDays() {
        // Four models wet all day, two dry: the chance is calibrated, the total is the middle of the models' own totals.
        val zone = java.time.ZoneId.of("Europe/Rome")
        val start = java.time.LocalDate.of(2026, 6, 10).atStartOfDay(zone).toEpochSecond()
        fun m(id: ModelId, mmPerHour: Double) = RawModelForecast(id, start, timezoneId = "Europe/Rome", points = (0 until 72).map { RawHourlyPoint(start + it * 3600L, temperature2m = 18.0, precipitationMm = mmPerHour) })
        val fused = WeatherFusionEngine.fuse(
            milan, start - 86_400L,
            listOf(m(ModelId.ICON_2I, 0.5), m(ModelId.ICON_D2, 0.4), m(ModelId.AROME, 0.3), m(ModelId.ECMWF_IFS, 0.2), m(ModelId.GFS, 0.0), m(ModelId.GEM, 0.0)),
        )
        val d = fused.daily.first { it.dateIso == "2026-06-11" }
        assertTrue("${d.precipProbMaxPct}", d.precipProbMaxPct in 55..95)
        assertEquals(0, d.precipProbMaxPct % 5)
        assertEquals(median(listOf(12.0, 9.6, 7.2, 4.8, 0.0, 0.0)), d.precipExpectedSumMm, 0.01)
    }

    @Test
    fun dailySunshineIsTheModelsMedianTimesTheMeasuredShare() {
        // Three models with 20, 30 and 40 minutes of sun in every hour: the median day has 12 h, the shipped factor cuts it.
        val zone = java.time.ZoneId.of("Europe/Rome")
        val start = java.time.LocalDate.of(2026, 6, 10).atStartOfDay(zone).toEpochSecond()
        fun m(id: ModelId, sunMinutes: Double, hours: Int = 72) = RawModelForecast(id, start, timezoneId = "Europe/Rome",
            points = (0 until hours).map { RawHourlyPoint(start + it * 3600L, temperature2m = 18.0, sunshineSec = sunMinutes * 60) })
        val now = start - 86_400L
        val fused = WeatherFusionEngine.fuse(milan, now, listOf(m(ModelId.ICON_2I, 20.0), m(ModelId.ECMWF_IFS, 30.0), m(ModelId.GFS, 40.0)))
        val d = fused.daily.first { it.dateIso == "2026-06-11" }
        val mid = ((start + 86_400L - now) + (start + 2 * 86_400L - 3600L - now)) / 2.0 / 86_400.0
        assertEquals(12.0 * com.millibar.app.domain.engine.Statistics.shipped.sunshineFactor(mid)!!, d.sunshineHours!!, 1e-6)
        assertTrue("the models show too much sun", d.sunshineHours!! < 12.0)
        // A day only one model covers in full has no figure.
        val one = WeatherFusionEngine.fuse(milan, now, listOf(m(ModelId.ICON_2I, 20.0), m(ModelId.ECMWF_IFS, 30.0, hours = 30)))
        assertEquals(null, one.daily.first { it.dateIso == "2026-06-11" }.sunshineHours)
    }

    private fun median(v: List<Double>) = v.sorted().let { (it[it.size / 2 - 1] + it[it.size / 2]) / 2 }

    @Test
    fun hyperShortNowcastFuses15MinModelsAndCrossFadesDwdRadar() {
        val m1 = RawModelForecast(
            modelId = ModelId.ICON_D2,
            fetchedAtEpochSec = baseHour,
            points = (0..6).map { RawHourlyPoint(baseHour + it * 3600L, temperature2m = 12.0, precipitationMm = 0.0) },
        )
        val fused = WeatherFusionEngine.fuse(milan, baseHour, listOf(m1))

        val minutely = listOf(
            com.millibar.app.domain.model.RawMinutely15ModelSeries(
                modelId = ModelId.ICON_D2,
                points = (0 until 24).map { idx ->
                    com.millibar.app.domain.model.RawMinutely15Point(
                        epochSec = baseHour + idx * 900L,
                        tempC = 12.0 - idx * 0.1,
                        precipMm15m = if (idx in 4..7) 0.5 else 0.0, // 0.5 mm / 15m = 2.0 mm/h
                        windGustKmh = 25.0,
                    )
                },
            ),
        )
        val radarFrames = listOf(
            com.millibar.app.domain.model.RadarNowcastPoint(baseHour, precipMm5Min = 0.30),
            com.millibar.app.domain.model.RadarNowcastPoint(baseHour + 300L, precipMm5Min = 0.30),
            com.millibar.app.domain.model.RadarNowcastPoint(baseHour + 600L, precipMm5Min = 0.30),
        ) // 0.90 mm in 15m -> 3.6 mm/h at step 0!

        val hs = WeatherFusionEngine.fuseHyperShortNowcast(baseHour, minutely, radarFrames, fused.hourly)!!
        assertEquals(24, hs.points.size)
        assertTrue(hs.points[0].isRadarObserved)
        assertEquals(3.6, hs.points[0].precipRateMmH, 0.05)
        assertEquals(2.0, hs.points[5].precipRateMmH, 0.05)
        assertTrue(hs.hasActivePrecip)
    }
}
