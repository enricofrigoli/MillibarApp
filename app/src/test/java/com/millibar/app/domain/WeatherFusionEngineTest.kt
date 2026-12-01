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
    fun precipitationDoesNotSmearConvectivePeakAndUsesSlidingWindowPop() {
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
        // Sliding +-1h window sees both models predicting rain near h0 -> PoP = 100%
        assertEquals(100, h0.precipProbPct)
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
        val fused = WeatherFusionEngine.fuse(milan, baseHour, listOf(highRes, coarse))
        val h0 = fused.hourly[0]
        assertTrue(h0.cloudBimodalFogRisk)
        // Should pick 1 km model's overcast value (98%) instead of averaging to ~51%
        assertEquals(98.0, h0.cloudCoverPct, 0.1)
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
    fun stationObservationAnchorsHourZeroAndCalibrationShiftsConsensus() {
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

        val uncalibrated = WeatherFusionEngine.fuse(milan, baseHour, listOf(m1), currentObservation = obs, calibrationRecords = warmBias, applyCalibration = false)
        val calibrated = WeatherFusionEngine.fuse(milan, baseHour, listOf(m1), currentObservation = obs, calibrationRecords = warmBias, applyCalibration = true)

        // Hour 0 is anchored toward the 18 C station observation
        assertEquals(18.0, uncalibrated.hourly[0].tempC, 0.2)
        // Hour +5 has no obs anchor decay; calibration subtracts 0.7 * 2.0 = 1.4 C
        assertEquals(22.0, uncalibrated.hourly[1].tempC, 0.05)
        assertEquals(20.6, calibrated.hourly[1].tempC, 0.05)

        // Station > 40 km away (48 km) must be ignored and stripped from bundle.currentObservation
        val farObs = obs.copy(stationDistanceKm = 48.0, temperatureC = 5.0)
        val withFarObs = WeatherFusionEngine.fuse(milan, baseHour, listOf(m1), currentObservation = farObs, applyCalibration = false)
        assertEquals(null, withFarObs.currentObservation)
        assertEquals(20.0, withFarObs.hourly[0].tempC, 0.05)
    }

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
