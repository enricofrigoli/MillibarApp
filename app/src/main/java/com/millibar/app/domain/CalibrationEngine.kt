package com.millibar.app.domain

import com.millibar.app.domain.model.LiveStationReading
import com.millibar.app.domain.model.ModelId
import com.millibar.app.domain.model.StationConstants
import com.millibar.app.domain.model.WeatherVariable
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Rolling 21-day EWMA self-calibration mathematics:
 * - Tracks per-city, per-model, per-variable bias and MAE/RMSE (with separate Day/Night temperature bias).
 * - Uses cold-start shrinkage (ramps from 0 -> 1 over 10 verified samples)
 *   so freshly added cities rely cleanly on meteorological priors.
 * - Computes clamped inverse-squared-MAE multipliers [0.35x .. 2.2x].
 * - Estimates live vertical lapse rates (dT/dz) across Alpine stations to detect cold-air valley inversions.
 */
object CalibrationEngine {

    const val EWMA_ALPHA = 0.09 // ~21-day effective window (2 / (21 + 1))
    const val BIAS_DAMPING = 0.70
    const val COLD_START_SAMPLES = 10.0
    const val MIN_WEIGHT_MULTIPLIER = 0.35
    const val MAX_WEIGHT_MULTIPLIER = 2.20
    const val STANDARD_LAPSE_RATE_C_PER_M = 0.0065
    const val STANDARD_LAPSE_RATE_C_PER_100M = -0.65

    /** Stored in existing model_calibration.variable column with zero Room DB schema migration. */
    const val DIURNAL_TEMP_DAY_KEY = "TEMPERATURE_DAY"
    const val DIURNAL_TEMP_NIGHT_KEY = "TEMPERATURE_NIGHT"

    data class CalibrationRecord(
        val modelId: ModelId,
        val variable: WeatherVariable,
        val sampleCount: Int,
        val ewmaBias: Double,
        val ewmaMae: Double,
        val ewmaRmseSq: Double,
    )

    data class LapseRateEstimate(
        val rateCPer100m: Double, // Negative = normal cooling with height (-0.65 std); positive = warm aloft (inversion)
        val isInversion: Boolean,
        val pairLabel: String,
    )

    fun updateRecord(
        existing: CalibrationRecord?,
        modelId: ModelId,
        variable: WeatherVariable,
        predicted: Double,
        observed: Double,
    ): CalibrationRecord {
        val error = predicted - observed
        val absError = abs(error)
        val sqError = error * error

        if (existing == null || existing.sampleCount == 0) {
            return CalibrationRecord(
                modelId = modelId,
                variable = variable,
                sampleCount = 1,
                ewmaBias = error,
                ewmaMae = absError,
                ewmaRmseSq = sqError,
            )
        }

        // Use running mean while sampleCount < 10 for stability, then EWMA
        val n = existing.sampleCount + 1
        val alpha = if (n <= 10) 1.0 / n else EWMA_ALPHA

        return CalibrationRecord(
            modelId = modelId,
            variable = variable,
            sampleCount = n,
            ewmaBias = (1.0 - alpha) * existing.ewmaBias + alpha * error,
            ewmaMae = (1.0 - alpha) * existing.ewmaMae + alpha * absError,
            ewmaRmseSq = (1.0 - alpha) * existing.ewmaRmseSq + alpha * sqError,
        )
    }

    /** Shrinkage factor in [0, 1] controlling how strongly local calibration overrides priors. */
    fun shrinkage(sampleCount: Int): Double =
        min(1.0, max(0.0, sampleCount / COLD_START_SAMPLES))

    /**
     * Selects the diurnal (Day vs. Night) temperature calibration record when available,
     * smoothly blending from the overall temperature record during the first 4 diurnal samples
     * so valleys with daytime solar-heating vs. nighttime radiative-cooling bias calibrate separately.
     */
    fun selectDiurnalTempRecord(
        overall: CalibrationRecord?,
        dayRecord: CalibrationRecord?,
        nightRecord: CalibrationRecord?,
        isDay: Boolean,
    ): CalibrationRecord? {
        val diurnal = if (isDay) dayRecord else nightRecord
        if (diurnal == null || diurnal.sampleCount <= 0) return overall
        if (overall == null || overall.sampleCount <= 0 || diurnal.sampleCount >= 4) return diurnal

        val w = (diurnal.sampleCount / 4.0).coerceIn(0.0, 1.0)
        return CalibrationRecord(
            modelId = diurnal.modelId,
            variable = WeatherVariable.TEMPERATURE,
            sampleCount = max(diurnal.sampleCount, overall.sampleCount),
            ewmaBias = w * diurnal.ewmaBias + (1.0 - w) * overall.ewmaBias,
            ewmaMae = w * diurnal.ewmaMae + (1.0 - w) * overall.ewmaMae,
            ewmaRmseSq = w * diurnal.ewmaRmseSq + (1.0 - w) * overall.ewmaRmseSq,
        )
    }

    /**
     * Damped bias correction for continuous variables (temperature, dew point).
     * Never corrects precipitation or wind gusts directly via additive offset.
     */
    fun applyBiasCorrection(
        rawValue: Double,
        variable: WeatherVariable,
        record: CalibrationRecord?,
    ): Double {
        if (record == null || record.sampleCount == 0) return rawValue
        if (variable != WeatherVariable.TEMPERATURE && variable != WeatherVariable.DEW_POINT) {
            return rawValue
        }
        val lambda = shrinkage(record.sampleCount)
        val clampedBias = record.ewmaBias.coerceIn(-4.5, 4.5)
        return rawValue - BIAS_DAMPING * lambda * clampedBias
    }

    /**
     * Computes weight multipliers relative to peer models for a given variable.
     * A model with lower MAE than the peer average receives > 1.0x multiplier (up to 2.2x);
     * a model with higher MAE receives < 1.0x (down to 0.35x).
     */
    fun computeWeightMultipliers(
        records: Map<ModelId, CalibrationRecord>,
        floorMae: Double = 0.5,
    ): Map<ModelId, Double> {
        val eligible = records.filterValues { it.sampleCount > 0 }
        if (eligible.isEmpty()) return emptyMap()

        val rawScores = eligible.mapValues { (_, rec) ->
            val denom = max(rec.ewmaMae, floorMae)
            1.0 / (denom * denom)
        }
        val meanScore = rawScores.values.average().coerceAtLeast(1e-6)

        return eligible.mapValues { (modelId, rec) ->
            val lambda = shrinkage(rec.sampleCount)
            val relative = (rawScores.getValue(modelId) / meanScore)
                .coerceIn(MIN_WEIGHT_MULTIPLIER, MAX_WEIGHT_MULTIPLIER)
            // Smoothly interpolate from 1.0 (pure prior) to calibrated relative multiplier
            1.0 + lambda * (relative - 1.0)
        }
    }

    /**
     * Adjusts a station temperature measurement to the user's elevation using standard lapse rate (-0.65°C/100m).
     */
    fun adjustTempForElevation(
        tempC: Double,
        sourceElevationM: Double,
        targetElevationM: Double,
    ): Double = adjustTempWithLapseRate(
        tempC = tempC,
        sourceElevationM = sourceElevationM,
        targetElevationM = targetElevationM,
        lapseRateCPer100m = STANDARD_LAPSE_RATE_C_PER_100M,
    )

    /**
     * Adjusts temperature between elevations using a measured vertical lapse rate (dT/dz in °C per 100 m),
     * clamped to physically plausible atmospheric bounds [-1.0, +0.8] °C / 100 m.
     */
    fun adjustTempWithLapseRate(
        tempC: Double,
        sourceElevationM: Double,
        targetElevationM: Double,
        lapseRateCPer100m: Double,
    ): Double {
        val clampedRate = lapseRateCPer100m.coerceIn(-1.0, 0.8)
        val delta100m = (targetElevationM - sourceElevationM) / 100.0
        return tempC + delta100m * clampedRate
    }

    /**
     * Elevation-aware station selection score (lower is better), from the dev weather app: 100 m of height difference
     * counts like 5 km of distance, and every minute of age beyond 20 like 100 m of distance, so a nearby reading that is an
     * hour old still beats a fresh one from another valley. Height matters that much: in the dev app's test at 47 stations a
     * neighbour more than 200 m higher or lower was almost never closer to the truth than the models, however near
     * (Phase 0, 6c), and ranking by freshness first picked a station in another valley (Piancogno). v0.1.1 counted 80 m
     * like 1 km. Stations of unknown height come last.
     */
    fun stationSelectionScore(
        distanceKm: Double,
        stationElevationM: Double?,
        targetElevationM: Double,
        ageMinutes: Double = 0.0,
    ): Double {
        val elevPenaltyKm = if (stationElevationM != null) abs(stationElevationM - targetElevationM) * 0.05 else 100.0
        return distanceKm + elevPenaltyKm + max(0.0, ageMinutes - 20.0) * 0.1
    }

    /**
     * Estimates live vertical temperature lapse rate (dT/dz) across fresh official stations within 40 km
     * spanning at least 250 m of vertical relief AND <= 25 km of horizontal separation (preventing
     * cross-crest Foehn/Stau pairs from masquerading as local valley inversions).
     */
    fun estimateLiveLapseRate(
        stations: List<LiveStationReading>,
        nowEpochSec: Long,
    ): LapseRateEstimate? {
        val eligible = stations.filter { st ->
            st.kind.isOfficialReference &&
                st.temperatureC != null &&
                st.elevationM != null &&
                st.distanceKm <= StationConstants.MAX_STATION_DISTANCE_KM &&
                abs(nowEpochSec - st.observedAtEpochSec) <= 3 * 3600L
        }
        if (eligible.size < 2) return null

        var bestLow: LiveStationReading? = null
        var bestHigh: LiveStationReading? = null
        var bestRate = 0.0
        var bestScore = Double.NEGATIVE_INFINITY

        for (i in eligible.indices) {
            for (j in eligible.indices) {
                if (i == j) continue
                val low = eligible[i]
                val high = eligible[j]
                val deltaElevM = high.elevationM!! - low.elevationM!!
                if (deltaElevM < 250.0) continue
                val pairDistKm = haversineKm(low.lat, low.lon, high.lat, high.lon)
                if (pairDistKm > 25.0) continue
                val rateCPer100m = (high.temperatureC!! - low.temperatureC!!) / (deltaElevM / 100.0)
                if (rateCPer100m !in -1.6..1.8) continue
                // Prefer strong vertical relief on the same valley slope (penalize horizontal spread)
                val pairScore = deltaElevM - pairDistKm * 15.0
                if (pairScore > bestScore) {
                    bestScore = pairScore
                    bestLow = low
                    bestHigh = high
                    bestRate = rateCPer100m
                }
            }
        }

        val low = bestLow ?: return null
        val high = bestHigh ?: return null
        val isInversion = bestRate > -0.15
        val pairLabel = "${low.name.take(16)} (${low.elevationM!!.roundToInt()}m) → " +
            "${high.name.take(16)} (${high.elevationM!!.roundToInt()}m)"

        return LapseRateEstimate(
            rateCPer100m = bestRate,
            isInversion = isInversion,
            pairLabel = pairLabel,
        )
    }

    fun haversineKm(lat1: Double, lon1: Double, lat2: Double, lon2: Double): Double {
        val r = 6371.0
        val dLat = Math.toRadians(lat2 - lat1)
        val dLon = Math.toRadians(lon2 - lon1)
        val a = sin(dLat / 2).pow(2) +
            cos(Math.toRadians(lat1)) * cos(Math.toRadians(lat2)) * sin(dLon / 2).pow(2)
        return 2 * r * atan2(sqrt(a), sqrt(1 - a))
    }
}
