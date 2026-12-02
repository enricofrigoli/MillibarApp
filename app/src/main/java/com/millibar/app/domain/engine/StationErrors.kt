package com.millibar.app.domain.engine

import com.millibar.app.domain.model.CurrentErrorSample
import com.millibar.app.domain.model.LiveStationKind
import com.millibar.app.domain.model.LiveStationReading
import com.millibar.app.domain.model.ModelId
import com.millibar.app.domain.model.WeatherVariable

/**
 * Turns live station readings into current-error samples for [CurrentAdjustment]: each station's latest temperature
 * against the models' blend at that station's own spot and height, so height differences never look like model errors
 * (dev app NowService.adjust).
 */
object StationErrors {
    /** Stations are pooled out to this distance (dev app); the Now tab keeps showing its own list. */
    const val POOL_KM = 60.0
    const val MOST = 12
    private const val MAX_AGE_SEC = 3 * 3600L

    /** Official stations with a fresh temperature and a known height, nearest first, airports next to a national station dropped. */
    fun candidates(stations: List<LiveStationReading>, nowEpochSec: Long): List<LiveStationReading> {
        val fresh = stations.filter {
            it.kind.isOfficialReference && it.temperatureC != null && it.elevationM != null && it.distanceKm <= POOL_KM &&
                it.observedAtEpochSec <= nowEpochSec + 600 && nowEpochSec - it.observedAtEpochSec <= MAX_AGE_SEC
        }.distinctBy { it.id }
        // An airport within 5 km and 50 m of a national station is the same air (Frankfurt's DWD station is 3.5 km from the airport point).
        val national = fresh.filter { it.kind != LiveStationKind.AIRPORT_METAR }
        return fresh.filter { a ->
            a.kind != LiveStationKind.AIRPORT_METAR || national.none { n ->
                Anchoring.km(Site(a.id, a.lat, a.lon, a.elevationM!!), Site(n.id, n.lat, n.lon, n.elevationM!!)) <= 5.0 && kotlin.math.abs(n.elevationM - a.elevationM) <= 50.0
            }
        }.sortedBy { it.distanceKm }.take(MOST)
    }

    /** The models whose values the samples need: those with shipped figures (ICON-CH1 joins ICON-CH2's vote). */
    val models: List<ModelId> get() = ModelId.entries.filter { it.statsId != null && it.openMeteoNames.isNotEmpty() }

    /** Blend of the models at one station for [epochSec]: linear between hours, shipped one-day weights (dev app NowService.blend). */
    fun blendAt(perModel: Map<ModelId, Map<Long, Double>>, epochSec: Long, k: ModelKnowledge = Statistics.shipped): Double? {
        fun at(series: Map<Long, Double>): Double? {
            val h0 = Math.floorDiv(epochSec, 3600L) * 3600L
            val a = series[h0] ?: return null
            if (h0 == epochSec) return a
            val b = series[h0 + 3600L] ?: return null
            return a + (b - a) * (epochSec - h0) / 3600.0
        }
        // ICON-CH1 while it runs, then ICON-CH2, as one vote.
        val ch = perModel[ModelId.ICON_CH1]?.let(::at) ?: perModel[ModelId.ICON_CH2]?.let(::at)
        val values = perModel.filterKeys { it != ModelId.ICON_CH1 && it != ModelId.ICON_CH2 }.mapNotNull { (id, s) -> at(s)?.let { id.statsId!! to it } }.toMap() +
            (if (ch != null) mapOf(ModelId.ICON_CH2.statsId!! to ch) else emptyMap())
        if (values.size < 2) return null
        val w = k.weights(WeatherVariable.TEMPERATURE, values.keys.toList(), 1.0)
        val ws = values.mapValues { (m, _) -> if (w != null) w[m] ?: 0.0 else 1.0 }
        val sum = ws.values.sum()
        return if (sum < 0.5) null else values.entries.sumOf { (m, x) -> ws.getValue(m) * x } / sum
    }

    fun sample(st: LiveStationReading, perModel: Map<ModelId, Map<Long, Double>>): CurrentErrorSample? {
        val modelled = blendAt(perModel, st.observedAtEpochSec) ?: return null
        return CurrentErrorSample(st.id, st.lat, st.lon, st.elevationM ?: return null, st.temperatureC ?: return null, modelled, st.observedAtEpochSec)
    }

    fun toEngine(samples: List<CurrentErrorSample>): List<CurrentAdjustment.Sample> =
        samples.map { CurrentAdjustment.Sample(Site(it.stationId, it.lat, it.lon, it.elevationM), it.measuredC, it.modelledC, it.observedAtEpochSec) }
}
