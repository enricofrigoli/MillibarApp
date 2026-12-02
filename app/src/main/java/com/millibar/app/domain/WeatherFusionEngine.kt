package com.millibar.app.domain

import com.millibar.app.domain.engine.CurrentAdjustment
import com.millibar.app.domain.engine.Merge
import com.millibar.app.domain.engine.ModelKnowledge
import com.millibar.app.domain.engine.Site
import com.millibar.app.domain.engine.SpreadModel
import com.millibar.app.domain.engine.Statistics
import com.millibar.app.domain.engine.Sunshine
import com.millibar.app.domain.i18n.tr
import com.millibar.app.domain.model.AirQualitySnapshot
import com.millibar.app.domain.model.CurrentObservation
import com.millibar.app.domain.model.DailyConsensusPoint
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
import java.time.LocalDate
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
 * Pure Kotlin variable-specific weather fusion engine. Since the accuracy port (Dec 2026) it follows the dev weather app's
 * measured method; every rule below was scored on stations its figures were not fitted on (replay: ReplayTest).
 * - One member per distinct forecast (near twins share one vote); DWD MOSMIX is a baseline outside the blend.
 * - Temperature & dew point: weighted mean with shipped minimum-variance weights (60 stations, one year), faded out over
 *   each model's last 12 h; calibrated 80% range from the models' spread. Local corrections only from pooled stations.
 * - Wind speed: mean with the temperature weights; direction: circular (u,v) mean + consistency R; gusts: median + upper
 *   percentile.
 * - Clouds, radiation, freezing level: median. Humidity: from merged dew point. Icons from the merged state.
 * - Rain: share of models wet in the hour + conditional wet median (no drizzle smearing); the day's chance of >= 1 mm is
 *   calibrated (logistic on share and amount); daily amounts, snow and gusts are the middle of the models' own daily values.
 */
object WeatherFusionEngine {

    /**
     * How wind speed is blended. Replay of a year at 110 stations (Dec 2026): weighting the models with the shipped
     * temperature weights beat the plain mean one day ahead (average −1.3% against +0.8% versus v0.1.1, worst group +4.5%
     * against +11.7%) and tied it at 3 and 5 days. Internal so the replay can compare the candidates.
     */
    internal enum class WindRule { PLAIN_MEAN, TEMPERATURE_WEIGHTS }

    @Volatile
    internal var windRule: WindRule = WindRule.TEMPERATURE_WEIGHTS

    /** A model that ends soon loses its weight over these hours, so that the curve has no jump where it ends (dev app). */
    private const val TAPER_HOURS = 12.0

    /** A wet hour for the share of models, as in the dev app. */
    private const val WET_HOUR_MM = 0.1

    /**
     * One distinct forecast in the blend. Near twins are one member: ICON-CH1 while it runs, then ICON-CH2, weighted with
     * CH2's figures. CH1 first because it was the better of the two: 30 daily runs (24 Oct - 22 Nov 2026) at 35 stations in
     * Switzerland, Austria, Lombardy and southern Germany, temperature error -2.5% (6-17 h) and -5.5% (18-33 h), dew point
     * -7% and -4%, Lombardy's valleys -6% and -12%. DWD MOSMIX is DWD's statistical correction of ICON and IFS, not a separate forecast, and has no archive
     * to weigh it by: it stays a scored baseline outside the blend. Google Weather stays a benchmark.
     */
    private class Member(val ids: List<ModelId>, val byHour: Map<Long, RawHourlyPoint>) {
        val primary: ModelId = ids.first()
        val statsId: String? = primary.statsId
        val lastTempHour: Long = byHour.values.filter { it.temperature2m != null }.maxOfOrNull { it.epochHour } ?: Long.MIN_VALUE

        /** AIFS delivers rain in 6-hour steps spread evenly over the hours: never used hour by hour (dev app Phase 0, 3a). */
        val hourlyRain: Boolean = primary != ModelId.ECMWF_AIFS
        val nativeGusts: Boolean = ids.all { it.supportsNativeGusts }
        val regionalHighRes: Boolean = primary.isRegionalHighRes
    }

    private fun members(models: List<RawModelForecast>): List<Member> {
        val byId = models.associateBy { it.modelId }
        val twins = listOf(ModelId.ICON_CH1, ModelId.ICON_CH2).filter { it in byId }
        val groups = (if (twins.isEmpty()) emptyList() else listOf(twins)) + models.map { it.modelId }.filter { it !in twins }.map { listOf(it) }
        return groups.map { ids -> Member(ids, Merge.points(ids.map { byId.getValue(it).points }).associateBy { it.epochHour }) }
    }

    /** Shipped (and, with station learning, local) weights; equal where fewer than two members have figures. */
    private fun weightsFor(k: ModelKnowledge, v: WeatherVariable, ms: List<Member>, leadDays: Double, taper: (Member) -> Double): Map<Member, Double> {
        val known = k.weights(v, ms.mapNotNull { it.statsId }.distinct(), leadDays)
        var w = ms.associateWith { m -> taper(m) * (if (known != null) m.statsId?.let { known[it] } ?: 0.0 else 1.0) }
        if (w.values.sum() < 1e-9) w = ms.associateWith { 1.0 }
        val sum = w.values.sum()
        return w.mapValues { it.value / sum }
    }

    private fun correction(k: ModelKnowledge, v: WeatherVariable, m: Member, leadDays: Double, hour: Long): Double =
        m.statsId?.let { k.correction(v, it, leadDays, hour) } ?: 0.0

    fun fuse(
        location: SavedLocation,
        nowEpochSec: Long,
        rawModels: List<RawModelForecast>,
        currentObservation: CurrentObservation? = null,
        alerts: List<WeatherAlert> = emptyList(),
        radarNowcast: List<RadarNowcastPoint> = emptyList(),
        airQuality: AirQualitySnapshot? = null,
        calibrationRecords: Map<Pair<ModelId, WeatherVariable>, CalibrationEngine.CalibrationRecord> = emptyMap(),
        terrainHorizon: TerrainHorizonProfile? = null,
        liveLapseRateCPer100m: Double? = null,
        applyCalibration: Boolean = true,
        activeGroundTruthLabel: String = "Open-Meteo Analysis",
        knowledge: ModelKnowledge = Statistics.shipped,
        /** Latest errors of the stations around (each against the models at its own spot): they shift now and the next 12 h. */
        currentSamples: List<CurrentAdjustment.Sample> = emptyList(),
    ): FusedForecastBundle {
        val effectiveLapseRate = liveLapseRateCPer100m ?: CalibrationEngine.STANDARD_LAPSE_RATE_C_PER_100M
        // "Apply calibration" (Models tab) switches the local station corrections; the shipped figures always apply.
        val k: ModelKnowledge = if (applyCalibration) knowledge else Statistics.shipped
        val samples = if (applyCalibration) currentSamples else emptyList()
        val displayModels = rawModels.filter { !it.modelId.isBenchmarkOnly }
        val fusionModels = displayModels.filter { it.modelId != ModelId.DWD_MOSMIX }
        val modelElevationMap: Map<ModelId, Double?> = displayModels.associate { it.modelId to it.stationElevationM }

        val resolvedZoneIdStr = rawModels.firstNotNullOfOrNull { it.timezoneId?.takeIf { tz -> tz.isNotBlank() } }
            ?: RegionResolver.defaultTimezoneForCountry(location.countryCode)
        val cityZone: ZoneId = runCatching { ZoneId.of(resolvedZoneIdStr) }.getOrDefault(ZoneOffset.UTC)

        val members = members(fusionModels)
        val place = Site("place", location.lat, location.lon, location.elevationM)
        val displayIndex: Map<ModelId, Map<Long, RawHourlyPoint>> = displayModels.associate { m -> m.modelId to m.points.associateBy { it.epochHour } }

        // Fuse past 24h (for full local-day Today High/Low & rain sum) + future forecast hours;
        // bundle.hourly itself starts cleanly at currentHour (no off-by-one past hour!)
        val currentHour = (nowEpochSec / 3600L) * 3600L
        val allHours = members.flatMap { it.byHour.keys }
            .filter { it >= currentHour - 24 * 3600L }
            .distinct()
            .sorted()
        val lastAll = members.maxOfOrNull { it.lastTempHour } ?: currentHour

        // Reject any station > 40 km away so distant lowland stations never warp local forecasts
        val validCurrentObs = currentObservation?.takeIf {
            it.stationDistanceKm == null || it.stationDistanceKm <= StationConstants.MAX_STATION_DISTANCE_KM
        }

        // Compute radar 1h / 2h total for Germany nowcast override (if available)
        val radarHour0Mm = radarNowcast
            .filter { it.epochSec in currentHour until (currentHour + 3600L) }
            .sumOf { it.precipMm5Min }
        val radarHour1Mm = radarNowcast
            .filter { it.epochSec in (currentHour + 3600L) until (currentHour + 7200L) }
            .sumOf { it.precipMm5Min }
        val hasRadarNowcast = radarNowcast.isNotEmpty()

        val rawSpreadByHour = HashMap<Long, Double>()

        val allFusedHourly = allHours.mapNotNull { hour ->
            val signedLeadHours = ((hour - currentHour) / 3600L).toInt()
            val leadHours = signedLeadHours.coerceAtLeast(0)
            val leadDays = (hour - nowEpochSec) / 86_400.0
            val here = members.mapNotNull { m -> m.byHour[hour]?.let { m to it } }
            if (here.isEmpty()) return@mapNotNull null
            val isDay = AstronomyEngine.solarPositionAt(location.lat, location.lon, hour).first > 0.0
            fun taper(m: Member): Double =
                if (m.lastTempHour >= lastAll) 1.0 else ((m.lastTempHour - hour + 3600L) / (TAPER_HOURS * 3600.0)).coerceIn(0.0, 1.0)

            // --- 1. TEMPERATURE: shipped minimum-variance weights, faded out over each model's last 12 h ---
            val temps = here.mapNotNull { (m, p) -> p.temperature2m?.let { m to it } }
            if (temps.isEmpty()) return@mapNotNull null
            val tw = weightsFor(k, WeatherVariable.TEMPERATURE, temps.map { it.first }, leadDays, ::taper)
            val lasting = temps.sumOf { (m, _) -> tw.getValue(m) * correction(k, WeatherVariable.TEMPERATURE, m, leadDays, hour) }
            var mergedTemp = temps.sumOf { (m, x) -> tw.getValue(m) * x } - lasting
            // Current errors of at least five stations around shift now and the next 12 hours, faded by their age (dev app
            // Phase 0, 6c: error -26%, -17% and -8% in three areas). They contain the lasting bias too, so the share of the
            // lasting correction they stand for is taken back.
            var currentShift = 0.0
            if (samples.isNotEmpty() && hour >= nowEpochSec - 1800L && leadDays <= 0.5) {
                val at = max(hour, nowEpochSec)
                val r = CurrentAdjustment.shift(place, samples, at)
                if (r.stations > 0) currentShift = r.shift + lasting * CurrentAdjustment.share((at - nowEpochSec) / 3600.0)
            }
            mergedTemp += currentShift
            val tv = temps.map { it.second }
            val rawP10 = quantile(tv, 0.10)
            val rawP90 = quantile(tv, 0.90)
            rawSpreadByHour[hour] = rawP90 - rawP10
            // Calibrated 80% range: variance = a + b × (models' variance), fitted on errors of comparable stations (dev app 6d).
            val sd = SpreadModel.spread(tv.toDoubleArray())
            val sm = if (sd != null && leadDays >= -0.5) k.spread(WeatherVariable.TEMPERATURE, location.lat, location.lon, leadDays) else null
            val half = if (sd != null && sm != null) sm.eightOfTen(sd) else null
            val tempP10 = if (half != null) mergedTemp - half else min(mergedTemp, rawP10 + currentShift)
            val tempP90 = if (half != null) mergedTemp + half else max(mergedTemp, rawP90 + currentShift)

            // --- 2. DEW POINT -> THERMODYNAMICALLY CONSISTENT RH ---
            val dews = here.mapNotNull { (m, p) ->
                val td = p.dewPoint2m ?: if (p.temperature2m != null && p.relativeHumidity2m != null) dewPointFromTempRh(p.temperature2m, p.relativeHumidity2m) else null
                td?.let { m to it }
            }
            val mergedDewPoint = if (dews.isNotEmpty()) {
                val dw = weightsFor(k, WeatherVariable.DEW_POINT, dews.map { it.first }, leadDays, ::taper)
                min(dews.sumOf { (m, x) -> dw.getValue(m) * (x - correction(k, WeatherVariable.DEW_POINT, m, leadDays, hour)) }, mergedTemp)
            } else {
                mergedTemp - 3.0
            }
            val mergedRh = relativeHumidityFromTempDewPoint(mergedTemp, mergedDewPoint)

            // --- 3. PRECIPITATION: share of models wet in the hour, conditional wet median (no drizzle smearing) ---
            val rainAll = here.mapNotNull { (m, p) -> p.precipitationMm?.let { m to max(0.0, it) } }
            val rainHourly = rainAll.filter { it.first.hourlyRain }
            val rainVals = (if (rainHourly.size >= 2) rainHourly else rainAll).map { it.second }
            var popPct = if (rainVals.isEmpty()) 0 else (100.0 * rainVals.count { it >= WET_HOUR_MM } / rainVals.size).roundToInt()
            val wetValues = rainVals.filter { it >= 0.1 }.sorted()
            var conditionalMm = when {
                popPct >= 30 && wetValues.isNotEmpty() -> median(wetValues)
                popPct in 20..29 && wetValues.isNotEmpty() -> median(wetValues) * ((popPct - 15) / 15.0)
                else -> 0.0
            }
            var peakMm = if (rainVals.isNotEmpty()) quantile(rainVals, 0.90) else 0.0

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

            // --- 4. WIND SPEED (SCALAR MEAN), DIRECTION (VECTOR), GUSTS (MEDIAN + UPPER PERCENTILE) ---
            val winds = here.mapNotNull { (m, p) -> p.windSpeed10mKmh?.let { m to max(0.0, it) } }
            val ww: Map<Member, Double> = when (windRule) {
                WindRule.PLAIN_MEAN -> winds.associate { it.first to 1.0 / winds.size }
                WindRule.TEMPERATURE_WEIGHTS -> weightsFor(k, WeatherVariable.TEMPERATURE, winds.map { it.first }, leadDays, ::taper)
            }
            val mergedWindSpeed = if (winds.isNotEmpty()) winds.sumOf { (m, x) -> ww.getValue(m) * x } else 0.0
            val (mergedWindDir, isWindVariable) = computeCircularWindDirection(
                here.associate { (m, p) -> m.primary to p },
                ww.mapKeys { it.key.primary },
                mergedWindSpeed,
            )
            val gustVals = here.mapNotNull { (m, p) -> if (!m.nativeGusts) null else p.windGusts10mKmh?.let { max(0.0, it) } }
            val mergedGustMedian = if (gustVals.isNotEmpty()) median(gustVals) else mergedWindSpeed * 1.4
            // An upper percentile, not the single highest model: the highest of 13 models runs higher than the highest of 8.
            val mergedGustPeak = max(mergedGustMedian, if (gustVals.size >= 4) quantile(gustVals, 0.90) else gustVals.maxOrNull() ?: mergedGustMedian)

            // --- 5. CLOUD COVER & SOLAR: median (13% better than the mean for clouds at one day, dev app 6f) ---
            val cloudVals = here.mapNotNull { (_, p) -> p.cloudCoverPct?.coerceIn(0.0, 100.0) }
            val cloudBimodal = cloudVals.size >= 2 && cloudVals.any { it <= 20.0 } && cloudVals.any { it >= 80.0 }
            val mergedCloud = if (cloudVals.isEmpty()) 50.0 else median(cloudVals)
            val solarVals = here.mapNotNull { (_, p) -> p.solarRadiationWm2?.let { max(0.0, it) } }
            val mergedSolar = if (solarVals.isNotEmpty()) median(solarVals) else 0.0

            // --- 6. FREEZING LEVEL, WET-BULB SNOW & FOG HEURISTIC ---
            val freezingVals = here.mapNotNull { (_, p) -> p.freezingLevelM }
            val mergedFreezing = if (freezingVals.isNotEmpty()) median(freezingVals) else null
            val mergedPressure = here.mapNotNull { (_, p) -> p.pressureMslHpa }.takeIf { it.isNotEmpty() }?.average()

            // Snowfall (cm/h) & Snowpack Depth (cm) favoring 1-2 km convection-permitting models
            val highResSnowfall = here.filter { it.first.regionalHighRes }.mapNotNull { it.second.snowfallCm }
                .ifEmpty { here.mapNotNull { it.second.snowfallCm } }
            val wetSnowModels = highResSnowfall.filter { it >= 0.05 }
            val mergedSnowfallCm = if (popPct >= 25 && wetSnowModels.isNotEmpty()) median(wetSnowModels) else 0.0
            val snowDepthVals = here.filter { it.first.regionalHighRes }.mapNotNull { it.second.snowDepthCm }
                .ifEmpty { here.mapNotNull { it.second.snowDepthCm } }
            val mergedSnowDepthCm = if (snowDepthVals.isNotEmpty()) median(snowDepthVals) else 0.0

            val wetBulb = wetBulbTempC(mergedTemp, mergedRh)
            val apparentTemp = apparentTemperatureC(mergedTemp, mergedRh, mergedWindSpeed)
            val fogRisk = (mergedTemp - mergedDewPoint) < 1.5 && mergedWindSpeed < 7.0 && (mergedCloud >= 70.0 || !isDay)
            val snowPhase = wetBulb <= 0.8 || (mergedFreezing != null && mergedFreezing <= location.elevationM + 200.0)
            val maxCape = here.mapNotNull { (_, p) -> p.capeJKg }.maxOrNull() ?: 0.0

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

            // --- 7. CONFIDENCE & MODEL AGREEMENT (from the models' own spread, as before) ---
            val precipSpread = (rainAll.maxOfOrNull { it.second } ?: 0.0) - (rainAll.minOfOrNull { it.second } ?: 0.0)
            val agreeing = tv.count { abs(it - mergedTemp) <= 1.8 }
            val confidence = computeConfidenceScore(
                tempSpreadC = rawP90 - rawP10,
                precipSpreadMm = precipSpread,
                cloudBimodal = cloudBimodal,
                leadHours = leadHours,
                modelCount = temps.size,
            )

            // Per-model values for the Models tab and disagreement highlights: every model shown, MOSMIX included.
            val atHour = displayIndex.mapNotNull { (id, byHour) -> byHour[hour]?.let { id to it } }
            fun perModel(f: (RawHourlyPoint) -> Double?): Map<ModelId, Double> = atHour.mapNotNull { (id, p) -> f(p)?.let { id to it } }.toMap()

            HourlyConsensusPoint(
                epochHour = hour,
                isDay = isDay,
                tempC = mergedTemp,
                tempP10C = tempP10,
                tempP90C = tempP90,
                apparentTempC = apparentTemp,
                dewPointC = mergedDewPoint,
                relativeHumidityPct = mergedRh,
                precipProbPct = popPct.coerceIn(0, 100),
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
                totalModels = temps.size,
                perModelTemp = atHour.mapNotNull { (id, p) ->
                    p.temperature2m?.let { id to adjustModelElevationIfNeeded(id, it, modelElevationMap, location.elevationM, effectiveLapseRate) }
                }.toMap(),
                perModelPrecip = perModel { it.precipitationMm?.let { x -> max(0.0, x) } },
                perModelWind = perModel { it.windSpeed10mKmh?.let { x -> max(0.0, x) } },
                perModelGusts = atHour.mapNotNull { (id, p) -> if (!id.supportsNativeGusts) null else p.windGusts10mKmh?.let { id to max(0.0, it) } }.toMap(),
                perModelDewPoint = perModel { p -> p.dewPoint2m ?: if (p.temperature2m != null && p.relativeHumidity2m != null) dewPointFromTempRh(p.temperature2m, p.relativeHumidity2m) else null },
                perModelClouds = perModel { it.cloudCoverPct?.coerceIn(0.0, 100.0) },
                perModelSolar = perModel { it.solarRadiationWm2?.let { x -> max(0.0, x) } },
                perModelFreezingLvl = perModel { it.freezingLevelM },
            )
        }

        val hourlyConsensus = allFusedHourly
            .filter { it.epochHour >= currentHour }
            .ifEmpty { allFusedHourly.takeLast(1) }

        val daily = aggregateDaily(
            allFusedHourly = allFusedHourly,
            members = members,
            rawSpreadByHour = rawSpreadByHour,
            k = k,
            location = location,
            cityZone = cityZone,
            nowEpochSec = nowEpochSec,
        )
        val disagreements = detectDisagreementHighlights(hourlyConsensus.take(72))
        val calibrationSummaries = buildCalibrationSummaries(
            rawModels = rawModels,
            members = members,
            k = k,
            calibrationRecords = calibrationRecords,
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
        return CalibrationEngine.adjustTempWithLapseRate(tempC, stationElev, targetElevM, lapseRateCPer100m)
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
        members: List<Member>,
        rawSpreadByHour: Map<Long, Double>,
        k: ModelKnowledge,
        location: SavedLocation,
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
                // The models' own spread, as before: it decides the "Temp spread" note, not the calibrated range.
                val maxSpread = pts.maxOf { rawSpreadByHour[it.epochHour] ?: (it.tempP90C - it.tempP10C) }
                val maxPop = pts.maxOf { it.precipProbPct }

                // Daily figures come from each model's own daily total, then their middle (dev app, measured):
                // only models that cover every hour of the day count, so a model that ends at noon does not look dry.
                val date = LocalDate.parse(dateIso)
                val fullDay = pts.size == ((date.plusDays(1).atStartOfDay(cityZone).toEpochSecond() - date.atStartOfDay(cityZone).toEpochSecond()) / 3600L).toInt()
                val hours = pts.map { it.epochHour }
                // Hourly totals and gusts belong to the hour before their label, so the local day's are labelled from 01:00
                // to 24:00 (dev app ForecastEngine.day). Before the audit (2 Dec 2026) they were taken from 00:00 to 23:00.
                val totalHours = hours.map { it + 3600L }
                fun totals(onlyHourly: Boolean = false, f: (RawHourlyPoint) -> Double?): List<Double> = if (!fullDay) emptyList() else members.mapNotNull { m ->
                    if (onlyHourly && !m.hourlyRain) return@mapNotNull null
                    val v = totalHours.map { h -> m.byHour[h]?.let(f) }
                    if (v.all { it != null }) v.sumOf { it!! } else null
                }
                val rainTotals = totals { it.precipitationMm?.let { x -> max(0.0, x) } }
                val leadMid = (((hours.first() - nowEpochSec) + (hours.last() - nowEpochSec)) / 2.0 / 86_400.0).coerceAtLeast(0.0)
                // Calibrated chance of a wet day (>= 1 mm): logistic on the share of models and their mean amount (dev app 6f, 6g).
                // Replay, Dec 2026: Brier skill 0.53–0.69 at 1 day against 0.46–0.55 for the highest hourly PoP of v0.1.1.
                val chancePct: Int = run {
                    val event = k.rainChance(0.0, 0.0, leadMid)?.eventMm ?: 1.0
                    val c = if (rainTotals.size >= 4) k.rainChance(rainTotals.count { it >= event }.toDouble() / rainTotals.size, rainTotals.average(), leadMid) else null
                    when {
                        c != null -> ((c.p * 100.0 / 5.0).roundToInt() * 5).coerceIn(5, 95)
                        rainTotals.size >= 2 -> (100.0 * rainTotals.count { it >= event } / rainTotals.size).roundToInt()
                        else -> maxPop
                    }
                }
                val expSum = if (rainTotals.size >= 2) median(rainTotals) else pts.sumOf { it.precipConditionalMm }
                val peakSum = max(
                    expSum,
                    when {
                        rainTotals.size >= 4 -> quantile(rainTotals, 0.90)
                        rainTotals.size >= 2 -> rainTotals.max()
                        else -> pts.sumOf { it.precipPeakMm }
                    },
                )
                val snowTotals = totals { it.snowfallCm?.let { x -> max(0.0, x) } }
                val snowSum = if (snowTotals.size >= 2) median(snowTotals) else pts.sumOf { it.snowfallCm }
                val maxWind = pts.maxOf { it.windSpeedKmh }
                // The day's highest gust: the middle of each model's own highest, not the highest hour of their median nor
                // the highest model (replay: error 7–54% smaller one day ahead).
                val ownHighest = if (!fullDay) emptyList() else members.filter { it.nativeGusts }.mapNotNull { m ->
                    val v = totalHours.map { h -> m.byHour[h]?.windGusts10mKmh }
                    if (v.all { it != null }) v.maxOf { it!! } else null
                }
                val maxGust = if (ownHighest.size >= 2) median(ownHighest) else pts.maxOf { it.windGustMedianKmh }
                // Hours of sunshine: the models' median daily total times the measured share (they show about 45% too much).
                val sunshineHours = Sunshine.dailyHours(totals { it.sunshineSec?.let { x -> x.coerceIn(0.0, 3600.0) } }, leadMid, k)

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
                    precipProbMaxPct = chancePct,
                    precipExpectedSumMm = expSum,
                    precipPeakSumMm = peakSum,
                    snowfallSumCm = snowSum,
                    windSpeedMaxKmh = maxWind,
                    windGustPeakKmh = maxGust,
                    condition = dominantCondition,
                    highDisagreement = highDisagreement,
                    disagreementNote = note,
                    sunshineHours = sunshineHours,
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

    /**
     * The Models tab table: each model's blend weight one day ahead (shipped figures, with local station learning where it
     * applies) next to its locally verified bias and error. MOSMIX stays a scored baseline and gets no weight.
     */
    private fun buildCalibrationSummaries(
        rawModels: List<RawModelForecast>,
        members: List<Member>,
        k: ModelKnowledge,
        calibrationRecords: Map<Pair<ModelId, WeatherVariable>, CalibrationEngine.CalibrationRecord>,
    ): List<ModelCalibrationSummary> {
        val activeSet = (rawModels.map { it.modelId } + calibrationRecords.keys.map { it.first }).distinct()
        fun weightsAt(kn: ModelKnowledge, variable: WeatherVariable): Map<ModelId, Double> {
            if (members.isEmpty()) return emptyMap()
            val w = if (variable == WeatherVariable.TEMPERATURE || variable == WeatherVariable.DEW_POINT) {
                weightsFor(kn, variable, members, 1.0) { 1.0 }
            } else {
                members.associateWith { 1.0 / members.size }
            }
            return w.mapKeys { it.key.primary }
        }
        return WeatherVariable.entries.flatMap { variable ->
            val prior = weightsAt(Statistics.shipped, variable)
            val effective = weightsAt(k, variable)
            activeSet.mapNotNull { id ->
                val rec = calibrationRecords[id to variable]
                if (id.isBenchmarkOnly && rec == null && rawModels.none { it.modelId == id }) return@mapNotNull null
                val p = prior[id] ?: 0.0
                val e = effective[id] ?: 0.0
                ModelCalibrationSummary(
                    modelId = id,
                    variable = variable,
                    sampleCount = rec?.sampleCount ?: 0,
                    ewmaBias = rec?.ewmaBias ?: 0.0,
                    ewmaMae = rec?.ewmaMae ?: 0.0,
                    priorWeight = p,
                    effectiveWeight = e,
                    weightMultiplier = if (p > 1e-9) e / p else if (e > 0) 1.0 else 0.0,
                )
            }.sortedWith(
                compareBy<ModelCalibrationSummary> { it.modelId.isBenchmarkOnly }
                    .thenByDescending { it.effectiveWeight }
                    .thenByDescending { it.sampleCount },
            )
        }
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
