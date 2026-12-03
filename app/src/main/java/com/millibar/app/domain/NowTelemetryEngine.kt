package com.millibar.app.domain

import com.millibar.app.domain.model.AirQualityNowSummary
import com.millibar.app.domain.model.AirQualitySnapshot
import com.millibar.app.domain.model.HourlyConsensusPoint
import com.millibar.app.domain.model.LiveModelResidual
import com.millibar.app.domain.model.LiveStationKind
import com.millibar.app.domain.model.LiveStationReading
import com.millibar.app.domain.model.NowSituationalSummary
import com.millibar.app.domain.model.OfficialAqStationReading
import com.millibar.app.domain.model.RadiationNowSummary
import com.millibar.app.domain.model.RawLiveTelemetry
import com.millibar.app.domain.model.RawModelForecast
import com.millibar.app.domain.model.SavedLocation
import com.millibar.app.domain.model.StationConstants
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlin.math.abs

/**
 * Synthesizes real-time situational awareness for a selected city:
 * - Strict <= 40 km spatial cutoff on all stations (distant airports/stations are never shown)
 * - Live Model vs. Nearby Station residuals (ranking which model matches reality right now)
 * - Microclimate spatial spread across nearby stations
 * - 3-Tier Air Quality: CAMS 11 km vs. Official Regulatory (UBA DE / ARPA IT) vs. Street Sensors
 * - Total Solar Radiation (modelled vs. Meteosat satellite) + UV Index protection window
 * - 3h synoptic pressure tendency & convective/fog stability indices
 */
object NowTelemetryEngine {

    private val localHourFmt = DateTimeFormatter.ofPattern("HH:mm", Locale.US)
    const val SAT_SOLAR_SUFFIX = " · Meteosat Solar"

    fun buildSummary(
        location: SavedLocation,
        nowEpochSec: Long,
        hourlyConsensus: List<HourlyConsensusPoint>,
        rawModels: List<RawModelForecast>,
        airQuality: AirQualitySnapshot?,
        liveTelemetry: RawLiveTelemetry?,
        timeZone: ZoneId = ZoneId.systemDefault(),
    ): NowSituationalSummary? {
        val nowPt = hourlyConsensus.firstOrNull() ?: return null
        val currentHour = nowPt.epochHour

        // Strictly reject any station > 40.0 km away so distant lowland airports never pollute valleys
        val stations = liveTelemetry?.stations.orEmpty()
            .filter { it.distanceKm <= StationConstants.MAX_STATION_DISTANCE_KM }
            .sortedBy { it.distanceKm }

        // 0. Estimate live vertical lapse rate (dT/dz) across <= 40 km stations spanning >= 250 m altitude
        // Italy: MeteoHub's stations join (stations far above or below the place are left out: they measure another layer).
        val lapseEstimate = CalibrationEngine.estimateLiveLapseRate(stations + liveTelemetry?.lapseStations.orEmpty(), nowEpochSec)
        val effectiveLapseRate = lapseEstimate?.rateCPer100m ?: CalibrationEngine.STANDARD_LAPSE_RATE_C_PER_100M

        // 1. The reference station for the temperature and humidity at the place (Model-vs-Reality, humidity tile): only one
        // within 20 km and 250 m of height (StationConstants.standsForPlace; replay, Dec 2026: farther or higher stations
        // were less accurate than the models for temperature and dew point). Suspect stations never (dev app NowPanel.decide).
        val usable = stations.filter {
            it.temperatureC != null && !it.suspect && abs(nowEpochSec - it.observedAtEpochSec) <= 4 * 3600L
        }
        val freshStations = usable.filter { StationConstants.standsForPlace(it.distanceKm, it.elevationM, location.elevationM) }
        val refStation = freshStations
            .filter {
                it.kind.isOfficialReference &&
                    it.kind != LiveStationKind.AIRPORT_METAR &&
                    abs(nowEpochSec - it.observedAtEpochSec) <= 3 * 3600L
            }
            .minByOrNull { CalibrationEngine.stationSelectionScore(it.distanceKm, it.elevationM, location.elevationM, (nowEpochSec - it.observedAtEpochSec) / 60.0) }
            ?: freshStations
                .filter { it.kind.isOfficialReference && it.kind != LiveStationKind.AIRPORT_METAR }
                .minByOrNull { CalibrationEngine.stationSelectionScore(it.distanceKm, it.elevationM, location.elevationM, (nowEpochSec - it.observedAtEpochSec) / 60.0) }
            ?: freshStations
                .filter { it.kind == LiveStationKind.AIRPORT_METAR }
                .minByOrNull { CalibrationEngine.stationSelectionScore(it.distanceKm, it.elevationM, location.elevationM, (nowEpochSec - it.observedAtEpochSec) / 60.0) }
        // Street sensors (Sensor.Community) are shown, never the reference (plan, Phase 6; dev app: display only).

        val refElevDeltaM = refStation?.elevationM?.let { it - location.elevationM }
        val obsAdjustedTempC = refStation?.temperatureC?.let { rawT ->
            val stElev = refStation.elevationM
            if (stElev != null && abs(stElev - location.elevationM) > 20.0) {
                CalibrationEngine.adjustTempWithLapseRate(rawT, stElev, location.elevationM, effectiveLapseRate)
            } else {
                rawT
            }
        }

        // 2. Compute per-model live residuals against reference station
        val residuals: List<LiveModelResidual> = if (obsAdjustedTempC != null) {
            val refHour = ((refStation.observedAtEpochSec + 1800L) / 3600L) * 3600L
            val obsWind = refStation.windSpeedKmh

            val unranked = rawModels.mapNotNull { m ->
                val byHour = m.points.associateBy { it.epochHour }
                val pt = byHour[refHour] ?: byHour[currentHour] ?: m.points.firstOrNull() ?: return@mapNotNull null
                val rawModelT = pt.temperature2m ?: return@mapNotNull null
                val modelT = if (m.modelId == com.millibar.app.domain.model.ModelId.DWD_MOSMIX && m.stationElevationM != null) {
                    CalibrationEngine.adjustTempWithLapseRate(
                        rawModelT,
                        m.stationElevationM,
                        location.elevationM,
                        effectiveLapseRate,
                    )
                } else {
                    rawModelT
                }
                val dWind = if (pt.windSpeed10mKmh != null && obsWind != null) {
                    pt.windSpeed10mKmh - obsWind
                } else {
                    null
                }
                Triple(m.modelId, pt, modelT - obsAdjustedTempC) to dWind
            }.sortedBy { (triple, _) -> abs(triple.third) }

            unranked.mapIndexed { idx, (triple, dWind) ->
                val (modelId, pt, dTemp) = triple
                LiveModelResidual(
                    modelId = modelId,
                    modelTempC = obsAdjustedTempC + dTemp,
                    deltaTempC = dTemp,
                    modelWindKmh = pt.windSpeed10mKmh,
                    deltaWindKmh = dWind,
                    modelRadiationWm2 = pt.solarRadiationWm2,
                    absErrorRank = idx + 1,
                )
            }
        } else {
            emptyList()
        }

        val closestModel = residuals.firstOrNull()?.modelId
        val consensusDelta = obsAdjustedTempC?.let { nowPt.tempC - it }

        // Microclimate temperature spread across distinct nearby stations (<= 40 km)
        val stationTemps = freshStations.mapNotNull { it.temperatureC }
        val microSpread = if (stationTemps.size >= 2) {
            stationTemps.max() - stationTemps.min()
        } else {
            null
        }

        // 3. 3-Tier Air Quality: CAMS 11 km vs. Official Regulatory (UBA/ARPA <= 40 km) vs. Street Sensors
        val streetCluster = stations.firstOrNull { it.kind == LiveStationKind.CITIZEN_CLUSTER }
        val officialAq = liveTelemetry?.officialAqStation?.takeIf {
            it.distanceKm <= StationConstants.MAX_STATION_DISTANCE_KM
        }
        val aqNow = airQuality?.let {
            buildAirQualityNow(it, officialAq, streetCluster, hourlyConsensus, timeZone)
        }

        // 4. Total Radiation & UV Summary
        val radiationNow = buildRadiationNow(
            nowEpochSec = nowEpochSec,
            nowPt = nowPt,
            hourlyConsensus = hourlyConsensus,
            airQuality = airQuality,
            satellitePoints = liveTelemetry?.satelliteRadiation.orEmpty(),
            timeZone = timeZone,
        )

        // 5. 3h Synoptic Pressure Tendency & Stability
        // Sea-level pressure changes slowly across space: the best official station within 40 km stands for the place.
        val pressureStation = usable.filter { it.kind.isOfficialReference && it.pressureMslHpa != null && abs(nowEpochSec - it.observedAtEpochSec) <= 3 * 3600L }
            .minByOrNull { CalibrationEngine.stationSelectionScore(it.distanceKm, it.elevationM, location.elevationM, (nowEpochSec - it.observedAtEpochSec) / 60.0) }
        val currentPressure = pressureStation?.pressureMslHpa ?: nowPt.pressureMslHpa
        val future3hPressure = hourlyConsensus.getOrNull(3)?.pressureMslHpa
        val pressureDelta3h = if (nowPt.pressureMslHpa != null && future3hPressure != null) {
            future3hPressure - nowPt.pressureMslHpa
        } else {
            null
        }
        val pressureTrendLabel = when {
            pressureDelta3h == null -> com.millibar.app.domain.i18n.tr("Steady", "Beständig", "Stazionaria")
            pressureDelta3h >= 2.5 -> com.millibar.app.domain.i18n.tr(
                "Rising rapidly (+${"%.1f".format(pressureDelta3h)} hPa/3h)",
                "Stark steigend (+${"%.1f".format(pressureDelta3h)} hPa/3h)",
                "In rapido aumento (+${"%.1f".format(pressureDelta3h)} hPa/3h)",
            )
            pressureDelta3h >= 0.8 -> com.millibar.app.domain.i18n.tr(
                "Rising (+${"%.1f".format(pressureDelta3h)} hPa/3h)",
                "Steigend (+${"%.1f".format(pressureDelta3h)} hPa/3h)",
                "In aumento (+${"%.1f".format(pressureDelta3h)} hPa/3h)",
            )
            pressureDelta3h <= -2.5 -> com.millibar.app.domain.i18n.tr(
                "Falling rapidly (${"%.1f".format(pressureDelta3h)} hPa/3h)",
                "Stark fallend (${"%.1f".format(pressureDelta3h)} hPa/3h)",
                "In rapido calo (${"%.1f".format(pressureDelta3h)} hPa/3h)",
            )
            pressureDelta3h <= -0.8 -> com.millibar.app.domain.i18n.tr(
                "Falling (${"%.1f".format(pressureDelta3h)} hPa/3h)",
                "Fallend (${"%.1f".format(pressureDelta3h)} hPa/3h)",
                "In calo (${"%.1f".format(pressureDelta3h)} hPa/3h)",
            )
            else -> com.millibar.app.domain.i18n.tr(
                "Steady (${if (pressureDelta3h >= 0) "+" else ""}${"%.1f".format(pressureDelta3h)} hPa/3h)",
                "Beständig (${if (pressureDelta3h >= 0) "+" else ""}${"%.1f".format(pressureDelta3h)} hPa/3h)",
                "Stazionaria (${if (pressureDelta3h >= 0) "+" else ""}${"%.1f".format(pressureDelta3h)} hPa/3h)",
            )
        }

        val maxCapeNext6h = rawModels.flatMap { m ->
            m.points.filter { it.epochHour in currentHour..(currentHour + 6 * 3600L) }
                .mapNotNull { it.capeJKg }
        }.maxOrNull() ?: 0.0

        val past24hSummary = buildPast24hSummary(liveTelemetry, timeZone)

        return NowSituationalSummary(
            fetchedAtEpochSec = liveTelemetry?.fetchedAtEpochSec ?: nowEpochSec,
            referenceStation = refStation,
            observedTempAdjustedC = obsAdjustedTempC,
            consensusVsObsDeltaC = consensusDelta,
            closestModelRightNow = closestModel,
            modelResiduals = residuals,
            nearbyStations = stations,
            microclimateSpreadC = microSpread,
            airQualityNow = aqNow,
            radiationNow = radiationNow,
            pressureMslHpa = currentPressure,
            pressureDelta3hHpa = pressureDelta3h,
            pressureTrendLabel = pressureTrendLabel,
            dewPointSpreadC = (nowPt.tempC - nowPt.dewPointC).coerceAtLeast(0.0),
            wetBulbC = nowPt.wetBulbCSafe(),
            maxCapeJKg = maxCapeNext6h,
            past24hHistory = past24hSummary,
            measuredLapseRateCPer100m = lapseEstimate?.rateCPer100m,
            valleyInversionActive = lapseEstimate?.isInversion == true,
            lapseRatePairLabel = lapseEstimate?.pairLabel,
            referenceStationElevDeltaM = refElevDeltaM,
            dpcRadar = liveTelemetry?.dpcRadar,
            stationHistoryOfferMb = liveTelemetry?.stationHistoryOfferMb,
            stationOverview = liveTelemetry?.stationOverview,
        )
    }

    private fun buildPast24hSummary(
        liveTelemetry: RawLiveTelemetry?,
        timeZone: ZoneId,
    ): com.millibar.app.domain.model.Past24hHistorySummary? {
        val pts = liveTelemetry?.past24hPoints.orEmpty().sortedBy { it.epochHour }
        if (pts.size < 2) return null

        val temps = pts.mapNotNull { it.tempC }
        val precs = pts.mapNotNull { it.precipMm }
        val rhs = pts.mapNotNull { it.relativeHumidityPct }
        val rads = pts.mapNotNull { it.solarRadiationWm2 }
        val winds = pts.mapNotNull { it.windSpeedKmh }
        val gusts = pts.mapNotNull { it.windGustKmh }

        // Sum over the last 24 one-hour intervals (avoid double-counting endpoint when 25 hours present)
        val intervalPts = if (pts.size > 24) pts.takeLast(24) else pts
        val rainTotal = intervalPts.sumOf { (it.precipMm ?: 0.0).coerceAtLeast(0.0) }
        val solarKwhM2 = intervalPts.sumOf { (it.solarRadiationWm2 ?: 0.0).coerceAtLeast(0.0) } / 1000.0

        val observed = liveTelemetry?.past24hIsStationObserved == true
        val sources = liveTelemetry?.past24hSources?.takeIf { observed }
        // The stations, and from which hour each gave the chart, in the place's time zone.
        val stationLabel = sources?.label { h -> localHourFmt.format(Instant.ofEpochSecond(h).atZone(timeZone)) }
            ?.let { l -> if (liveTelemetry.past24hSourceLabel?.endsWith(SAT_SOLAR_SUFFIX) == true) l + SAT_SOLAR_SUFFIX else l }
        return com.millibar.app.domain.model.Past24hHistorySummary(
            sourceLabel = stationLabel ?: liveTelemetry?.past24hSourceLabel
                ?: com.millibar.app.domain.i18n.tr("Open-Meteo High-Res Analysis", "Open-Meteo Hochauflösende Analyse", "Analisi ad alta risoluzione Open-Meteo"),
            isStationObserved = observed,
            points = pts,
            stationNames = sources?.stations?.toList().orEmpty(),
            tempMinC = temps.minOrNull(),
            tempMaxC = temps.maxOrNull(),
            rainTotal24hMm = rainTotal,
            rainPeakMmH = precs.maxOrNull() ?: 0.0,
            rhMinPct = rhs.minOrNull(),
            rhMaxPct = rhs.maxOrNull(),
            solarPeakWm2 = rads.maxOrNull() ?: 0.0,
            solarEnergyKwhM2 = solarKwhM2,
            windMaxKmh = winds.maxOrNull() ?: 0.0,
            gustMaxKmh = gusts.maxOrNull() ?: (winds.maxOrNull() ?: 0.0),
        )
    }

    private fun HourlyConsensusPoint.wetBulbCSafe(): Double = wetBulbTempC

    private fun buildAirQualityNow(
        aq: AirQualitySnapshot,
        officialStation: OfficialAqStationReading?,
        streetCluster: LiveStationReading?,
        hourlyConsensus: List<HourlyConsensusPoint>,
        timeZone: ZoneId,
    ): AirQualityNowSummary {
        val aqi = aq.europeanAqi ?: 0
        val category = when {
            aqi <= 20 -> com.millibar.app.domain.i18n.tr("Good", "Gut", "Buona")
            aqi <= 40 -> com.millibar.app.domain.i18n.tr("Fair", "Ordentlich", "Discreta")
            aqi <= 60 -> com.millibar.app.domain.i18n.tr("Moderate", "Mäßig", "Moderata")
            aqi <= 80 -> com.millibar.app.domain.i18n.tr("Poor", "Schlecht", "Scarsa")
            aqi <= 100 -> com.millibar.app.domain.i18n.tr("Very Poor", "Sehr schlecht", "Molto scarsa")
            else -> com.millibar.app.domain.i18n.tr("Extremely Poor", "Extrem schlecht", "Estremamente scarsa")
        }

        val effPm25 = officialStation?.pm25 ?: aq.pm25
        val effPm10 = officialStation?.pm10 ?: aq.pm10
        val effNo2 = officialStation?.no2 ?: aq.no2
        val effO3 = officialStation?.ozone ?: aq.ozone

        val subScores = listOfNotNull(
            effPm25?.let { "PM2.5" to (it / 20.0) },
            effPm10?.let { "PM10" to (it / 40.0) },
            effNo2?.let { "NO₂" to (it / 90.0) },
            effO3?.let { com.millibar.app.domain.i18n.tr("O₃ (Ozone)", "O₃ (Ozon)", "O₃ (Ozono)") to (it / 100.0) },
            aq.so2?.let { "SO₂" to (it / 200.0) },
        )
        val dominant = subScores.maxByOrNull { it.second }?.first
            ?: com.millibar.app.domain.i18n.tr("Particulates", "Feinstaub", "Particolato")

        // Best 2-hour window to ventilate/exercise in the next 18 hours
        val popByHour = hourlyConsensus.associate { it.epochHour to it.precipProbPct }
        val candidates = aq.hourlySeries.take(18)
        var bestIdx = -1
        var bestScore = Double.MAX_VALUE
        for (i in 0 until (candidates.size - 1)) {
            val a1 = candidates[i].europeanAqi ?: continue
            val a2 = candidates[i + 1].europeanAqi ?: continue
            val rainPenalty = maxOf(
                popByHour[candidates[i].epochHour] ?: 0,
                popByHour[candidates[i + 1].epochHour] ?: 0,
            ).let { if (it >= 45) 50.0 else 0.0 }
            val score = (a1 + a2) / 2.0 + rainPenalty
            if (score < bestScore) {
                bestScore = score
                bestIdx = i
            }
        }
        val bestWindow = if (bestIdx >= 0) {
            val startStr = localHourFmt.format(Instant.ofEpochSecond(candidates[bestIdx].epochHour).atZone(timeZone))
            val endStr = localHourFmt.format(Instant.ofEpochSecond(candidates[bestIdx + 1].epochHour + 3600L).atZone(timeZone))
            val winAqi = ((candidates[bestIdx].europeanAqi ?: 0) + (candidates[bestIdx + 1].europeanAqi ?: 0)) / 2
            "$startStr–$endStr (AQI ~$winAqi)"
        } else {
            com.millibar.app.domain.i18n.tr(
                "Anytime (low pollution)",
                "Jederzeit (geringe Belastung)",
                "Sempre (basso inquinamento)",
            )
        }

        val deltaOfficialPm25 = if (officialStation?.pm25 != null && aq.pm25 != null) {
            officialStation.pm25 - aq.pm25
        } else {
            null
        }
        val deltaOfficialPm10 = if (officialStation?.pm10 != null && aq.pm10 != null) {
            officialStation.pm10 - aq.pm10
        } else {
            null
        }

        val streetPm25 = streetCluster?.pm25
        val streetPm10 = streetCluster?.pm10
        val deltaPm25 = if (streetPm25 != null && aq.pm25 != null) streetPm25 - aq.pm25 else null
        val deltaPm10 = if (streetPm10 != null && aq.pm10 != null) streetPm10 - aq.pm10 else null

        val pollens = listOfNotNull(
            aq.birchPollen?.takeIf { it >= 5.0 }?.let { com.millibar.app.domain.i18n.tr("Birch", "Birke", "Betulla") to it },
            aq.grassPollen?.takeIf { it >= 5.0 }?.let { com.millibar.app.domain.i18n.tr("Grass", "Gräser", "Graminacee") to it },
            aq.alderPollen?.takeIf { it >= 5.0 }?.let { com.millibar.app.domain.i18n.tr("Alder", "Erle", "Ontano") to it },
            aq.olivePollen?.takeIf { it >= 5.0 }?.let { com.millibar.app.domain.i18n.tr("Olive", "Olive", "Olivo") to it },
            aq.mugwortPollen?.takeIf { it >= 5.0 }?.let { com.millibar.app.domain.i18n.tr("Mugwort", "Beifuß", "Artemisia") to it },
            aq.ragweedPollen?.takeIf { it >= 5.0 }?.let { com.millibar.app.domain.i18n.tr("Ragweed", "Ambrosia", "Ambrosia") to it },
        ).sortedByDescending { it.second }

        return AirQualityNowSummary(
            camsSnapshot = aq,
            dominantPollutant = dominant,
            aqiCategory = category,
            bestVentilationWindow = bestWindow,
            officialStation = officialStation,
            deltaPm25OfficialVsCams = deltaOfficialPm25,
            deltaPm10OfficialVsCams = deltaOfficialPm10,
            streetPm25 = streetPm25,
            streetPm10 = streetPm10,
            streetSensorCount = streetCluster?.sensorCount ?: 0,
            streetHumidityWarning = streetCluster?.humidityHighForPm ?: false,
            deltaPm25StreetVsCams = deltaPm25,
            deltaPm10StreetVsCams = deltaPm10,
            activePollens = pollens,
        )
    }

    private fun buildRadiationNow(
        nowEpochSec: Long,
        nowPt: HourlyConsensusPoint,
        hourlyConsensus: List<HourlyConsensusPoint>,
        airQuality: AirQualitySnapshot?,
        satellitePoints: List<com.millibar.app.domain.model.SatelliteRadiationPoint>,
        timeZone: ZoneId,
    ): RadiationNowSummary {
        val next24 = hourlyConsensus.take(24)
        val maxTodayRad = next24.maxOfOrNull { it.solarRadiationWm2 } ?: nowPt.solarRadiationWm2
        val hourlyRad = next24.map { it.epochHour to it.solarRadiationWm2 }

        val consensusByHour = hourlyConsensus.associateBy { it.epochHour }
        val latestSat = satellitePoints
            .filter { it.epochHour <= nowEpochSec && (nowEpochSec - it.epochHour) <= 6 * 3600L }
            .maxByOrNull { it.epochHour }
        val modelledAtSat = latestSat?.let { sat ->
            consensusByHour[sat.epochHour]?.solarRadiationWm2
                ?: if (abs(sat.epochHour - nowPt.epochHour) <= 3600L) nowPt.solarRadiationWm2 else null
        }

        val uvSeries = airQuality?.hourlySeries.orEmpty().take(24).mapNotNull { pt ->
            val uv = pt.uvIndex ?: return@mapNotNull null
            Triple(pt.epochHour, uv, pt.uvClearSky ?: uv)
        }
        val highUvHours = uvSeries.filter { it.second >= 3.0 }
        val uvWindow = if (highUvHours.isNotEmpty()) {
            val start = localHourFmt.format(Instant.ofEpochSecond(highUvHours.first().first).atZone(timeZone))
            val end = localHourFmt.format(Instant.ofEpochSecond(highUvHours.last().first + 3600L).atZone(timeZone))
            com.millibar.app.domain.i18n.tr(
                "Protect $start–$end (UV ≥ 3)",
                "Schutz $start–$end (UV ≥ 3)",
                "Protezione $start–$end (UV ≥ 3)",
            )
        } else {
            val peakUv = uvSeries.maxOfOrNull { it.second } ?: (airQuality?.uvIndex ?: 0.0)
            com.millibar.app.domain.i18n.tr(
                "Low all day (peak UV ${"%.1f".format(peakUv)})",
                "Ganztägig niedrig (Max. UV ${"%.1f".format(peakUv)})",
                "Basso tutto il giorno (picco UV ${"%.1f".format(peakUv)})",
            )
        }

        return RadiationNowSummary(
            currentTotalWm2 = nowPt.solarRadiationWm2,
            maxTodayTotalWm2 = maxTodayRad,
            uvIndex = airQuality?.uvIndex,
            uvClearSky = airQuality?.uvIndexClearSky,
            uvProtectionWindow = uvWindow,
            satelliteObservedWm2 = latestSat?.shortwaveWm2,
            satelliteEpochHour = latestSat?.epochHour,
            modelledAtSatelliteHourWm2 = modelledAtSat,
            perModelCurrentWm2 = nowPt.perModelSolar,
            hourlyTotalWm2 = hourlyRad,
            hourlyUv = uvSeries,
        )
    }
}
