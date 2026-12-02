package com.millibar.app.domain.engine

import com.millibar.app.domain.model.CurrentErrorSample
import com.millibar.app.domain.model.LiveStationKind
import com.millibar.app.domain.model.LiveStationReading
import com.millibar.app.domain.model.ModelId
import com.millibar.app.domain.model.WeatherVariable
import com.millibar.app.domain.trust.TrustBook
import com.millibar.app.domain.trust.TrustVariable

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

    /** Why a station is or is not among the pooled stations (shown in the Models tab's station overview). */
    enum class PoolStatus { PICKED, NOT_OFFICIAL, NO_TEMPERATURE, NO_HEIGHT, TOO_FAR, SUSPECT, TOO_OLD, AIRPORT_TWIN, NETWORK_TWIN, GROSS_ERROR, BEYOND_NEAREST }

    /**
     * Official stations with a fresh temperature and a known height, nearest first, airports next to a national station
     * dropped, and stations the on-device checks hold under suspicion ([trust], keyed by station id) left out.
     */
    fun candidates(stations: List<LiveStationReading>, nowEpochSec: Long, trust: TrustBook = TrustBook.EMPTY): List<LiveStationReading> =
        assess(stations, nowEpochSec, trust).first

    /** [candidates], and for every station id the reason it was or was not picked. */
    fun assess(stations: List<LiveStationReading>, nowEpochSec: Long, trust: TrustBook = TrustBook.EMPTY): Pair<List<LiveStationReading>, Map<String, PoolStatus>> {
        val status = LinkedHashMap<String, PoolStatus>()
        fun usable(it: LiveStationReading) = it.kind.isOfficialReference && it.temperatureC != null && it.elevationM != null && it.distanceKm <= POOL_KM &&
            !trust.suspect(it.id, TrustVariable.TEMPERATURE) &&
            it.observedAtEpochSec <= nowEpochSec + 600 && nowEpochSec - it.observedAtEpochSec <= MAX_AGE_SEC
        val fresh = stations.filter(::usable).distinctBy { it.id }
        val freshIds = fresh.map { it.id }.toSet()
        for (it in stations) if (it.id !in freshIds && it.id !in status) status[it.id] = when {
            !it.kind.isOfficialReference -> PoolStatus.NOT_OFFICIAL
            it.temperatureC == null -> PoolStatus.NO_TEMPERATURE
            it.elevationM == null -> PoolStatus.NO_HEIGHT
            it.distanceKm > POOL_KM -> PoolStatus.TOO_FAR
            trust.suspect(it.id, TrustVariable.TEMPERATURE) -> PoolStatus.SUSPECT
            else -> PoolStatus.TOO_OLD
        }
        fun site(r: LiveStationReading) = Site(r.id, r.lat, r.lon, r.elevationM!!)
        // An airport within 5 km and 50 m of a national station is the same air (Frankfurt's DWD station is 3.5 km from the airport point).
        val national = fresh.filter { it.kind != LiveStationKind.AIRPORT_METAR }
        val noAirportTwins = fresh.filter { a ->
            val twin = a.kind == LiveStationKind.AIRPORT_METAR && national.any { n ->
                Anchoring.km(site(a), site(n)) <= 5.0 && kotlin.math.abs(n.elevationM!! - a.elevationM!!) <= 50.0
            }
            if (twin) status[a.id] = PoolStatus.AIRPORT_TWIN
            !twin
        }
        // The same physical station from two networks (an ARPA feed and its MeteoHub copy) must not count twice. Live check
        // (Bergamo, Torino, 2 Dec 2026): copies sit within 0.2 km, heights differ by up to 28 m (MeteoHub's come from terrain).
        val unique = ArrayList<LiveStationReading>()
        for (r in noAirportTwins) {
            if (unique.none { u -> Anchoring.km(site(u), site(r)) <= 0.3 && kotlin.math.abs(u.elevationM!! - r.elevationM!!) <= 50.0 }) unique += r
            else status[r.id] = PoolStatus.NETWORK_TWIN
        }
        val sound = dropGrossErrors(unique)
        val soundIds = sound.map { it.id }.toSet()
        unique.filter { it.id !in soundIds }.forEach { status[it.id] = PoolStatus.GROSS_ERROR }
        val sorted = sound.sortedBy { it.distanceKm }
        val picked = sorted.take(MOST)
        picked.forEach { status[it.id] = PoolStatus.PICKED }
        sorted.drop(MOST).forEach { status[it.id] = PoolStatus.BEYOND_NEAREST }
        return picked to status
    }

    private const val LAPSE_PER_M = 0.0065
    private const val NEIGHBOUR_KM = 60.0
    private const val NEIGHBOUR_HEIGHT = 150.0
    private const val NEIGHBOURS_USED = 8

    /** A single reading this far from its neighbours happened in fewer than 1 of 10,000 cases at healthy stations (dev app 7.2). */
    const val GROSS_ERROR_C = 9.0

    /**
     * The dev app's station check that needs no history (TrustService.outliersNow): a reading more than 9° from the median
     * of at least five comparable neighbours (within 60 km and 150 m, reported within 45 minutes, moved to the station's
     * height with a standard lapse rate) is dropped. The checks that need a station's past (stuck sensor, sudden step,
     * overheating in the sun, wrong clock) are in domain/trust.
     */
    fun dropGrossErrors(stations: List<LiveStationReading>): List<LiveStationReading> = stations.filter { s -> grossError(s, stations) == null }

    /** Stations whose current reading is a gross error, with how far it lies from the neighbours (positive: too warm). */
    fun grossErrors(stations: List<LiveStationReading>): Map<String, Double> {
        val usable = stations.filter { it.temperatureC != null && it.elevationM != null }
        return usable.mapNotNull { s -> grossError(s, usable)?.let { s.id to it } }.toMap()
    }

    private fun grossError(s: LiveStationReading, stations: List<LiveStationReading>): Double? {
        val n = stations.filter { o ->
            o.id != s.id && kotlin.math.abs(o.elevationM!! - s.elevationM!!) <= NEIGHBOUR_HEIGHT &&
                Anchoring.km(Site(s.id, s.lat, s.lon, s.elevationM), Site(o.id, o.lat, o.lon, o.elevationM)) in 0.1..NEIGHBOUR_KM &&
                kotlin.math.abs(o.observedAtEpochSec - s.observedAtEpochSec) <= 45 * 60
        }.sortedBy { Anchoring.km(Site(s.id, s.lat, s.lon, s.elevationM!!), Site(it.id, it.lat, it.lon, it.elevationM!!)) + kotlin.math.abs(it.elevationM!! - s.elevationM) * 0.05 }
            .take(NEIGHBOURS_USED)
        if (n.size < Anchoring.MINIMUM_STATIONS) return null
        val moved = n.map { it.temperatureC!! + LAPSE_PER_M * (it.elevationM!! - s.elevationM!!) }.sorted()
        val median = if (moved.size % 2 == 1) moved[moved.size / 2] else (moved[moved.size / 2 - 1] + moved[moved.size / 2]) / 2
        val d = s.temperatureC!! - median
        return if (kotlin.math.abs(d) > GROSS_ERROR_C) d else null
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
