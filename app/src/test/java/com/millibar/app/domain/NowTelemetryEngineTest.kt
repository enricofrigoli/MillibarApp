package com.millibar.app.domain

import com.millibar.app.domain.model.AirQualityHourlyPoint
import com.millibar.app.domain.model.AirQualitySnapshot
import com.millibar.app.domain.model.LiveStationKind
import com.millibar.app.domain.model.LiveStationReading
import com.millibar.app.domain.model.ModelId
import com.millibar.app.domain.model.OfficialAqStationReading
import com.millibar.app.domain.model.RawHourlyPoint
import com.millibar.app.domain.model.RawLiveTelemetry
import com.millibar.app.domain.model.RawModelForecast
import com.millibar.app.domain.model.RegionTag
import com.millibar.app.domain.model.SatelliteRadiationPoint
import com.millibar.app.domain.model.SavedLocation
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.ZoneOffset

class NowTelemetryEngineTest {

    private val milan = SavedLocation(
        id = 1,
        name = "Milan",
        adminRegion = "Lombardy",
        countryCode = "IT",
        lat = 45.4642,
        lon = 9.1900,
        elevationM = 120.0,
        regionTag = RegionTag.IT_NORTH,
    )

    private val piancogno = SavedLocation(
        id = 2,
        name = "Piancogno",
        adminRegion = "Lombardy",
        countryCode = "IT",
        lat = 45.9197,
        lon = 10.2253,
        elevationM = 240.0,
        regionTag = RegionTag.IT_NORTH,
    )

    private val baseHour = 1_763_798_400L

    @Test
    fun ranksClosestModelAgainstOfficialStationAndComputes3TierAqDeltas() {
        val mIcon2i = RawModelForecast(
            modelId = ModelId.ICON_2I,
            fetchedAtEpochSec = baseHour,
            points = (0..5).map { i ->
                RawHourlyPoint(
                    epochHour = baseHour + i * 3600L,
                    temperature2m = 10.3,
                    dewPoint2m = 6.0,
                    windSpeed10mKmh = 12.0,
                    solarRadiationWm2 = 300.0,
                    pressureMslHpa = 1020.0 - i * 1.2,
                )
            },
        )
        val mGfs = RawModelForecast(
            modelId = ModelId.GFS,
            fetchedAtEpochSec = baseHour,
            points = (0..5).map { i ->
                RawHourlyPoint(
                    epochHour = baseHour + i * 3600L,
                    temperature2m = 7.2,
                    dewPoint2m = 5.0,
                    windSpeed10mKmh = 18.0,
                    solarRadiationWm2 = 220.0,
                    pressureMslHpa = 1020.0 - i * 1.2,
                )
            },
        )

        val fused = WeatherFusionEngine.fuse(milan, baseHour, listOf(mIcon2i, mGfs))

        val linateMetar = LiveStationReading(
            id = "LIML",
            name = "Milan/Linate (LIML)",
            kind = LiveStationKind.AIRPORT_METAR,
            lat = 45.445,
            lon = 9.276,
            elevationM = 108.0,
            distanceKm = 6.8,
            observedAtEpochSec = baseHour - 600L,
            temperatureC = 10.1,
            dewPointC = 6.0,
            windSpeedKmh = 11.0,
            pressureMslHpa = 1020.0,
        )
        val streetCluster = LiveStationReading(
            id = "sc_4km",
            name = "Street Sensors (14 within 4 km)",
            kind = LiveStationKind.CITIZEN_CLUSTER,
            lat = milan.lat,
            lon = milan.lon,
            elevationM = 120.0,
            distanceKm = 1.8,
            observedAtEpochSec = baseHour - 120L,
            temperatureC = 10.4,
            relativeHumidityPct = 82.0,
            pm25 = 38.0,
            pm10 = 54.0,
            sensorCount = 14,
            humidityHighForPm = true,
        )
        val officialAq = OfficialAqStationReading(
            stationId = "ARPA_LO_501",
            stationName = "Milano v.Marche (MI)",
            networkLabel = "ARPA Lombardia Official",
            settingLabel = "regulatory",
            distanceKm = 3.5,
            observedAtEpochSec = baseHour - 300L,
            pm25 = 29.0,
            pm10 = 44.0,
            no2 = 52.0,
        )

        val aq = AirQualitySnapshot(
            europeanAqi = 52,
            pm25 = 22.0,
            pm10 = 34.0,
            no2 = 45.0,
            ozone = 30.0,
            dust = 28.0,
            uvIndex = 3.4,
            uvIndexClearSky = 4.2,
            birchPollen = 18.0,
            hourlySeries = listOf(
                AirQualityHourlyPoint(baseHour, europeanAqi = 52, uvIndex = 3.4, uvClearSky = 4.2),
                AirQualityHourlyPoint(baseHour + 3600L, europeanAqi = 28, uvIndex = 3.1, uvClearSky = 3.8),
                AirQualityHourlyPoint(baseHour + 7200L, europeanAqi = 24, uvIndex = 1.5, uvClearSky = 2.0),
            ),
        )

        val telemetry = RawLiveTelemetry(
            fetchedAtEpochSec = baseHour,
            stations = listOf(linateMetar, streetCluster),
            satelliteRadiation = listOf(SatelliteRadiationPoint(baseHour, shortwaveWm2 = 275.0)),
            officialAqStation = officialAq,
        )

        val summary = NowTelemetryEngine.buildSummary(
            location = milan,
            nowEpochSec = baseHour,
            hourlyConsensus = fused.hourly,
            rawModels = listOf(mIcon2i, mGfs),
            airQuality = aq,
            liveTelemetry = telemetry,
            timeZone = ZoneOffset.UTC,
        )

        assertNotNull(summary)
        assertEquals(ModelId.ICON_2I, summary!!.closestModelRightNow)
        assertEquals(2, summary.modelResiduals.size)
        assertEquals(ModelId.ICON_2I, summary.modelResiduals.first().modelId)

        val aqSummary = summary.airQualityNow!!
        assertEquals(16.0, aqSummary.deltaPm25StreetVsCams!!, 0.1)
        assertEquals(10.0, aqSummary.deltaPm10OfficialVsCams!!, 0.1)
        assertEquals("Milano v.Marche (MI)", aqSummary.officialStation?.stationName)
        assertTrue(aqSummary.streetHumidityWarning)
        assertEquals("Birch", aqSummary.activePollens.first().first)

        assertEquals(275.0, summary.radiationNow.satelliteObservedWm2!!, 0.1)
        assertTrue(summary.radiationNow.uvProtectionWindow.contains("UV ≥ 3"))
        assertTrue(summary.pressureTrendLabel.contains("Falling"))
    }

    @Test
    fun listsStationsWithin40KmAndTakesTheReferenceWithin20KmAnd250m() {
        val mIcon2i = RawModelForecast(
            modelId = ModelId.ICON_2I,
            fetchedAtEpochSec = baseHour,
            points = listOf(RawHourlyPoint(epochHour = baseHour, temperature2m = 6.0)),
        )
        val fused = WeatherFusionEngine.fuse(piancogno, baseHour, listOf(mIcon2i))

        val bergamoFarMetar = LiveStationReading(
            id = "LIME",
            name = "Bergamo/Orio al Serio (LIME)",
            kind = LiveStationKind.AIRPORT_METAR,
            lat = 45.6739,
            lon = 9.7042,
            elevationM = 238.0,
            distanceKm = 48.6, // > 40 km! Must NEVER be shown!
            observedAtEpochSec = baseHour - 300L,
            temperatureC = 9.5,
        )

        // Case A: Only a > 40 km station is returned -> must hide all stations and leave referenceStation null
        val summaryFarOnly = NowTelemetryEngine.buildSummary(
            location = piancogno,
            nowEpochSec = baseHour,
            hourlyConsensus = fused.hourly,
            rawModels = listOf(mIcon2i),
            airQuality = null,
            liveTelemetry = RawLiveTelemetry(baseHour, stations = listOf(bergamoFarMetar)),
        )!!
        assertNull(summaryFarOnly.referenceStation)
        assertTrue(summaryFarOnly.nearbyStations.isEmpty())

        // Case B: Close ARPA station (Bienno Piazze, 5.2 km) + far METAR (48.6 km) -> only Bienno kept!
        val biennoArpa = LiveStationReading(
            id = "arpa_lom_1692",
            name = "Bienno Piazze (BS)",
            kind = LiveStationKind.ITALIAN_ARPA,
            lat = 45.936,
            lon = 10.289,
            elevationM = 472.0,
            distanceKm = 5.2,
            observedAtEpochSec = baseHour - 600L,
            temperatureC = 5.5,
        )
        val summaryMixed = NowTelemetryEngine.buildSummary(
            location = piancogno,
            nowEpochSec = baseHour,
            hourlyConsensus = fused.hourly,
            rawModels = listOf(mIcon2i),
            airQuality = null,
            liveTelemetry = RawLiveTelemetry(baseHour, stations = listOf(bergamoFarMetar, biennoArpa)),
        )!!
        // Bienno, 232 m above Piancogno, stands for it (20 km and 250 m rule; the replay found Bienno far better than the models
        // for the Val Camonica floor).
        assertEquals("Bienno Piazze (BS)", summaryMixed.referenceStation?.name)
        assertEquals(1, summaryMixed.nearbyStations.size)
        assertEquals("Bienno Piazze (BS)", summaryMixed.nearbyStations.single().name)

        // Case C: a closer match in height wins (score: distance plus 5 km per 100 m).
        val darfo = biennoArpa.copy(id = "arpa_lom_100", name = "Darfo Boario Terme (BS)", elevationM = 220.0, distanceKm = 12.0)
        val summaryNear = NowTelemetryEngine.buildSummary(
            location = piancogno,
            nowEpochSec = baseHour,
            hourlyConsensus = fused.hourly,
            rawModels = listOf(mIcon2i),
            airQuality = null,
            liveTelemetry = RawLiveTelemetry(baseHour, stations = listOf(bergamoFarMetar, biennoArpa, darfo)),
        )!!
        assertEquals("Darfo Boario Terme (BS)", summaryNear.referenceStation?.name)
        assertEquals(2, summaryNear.nearbyStations.size)
    }
}
