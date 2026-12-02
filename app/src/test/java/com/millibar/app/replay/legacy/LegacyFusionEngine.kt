package com.millibar.app.replay.legacy

import com.millibar.app.domain.AstronomyEngine
import com.millibar.app.domain.i18n.tr
import com.millibar.app.domain.model.AirQualitySnapshot
import com.millibar.app.domain.model.CurrentObservation
import com.millibar.app.domain.model.DailyConsensusPoint
import com.millibar.app.domain.model.EnsembleSpreadPoint
import com.millibar.app.domain.model.FusedForecastBundle
import com.millibar.app.domain.model.HourlyConsensusPoint
import com.millibar.app.domain.model.HyperShortNowcastPoint
import com.millibar.app.domain.model.HyperShortNowcastSummary
import com.millibar.app.domain.model.ModelCalibrationSummary
import com.millibar.app.domain.model.ModelDisagreementHighlight
import com.millibar.app.domain.model.ModelId
import com.millibar.app.domain.model.RadarNowcastPoint
import com.millibar.app.domain.model.RawHourlyPoint
import com.millibar.app.domain.model.RawMinutely15ModelSeries
import com.millibar.app.domain.model.RawModelForecast
import com.millibar.app.domain.model.SavedLocation
import com.millibar.app.domain.model.StationConstants
import com.millibar.app.domain.model.TerrainHorizonProfile
import com.millibar.app.domain.model.WeatherAlert
import com.millibar.app.domain.model.WeatherCondition
import com.millibar.app.domain.model.WeatherVariable
import java.time.Instant
import java.time.ZoneId
import java.time.ZoneOffset
import kotlin.math.abs
import kotlin.math.atan
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Pure Kotlin variable-specific weather fusion engine.
 * Implements the Germany & Italy meteorological fusion playbook:
 * - Temperature: diurnal (day/night) bias-corrected weighted mean + extreme/inversion guard + SYNOP 0-3h anchor
 * - Precipitation: sliding +-1h window PoP + conditional wet median + peak p90/max (no drizzle smearing)
 * - Wind speed: scalar weighted mean; Direction: circular (u,v) mean + consistency R; Gusts: median + peak max
 * - Humidity: merge Dew Point (Td), then recompute RH and Apparent Temp
 * - Clouds: bimodal stratus/fog detector (Po Valley / German inversions)
 * - Snow: 1-2 km freezing level + merged wet-bulb temperature
 * - Icons: deterministically synthesized from merged physical state
 */
object LegacyFusionEngine {

    fun fuse(
        location: SavedLocation,
        nowEpochSec: Long,
        rawModels: List<RawModelForecast>,
        ensembleSpread: Map<Long, EnsembleSpreadPoint> = emptyMap(),
        currentObservation: CurrentObservation? = null,
        alerts: List<WeatherAlert> = emptyList(),
        radarNowcast: List<RadarNowcastPoint> = emptyList(),
        airQuality: AirQualitySnapshot? = null,
        calibrationRecords: Map<Pair<ModelId, WeatherVariable>, LegacyCalibrationEngine.CalibrationRecord> = emptyMap(),
        diurnalTempCalibration: Map<Pair<ModelId, Boolean>, LegacyCalibrationEngine.CalibrationRecord> = emptyMap(),
        terrainHorizon: TerrainHorizonProfile? = null,
        liveLapseRateCPer100m: Double? = null,
        applyCalibration: Boolean = true,
        activeGroundTruthLabel: String = "Open-Meteo Analysis",
    ): FusedForecastBundle {
        val region = location.regionTag
        val effectiveLapseRate = liveLapseRateCPer100m ?: LegacyCalibrationEngine.STANDARD_LAPSE_RATE_C_PER_100M
        val fusionModels = rawModels.filter { !it.modelId.isBenchmarkOnly }
        val modelElevationMap: Map<ModelId, Double?> = fusionModels.associate { it.modelId to it.stationElevationM }

        val resolvedZoneIdStr = rawModels.firstNotNullOfOrNull { it.timezoneId?.takeIf { tz -> tz.isNotBlank() } }
            ?: LegacyRegionResolver.defaultTimezoneForCountry(location.countryCode)
        val cityZone: ZoneId = runCatching { ZoneId.of(resolvedZoneIdStr) }.getOrDefault(ZoneOffset.UTC)

        // Index each fusion model's points by epochHour for O(1) lookup (benchmark-only models excluded!)
        val indexedByModel: Map<ModelId, Map<Long, RawHourlyPoint>> = fusionModels.associate { m ->
            m.modelId to m.points.associateBy { it.epochHour }
        }

        // Fuse past 24h (for full local-day Today High/Low & rain sum) + future forecast hours;
        // bundle.hourly itself starts cleanly at currentHour (no off-by-one past hour!)
        val currentHour = (nowEpochSec / 3600L) * 3600L
        val allHours = fusionModels.flatMap { it.points }
            .map { it.epochHour }
            .filter { it >= currentHour - 24 * 3600L }
            .distinct()
            .sorted()

        // Precompute calibration weight multipliers per variable
        val multipliersByVar: Map<WeatherVariable, Map<ModelId, Double>> =
            if (!applyCalibration) {
                emptyMap()
            } else {
                WeatherVariable.entries.associateWith { variable ->
                    val subset = calibrationRecords
                        .filterKeys { it.second == variable }
                        .mapKeys { it.key.first }
                    val floorMae = when (variable) {
                        WeatherVariable.TEMPERATURE, WeatherVariable.DEW_POINT -> 0.6
                        WeatherVariable.PRECIPITATION -> 0.5
                        WeatherVariable.WIND_SPEED, WeatherVariable.WIND_GUSTS -> 2.0
                        else -> 1.0
                    }
                    LegacyCalibrationEngine.computeWeightMultipliers(subset, floorMae)
                }
            }

        // Reject any station > 40 km away so distant lowland stations never warp local forecasts
        val validCurrentObs = currentObservation?.takeIf {
            it.stationDistanceKm == null || it.stationDistanceKm <= StationConstants.MAX_STATION_DISTANCE_KM
        }

        // Compute station observation anchor delta (only if obs is < 90 min old and <= 40 km)
        val obsAnchorDeltaC: Double? = validCurrentObs?.takeIf {
            abs(nowEpochSec - it.observedAtEpochSec) <= 5400L
        }?.let { obs ->
            val adjustedObsTemp = if (obs.stationElevationM != null) {
                LegacyCalibrationEngine.adjustTempWithLapseRate(
                    tempC = obs.temperatureC,
                    sourceElevationM = obs.stationElevationM,
                    targetElevationM = location.elevationM,
                    lapseRateCPer100m = effectiveLapseRate,
                )
            } else {
                obs.temperatureC
            }
            val rawHour0Temps = fusionModels.mapNotNull { model ->
                val map = indexedByModel[model.modelId] ?: return@mapNotNull null
                val rawPt = map[currentHour]?.temperature2m ?: map.entries
                    .minByOrNull { abs(it.key - currentHour) }
                    ?.takeIf { abs(it.key - currentHour) <= 3600L }
                    ?.value?.temperature2m
                rawPt?.let {
                    adjustModelElevationIfNeeded(model.modelId, it, modelElevationMap, location.elevationM, effectiveLapseRate)
                }
            }
            if (rawHour0Temps.isNotEmpty()) {
                (adjustedObsTemp - rawHour0Temps.average()).coerceIn(-4.0, 4.0)
            } else {
                null
            }
        }

        // Compute radar 1h / 2h total for Germany nowcast override (if available)
        val radarHour0Mm = radarNowcast
            .filter { it.epochSec in currentHour until (currentHour + 3600L) }
            .sumOf { it.precipMm5Min }
        val radarHour1Mm = radarNowcast
            .filter { it.epochSec in (currentHour + 3600L) until (currentHour + 7200L) }
            .sumOf { it.precipMm5Min }
        val hasRadarNowcast = radarNowcast.isNotEmpty()

        val allFusedHourly = allHours.mapNotNull { hour ->
            val signedLeadHours = ((hour - currentHour) / 3600L).toInt()
            val leadHours = signedLeadHours.coerceAtLeast(0)
            val pointsAtHour = fusionModels.mapNotNull { m ->
                indexedByModel[m.modelId]?.get(hour)?.let { m.modelId to it }
            }.toMap()
            if (pointsAtHour.isEmpty()) return@mapNotNull null

            val isDay = pointsAtHour.values.count { it.isDay } * 2 >= pointsAtHour.size
            val ens = ensembleSpread[hour]

            // --- 1. TEMPERATURE (2m) ---
            val rawTemps = pointsAtHour.mapNotNull { (id, pt) ->
                pt.temperature2m?.let { t ->
                    val adj = adjustModelElevationIfNeeded(id, t, modelElevationMap, location.elevationM, effectiveLapseRate)
                    val corrected = if (applyCalibration) {
                        val tempCalRec = LegacyCalibrationEngine.selectDiurnalTempRecord(
                            overall = calibrationRecords[id to WeatherVariable.TEMPERATURE],
                            dayRecord = diurnalTempCalibration[id to true],
                            nightRecord = diurnalTempCalibration[id to false],
                            isDay = isDay,
                        )
                        LegacyCalibrationEngine.applyBiasCorrection(
                            adj,
                            WeatherVariable.TEMPERATURE,
                            tempCalRec,
                        )
                    } else {
                        adj
                    }
                    id to corrected
                }
            }.toMap()

            if (rawTemps.isEmpty()) return@mapNotNull null

            val preliminaryMedianTemp = median(rawTemps.values.toList())
            val isExtremeTemp = preliminaryMedianTemp <= -5.0 || preliminaryMedianTemp >= 33.0
            val tempWeights = resolveWeights(
                models = rawTemps.keys,
                region = region,
                variable = WeatherVariable.TEMPERATURE,
                leadHours = leadHours,
                multipliers = multipliersByVar[WeatherVariable.TEMPERATURE].orEmpty(),
                isExtreme = isExtremeTemp,
            )
            var mergedTemp = weightedMean(rawTemps, tempWeights)

            // Apply smooth 0..3h SYNOP station observation anchor only to current/near-future hours
            if (obsAnchorDeltaC != null && signedLeadHours in 0..3) {
                val decay = exp(-signedLeadHours / 1.5)
                mergedTemp += obsAnchorDeltaC * decay
            }

            val modelTempP10 = quantile(rawTemps.values.toList(), 0.10)
            val modelTempP90 = quantile(rawTemps.values.toList(), 0.90)
            val tempP10 = min(modelTempP10, ens?.tempP10 ?: modelTempP10)
            val tempP90 = max(modelTempP90, ens?.tempP90 ?: modelTempP90)

            // --- 2. DEW POINT -> THERMODYNAMICALLY CONSISTENT RH ---
            val rawDewPoints = pointsAtHour.mapNotNull { (id, pt) ->
                val td = pt.dewPoint2m ?: if (pt.temperature2m != null && pt.relativeHumidity2m != null) {
                    dewPointFromTempRh(pt.temperature2m, pt.relativeHumidity2m)
                } else {
                    null
                }
                td?.let {
                    val corrected = if (applyCalibration) {
                        LegacyCalibrationEngine.applyBiasCorrection(
                            it,
                            WeatherVariable.DEW_POINT,
                            calibrationRecords[id to WeatherVariable.DEW_POINT],
                        )
                    } else {
                        it
                    }
                    id to corrected
                }
            }.toMap()

            val mergedDewPoint = if (rawDewPoints.isNotEmpty()) {
                val tdWeights = resolveWeights(
                    rawDewPoints.keys, region, WeatherVariable.DEW_POINT, leadHours,
                    multipliersByVar[WeatherVariable.DEW_POINT].orEmpty(), false,
                )
                min(weightedMean(rawDewPoints, tdWeights), mergedTemp)
            } else {
                mergedTemp - 3.0
            }
            val mergedRh = relativeHumidityFromTempDewPoint(mergedTemp, mergedDewPoint)

            // --- 3. PRECIPITATION (NO DRIZZLE SMEARING!) ---
            val precipAtHour = pointsAtHour.mapNotNull { (id, pt) ->
                pt.precipitationMm?.let { id to max(0.0, it) }
            }.toMap()

            // Sliding +-1h window per model to tolerate timing jitter on convective cells
            val windowWetWeights = mutableListOf<Pair<Boolean, Double>>()
            val precipWeights = resolveWeights(
                precipAtHour.keys, region, WeatherVariable.PRECIPITATION, leadHours,
                multipliersByVar[WeatherVariable.PRECIPITATION].orEmpty(), false,
            )
            precipAtHour.keys.forEach { id ->
                val map = indexedByModel[id].orEmpty()
                val maxWindowMm = listOf(hour - 3600L, hour, hour + 3600L)
                    .mapNotNull { map[it]?.precipitationMm }
                    .maxOrNull() ?: 0.0
                val w = precipWeights[id] ?: 0.0
                if (w > 0.0) {
                    windowWetWeights += (maxWindowMm >= 0.2) to w
                }
            }
            val totalPw = windowWetWeights.sumOf { it.second }.coerceAtLeast(1e-6)
            val modelWindowPop = (windowWetWeights.filter { it.first }.sumOf { it.second } / totalPw) * 100.0

            val explicitPop = pointsAtHour.values.mapNotNull { it.precipitationProbPct }
                .takeIf { it.isNotEmpty() }?.average()
            var popPct = when {
                ens?.precipProbPct != null -> (0.55 * ens.precipProbPct + 0.45 * modelWindowPop).roundToInt()
                explicitPop != null -> (0.45 * explicitPop + 0.55 * modelWindowPop).roundToInt()
                else -> modelWindowPop.roundToInt()
            }.coerceIn(0, 100)

            val wetValues = precipAtHour.values.filter { it >= 0.1 }.sorted()
            var conditionalMm = when {
                popPct >= 30 && wetValues.isNotEmpty() -> median(wetValues)
                popPct in 20..29 && wetValues.isNotEmpty() -> median(wetValues) * ((popPct - 15) / 15.0)
                else -> 0.0
            }
            var peakMm = max(
                if (precipAtHour.isNotEmpty()) quantile(precipAtHour.values.toList(), 0.90) else 0.0,
                ens?.precipP90Mm ?: 0.0,
            )

            // Cross-fade with live DWD radar nowcast for Germany at hours 0 and 1
            if (hasRadarNowcast && signedLeadHours == 0) {
                conditionalMm = radarHour0Mm
                peakMm = max(peakMm, radarHour0Mm)
                if (radarHour0Mm >= 0.15) popPct = max(popPct, 85)
                else if (radarHour0Mm == 0.0) popPct = min(popPct, 25)
            } else if (hasRadarNowcast && signedLeadHours == 1) {
                conditionalMm = 0.65 * radarHour1Mm + 0.35 * conditionalMm
                peakMm = max(peakMm, radarHour1Mm)
                if (radarHour1Mm >= 0.2) popPct = max(popPct, 75)
            }

            // --- 4. WIND SPEED (SCALAR), DIRECTION (VECTOR), GUSTS (MEDIAN + PEAK) ---
            val rawWinds = pointsAtHour.mapNotNull { (id, pt) ->
                pt.windSpeed10mKmh?.let { id to max(0.0, it) }
            }.toMap()
            val isGale = rawWinds.values.any { it >= 54.0 } // >= 15 m/s
            val windWeights = resolveWeights(
                rawWinds.keys, region, WeatherVariable.WIND_SPEED, leadHours,
                multipliersByVar[WeatherVariable.WIND_SPEED].orEmpty(), isGale,
            )
            val mergedWindSpeed = if (rawWinds.isNotEmpty()) weightedMean(rawWinds, windWeights) else 0.0

            val (mergedWindDir, isWindVariable) = computeCircularWindDirection(pointsAtHour, windWeights, mergedWindSpeed)

            val rawGusts = pointsAtHour.mapNotNull { (id, pt) ->
                if (!id.supportsNativeGusts) null else pt.windGusts10mKmh?.let { id to max(0.0, it) }
            }.toMap()
            val gustWeights = resolveWeights(
                rawGusts.keys, region, WeatherVariable.WIND_GUSTS, leadHours,
                multipliersByVar[WeatherVariable.WIND_GUSTS].orEmpty(), isGale,
            )
            val mergedGustMedian = if (rawGusts.isNotEmpty()) {
                weightedMedian(rawGusts, gustWeights)
            } else {
                mergedWindSpeed * 1.4
            }
            val mergedGustPeak = max(
                mergedGustMedian,
                rawGusts.values.maxOrNull() ?: mergedGustMedian,
            )

            // --- 5. CLOUD COVER (BIMODAL FOG/STRATUS DETECTOR) & SOLAR ---
            val rawClouds = pointsAtHour.mapNotNull { (id, pt) ->
                pt.cloudCoverPct?.let { id to it.coerceIn(0.0, 100.0) }
            }.toMap()
            val hasClear = rawClouds.values.any { it <= 20.0 }
            val hasOvercast = rawClouds.values.any { it >= 80.0 }
            val cloudBimodal = rawClouds.size >= 2 && hasClear && hasOvercast
            val mergedCloud = if (rawClouds.isEmpty()) {
                50.0
            } else if (cloudBimodal) {
                // Avoid fake "50% partly cloudy": pick highest-resolution model available
                rawClouds.entries.minByOrNull { it.key.resolutionKm }?.value ?: median(rawClouds.values.toList())
            } else {
                val cw = resolveWeights(
                    rawClouds.keys, region, WeatherVariable.CLOUD_COVER, leadHours,
                    multipliersByVar[WeatherVariable.CLOUD_COVER].orEmpty(), false,
                )
                weightedMedian(rawClouds, cw)
            }

            val rawSolar = pointsAtHour.mapNotNull { (id, pt) ->
                pt.solarRadiationWm2?.let { id to max(0.0, it) }
            }.toMap()
            val mergedSolar = if (rawSolar.isNotEmpty()) {
                val sw = resolveWeights(
                    rawSolar.keys, region, WeatherVariable.SOLAR_RADIATION, leadHours,
                    multipliersByVar[WeatherVariable.SOLAR_RADIATION].orEmpty(), false,
                )
                weightedMean(rawSolar, sw)
            } else {
                0.0
            }

            // --- 6. FREEZING LEVEL, WET-BULB SNOW & FOG HEURISTIC ---
            val rawFreezing = pointsAtHour.mapNotNull { (id, pt) ->
                pt.freezingLevelM?.let { id to it }
            }.toMap()
            val mergedFreezing = if (rawFreezing.isNotEmpty()) {
                val fw = resolveWeights(
                    rawFreezing.keys, region, WeatherVariable.FREEZING_LEVEL, leadHours,
                    emptyMap(), false,
                )
                val nonZero = fw.filterValues { it > 0.0 }
                if (nonZero.isNotEmpty()) weightedMedian(rawFreezing, nonZero) else median(rawFreezing.values.toList())
            } else {
                null
            }

            val mergedPressure = pointsAtHour.values.mapNotNull { it.pressureMslHpa }
                .takeIf { it.isNotEmpty() }?.average()

            // Snowfall (cm/h) & Snowpack Depth (cm) favoring 1-2 km convection-permitting models
            val highResSnowfall = pointsAtHour.filter { it.key.isRegionalHighRes }
                .values.mapNotNull { it.snowfallCm }
                .ifEmpty { pointsAtHour.values.mapNotNull { it.snowfallCm } }
            val wetSnowModels = highResSnowfall.filter { it >= 0.05 }
            val mergedSnowfallCm = if (popPct >= 25 && wetSnowModels.isNotEmpty()) {
                median(wetSnowModels)
            } else {
                0.0
            }
            val snowDepthVals = pointsAtHour.filter { it.key.isRegionalHighRes }
                .values.mapNotNull { it.snowDepthCm }
                .ifEmpty { pointsAtHour.values.mapNotNull { it.snowDepthCm } }
            val mergedSnowDepthCm = if (snowDepthVals.isNotEmpty()) median(snowDepthVals) else 0.0

            val wetBulb = wetBulbTempC(mergedTemp, mergedRh)
            val apparentTemp = apparentTemperatureC(mergedTemp, mergedRh, mergedWindSpeed)
            val fogRisk = (mergedTemp - mergedDewPoint) < 1.5 && mergedWindSpeed < 7.0 && (mergedCloud >= 70.0 || !isDay)
            val snowPhase = wetBulb <= 0.8 || (mergedFreezing != null && mergedFreezing <= location.elevationM + 200.0)
            val maxCape = pointsAtHour.values.mapNotNull { it.capeJKg }.maxOrNull() ?: 0.0

            val condition = synthesizeCondition(
                isDay = isDay,
                popPct = popPct,
                conditionalMm = conditionalMm,
                peakMm = peakMm,
                cloudCoverPct = mergedCloud,
                fogRisk = fogRisk,
                wetBulbC = wetBulb,
                maxCape = maxCape,
            )

            // --- 7. CONFIDENCE & MODEL AGREEMENT ---
            val tempSpread = tempP90 - tempP10
            val precipSpread = (precipAtHour.values.maxOrNull() ?: 0.0) - (precipAtHour.values.minOrNull() ?: 0.0)
            val agreeing = rawTemps.values.count { abs(it - mergedTemp) <= 1.8 }
            val confidence = computeConfidenceScore(
                tempSpreadC = tempSpread,
                precipSpreadMm = precipSpread,
                cloudBimodal = cloudBimodal,
                leadHours = leadHours,
                modelCount = rawTemps.size,
            )

            HourlyConsensusPoint(
                epochHour = hour,
                isDay = isDay,
                tempC = mergedTemp,
                tempP10C = tempP10,
                tempP90C = tempP90,
                apparentTempC = apparentTemp,
                dewPointC = mergedDewPoint,
                relativeHumidityPct = mergedRh,
                precipProbPct = popPct,
                precipConditionalMm = conditionalMm,
                precipPeakMm = max(peakMm, conditionalMm),
                snowfallCm = mergedSnowfallCm,
                snowDepthCm = mergedSnowDepthCm,
                windSpeedKmh = mergedWindSpeed,
                windDirectionDeg = mergedWindDir,
                windDirectionVariable = isWindVariable,
                windGustMedianKmh = mergedGustMedian,
                windGustPeakKmh = mergedGustPeak,
                cloudCoverPct = mergedCloud,
                cloudBimodalFogRisk = cloudBimodal,
                solarRadiationWm2 = mergedSolar,
                freezingLevelM = mergedFreezing,
                pressureMslHpa = mergedPressure,
                wetBulbTempC = wetBulb,
                fogRisk = fogRisk,
                snowPhase = snowPhase,
                condition = condition,
                confidenceScore = confidence,
                agreeingModels = agreeing,
                totalModels = rawTemps.size,
                perModelTemp = rawTemps,
                perModelPrecip = precipAtHour,
                perModelWind = rawWinds,
                perModelGusts = rawGusts,
                perModelDewPoint = rawDewPoints,
                perModelClouds = rawClouds,
                perModelSolar = rawSolar,
                perModelFreezingLvl = rawFreezing,
            )
        }

        val hourlyConsensus = allFusedHourly
            .filter { it.epochHour >= currentHour }
            .ifEmpty { allFusedHourly.takeLast(1) }

        val daily = aggregateDaily(
            allFusedHourly = allFusedHourly,
            cityZone = cityZone,
            nowEpochSec = nowEpochSec,
        )
        val disagreements = detectDisagreementHighlights(hourlyConsensus.take(72))
        val calibrationSummaries = buildCalibrationSummaries(
            region = region,
            rawModels = rawModels,
            calibrationRecords = calibrationRecords,
            multipliersByVar = multipliersByVar,
        )
        val astronomy = AstronomyEngine.compute(
            lat = location.lat,
            lon = location.lon,
            nowEpochSec = nowEpochSec,
            timeZone = cityZone,
            horizon = terrainHorizon,
        )

        return FusedForecastBundle(
            location = location,
            fetchedAtEpochSec = nowEpochSec,
            timezoneId = cityZone.id,
            currentObservation = validCurrentObs,
            hourly = hourlyConsensus,
            daily = daily,
            rawModels = rawModels,
            disagreements = disagreements,
            alerts = alerts,
            radarNowcast = radarNowcast,
            airQuality = airQuality,
            astronomy = astronomy,
            calibrationSummaries = calibrationSummaries,
            activeGroundTruthLabel = activeGroundTruthLabel,
            appliedCalibration = applyCalibration,
        )
    }

    private fun adjustModelElevationIfNeeded(
        modelId: ModelId,
        tempC: Double,
        modelElevations: Map<ModelId, Double?>,
        targetElevM: Double,
        lapseRateCPer100m: Double,
    ): Double {
        val stationElev = modelElevations[modelId] ?: return tempC
        if (abs(stationElev - targetElevM) <= 25.0) return tempC
        return LegacyCalibrationEngine.adjustTempWithLapseRate(tempC, stationElev, targetElevM, lapseRateCPer100m)
    }

    private fun resolveWeights(
        models: Set<ModelId>,
        region: com.millibar.app.domain.model.RegionTag,
        variable: WeatherVariable,
        leadHours: Int,
        multipliers: Map<ModelId, Double>,
        isExtreme: Boolean,
    ): Map<ModelId, Double> {
        val hasIconCh1 = ModelId.ICON_CH1 in models
        val hasFineIconRegional = ModelId.ICON_D2 in models || ModelId.ICON_2I in models
        val raw = models.associateWith { m ->
            // Prevent nested ICON sibling double-counting when finer nest is present at this hour:
            // ICON-CH1 (1 km, 0..33h) seamlessly hands off to ICON-CH2 (2.1 km, 34..120h) at +34h!
            val prior = when {
                m == ModelId.ICON_CH2 && hasIconCh1 -> 0.0
                m == ModelId.ICON_EU && hasFineIconRegional ->
                    LegacyRegionResolver.priorWeight(region, m, variable, leadHours, isExtreme) * 0.25
                else -> LegacyRegionResolver.priorWeight(region, m, variable, leadHours, isExtreme)
            }
            val mult = multipliers[m] ?: 1.0
            prior * mult
        }
        val sum = raw.values.sum()
        return if (sum > 1e-9) {
            raw.mapValues { it.value / sum }
        } else {
            val uniform = 1.0 / models.size.coerceAtLeast(1)
            models.associateWith { uniform }
        }
    }

    fun computeCircularWindDirection(
        pointsAtHour: Map<ModelId, RawHourlyPoint>,
        weights: Map<ModelId, Double>,
        mergedSpeedKmh: Double,
    ): Pair<Double?, Boolean> {
        var uSum = 0.0
        var vSum = 0.0
        var sinSum = 0.0
        var cosSum = 0.0
        var wSum = 0.0

        pointsAtHour.forEach { (id, pt) ->
            val dir = pt.windDirection10mDeg ?: return@forEach
            val speed = pt.windSpeed10mKmh ?: 1.0
            val w = weights[id] ?: 0.0
            if (w <= 0.0) return@forEach
            val rad = Math.toRadians(dir)
            uSum += w * (-speed * sin(rad))
            vSum += w * (-speed * cos(rad))
            sinSum += w * sin(rad)
            cosSum += w * cos(rad)
            wSum += w
        }

        if (wSum <= 1e-6) return null to true
        val r = sqrt(sinSum * sinSum + cosSum * cosSum) / wSum
        val isVariable = r < 0.60 || mergedSpeedKmh < 5.0
        val deg = (Math.toDegrees(atan2(-uSum, -vSum)) + 360.0) % 360.0
        return deg to isVariable
    }

    /** Magnus-Tetens formula for RH (%) from T (°C) and Dew Point Td (°C). */
    fun relativeHumidityFromTempDewPoint(tempC: Double, dewPointC: Double): Double {
        val a = 17.625
        val b = 243.04
        val rh = 100.0 * exp((a * dewPointC) / (b + dewPointC) - (a * tempC) / (b + tempC))
        return rh.coerceIn(1.0, 100.0)
    }

    /** Inverse Magnus-Tetens for Td (°C) from T (°C) and RH (%). */
    fun dewPointFromTempRh(tempC: Double, rhPct: Double): Double {
        val rh = rhPct.coerceIn(1.0, 100.0)
        val a = 17.625
        val b = 243.04
        val gamma = ln(rh / 100.0) + (a * tempC) / (b + tempC)
        return (b * gamma) / (a - gamma)
    }

    /** Stull (2011) empirical wet-bulb temperature formula (°C). */
    fun wetBulbTempC(tempC: Double, rhPct: Double): Double {
        val rh = rhPct.coerceIn(5.0, 99.0)
        return tempC * atan(0.151977 * sqrt(rh + 8.313659)) +
            atan(tempC + rh) -
            atan(rh - 1.676331) +
            0.00391838 * rh.pow(1.5) * atan(0.023101 * rh) -
            4.686035
    }

    /** Australian BOM / Steadman apparent temperature (°C). */
    fun apparentTemperatureC(tempC: Double, rhPct: Double, windKmh: Double): Double {
        val windMs = windKmh / 3.6
        val vaporPressure = (rhPct / 100.0) * 6.105 * exp((17.27 * tempC) / (237.7 + tempC))
        return tempC + 0.33 * vaporPressure - 0.70 * windMs - 4.00
    }

    fun synthesizeCondition(
        isDay: Boolean,
        popPct: Int,
        conditionalMm: Double,
        peakMm: Double,
        cloudCoverPct: Double,
        fogRisk: Boolean,
        wetBulbC: Double,
        maxCape: Double,
    ): WeatherCondition {
        if (popPct >= 40 && maxCape >= 500.0 && (conditionalMm >= 0.8 || peakMm >= 3.0)) {
            return WeatherCondition.THUNDERSTORM
        }
        if (popPct >= 35 && conditionalMm >= 0.2) {
            return when {
                wetBulbC <= 0.5 -> WeatherCondition.SNOW
                wetBulbC <= 1.5 -> WeatherCondition.SLEET
                conditionalMm >= 4.0 || peakMm >= 8.0 -> WeatherCondition.HEAVY_RAIN
                conditionalMm >= 0.8 -> WeatherCondition.RAIN
                else -> WeatherCondition.DRIZZLE
            }
        }
        if (fogRisk) return WeatherCondition.FOG
        return when {
            cloudCoverPct >= 80.0 -> WeatherCondition.OVERCAST
            cloudCoverPct >= 30.0 -> if (isDay) WeatherCondition.PARTLY_CLOUDY_DAY else WeatherCondition.PARTLY_CLOUDY_NIGHT
            else -> if (isDay) WeatherCondition.CLEAR_DAY else WeatherCondition.CLEAR_NIGHT
        }
    }

    private fun computeConfidenceScore(
        tempSpreadC: Double,
        precipSpreadMm: Double,
        cloudBimodal: Boolean,
        leadHours: Int,
        modelCount: Int,
    ): Int {
        var score = 96.0
        score -= (tempSpreadC * 8.5).coerceAtMost(38.0)
        score -= (precipSpreadMm * 4.5).coerceAtMost(32.0)
        if (cloudBimodal) score -= 10.0
        score -= (leadHours / 18.0).coerceAtMost(18.0)
        if (modelCount <= 1) score -= 15.0
        return score.roundToInt().coerceIn(20, 99)
    }

    private fun aggregateDaily(
        allFusedHourly: List<HourlyConsensusPoint>,
        cityZone: ZoneId,
        nowEpochSec: Long,
    ): List<DailyConsensusPoint> {
        val todayIso = Instant.ofEpochSecond(nowEpochSec).atZone(cityZone).toLocalDate().toString()
        val currentHour = (nowEpochSec / 3600L) * 3600L
        return allFusedHourly
            .groupBy { Instant.ofEpochSecond(it.epochHour).atZone(cityZone).toLocalDate().toString() }
            .entries
            .filter { (dateIso, _) -> dateIso >= todayIso }
            .mapNotNull { (dateIso, pts) ->
                val isToday = dateIso == todayIso
                // Keep Today even late at night (< 4h left before midnight); require >= 4h for future days
                if (!isToday && pts.size < 4) return@mapNotNull null
                if (pts.isEmpty()) return@mapNotNull null

                val tMin = pts.minOf { it.tempC }
                val tMax = pts.maxOf { it.tempC }
                val maxSpread = pts.maxOf { it.tempP90C - it.tempP10C }
                val maxPop = pts.maxOf { it.precipProbPct }

                // Compute 24h precipitation from median of per-model daily sums so scattered showers
                // with timing jitter across models never sum to 0.0 mm
                val modelsInDay = pts.flatMap { it.perModelPrecip.keys }.distinct()
                val perModelDailySums = modelsInDay.mapNotNull { m ->
                    val vals = pts.mapNotNull { it.perModelPrecip[m] }
                    if (vals.size * 2 >= pts.size) vals.sum() else null
                }
                val hourlyCondSum = pts.sumOf { it.precipConditionalMm }
                val modelDailyMedian = if (maxPop >= 20 && perModelDailySums.isNotEmpty()) {
                    median(perModelDailySums)
                } else {
                    0.0
                }
                val expSum = max(hourlyCondSum, modelDailyMedian)
                val peakSum = max(pts.sumOf { it.precipPeakMm }, expSum)
                val snowSum = pts.sumOf { it.snowfallCm }
                val maxWind = pts.maxOf { it.windSpeedKmh }
                val maxGust = pts.maxOf { it.windGustPeakKmh }

                val futureOrAllPts = if (isToday) {
                    pts.filter { it.epochHour >= currentHour }.ifEmpty { pts }
                } else {
                    pts
                }
                val dayPoints = futureOrAllPts.filter { it.isDay }.ifEmpty { futureOrAllPts }
                val dominantCondition = pickWorstRepresentativeCondition(dayPoints)

                val precipDivergence = peakSum - expSum
                val highDisagreement = maxSpread >= 3.5 || precipDivergence >= 6.0 || pts.any { it.cloudBimodalFogRisk }
                val note = when {
                    precipDivergence >= 6.0 -> tr(
                        "Rain spread ${"%.0f".format(expSum)}–${"%.0f".format(peakSum)} mm",
                        "Niederschlagsspanne ${"%.0f".format(expSum)}–${"%.0f".format(peakSum)} mm",
                        "Forbice pioggia ${"%.0f".format(expSum)}–${"%.0f".format(peakSum)} mm",
                    )
                    maxSpread >= 3.5 -> tr(
                        "Temp spread ±${"%.1f".format(maxSpread / 2)}°C",
                        "Temp.-Spanne ±${"%.1f".format(maxSpread / 2)}°C",
                        "Forbice temp. ±${"%.1f".format(maxSpread / 2)}°C",
                    )
                    pts.any { it.cloudBimodalFogRisk } -> tr(
                        "Fog/stratus split",
                        "Nebel-/Hochnebel-Split",
                        "Divergenza nebbia/strati",
                    )
                    else -> null
                }

                // Use noon of the local date for stable weekday formatting across timezones
                val repEpoch = pts.firstOrNull {
                    Instant.ofEpochSecond(it.epochHour).atZone(cityZone).hour == 12
                }?.epochHour ?: pts.first().epochHour

                DailyConsensusPoint(
                    dateIso = dateIso,
                    dayEpochSec = repEpoch,
                    tempMinC = tMin,
                    tempMaxC = tMax,
                    tempSpreadC = maxSpread,
                    precipProbMaxPct = maxPop,
                    precipExpectedSumMm = expSum,
                    precipPeakSumMm = peakSum,
                    snowfallSumCm = snowSum,
                    windSpeedMaxKmh = maxWind,
                    windGustPeakKmh = maxGust,
                    condition = dominantCondition,
                    highDisagreement = highDisagreement,
                    disagreementNote = note,
                )
            }
            .take(10)
    }

    private fun pickWorstRepresentativeCondition(points: List<HourlyConsensusPoint>): WeatherCondition {
        val wet = points.filter { it.precipProbPct >= 35 && it.precipConditionalMm >= 0.2 }
        if (wet.isNotEmpty()) {
            val priority = listOf(
                WeatherCondition.THUNDERSTORM,
                WeatherCondition.HEAVY_RAIN,
                WeatherCondition.SNOW,
                WeatherCondition.SLEET,
                WeatherCondition.RAIN,
                WeatherCondition.DRIZZLE,
            )
            return priority.firstOrNull { p -> wet.any { it.condition == p } } ?: WeatherCondition.RAIN
        }
        val avgCloud = points.map { it.cloudCoverPct }.average()
        if (points.count { it.fogRisk } >= points.size / 3) return WeatherCondition.FOG
        return when {
            avgCloud >= 75.0 -> WeatherCondition.OVERCAST
            avgCloud >= 30.0 -> WeatherCondition.PARTLY_CLOUDY_DAY
            else -> WeatherCondition.CLEAR_DAY
        }
    }

    private fun detectDisagreementHighlights(hourly72: List<HourlyConsensusPoint>): List<ModelDisagreementHighlight> {
        val list = mutableListOf<ModelDisagreementHighlight>()

        // Top precipitation disagreement
        hourly72.maxByOrNull { pt ->
            val vals = pt.perModelPrecip.values
            if (vals.size < 2) 0.0 else (vals.max() - vals.min())
        }?.let { pt ->
            val vals = pt.perModelPrecip
            if (vals.size >= 2) {
                val maxEntry = vals.maxBy { it.value }
                val minEntry = vals.minBy { it.value }
                val spread = maxEntry.value - minEntry.value
                if (spread >= 2.0) {
                    list += ModelDisagreementHighlight(
                        epochHour = pt.epochHour,
                        variable = WeatherVariable.PRECIPITATION,
                        title = tr(
                            "Rain Timing / Intensity Split",
                            "Niederschlags-Timing / Intensitäts-Split",
                            "Divergenza tempistica / intensità pioggia",
                        ),
                        detail = "${maxEntry.key.shortName}: ${"%.1f".format(maxEntry.value)} mm vs ${minEntry.key.shortName}: ${"%.1f".format(minEntry.value)} mm",
                        spreadValue = spread,
                    )
                }
            }
        }

        // Top temperature disagreement
        hourly72.maxByOrNull { pt ->
            val vals = pt.perModelTemp.values
            if (vals.size < 2) 0.0 else (vals.max() - vals.min())
        }?.let { pt ->
            val vals = pt.perModelTemp
            if (vals.size >= 2) {
                val maxEntry = vals.maxBy { it.value }
                val minEntry = vals.minBy { it.value }
                val spread = maxEntry.value - minEntry.value
                if (spread >= 2.5) {
                    list += ModelDisagreementHighlight(
                        epochHour = pt.epochHour,
                        variable = WeatherVariable.TEMPERATURE,
                        title = tr(
                            "Temperature Divergence",
                            "Temperatur-Divergenz",
                            "Divergenza termica",
                        ),
                        detail = "${maxEntry.key.shortName}: ${"%.1f".format(maxEntry.value)}° vs ${minEntry.key.shortName}: ${"%.1f".format(minEntry.value)}°",
                        spreadValue = spread,
                    )
                }
            }
        }

        // Top gust disagreement
        hourly72.maxByOrNull { pt ->
            val vals = pt.perModelGusts.values
            if (vals.size < 2) 0.0 else (vals.max() - vals.min())
        }?.let { pt ->
            val vals = pt.perModelGusts
            if (vals.size >= 2) {
                val maxEntry = vals.maxBy { it.value }
                val minEntry = vals.minBy { it.value }
                val spread = maxEntry.value - minEntry.value
                if (spread >= 15.0) {
                    list += ModelDisagreementHighlight(
                        epochHour = pt.epochHour,
                        variable = WeatherVariable.WIND_GUSTS,
                        title = tr(
                            "Wind Gust Spread",
                            "Windböen-Streuung",
                            "Dispersione raffiche di vento",
                        ),
                        detail = "${maxEntry.key.shortName}: ${"%.0f".format(maxEntry.value)} km/h vs ${minEntry.key.shortName}: ${"%.0f".format(minEntry.value)} km/h",
                        spreadValue = spread,
                    )
                }
            }
        }

        // Bimodal fog/stratus highlight
        hourly72.firstOrNull { it.cloudBimodalFogRisk }?.let { pt ->
            val clearModels = pt.perModelClouds.filterValues { it <= 20.0 }.keys.joinToString("/") { it.shortName }
            val cloudyModels = pt.perModelClouds.filterValues { it >= 80.0 }.keys.joinToString("/") { it.shortName }
            list += ModelDisagreementHighlight(
                epochHour = pt.epochHour,
                variable = WeatherVariable.CLOUD_COVER,
                title = tr(
                    "Low Stratus / Fog Split",
                    "Hochnebel- / Nebel-Split",
                    "Divergenza nebbia / strati bassi",
                ),
                detail = tr(
                    "Clear ($clearModels) vs Overcast ($cloudyModels)",
                    "Klar ($clearModels) vs. Bedeckt ($cloudyModels)",
                    "Sereno ($clearModels) vs Coperto ($cloudyModels)",
                ),
                spreadValue = 80.0,
            )
        }

        return list
    }

    private fun buildCalibrationSummaries(
        region: com.millibar.app.domain.model.RegionTag,
        rawModels: List<RawModelForecast>,
        calibrationRecords: Map<Pair<ModelId, WeatherVariable>, LegacyCalibrationEngine.CalibrationRecord>,
        multipliersByVar: Map<WeatherVariable, Map<ModelId, Double>>,
    ): List<ModelCalibrationSummary> {
        val activeSet = (rawModels.map { it.modelId } + calibrationRecords.keys.map { it.first })
            .distinct()
        val hasFineIconRegional = ModelId.ICON_D2 in activeSet || ModelId.ICON_2I in activeSet
        val hasIconCh1 = ModelId.ICON_CH1 in activeSet

        return WeatherVariable.entries.flatMap { variable ->
            val mults = multipliersByVar[variable].orEmpty()
            val rawPriors = activeSet.associateWith { m ->
                when {
                    m.isBenchmarkOnly -> 0.0
                    m == ModelId.ICON_CH2 && hasIconCh1 -> 0.0
                    m == ModelId.ICON_EU && hasFineIconRegional ->
                        LegacyRegionResolver.priorWeight(region, m, variable, leadHours = 24) * 0.25
                    else -> LegacyRegionResolver.priorWeight(region, m, variable, leadHours = 24)
                }
            }
            val priorSum = rawPriors.values.sum().coerceAtLeast(1e-6)
            val effRaw = activeSet.associateWith { m ->
                if (m.isBenchmarkOnly) 0.0 else (rawPriors[m] ?: 0.0) * (mults[m] ?: 1.0)
            }
            val effSum = effRaw.values.sum().coerceAtLeast(1e-6)

            activeSet.mapNotNull { id ->
                val rec = calibrationRecords[id to variable]
                // Only include benchmark-only models if present in rawModels or have verified samples
                if (id.isBenchmarkOnly && rec == null && rawModels.none { it.modelId == id }) {
                    return@mapNotNull null
                }
                ModelCalibrationSummary(
                    modelId = id,
                    variable = variable,
                    sampleCount = rec?.sampleCount ?: 0,
                    ewmaBias = rec?.ewmaBias ?: 0.0,
                    ewmaMae = rec?.ewmaMae ?: 0.0,
                    priorWeight = if (id.isBenchmarkOnly) 0.0 else (rawPriors[id] ?: 0.0) / priorSum,
                    effectiveWeight = if (id.isBenchmarkOnly) 0.0 else (effRaw[id] ?: 0.0) / effSum,
                    weightMultiplier = if (id.isBenchmarkOnly) 0.0 else (mults[id] ?: 1.0),
                )
            }.sortedWith(
                compareBy<ModelCalibrationSummary> { it.modelId.isBenchmarkOnly }
                    .thenByDescending { it.effectiveWeight }
                    .thenByDescending { it.sampleCount },
            )
        }
    }

    private fun weightedMean(values: Map<ModelId, Double>, weights: Map<ModelId, Double>): Double {
        var num = 0.0
        var den = 0.0
        values.forEach { (id, v) ->
            val w = weights[id] ?: 0.0
            num += w * v
            den += w
        }
        return if (den > 1e-9) num / den else values.values.average()
    }

    private fun weightedMedian(values: Map<ModelId, Double>, weights: Map<ModelId, Double>): Double {
        val sorted = values.entries.sortedBy { it.value }
        val total = sorted.sumOf { weights[it.key] ?: 0.0 }
        if (total <= 1e-9) return median(sorted.map { it.value })
        var acc = 0.0
        for (entry in sorted) {
            acc += weights[entry.key] ?: 0.0
            if (acc >= total / 2.0) return entry.value
        }
        return sorted.last().value
    }

    private fun median(values: List<Double>): Double = quantile(values, 0.5)

    private fun quantile(values: List<Double>, q: Double): Double {
        if (values.isEmpty()) return 0.0
        val sorted = values.sorted()
        if (sorted.size == 1) return sorted[0]
        val pos = q.coerceIn(0.0, 1.0) * (sorted.size - 1)
        val lo = pos.toInt()
        val hi = min(lo + 1, sorted.size - 1)
        val frac = pos - lo
        return sorted[lo] * (1.0 - frac) + sorted[hi] * frac
    }

    /**
     * Fuses multi-model 15-minute high-res NWP forecasts (ICON-D2, ICON-2I, AROME, ICON-CH1)
     * across the next 6 hours (24 x 15-min steps) and seamlessly cross-fades with live 5-min
     * DWD 1 km radar in Germany (0..2h) or optional BYOK Rainbow.ai 1 km AI radar (0..4h) everywhere else.
     */
    fun fuseHyperShortNowcast(
        nowEpochSec: Long,
        minutelySeries: List<RawMinutely15ModelSeries>,
        radarNowcast: List<RadarNowcastPoint>,
        hourlyConsensus: List<HourlyConsensusPoint>,
        rainbowNowcast: List<com.millibar.app.domain.model.RainbowNowcastPoint> = emptyList(),
    ): HyperShortNowcastSummary? {
        if (hourlyConsensus.isEmpty()) return null
        val startSlot = (nowEpochSec / 900L) * 900L
        val slots = (0 until 24).map { startSlot + it * 900L }

        val indexedMinutely = minutelySeries.associate { m ->
            m.modelId to m.points.associateBy { it.epochSec }
        }
        val hourlyByEpoch = hourlyConsensus.associateBy { it.epochHour }
        val useRainbowForNowcast = radarNowcast.isEmpty() && rainbowNowcast.isNotEmpty()

        // Offset anchor from Hour 0 consensus (incorporates station observation + EWMA bias)
        val rawFirstTemps = minutelySeries.mapNotNull { m ->
            indexedMinutely[m.modelId]?.get(startSlot)?.tempC
        }
        val tempOffset = if (rawFirstTemps.isNotEmpty()) {
            (hourlyConsensus.first().tempC - rawFirstTemps.average()).coerceIn(-3.5, 3.5)
        } else {
            0.0
        }

        val fusedPoints = slots.mapIndexed { stepIdx, slotSec ->
            val hourBucket = (slotSec / 3600L) * 3600L
            val nextHourBucket = hourBucket + 3600L
            val hourFrac = ((slotSec - hourBucket) / 3600.0).coerceIn(0.0, 1.0)
            val h0 = hourlyByEpoch[hourBucket] ?: hourlyConsensus.first()
            val h1 = hourlyByEpoch[nextHourBucket] ?: h0

            val modelPts = minutelySeries.mapNotNull { m -> indexedMinutely[m.modelId]?.get(slotSec) }

            val interpTemp = h0.tempC * (1.0 - hourFrac) + h1.tempC * hourFrac
            val tempC = modelPts.mapNotNull { it.tempC }.takeIf { it.isNotEmpty() }
                ?.let { it.average() + tempOffset }
                ?: interpTemp

            val interpGust = h0.windGustMedianKmh * (1.0 - hourFrac) + h1.windGustMedianKmh * hourFrac
            val gustKmh = modelPts.mapNotNull { it.windGustKmh }.takeIf { it.isNotEmpty() }
                ?.let { median(it) }
                ?: interpGust

            // Instantaneous precipitation rate (mm/h = 15-min mm * 4)
            val modelRates = modelPts.mapNotNull { it.precipMm15m?.coerceAtLeast(0.0)?.times(4.0) }
            val wetRates = modelRates.filter { it >= 0.08 }
            var nwpRate = when {
                modelRates.isEmpty() -> h0.precipConditionalMm * (1.0 - hourFrac) + h1.precipConditionalMm * hourFrac
                wetRates.size * 2 >= modelRates.size || (wetRates.maxOrNull() ?: 0.0) >= 0.8 -> median(wetRates)
                else -> 0.0
            }
            var maxRate = max(nwpRate, modelRates.maxOrNull() ?: (h0.precipPeakMm * (1.0 - hourFrac) + h1.precipPeakMm * hourFrac))

            // Cross-fade with live 5-min DWD 1 km radar in Germany (0..2h) OR Rainbow.ai 1 km AI radar (0..4h)
            val radarFramesInSlot = radarNowcast.filter { it.epochSec in slotSec until (slotSec + 900L) }
            val rainbowInSlot = if (useRainbowForNowcast) {
                rainbowNowcast.filter { it.epochSec in slotSec until (slotSec + 900L) }
            } else {
                emptyList()
            }
            val hasRadar = radarFramesInSlot.isNotEmpty() || rainbowInSlot.isNotEmpty()
            var rainbowSnow = false
            if (radarFramesInSlot.isNotEmpty()) {
                val radarMm15m = radarFramesInSlot.sumOf { it.precipMm5Min } * (3.0 / radarFramesInSlot.size.coerceAtLeast(1))
                val radarRateMmH = radarMm15m * 4.0
                if (stepIdx < 4) {
                    nwpRate = radarRateMmH
                    maxRate = max(maxRate, radarRateMmH)
                } else {
                    nwpRate = 0.70 * radarRateMmH + 0.30 * nwpRate
                    maxRate = max(maxRate, radarRateMmH)
                }
            } else if (rainbowInSlot.isNotEmpty()) {
                val rainbowRateMmH = rainbowInSlot.map { it.precipRateMmH }.average()
                rainbowSnow = rainbowInSlot.any { it.precipType == "snow" }
                if (stepIdx < 8) {
                    nwpRate = rainbowRateMmH
                    maxRate = max(maxRate, rainbowRateMmH)
                } else {
                    nwpRate = 0.70 * rainbowRateMmH + 0.30 * nwpRate
                    maxRate = max(maxRate, rainbowRateMmH)
                }
            }

            val modelSnow = modelPts.mapNotNull { it.snowfallCm15m }.any { it >= 0.02 }
            val isSnow = rainbowSnow || modelSnow || h0.snowPhase

            HyperShortNowcastPoint(
                epochSec = slotSec,
                precipRateMmH = nwpRate,
                precipRateMaxMmH = maxRate,
                tempC = tempC,
                windGustKmh = gustKmh,
                isSnow = isSnow,
                isRadarObserved = hasRadar,
            )
        }

        val maxRate = fusedPoints.maxOfOrNull { it.precipRateMmH } ?: 0.0
        val total6hMm = fusedPoints.sumOf { it.precipRateMmH * 0.25 }
        val maxGust = fusedPoints.maxOfOrNull { it.windGustKmh } ?: 0.0
        val hasPrecip = maxRate >= 0.12 || fusedPoints.any { it.precipRateMaxMmH >= 0.6 }

        val activeModelNames = minutelySeries.map { it.modelId.shortName }.distinct()
        val sourceLabel = buildString {
            when {
                radarNowcast.isNotEmpty() -> append("DWD 1km Radar + ")
                useRainbowForNowcast -> append("Rainbow.ai 1km AI Radar + ")
            }
            if (activeModelNames.isNotEmpty()) {
                append("15m NWP (${activeModelNames.joinToString("/")})")
            } else {
                append(tr("Interpolated Consensus", "Interpolierter Konsens", "Consenso interpolato"))
            }
        }

        val firstWetIdx = fusedPoints.indexOfFirst { it.precipRateMmH >= 0.15 }
        val headline = when {
            firstWetIdx == 0 -> {
                val pTypeEn = if (fusedPoints.first().isSnow) "Snow" else "Rain"
                val pTypeDe = if (fusedPoints.first().isSnow) "Schnee" else "Regen"
                val pTypeIt = if (fusedPoints.first().isSnow) "Neve" else "Pioggia"
                val dryIdx = fusedPoints.indexOfFirst { it.precipRateMmH < 0.10 }
                if (dryIdx in 1..16) {
                    tr(
                        "$pTypeEn ongoing · Tapering off in ~${dryIdx * 15} min",
                        "$pTypeDe aktuell · Nachlassend in ~${dryIdx * 15} Min.",
                        "$pTypeIt in corso · In attenuazione tra ~${dryIdx * 15} min",
                    )
                } else {
                    tr(
                        "$pTypeEn continuing over the next hours (peak ${"%.1f".format(maxRate)} mm/h)",
                        "$pTypeDe hält in den nächsten Stunden an (Spitze ${"%.1f".format(maxRate)} mm/h)",
                        "$pTypeIt continua nelle prossime ore (picco ${"%.1f".format(maxRate)} mm/h)",
                    )
                }
            }
            firstWetIdx > 0 -> {
                val pTypeEn = if (fusedPoints[firstWetIdx].isSnow) "Snow" else "Rain"
                val pTypeDe = if (fusedPoints[firstWetIdx].isSnow) "Schnee" else "Regen"
                val pTypeIt = if (fusedPoints[firstWetIdx].isSnow) "Neve" else "Pioggia"
                val mins = firstWetIdx * 15
                val whenStr = if (mins < 60) "~$mins min" else "~${"%.1f".format(mins / 60.0)}h"
                tr(
                    "$pTypeEn starting in $whenStr · Peak ${"%.1f".format(maxRate)} mm/h",
                    "$pTypeDe beginnt in $whenStr · Spitze ${"%.1f".format(maxRate)} mm/h",
                    "$pTypeIt tra $whenStr · Picco ${"%.1f".format(maxRate)} mm/h",
                )
            }
            fusedPoints.any { it.precipRateMaxMmH >= 0.6 } -> tr(
                "Mostly dry · Isolated shower risk (low model agreement)",
                "Meist trocken · Einzelnes Schauerrisiko (geringe Modelleinigkeit)",
                "Per lo più asciutto · Rischio rovesci isolati (basso accordo modelli)",
            )
            else -> {
                val tStart = fusedPoints.first().tempC.roundToInt()
                val tEnd = fusedPoints.last().tempC.roundToInt()
                tr(
                    "Dry for the next 6 hours · Temp $tStart° → $tEnd°C",
                    "Trocken in den nächsten 6 Stunden · Temp. $tStart° → $tEnd°C",
                    "Asciutto per le prossime 6 ore · Temp. $tStart° → $tEnd°C",
                )
            }
        }

        return HyperShortNowcastSummary(
            headline = headline,
            sourceLabel = sourceLabel,
            hasActivePrecip = hasPrecip,
            maxRateMmH = maxRate,
            total6hMm = total6hMm,
            maxGust6hKmh = maxGust,
            points = fusedPoints,
        )
    }
}
