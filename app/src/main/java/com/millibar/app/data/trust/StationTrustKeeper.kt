package com.millibar.app.data.trust

import android.content.Context
import android.net.ConnectivityManager
import com.millibar.app.data.local.RoomDayStore
import com.millibar.app.data.local.StationHourDao
import com.millibar.app.data.remote.AlpineStationsClient
import com.millibar.app.data.remote.BrightSkyClient
import com.millibar.app.data.remote.MeteoHubClient
import com.millibar.app.domain.engine.StationErrors
import com.millibar.app.domain.model.LiveStationReading
import com.millibar.app.domain.trust.Collector
import com.millibar.app.domain.trust.Evidence
import com.millibar.app.domain.trust.HistorySource
import com.millibar.app.domain.trust.Outcome
import com.millibar.app.domain.trust.StationArchive
import com.millibar.app.domain.trust.StationHours
import com.millibar.app.domain.trust.TrustBook
import com.millibar.app.domain.trust.TrustCheck
import com.millibar.app.domain.trust.TrustService
import com.millibar.app.domain.trust.TrustStation
import com.millibar.app.domain.trust.TrustVariable
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json
import java.time.Duration
import java.time.Instant
import kotlin.math.abs

/**
 * Keeps the station archive of each saved place and rates its stations (dev app Weather.collect / Weather.trust).
 * Each live refresh adds the readings it fetched and rates from what the archive holds, which takes no network. The
 * networks' own history is fetched in the background, never inside a refresh (a first filling on Wi-Fi can take minutes):
 * at most hourly on Wi-Fi and every six hours otherwise, and only the last 30 hours without Wi-Fi. The next refresh after
 * it rates again; otherwise ratings are redone at most hourly.
 */
class StationTrustKeeper(
    context: Context,
    dao: StationHourDao,
    private val sources: List<HistorySource>,
    private val json: Json,
) {
    private val app = context.applicationContext
    private val archive = StationArchive(RoomDayStore(dao))
    private val prefs = app.getSharedPreferences("station_trust", Context.MODE_PRIVATE)
    private val mutex = Mutex()
    private val books = HashMap<Long, Pair<Long, TrustBook>>()
    private val scope = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.SupervisorJob() + Dispatchers.IO)
    private val collecting = java.util.concurrent.ConcurrentHashMap.newKeySet<Long>()

    private fun unmetered() = runCatching { (app.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager).isActiveNetworkMetered.not() }.getOrDefault(false)

    /**
     * Megabytes a first filling would take now, when the phone is on mobile data and a network that serves two months of
     * history covers the place but has not been filled yet (on Wi-Fi it happens by itself). Measured on 2 Dec 2026: 16 DWD
     * stations about 10 MB, GeoSphere around Innsbruck about 4 MB. MeteoHub (nine days) and MeteoSwiss (today) are not
     * offered: their stations need a month of the app's own collecting anyway.
     */
    fun historyOfferMb(locationId: Long, lat: Double, lon: Double): Int? {
        if (unmetered() || locationId in collecting) return null
        val marks = loadMarks(locationId)
        val mb = sources.filter { it.covers(lat, lon) && it.id in FIRST_FILL_MB }.filter { s -> marks[s.id].let { it == null || it.gapFrom != null } }
            .sumOf { FIRST_FILL_MB.getValue(it.id) }
        return mb.takeIf { it > 0 }
    }

    /** The first filling now, also on mobile data (the user asked for it). Returns when it is done. */
    suspend fun fillNow(locationId: Long, lat: Double, lon: Double) {
        if (!collecting.add(locationId)) return
        try {
            withContext(Dispatchers.IO) {
                val now = System.currentTimeMillis() / 1000L
                val r = Collector(sources, archive) { Instant.ofEpochSecond(now) }.run(lat, lon, loadMarks(locationId), far = true)
                saveMarks(locationId, r.marks)
                saveStations(locationId, (r.stations + loadStations(locationId)).distinctBy { it.key })
                prefs.edit().putLong("ran_$locationId", now).apply()
                synchronized(books) { books.remove(locationId) }
            }
        } finally {
            collecting.remove(locationId)
        }
    }

    /** The stations whose history this place collects (for the Models tab's station overview). */
    fun archivedStations(locationId: Long): List<TrustStation> = loadStations(locationId)

    /** Stations the last rating of this place held under suspicion (no network, no new rating). */
    fun suspects(locationId: Long): Set<String> = synchronized(books) { books[locationId]?.second?.suspects() }.orEmpty()

    @Serializable
    private data class StoredMark(val source: String, val until: Long, val gapFrom: Long? = null)

    /** [hours]: hourly values the refresh got anyway (the MeteoHub reply), put into the archive as they are. */
    suspend fun update(locationId: Long, lat: Double, lon: Double, readings: List<LiveStationReading>, nowSec: Long, hours: StationHours = emptyMap()): TrustBook = mutex.withLock {
        withContext(Dispatchers.IO) {
            val official = readings.filter { it.kind.isOfficialReference && it.temperatureC != null }
            if (hours.isNotEmpty()) archive.put(hours)
            // What this refresh fetched, on its full hour.
            archive.put(official.mapNotNull { r -> StationArchive.hourOf(r.observedAtEpochSec)?.let { h -> r.id to mapOf(TrustVariable.TEMPERATURE to mapOf(h to r.temperatureC!!)) } }.toMap())

            val unmetered = unmetered()
            if (nowSec - prefs.getLong("ran_$locationId", 0L) >= (if (unmetered) 3600L else 6 * 3600L) && collecting.add(locationId)) {
                scope.launch {
                    try {
                        val now = System.currentTimeMillis() / 1000L
                        val r = Collector(sources, archive) { Instant.ofEpochSecond(now) }.run(lat, lon, loadMarks(locationId), far = unmetered)
                        saveMarks(locationId, r.marks)
                        saveStations(locationId, (r.stations + loadStations(locationId)).distinctBy { it.key })
                        prefs.edit().putLong("ran_$locationId", now).apply()
                        // The next refresh rates again with what arrived.
                        synchronized(books) { books.remove(locationId) }
                    } catch (e: kotlinx.coroutines.CancellationException) {
                        throw e
                    } catch (_: Exception) {
                        // Asked again at the next refresh after the interval.
                        prefs.edit().putLong("ran_$locationId", System.currentTimeMillis() / 1000L).apply()
                    } finally {
                        collecting.remove(locationId)
                    }
                }
            }
            if (nowSec - prefs.getLong("pruned", 0L) >= 86_400L) {
                archive.prune(Instant.ofEpochSecond(nowSec) - Duration.ofDays(KEEP_DAYS))
                prefs.edit().putLong("pruned", nowSec).apply()
            }

            val cached = synchronized(books) { books[locationId] }
            val rated = if (cached != null && nowSec - cached.first < 3600L) cached.second else {
                val live = official.filter { it.elevationM != null }.map { TrustStation(it.id, it.lat, it.lon, it.elevationM) }
                TrustService.rate(unique(live + loadStations(locationId)), archive, Instant.ofEpochSecond(nowSec))
            }
            // A gross error in the current readings counts at once, without history (dev app TrustService.outliersNow).
            val fresh = official.filter { it.elevationM != null && abs(nowSec - it.observedAtEpochSec) <= 3 * 3600L }
            val book = rated.with(StationErrors.grossErrors(fresh).mapValues { Evidence(TrustCheck.NOW, Outcome.FAILED, it.value) })
            // Kept without this refresh's gross errors, which are added again each time.
            if (rated !== cached?.second) synchronized(books) { books[locationId] = nowSec to rated }
            book
        }
    }

    /** The same station from two networks (an ARPA feed and its MeteoHub copy) is rated once: it would vouch for itself. */
    private fun unique(stations: List<TrustStation>): List<TrustStation> {
        val out = ArrayList<TrustStation>()
        for (s in stations.distinctBy { it.key }) {
            if (out.none { u -> u.metresTo(s) <= 300.0 && (u.elevationM == null || s.elevationM == null || abs(u.elevationM - s.elevationM) <= 50.0) }) out += s
        }
        return out
    }

    private fun loadMarks(id: Long): Map<String, Collector.Mark> = runCatching {
        json.decodeFromString(ListSerializer(StoredMark.serializer()), prefs.getString("marks_$id", "[]")!!)
            .associate { it.source to Collector.Mark(Instant.ofEpochSecond(it.until), it.gapFrom?.let(Instant::ofEpochSecond)) }
    }.getOrDefault(emptyMap())

    private fun saveMarks(id: Long, marks: Map<String, Collector.Mark>) = prefs.edit().putString("marks_$id",
        json.encodeToString(ListSerializer(StoredMark.serializer()), marks.map { (k, m) -> StoredMark(k, m.until.epochSecond, m.gapFrom?.epochSecond) })).apply()

    private fun loadStations(id: Long): List<TrustStation> = runCatching {
        json.decodeFromString(ListSerializer(TrustStation.serializer()), prefs.getString("stations_$id", "[]")!!)
    }.getOrDefault(emptyList())

    private fun saveStations(id: Long, s: List<TrustStation>) = prefs.edit().putString("stations_$id", json.encodeToString(ListSerializer(TrustStation.serializer()), s)).apply()

    companion object {
        /** The checks look 60 days back; a little more is kept. */
        const val KEEP_DAYS = 70L
        /** Rough size of a first filling per network (measured 2 Dec 2026), for the offer on mobile data. */
        private val FIRST_FILL_MB = mapOf("dwd" to 10, "geosphere" to 4)

        /** Stations are compared out to this distance from each other, so the place collects them that far out. */
        const val RADIUS_KM = TrustService.NEIGHBOUR_METRES / 1000.0

        fun sources(brightSky: BrightSkyClient, meteoHub: MeteoHubClient, alpine: AlpineStationsClient): List<HistorySource> =
            listOf(DwdHistory(brightSky), MeteoHubHistory(meteoHub), TawesHistory(alpine), SmnHistory(alpine))
    }
}

private fun box(lat: Double, lon: Double, la: ClosedRange<Double>, lo: ClosedRange<Double>) = lat in la && lon in lo

/** DWD through Bright Sky: up to 16 temperature stations within 60 km, about two months back (dev app DwdSource). */
internal class DwdHistory(private val api: BrightSkyClient) : HistorySource {
    override val id = "dwd"
    override val reach: Duration = Duration.ofDays(62)
    override val slice: Duration = Duration.ofDays(62)
    override fun covers(lat: Double, lon: Double) = box(lat, lon, 47.0..55.3, 5.5..15.5)
    override suspend fun past(lat: Double, lon: Double, from: Instant, to: Instant): Pair<List<TrustStation>, StationHours> {
        val near = api.temperatureStationsWithin(lat, lon, StationTrustKeeper.RADIUS_KM, 16)
        val hours = near.associate { "dwd_${it.id}" to api.fetchHourlyHistory(it.id, from, to) }.filterValues { it.isNotEmpty() }
        return near.map { TrustStation("dwd_${it.id}", it.lat, it.lon, it.heightM, it.name) } to hours
    }
}

/** Italian regional networks through MeteoHub: about ten days back, three days per request (dev app MeteoHubSource). */
internal class MeteoHubHistory(private val api: MeteoHubClient) : HistorySource {
    override val id = "meteohub"
    override val reach: Duration = Duration.ofHours(220)
    override val slice: Duration = Duration.ofHours(60)
    override fun covers(lat: Double, lon: Double) = box(lat, lon, 35.3..47.3, 6.4..18.8)
    override suspend fun past(lat: Double, lon: Double, from: Instant, to: Instant) = api.fetchArchive(lat, lon, StationTrustKeeper.RADIUS_KM, from, to)
}

/** GeoSphere Austria TAWES: all stations within 60 km in one request, eight days per request (dev app GeoSphereSource). */
internal class TawesHistory(private val api: AlpineStationsClient) : HistorySource {
    override val id = "geosphere"
    override val reach: Duration = Duration.ofDays(62)
    override val slice: Duration = Duration.ofDays(8)
    override fun covers(lat: Double, lon: Double) = box(lat, lon, 46.2..49.2, 9.3..17.4)
    override suspend fun past(lat: Double, lon: Double, from: Instant, to: Instant) = api.fetchTawesArchive(lat, lon, StationTrustKeeper.RADIUS_KM, from, to)
}

/**
 * MeteoSwiss SwissMetNet (dev app MeteoSwissSource): the "now" files hold only today, so Swiss stations build their history
 * from regular use and take about a month of it before they can be rated.
 */
internal class SmnHistory(private val api: AlpineStationsClient) : HistorySource {
    override val id = "meteoswiss"
    override val reach: Duration = Duration.ofHours(24)
    override val slice: Duration = Duration.ofHours(24)
    override fun covers(lat: Double, lon: Double) = box(lat, lon, 45.6..48.0, 5.7..10.7)
    override suspend fun past(lat: Double, lon: Double, from: Instant, to: Instant): Pair<List<TrustStation>, StationHours> {
        val (st, h) = api.fetchSmnArchive(lat, lon, StationTrustKeeper.RADIUS_KM)
        val a = from.epochSecond; val b = to.epochSecond
        return st to h.mapValues { (_, byVar) -> byVar.mapValues { (_, m) -> m.filterKeys { it in a..b } } }
    }
}
