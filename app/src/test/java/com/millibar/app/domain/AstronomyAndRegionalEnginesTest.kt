package com.millibar.app.domain

import com.millibar.app.data.remote.RadarMapClient
import com.millibar.app.domain.model.AvalancheBulletinSummary
import com.millibar.app.domain.model.ForecastTrendDirection
import com.millibar.app.domain.model.LiveStationKind
import com.millibar.app.domain.model.LiveStationReading
import com.millibar.app.domain.model.ModelId
import com.millibar.app.domain.model.PreviousRunHourlyPoint
import com.millibar.app.domain.model.RawHourlyPoint
import com.millibar.app.domain.model.RawModelForecast
import com.millibar.app.domain.model.RawPreviousRunsSeries
import com.millibar.app.domain.model.RawRegionalContext
import com.millibar.app.domain.model.RegionTag
import com.millibar.app.domain.model.SavedLocation
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.ZoneOffset

class AstronomyAndRegionalEnginesTest {

    private val munichZone = ZoneId.of("Europe/Berlin")

    @Test
    fun astronomyComputesAccurateSunriseSunsetAndSeasonalDaylightDeltas() {
        // Late November in Munich (48.137N, 11.576E): days are getting shorter (~9h daylight, negative delta)
        val novEpoch = LocalDateTime.of(2026, 11, 29, 12, 15).atZone(munichZone).toEpochSecond()
        val novAstro = AstronomyEngine.compute(48.1372, 11.5756, novEpoch, munichZone)

        assertNotNull(novAstro.sunriseEpochSec)
        assertNotNull(novAstro.sunsetEpochSec)
        assertTrue(novAstro.sunriseEpochSec!! < novAstro.solarNoonEpochSec)
        assertTrue(novAstro.solarNoonEpochSec < novAstro.sunsetEpochSec!!)
        // Daylight in Munich on Nov 29 is ~8h 40m (between 8h and 9.5h)
        assertTrue(novAstro.daylightSeconds in (8 * 3600L)..(10 * 3600L))
        // Before winter solstice, daylight shrinks by ~1-3 minutes per day
        assertTrue("Expected negative daylight delta in Nov, got ${novAstro.daylightDeltaVsYesterdaySec}", novAstro.daylightDeltaVsYesterdaySec in -240L..-30L)
        assertTrue(novAstro.isSunUp)
        assertTrue(novAstro.moon.illuminationPct in 0..100)

        // Mid April in Munich: days are getting longer (positive delta)
        val aprEpoch = LocalDateTime.of(2026, 4, 15, 12, 15).atZone(munichZone).toEpochSecond()
        val aprAstro = AstronomyEngine.compute(48.1372, 11.5756, aprEpoch, munichZone)
        assertTrue("Expected positive daylight delta in Apr, got ${aprAstro.daylightDeltaVsYesterdaySec}", aprAstro.daylightDeltaVsYesterdaySec in 120L..300L)
    }

    @Test
    fun forecastTrendEngineDetectsWarmerAndWetterShifts() {
        val base = 1_763_798_400L
        val loc = SavedLocation(
            id = 1,
            name = "Munich",
            countryCode = "DE",
            lat = 48.1372,
            lon = 11.5756,
            elevationM = 519.0,
            regionTag = RegionTag.DE_SOUTH,
        )
        val raw = RawModelForecast(
            modelId = ModelId.ICON_D2,
            fetchedAtEpochSec = base,
            points = (0..48).map { h ->
                RawHourlyPoint(epochHour = base + h * 3600L, temperature2m = 10.0, precipitationMm = 0.0)
            },
        )
        val fused = WeatherFusionEngine.fuse(loc, base, listOf(raw))

        val prevSeries = RawPreviousRunsSeries(
            fetchedAtEpochSec = base,
            sourceLabel = "Test Previous Runs",
            points = (0..48).map { h ->
                PreviousRunHourlyPoint(
                    epochHour = base + h * 3600L,
                    currentTempC = 10.0,
                    prev24hTempC = 7.4, // Current run is +2.6 C warmer than 24h ago!
                    prev48hTempC = 6.5,
                    currentPrecipMm = 0.0,
                    prev24hPrecipMm = 0.0,
                )
            },
        )

        val (trend, annotatedDaily) = ForecastTrendEngine.buildTrendAndAnnotateDaily(
            nowEpochSec = base,
            hourlyConsensus = fused.hourly,
            dailyConsensus = fused.daily,
            previousRuns = prevSeries,
        )

        assertNotNull(trend)
        assertEquals(ForecastTrendDirection.WARMER, trend!!.direction)
        assertEquals(2.6, trend.meanTempDelta24hC, 0.05)
        assertTrue(annotatedDaily.any { (it.tempTrend24hDeltaC ?: 0.0) > 2.0 })
    }

    @Test
    fun alpineEngineDetectsNorthFoehnFavonioAndWetBulbSnowLine() {
        val base = 1_763_798_400L
        val piancogno = SavedLocation(
            id = 2,
            name = "Piancogno",
            adminRegion = "Lombardy",
            countryCode = "IT",
            lat = 45.9197,
            lon = 10.2253,
            elevationM = 650.0,
            regionTag = RegionTag.IT_NORTH,
        )
        val model = RawModelForecast(
            modelId = ModelId.ICON_2I,
            fetchedAtEpochSec = base,
            points = (0..24).map { h ->
                RawHourlyPoint(
                    epochHour = base + h * 3600L,
                    temperature2m = 6.0,
                    dewPoint2m = -4.0,
                    snowfallCm = 0.5,
                    snowDepthCm = 12.0,
                    freezingLevelM = 1800.0,
                    windGusts10mKmh = 58.0,
                )
            },
        )
        val fused = WeatherFusionEngine.fuse(piancogno, base, listOf(model))
        val snowGauge = LiveStationReading(
            id = "m3r_snow",
            name = "Passo Tonale",
            kind = LiveStationKind.ITALIAN_ARPA,
            lat = 46.25,
            lon = 10.58,
            elevationM = 1880.0,
            distanceKm = 28.0,
            observedAtEpochSec = base,
            temperatureC = -1.0,
            snowDepthCm = 42.0,
        )
        val ctx = RawRegionalContext(
            fetchedAtEpochSec = base,
            transAlpineDeltaPHpa = -6.8, // Munich 6.8 hPa higher than Lugano -> North Foehn (Favonio)!
            adriaticBoraDeltaPHpa = 1.2,
            avalancheBulletin = AvalancheBulletinSummary(
                source = "Avalanche.report",
                regionName = "Adamello",
                dangerLevel = 3,
                dangerLabel = "3 — Considerable",
                elevationBand = "Above 2200m",
                primaryProblem = "Wind slab",
            ),
        )

        val summary = AlpineAndRegionalWindEngine.buildSummary(piancogno, fused.hourly, listOf(snowGauge), ctx)
        assertNotNull(summary)
        assertEquals(42.0, summary!!.observedStationSnowDepthCm!!, 0.1)
        assertTrue(summary.snowLineWetBulbM!! < summary.freezingLevelM!!)
        val foehn = summary.regionalWinds.first()
        assertTrue(foehn.active)
        assertTrue(foehn.name.contains("North Foehn"))
        assertEquals(3, summary.avalanche?.dangerLevel)
    }

    @Test
    fun radarMapOverzoomClampsToZoom7AndCropsExactSubQuadrant() {
        // At z=9 (2 zoom levels deeper than z=7 -> 4x4 subgrid -> 64x64 sub-quadrant)
        val req = RadarMapClient.buildRadarTileRequest(
            host = "https://tilecache.rainviewer.com",
            framePath = "/v2/radar/abc",
            z = 9,
            x = 273, // 273 = 68 * 4 + 1 -> rx=68, subX = 1 * 64 = 64
            y = 182, // 182 = 45 * 4 + 2 -> ry=45, subY = 2 * 64 = 128
        )
        assertEquals("https://tilecache.rainviewer.com/v2/radar/abc/256/7/68/45/2/1_1.png", req.url)
        assertEquals(64, req.srcSize)
        assertEquals(64, req.srcX)
        assertEquals(128, req.srcY)

        // Web-Mercator round-trip check
        val (px, py) = RadarMapClient.latLonToGlobalPixel(45.9197, 10.2253, 8)
        val (lat2, lon2) = RadarMapClient.globalPixelToLatLon(px, py, 8)
        assertEquals(45.9197, lat2, 0.001)
        assertEquals(10.2253, lon2, 0.001)
    }

    @Test
    fun pollutantScaleBandsAndDwdRadarFootprintBehaveCorrectly() {
        val pm25 = com.millibar.app.ui.components.PollutantScales.PM25
        assertEquals(0, pm25.bandIndex(6.0))   // Good (<= 10)
        assertEquals(1, pm25.bandIndex(15.0))  // Fair (10..20)
        assertEquals(2, pm25.bandIndex(22.0))  // Moderate (20..25)
        assertEquals(3, pm25.bandIndex(38.0))  // Poor (25..50)
        assertEquals(4, pm25.bandIndex(65.0))  // Very Poor (> 50)

        // Exact boundary 10.0 µg/m³ sits at the end of segment 0 (20% of bar width)
        assertEquals(0.20f, pm25.normalizedMarkerPosition(10.0), 0.01f)
        // Exact boundary 25.0 µg/m³ sits at the end of segment 2 (60% of bar width)
        assertEquals(0.60f, pm25.normalizedMarkerPosition(25.0), 0.01f)

        // DWD 1 km radar grid covers Germany + South Tyrol (Bolzano 46.5N), excludes Rome (41.9N)
        assertTrue(com.millibar.app.data.remote.BrightSkyClient.supportsDwdRadarGrid(50.94, 6.96))
        assertTrue(com.millibar.app.data.remote.BrightSkyClient.supportsDwdRadarGrid(46.50, 11.35))
        assertTrue(!com.millibar.app.data.remote.BrightSkyClient.supportsDwdRadarGrid(41.90, 12.50))
    }

    @Test
    fun past24hHistoryAggregatesAllFiveVariablesCorrectly() {
        val base = 1_763_798_400L
        val loc = SavedLocation(
            id = 3,
            name = "Munich",
            adminRegion = "Bavaria",
            countryCode = "DE",
            lat = 48.1351,
            lon = 11.5820,
            elevationM = 519.0,
            regionTag = RegionTag.DE_SOUTH,
        )
        val model = RawModelForecast(
            modelId = ModelId.ICON_D2,
            fetchedAtEpochSec = base,
            points = (0..12).map { h ->
                RawHourlyPoint(
                    epochHour = base + h * 3600L,
                    temperature2m = 4.0,
                    dewPoint2m = 1.0,
                    relativeHumidity2m = 80.0,
                )
            },
        )
        val fused = WeatherFusionEngine.fuse(loc, base, listOf(model))
        val pastPts = (0..24).map { i ->
            com.millibar.app.domain.model.Past24hHourlyPoint(
                epochHour = base - (24 - i) * 3600L,
                tempC = 2.0 + i * 0.25, // 2.0 .. 8.0
                precipMm = if (i in 10..13) 1.5 else 0.0, // 4 hours * 1.5 = 6.0 mm
                relativeHumidityPct = 60.0 + (i % 5) * 5.0, // 60 .. 80
                solarRadiationWm2 = if (i in 10..13) 250.0 else 0.0, // 4 hours * 250 = 1.0 kWh/m2
                windSpeedKmh = 10.0 + i * 0.5, // max 22.0
                windGustKmh = 18.0 + i * 1.0, // max 42.0
            )
        }
        val telemetry = com.millibar.app.domain.model.RawLiveTelemetry(
            fetchedAtEpochSec = base,
            past24hPoints = pastPts,
            past24hSourceLabel = "DWD SYNOP · München-Stadt (4.3 km)",
            past24hIsStationObserved = true,
        )

        val nowSummary = NowTelemetryEngine.buildSummary(
            location = loc,
            nowEpochSec = base,
            hourlyConsensus = fused.hourly,
            rawModels = listOf(model),
            airQuality = null,
            liveTelemetry = telemetry,
        )

        val hist = nowSummary?.past24hHistory
        assertNotNull(hist)
        assertEquals(2.0, hist!!.tempMinC!!, 0.01)
        assertEquals(8.0, hist.tempMaxC!!, 0.01)
        assertEquals(6.0, hist.rainTotal24hMm, 0.01)
        assertEquals(1.5, hist.rainPeakMmH, 0.01)
        assertEquals(60.0, hist.rhMinPct!!, 0.01)
        assertEquals(80.0, hist.rhMaxPct!!, 0.01)
        assertEquals(250.0, hist.solarPeakWm2, 0.01)
        assertEquals(1.0, hist.solarEnergyKwhM2, 0.01)
        assertEquals(22.0, hist.windMaxKmh, 0.01)
        assertEquals(42.0, hist.gustMaxKmh, 0.01)
        assertTrue(hist.isStationObserved)
    }

    @Test
    fun liveLapseRateDetectsValleyInversionAndElevationMatchedStationSelection() {
        val now = 1_763_798_400L
        // Valley floor (500 m) is -2.0°C while nearby ridge (1100 m) is +2.2°C -> +0.70°C / 100 m inversion!
        val valleyStation = LiveStationReading(
            id = "valley",
            name = "Breno Valley",
            kind = LiveStationKind.ITALIAN_ARPA,
            lat = 45.95,
            lon = 10.30,
            elevationM = 500.0,
            distanceKm = 8.0,
            observedAtEpochSec = now - 600L,
            temperatureC = -2.0,
        )
        val ridgeStation = LiveStationReading(
            id = "ridge",
            name = "Passo Croce Domini",
            kind = LiveStationKind.ITALIAN_ARPA,
            lat = 45.91,
            lon = 10.40,
            elevationM = 1100.0,
            distanceKm = 5.0, // Closer horizontally, but +600 m higher!
            observedAtEpochSec = now - 600L,
            temperatureC = 2.2,
        )

        val est = CalibrationEngine.estimateLiveLapseRate(listOf(valleyStation, ridgeStation), now)
        assertNotNull(est)
        assertEquals(0.70, est!!.rateCPer100m, 0.01)
        assertTrue("Expected valley inversion flag for +0.70°C/100m", est.isInversion)

        // Elevation-matched selection for a 520 m valley city must pick Breno Valley (8 km, Δ20 m)
        // over Passo Croce Domini (5 km, Δ580 m -> 5 + 7.25 = 12.25 vs 8 + 0.25 = 8.25).
        val scoreValley = CalibrationEngine.stationSelectionScore(8.0, 500.0, 520.0)
        val scoreRidge = CalibrationEngine.stationSelectionScore(5.0, 1100.0, 520.0)
        assertTrue("Valley station ($scoreValley) should beat closer high pass ($scoreRidge)", scoreValley < scoreRidge)

        // Adjusting ridge temp (+2.2°C at 1100 m) down to 500 m using live +0.70°C/100m yields -2.0°C (exact valley temp!)
        val adjusted = CalibrationEngine.adjustTempWithLapseRate(2.2, 1100.0, 500.0, est.rateCPer100m)
        assertEquals(-2.0, adjusted, 0.05)

        // Normal lapse rate (-0.65°C/100m) must NOT flag inversion
        val normalRidge = ridgeStation.copy(temperatureC = -5.9)
        val normalEst = CalibrationEngine.estimateLiveLapseRate(listOf(valleyStation, normalRidge), now)
        assertNotNull(normalEst)
        assertEquals(-0.65, normalEst!!.rateCPer100m, 0.02)
        assertTrue(!normalEst.isInversion)
    }

    @Test
    fun diurnalTemperatureCalibrationSeparatesDayAndNightBiases() {
        val overall = CalibrationEngine.CalibrationRecord(
            modelId = ModelId.ECMWF_IFS,
            variable = com.millibar.app.domain.model.WeatherVariable.TEMPERATURE,
            sampleCount = 12,
            ewmaBias = 0.0,
            ewmaMae = 2.0,
            ewmaRmseSq = 4.0,
        )
        // Daytime model is -2.0°C too cold; Nighttime model is +3.0°C too warm (classic valley cold-pool error)
        val dayRec = overall.copy(sampleCount = 10, ewmaBias = -2.0)
        val nightRec = overall.copy(sampleCount = 10, ewmaBias = 3.0)

        val pickedDay = CalibrationEngine.selectDiurnalTempRecord(overall, dayRec, nightRec, isDay = true)
        val pickedNight = CalibrationEngine.selectDiurnalTempRecord(overall, dayRec, nightRec, isDay = false)

        val correctedDay = CalibrationEngine.applyBiasCorrection(
            rawValue = 10.0,
            variable = com.millibar.app.domain.model.WeatherVariable.TEMPERATURE,
            record = pickedDay,
        )
        val correctedNight = CalibrationEngine.applyBiasCorrection(
            rawValue = 10.0,
            variable = com.millibar.app.domain.model.WeatherVariable.TEMPERATURE,
            record = pickedNight,
        )
        // Daytime raw 10°C gets warmed (+1.4°C); Nighttime raw 10°C gets cooled (-2.1°C)
        assertEquals(11.4, correctedDay, 0.05)
        assertEquals(7.9, correctedNight, 0.05)
    }

    @Test
    fun terrainHorizonDelaysSunriseAndAdvancesSunsetInSteepAlpineValley() {
        val novEpoch = LocalDateTime.of(2026, 11, 29, 12, 0).atZone(munichZone).toEpochSecond()
        // Steep 18° mountain walls around an alpine valley (24 compass rays every 15°)
        val steepHorizon = com.millibar.app.domain.model.TerrainHorizonProfile(
            fetchedAtEpochSec = novEpoch,
            centerElevationM = 650.0,
            horizonAnglesDeg = List(24) { 18.0 },
        )
        val astro = AstronomyEngine.compute(
            lat = 46.50,
            lon = 11.35,
            nowEpochSec = novEpoch,
            timeZone = munichZone,
            horizon = steepHorizon,
        )
        assertNotNull(astro.sunriseEpochSec)
        assertNotNull(astro.sunsetEpochSec)
        assertNotNull(astro.terrainSunriseEpochSec)
        assertNotNull(astro.terrainSunsetEpochSec)
        assertTrue(
            "Terrain sunrise should be at least 60 min later than flat sunrise",
            astro.terrainSunriseEpochSec!! - astro.sunriseEpochSec!! >= 3600L,
        )
        assertTrue(
            "Terrain sunset should be at least 60 min earlier than flat sunset",
            astro.sunsetEpochSec!! - astro.terrainSunsetEpochSec!! >= 3600L,
        )
        assertTrue(astro.terrainDaylightSeconds!! < astro.daylightSeconds - 7200L)
        assertEquals(18.0, astro.maxBlockingPeakAngleDeg, 0.01)
    }

    @Test
    fun regionResolverIncludesIconCh2WithStrongMediumRangeAlpineWeight() {
        val itNorthModels = RegionResolver.openMeteoModelsFor(RegionTag.IT_NORTH, 45.92, 10.22)
        val deSouthModels = RegionResolver.openMeteoModelsFor(RegionTag.DE_SOUTH, 48.14, 11.58)
        val zurichModels = RegionResolver.openMeteoModelsFor(RegionTag.EU_OTHER, 47.37, 8.54)

        assertTrue(ModelId.ICON_CH2 in itNorthModels)
        assertTrue(ModelId.ICON_CH2 in deSouthModels)
        assertTrue(ModelId.ICON_CH2 in zurichModels)

        // At 72h (medium range), ICON-CH2 (2.1 km) carries higher weight than coarser ICON-EU (7 km)
        val ch2Weight72h = RegionResolver.priorWeight(
            RegionTag.IT_NORTH,
            ModelId.ICON_CH2,
            com.millibar.app.domain.model.WeatherVariable.TEMPERATURE,
            leadHours = 72,
        )
        val iconEuWeight72h = RegionResolver.priorWeight(
            RegionTag.IT_NORTH,
            ModelId.ICON_EU,
            com.millibar.app.domain.model.WeatherVariable.TEMPERATURE,
            leadHours = 72,
        )
        assertTrue("ICON-CH2 ($ch2Weight72h) should outweight ICON-EU ($iconEuWeight72h) at 72h", ch2Weight72h > iconEuWeight72h)
    }

    @Test
    fun googleWeatherParserExtractsExactMetricFieldsAndStaysIsolatedFromConsensus() {
        val json = kotlinx.serialization.json.Json { ignoreUnknownKeys = true }
        val sampleGoogleJson = """
            {
              "forecastHours": [
                {
                  "interval": { "startTime": "2026-11-30T12:00:00Z", "endTime": "2026-11-30T13:00:00Z" },
                  "isDaytime": true,
                  "weatherCondition": { "description": { "text": "Partly Cloudy" }, "type": "PARTLY_CLOUDY" },
                  "temperature": { "degrees": 14.5, "unit": "CELSIUS" },
                  "dewPoint": { "degrees": 5.2, "unit": "CELSIUS" },
                  "relativeHumidity": 54,
                  "precipitation": {
                    "probability": { "percent": 25, "type": "RAIN" },
                    "qpf": { "quantity": 1.2, "unit": "MILLIMETERS" },
                    "snowQpf": { "quantity": 15.0, "unit": "MILLIMETERS" }
                  },
                  "airPressure": { "meanSeaLevelMillibars": 1018.4 },
                  "wind": {
                    "direction": { "degrees": 240 },
                    "speed": { "value": 18.0, "unit": "KILOMETERS_PER_HOUR" },
                    "gust": { "value": 34.0, "unit": "KILOMETERS_PER_HOUR" }
                  },
                  "cloudCover": 65
                }
              ],
              "nextPageToken": "tok_page_2"
            }
        """.trimIndent()

        val parsed = com.millibar.app.data.remote.GoogleWeatherClient.parseHourlyResponse(json, sampleGoogleJson)
        assertEquals(1, parsed.points.size)
        assertEquals("Partly Cloudy", parsed.firstConditionText)
        assertEquals("tok_page_2", parsed.nextPageToken)
        val pt = parsed.points.first()
        assertEquals(14.5, pt.temperature2m!!, 0.01)
        assertEquals(5.2, pt.dewPoint2m!!, 0.01)
        assertEquals(1.2, pt.precipitationMm!!, 0.01)
        assertEquals(1.5, pt.snowfallCm!!, 0.01) // 15 mm unmelted snow -> 1.5 cm
        assertEquals(18.0, pt.windSpeed10mKmh!!, 0.01)
        assertEquals(34.0, pt.windGusts10mKmh!!, 0.01)
        assertEquals(1018.4, pt.pressureMslHpa!!, 0.01)

        // Verify WeatherFusionEngine NEVER blends GOOGLE_WEATHER into Millibar's weighted consensus
        val epoch = pt.epochHour
        val loc = SavedLocation(
            id = 9,
            name = "Milan",
            countryCode = "IT",
            lat = 45.46,
            lon = 9.19,
            elevationM = 122.0,
            regionTag = RegionTag.IT_NORTH,
        )
        val icon2i = RawModelForecast(
            modelId = ModelId.ICON_2I,
            fetchedAtEpochSec = epoch,
            points = listOf(RawHourlyPoint(epochHour = epoch, temperature2m = 8.0, dewPoint2m = 4.0)),
        )
        val googleExtreme = RawModelForecast(
            modelId = ModelId.GOOGLE_WEATHER,
            fetchedAtEpochSec = epoch,
            points = listOf(RawHourlyPoint(epochHour = epoch, temperature2m = 25.0, dewPoint2m = 4.0)),
        )
        val fused = WeatherFusionEngine.fuse(loc, epoch, listOf(icon2i, googleExtreme))
        // Consensus MUST remain pure 8.0°C (completely unaffected by Google's 25.0°C benchmark)
        assertEquals(8.0, fused.hourly.first().tempC, 0.01)
        assertEquals(1, fused.hourly.first().totalModels)
    }

    @Test
    fun rainbowAiParserAndHyperShortNowcastCrossFadeCorrectly() {
        val json = kotlinx.serialization.json.Json { ignoreUnknownKeys = true }
        val base = 1_764_504_000L
        val entries = (0 until 60).joinToString(",") { m ->
            val rate = if (m in 15..44) 2.4 else 0.0
            """{"precipRate":$rate,"precipType":"rain","timestampBegin":${base + m * 60L},"timestampEnd":${base + (m + 1) * 60L}}"""
        }
        val body = """{"forecast":[$entries],"latitude":45.46,"longitude":9.19,"summary":{"intensity":"moderate"}}"""

        val (pts, intensity) = com.millibar.app.data.remote.RainbowAiClient.parseNowcastResponse(json, body)
        assertEquals(60, pts.size)
        assertEquals("moderate", intensity)

        val summary = com.millibar.app.data.remote.RainbowAiClient.buildSummary(pts, intensity, base, base)
        assertNotNull(summary)
        assertEquals(15, summary!!.firstWetMinutes)
        assertEquals(2.4, summary.maxRateMmH, 0.01)
        // 30 wet minutes at 2.4 mm/h = 1.2 mm total
        assertEquals(1.2, summary.total4hMm, 0.05)
        assertTrue(summary.headline.contains("+15 min"))
    }

    @Test
    fun rainbowAiForecastFramesAndTileOverzoomRequestsMatchApiSpec() {
        val snapshot = 1_791_889_800L
        val frames = RadarMapClient.buildRainbowForecastFrames(snapshot)
        assertEquals(16, frames.size)
        assertTrue(frames.all { it.isNowcast && it.isRainbowAi })
        assertEquals(snapshot + 600L, frames.first().epochSec)
        assertEquals(snapshot + 14_400L, frames.last().epochSec)
        assertEquals("rainbow:$snapshot:600", frames.first().path)
        assertEquals("rainbow:$snapshot:14400", frames.last().path)

        // Native zoom 8 (<= 12): full 256x256 tile directly from precip-global endpoint
        val nativeReq = RadarMapClient.buildRadarTileRequest(
            host = "https://tilecache.rainviewer.com",
            framePath = frames.first().path,
            z = 8,
            x = 136,
            y = 91,
        )
        assertEquals("https://api.rainbow.ai/tiles/v1/precip-global/$snapshot/600/8/136/91", nativeReq.url)
        assertEquals(0, nativeReq.srcX)
        assertEquals(0, nativeReq.srcY)
        assertEquals(256, nativeReq.srcSize)

        // Overzoom 13 (> 12): clamped to zoom 12 with 128x128 sub-quadrant crop
        val overReq = RadarMapClient.buildRadarTileRequest(
            host = "https://tilecache.rainviewer.com",
            framePath = frames.last().path,
            z = 13,
            x = 4353, // 2176 * 2 + 1 -> rx=2176, subX=128
            y = 2912, // 1456 * 2 + 0 -> ry=1456, subY=0
        )
        assertEquals("https://api.rainbow.ai/tiles/v1/precip-global/$snapshot/14400/12/2176/1456", overReq.url)
        assertEquals(128, overReq.srcX)
        assertEquals(0, overReq.srcY)
        assertEquals(128, overReq.srcSize)
    }
}
