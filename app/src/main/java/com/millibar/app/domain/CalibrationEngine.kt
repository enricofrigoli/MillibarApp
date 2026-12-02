package com.millibar.app.domain

import com.millibar.app.domain.model.LiveStationReading
import com.millibar.app.domain.model.ModelId
import com.millibar.app.domain.model.StationConstants
import com.millibar.app.domain.model.WeatherVariable
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Station and verification helpers:
 * - Rolling 21-day EWMA scores per city, model and variable (bias, MAE, RMSE; separate Day/Night temperature records).
 *   Since the accuracy port (Dec 2026) these feed the Models tab scorecard only. v0.1.1 also used them to correct the
 *   forecast and reweight the models; that made temperature worse at 17 of 23 stations in the replay, and the code was
 *   removed (a frozen copy lives in the test replay, replay/legacy).
 * - Station choice by distance, height and age, and lapse-rate adjustment between heights.
 * - Estimates live vertical lapse rates (dT/dz) across Alpine stations to detect cold-air valley inversions.
 */
object CalibrationEngine {

    const val EWMA_ALPHA = 0.09 // ~21-day effective window (2 / (21 + 1))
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
