package com.millibar.app.data.remote

import com.millibar.app.domain.trust.Hourly
import com.millibar.app.domain.trust.StationHours
import com.millibar.app.domain.trust.TrustStation
import com.millibar.app.domain.trust.TrustVariable
import com.millibar.app.domain.CalibrationEngine
import com.millibar.app.domain.model.LiveStationKind
import com.millibar.app.domain.model.LiveStationReading
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.double
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import java.time.Instant
import java.time.LocalDateTime
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.util.Locale

/**
 * Italian regional civil-protection networks through MeteoHub (Agenzia ItaliaMeteo; CC BY compliant data only), ported
 * from the dev app. About 4,300 stations, so central and southern Italy get stations too. Used only to pool the stations'
 * current temperature errors; the Now tab keeps its own station list. MeteoNetwork volunteer stations are left out: without
 * a station history Millibar cannot check them. Times are UTC (checked by the dev app in November 2026).
 */
class MeteoHubClient(
    private val httpClient: OkHttpClient,
    private val json: Json,
) {
    /** Latest temperature of each official station within [radiusKm], nearest first. */
    suspend fun fetchLatestTemperatures(lat: Double, lon: Double, radiusKm: Double = 60.0, nowEpochSec: Long = System.currentTimeMillis() / 1000L): List<LiveStationReading> =
        fetchLatestWithHours(lat, lon, radiusKm, nowEpochSec).first

    /**
     * The same, plus every hourly value of the last three hours for the station archive (domain/trust): the reply holds
     * them anyway (about 130 kB around Bologna), so Italian stations gather history from normal use without more downloads.
     */
    suspend fun fetchLatestWithHours(lat: Double, lon: Double, radiusKm: Double = 60.0, nowEpochSec: Long = System.currentTimeMillis() / 1000L): Pair<List<LiveStationReading>, StationHours> =
        fetchLive(lat, lon, radiusKm, nowEpochSec).let { it.stations to it.hours }

    /**
     * The live reply in full: official stations (pooled), their hours (archived), and the MeteoNetwork volunteer stations
     * the same reply holds, which Millibar does not use but lists in the Models tab's station overview.
     */
    data class Live(val stations: List<LiveStationReading>, val hours: StationHours, val volunteers: List<LiveStationReading>)

    suspend fun fetchLive(lat: Double, lon: Double, radiusKm: Double = 60.0, nowEpochSec: Long = System.currentTimeMillis() / 1000L): Live =
        withContext(Dispatchers.IO) {
            val halfLat = radiusKm / 111.2
            val halfLon = halfLat / kotlin.math.cos(Math.toRadians(lat))
            val f = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm").withZone(ZoneOffset.UTC)
            val url = "https://meteohub.agenziaitaliameteo.it/api/observations".toHttpUrl().newBuilder()
                .addQueryParameter("q", "license:CCBY_COMPLIANT;reftime:>=${f.format(Instant.ofEpochSecond(nowEpochSec - 3 * 3600L))};reftime:<=${f.format(Instant.ofEpochSecond(nowEpochSec))};product:B12101")
                .addQueryParameter("latmin", "%.4f".format(Locale.US, lat - halfLat))
                .addQueryParameter("latmax", "%.4f".format(Locale.US, lat + halfLat))
                .addQueryParameter("lonmin", "%.4f".format(Locale.US, lon - halfLon))
                .addQueryParameter("lonmax", "%.4f".format(Locale.US, lon + halfLon))
                .build()
            val req = Request.Builder().url(url).header("User-Agent", "MillibarAndroid/1.0 (personal-weather-app)").build()
            val body = runCatching { httpClient.newCall(req).execute().use { if (it.isSuccessful) it.body?.string() else null } }.getOrNull()
                ?: return@withContext Live(emptyList(), emptyMap(), emptyList())
            val hours = runCatching { parseArchive(body, json, lat, lon, radiusKm).second }.getOrDefault(emptyMap())
            Live(
                parseLatest(body, json, lat, lon).filter { it.distanceKm <= radiusKm }.sortedBy { it.distanceKm },
                hours,
                parseLatest(body, json, lat, lon, volunteers = true).filter { it.distanceKm <= radiusKm }.sortedBy { it.distanceKm },
            )
        }

    /**
     * The recent hours of the official MeteoHub station at the same spot as a regional ARPA station (within [MATCH_KM]):
     * the civil-protection copy of the same station, which MeteoHub publishes sooner than some regions' own open data
     * (ARPA Lombardia about 3 hours late, MeteoHub under an hour, 3 Dec 2026). Null when MeteoHub has no such station.
     */
    suspend fun fetchStationRecent(lat: Double, lon: Double, from: Instant, to: Instant): StationRecent? = withContext(Dispatchers.IO) {
        val half = 0.005
        val f = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm").withZone(ZoneOffset.UTC)
        val url = "https://meteohub.agenziaitaliameteo.it/api/observations".toHttpUrl().newBuilder()
            .addQueryParameter("q", "license:CCBY_COMPLIANT;reftime:>=${f.format(from)};reftime:<=${f.format(to)};product:B12101 or B13003 or B13011 or B11002")
            .addQueryParameter("latmin", "%.4f".format(Locale.US, lat - half))
            .addQueryParameter("latmax", "%.4f".format(Locale.US, lat + half))
            .addQueryParameter("lonmin", "%.4f".format(Locale.US, lon - half))
            .addQueryParameter("lonmax", "%.4f".format(Locale.US, lon + half))
            .build()
        val req = Request.Builder().url(url).header("User-Agent", "MillibarAndroid/1.0 (personal-weather-app)").build()
        val body = runCatching { httpClient.newCall(req).execute().use { if (it.isSuccessful) it.body?.string() else null } }.getOrNull()
            ?: return@withContext null
        parseStationRecent(body, json, lat, lon)
    }

    /**
     * Hourly temperature, rain and radiation of every official station within [radiusKm], for the station archive
     * (domain/trust). MeteoHub serves at most three days per request and about ten days back without a login. Around
     * Bologna 60 hours are 6.2 MB (2 Dec 2026), so a 30-hour update on mobile data is about 3 MB. Throws when MeteoHub
     * does not answer, so the gap is asked for again.
     */
    suspend fun fetchArchive(lat: Double, lon: Double, radiusKm: Double, from: Instant, to: Instant): Pair<List<TrustStation>, StationHours> =
        withContext(Dispatchers.IO) {
            val halfLat = radiusKm / 111.2
            val halfLon = halfLat / kotlin.math.cos(Math.toRadians(lat))
            val f = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm").withZone(ZoneOffset.UTC)
            val url = "https://meteohub.agenziaitaliameteo.it/api/observations".toHttpUrl().newBuilder()
                .addQueryParameter("q", "license:CCBY_COMPLIANT;reftime:>=${f.format(from)};reftime:<=${f.format(to)};product:B12101 or B13011 or B14198")
                .addQueryParameter("latmin", "%.4f".format(Locale.US, lat - halfLat))
                .addQueryParameter("latmax", "%.4f".format(Locale.US, lat + halfLat))
                .addQueryParameter("lonmin", "%.4f".format(Locale.US, lon - halfLon))
                .addQueryParameter("lonmax", "%.4f".format(Locale.US, lon + halfLon))
                .build()
            val req = Request.Builder().url(url).header("User-Agent", "MillibarAndroid/1.0 (personal-weather-app)").build()
            val body = httpClient.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) throw java.io.IOException("MeteoHub ${resp.code}")
                resp.body?.string() ?: throw java.io.IOException("MeteoHub: empty reply")
            }
            parseArchive(body, json, lat, lon, radiusKm)
        }

    companion object {
        private const val RESOURCE = "/com/millibar/app/data/remote/meteohub-heights.csv"

        /**
         * Hourly values per official station (dev app MeteoHub.parse, FOR_ARCHIVE): 2 m temperature (Kelvin, at the label),
         * rain totals (trange 1: over the stated seconds before the label) and mean radiation (trange 0). Values MeteoHub
         * rejects (rel = 0) and MeteoNetwork volunteers are left out.
         */
        fun parseArchive(body: String, json: Json, lat: Double, lon: Double, radiusKm: Double): Pair<List<TrustStation>, StationHours> {
            val data = json.parseToJsonElement(body).jsonObject["data"]?.jsonArray ?: return emptyList<TrustStation>() to emptyMap()
            val stations = ArrayList<TrustStation>()
            val hours = HashMap<String, Map<TrustVariable, Map<Long, Double>>>()
            for (e in data) {
                val st = e.jsonObject["stat"]?.jsonObject ?: continue
                val net = st["net"]?.jsonPrimitive?.contentOrNull ?: continue
                if (net == "mnw") continue
                val sLat = st["lat"]?.jsonPrimitive?.doubleOrNull ?: continue
                val sLon = st["lon"]?.jsonPrimitive?.doubleOrNull ?: continue
                if (CalibrationEngine.haversineKm(lat, lon, sLat, sLon) > radiusKm) continue
                val details = (st["details"] as? JsonArray).orEmpty().map { it.jsonObject }
                val height = details.firstOrNull { it["var"]?.jsonPrimitive?.contentOrNull == "B07030" }?.get("val")?.jsonPrimitive?.doubleOrNull ?: heightOf(sLat, sLon)
                val stationName = details.firstOrNull { it["var"]?.jsonPrimitive?.contentOrNull == "B01019" }?.get("val")?.jsonPrimitive?.contentOrNull ?: net
                val key = "mh_${net}_${sLat}_$sLon"
                val t = ArrayList<Pair<Long, Double>>(); val rain = ArrayList<Triple<Long, Long, Double>>(); val rad = ArrayList<Triple<Long, Long, Double>>()
                for (p in (e.jsonObject["prod"] as? JsonArray).orEmpty().map { it.jsonObject }) {
                    val code = p["var"]?.jsonPrimitive?.contentOrNull
                    val lev = p["lev"]?.jsonPrimitive?.contentOrNull ?: continue
                    val tr = p["trange"]?.jsonPrimitive?.contentOrNull?.split(",")?.mapNotNull { it.trim().toLongOrNull() } ?: continue
                    if (tr.size < 3) continue
                    val values = (p["val"] as? JsonArray).orEmpty().map { it.jsonObject }.mapNotNull { v ->
                        if (v["rel"]?.jsonPrimitive?.intOrNull == 0) return@mapNotNull null
                        val x = v["val"]?.jsonPrimitive?.doubleOrNull ?: return@mapNotNull null
                        val at = runCatching { LocalDateTime.parse(v["ref"]!!.jsonPrimitive.content).toEpochSecond(ZoneOffset.UTC) }.getOrNull() ?: return@mapNotNull null
                        at to x
                    }
                    when {
                        code == "B12101" && lev.startsWith("103,2000,") && tr[0] == 254L -> values.forEach { t += it.first to it.second - 273.15 }
                        code == "B13011" && lev.startsWith("1,") && tr[0] == 1L && tr[2] in 60L..3600L -> values.forEach { rain += Triple(it.first, tr[2], it.second) }
                        code == "B14198" && lev.startsWith("1,") && tr[0] == 0L && tr[2] in 60L..3600L -> values.forEach { rad += Triple(it.first, tr[2], it.second) }
                    }
                }
                val byVar = HashMap<TrustVariable, Map<Long, Double>>()
                Hourly.points(t).takeIf { it.isNotEmpty() }?.let { byVar[TrustVariable.TEMPERATURE] = it }
                hourlyFromSpans(rain, sum = true).takeIf { it.isNotEmpty() }?.let { byVar[TrustVariable.RAIN] = it }
                hourlyFromSpans(rad, sum = false).takeIf { it.isNotEmpty() }?.let { byVar[TrustVariable.RADIATION] = it }
                if (byVar.isEmpty()) continue
                stations += TrustStation(key, sLat, sLon, height, stationName)
                hours[key] = byVar
            }
            return stations to hours
        }

        const val MATCH_KM = 0.3

        /** A MeteoHub station's recent hours; [hours] are labelled by their start, as the ARPA networks' hours are. */
        data class StationRecent(val name: String, val hours: List<com.millibar.app.domain.model.Past24hHourlyPoint>)

        /**
         * The official station nearest to [lat]/[lon] (within [MATCH_KM]) and its complete hours, labelled by their start
         * like the ARPA networks' hours (readings at :00 to :50 make the hour): rain only when all six 10-minute totals are
         * there, temperature, humidity and wind as the mean of at least five readings.
         */
        fun parseStationRecent(body: String, json: Json, lat: Double, lon: Double): StationRecent? {
            val data = runCatching { json.parseToJsonElement(body).jsonObject["data"]?.jsonArray }.getOrNull() ?: return null
            val st = data.mapNotNull { e ->
                val stat = e.jsonObject["stat"]?.jsonObject ?: return@mapNotNull null
                val net = stat["net"]?.jsonPrimitive?.contentOrNull ?: return@mapNotNull null
                if (net == "mnw") return@mapNotNull null
                val sLat = stat["lat"]?.jsonPrimitive?.doubleOrNull ?: return@mapNotNull null
                val sLon = stat["lon"]?.jsonPrimitive?.doubleOrNull ?: return@mapNotNull null
                val d = CalibrationEngine.haversineKm(lat, lon, sLat, sLon)
                if (d > MATCH_KM) null else Triple(d, stat, e.jsonObject)
            }.minByOrNull { it.first } ?: return null
            val details = (st.second["details"] as? JsonArray).orEmpty().map { it.jsonObject }
            val name = details.firstOrNull { it["var"]?.jsonPrimitive?.contentOrNull == "B01019" }?.get("val")?.jsonPrimitive?.contentOrNull
                ?: st.second["net"]!!.jsonPrimitive.content
            val t = ArrayList<Pair<Long, Double>>(); val rh = ArrayList<Pair<Long, Double>>()
            val rain = ArrayList<Pair<Long, Double>>(); val wind = ArrayList<Pair<Long, Double>>()
            for (p in (st.third["prod"] as? JsonArray).orEmpty().map { it.jsonObject }) {
                val code = p["var"]?.jsonPrimitive?.contentOrNull
                val lev = p["lev"]?.jsonPrimitive?.contentOrNull ?: continue
                val tr = p["trange"]?.jsonPrimitive?.contentOrNull?.split(",")?.mapNotNull { it.trim().toLongOrNull() } ?: continue
                if (tr.size < 3) continue
                val values = (p["val"] as? JsonArray).orEmpty().map { it.jsonObject }.mapNotNull { v ->
                    if (v["rel"]?.jsonPrimitive?.intOrNull == 0) return@mapNotNull null
                    val x = v["val"]?.jsonPrimitive?.doubleOrNull ?: return@mapNotNull null
                    val at = runCatching { LocalDateTime.parse(v["ref"]!!.jsonPrimitive.content).toEpochSecond(ZoneOffset.UTC) }.getOrNull() ?: return@mapNotNull null
                    at to x
                }
                when {
                    code == "B12101" && lev.startsWith("103,2000,") && tr[0] == 254L -> values.forEach { t += it.first to it.second - 273.15 }
                    code == "B13003" && lev.startsWith("103,2000,") && tr[0] == 254L -> values.forEach { rh += it.first to it.second.coerceIn(1.0, 100.0) }
                    code == "B13011" && lev.startsWith("1,") && tr[0] == 1L && tr[2] == 600L -> values.forEach { rain += it.first to it.second.coerceAtLeast(0.0) }
                    code == "B11002" && lev.startsWith("103,10000,") && tr[0] == 254L -> values.forEach { wind += it.first to it.second * 3.6 }
                }
            }
            fun byStart(xs: List<Pair<Long, Double>>) = xs.filter { it.first % 600L == 0L }.distinctBy { it.first }.groupBy { Math.floorDiv(it.first, 3600L) * 3600L }
            fun means(xs: List<Pair<Long, Double>>) = byStart(xs).filterValues { it.size >= 5 }.mapValues { (_, g) -> g.map { it.second }.average() }
            val rainH = byStart(rain).filterValues { it.size == 6 }.mapValues { (_, g) -> g.sumOf { it.second } }
            val tH = means(t); val rhH = means(rh); val windH = means(wind)
            val hours = (tH.keys + rainH.keys).sorted().map { h ->
                com.millibar.app.domain.model.Past24hHourlyPoint(
                    epochHour = h,
                    tempC = tH[h],
                    precipMm = rainH[h],
                    relativeHumidityPct = rhH[h],
                    windSpeedKmh = windH[h],
                )
            }
            return StationRecent(name, hours)
        }

        /** Pieces (end, seconds, value) to hours that end at the label: an hourly piece as it is, shorter ones only when they fill the hour. */
        internal fun hourlyFromSpans(pieces: List<Triple<Long, Long, Double>>, sum: Boolean): Map<Long, Double> =
            pieces.filter { it.first % 60L == 0L }.distinctBy { it.first to it.second }
                .groupBy { Math.floorDiv(it.first + 3599L, 3600L) * 3600L }
                .mapNotNull { (h, g) ->
                    g.firstOrNull { it.second == 3600L && it.first == h }?.let { return@mapNotNull h to it.third }
                    val short = g.filter { it.second < 3600L && it.first - it.second >= h - 3600L }
                    if (short.sumOf { it.second } != 3600L) return@mapNotNull null
                    h to if (sum) short.sumOf { it.third } else short.sumOf { it.third * it.second } / 3600.0
                }.toMap()

        /** MeteoHub gives no heights: the dev app's list from the Copernicus 30 m terrain model (4,310 stations). */
        private val heights: Map<Pair<Double, Double>, Double> by lazy {
            MeteoHubClient::class.java.getResourceAsStream(RESOURCE)!!.bufferedReader().useLines { lines ->
                lines.mapNotNull { l -> l.split(",").mapNotNull { it.toDoubleOrNull() }.takeIf { it.size == 3 }?.let { (it[0] to it[1]) to it[2] } }.toMap()
            }
        }

        fun heightOf(lat: Double, lon: Double): Double? = heights[lat to lon]

        /** One reading per official station: its latest 2 m temperature that MeteoHub marks reliable. */
        /** [volunteers]: the MeteoNetwork stations instead of the official ones. */
        fun parseLatest(body: String, json: Json, lat: Double, lon: Double, volunteers: Boolean = false): List<LiveStationReading> {
            val data = runCatching { json.parseToJsonElement(body).jsonObject["data"]?.jsonArray }.getOrNull() ?: return emptyList()
            return data.mapNotNull { e ->
                val st = e.jsonObject["stat"]?.jsonObject ?: return@mapNotNull null
                val net = st["net"]?.jsonPrimitive?.contentOrNull ?: return@mapNotNull null
                if ((net == "mnw") != volunteers) return@mapNotNull null
                val sLat = st["lat"]?.jsonPrimitive?.double ?: return@mapNotNull null
                val sLon = st["lon"]?.jsonPrimitive?.double ?: return@mapNotNull null
                val details = (st["details"] as? JsonArray).orEmpty().map { it.jsonObject }
                val name = details.firstOrNull { it["var"]?.jsonPrimitive?.contentOrNull == "B01019" }?.get("val")?.jsonPrimitive?.contentOrNull ?: net
                val height = details.firstOrNull { it["var"]?.jsonPrimitive?.contentOrNull == "B07030" }?.get("val")?.jsonPrimitive?.doubleOrNull ?: heightOf(sLat, sLon)
                val latest = (e.jsonObject["prod"] as? JsonArray).orEmpty().map { it.jsonObject }
                    .filter { p ->
                        p["var"]?.jsonPrimitive?.contentOrNull == "B12101" &&
                            p["lev"]?.jsonPrimitive?.contentOrNull?.startsWith("103,2000,") == true &&
                            p["trange"]?.jsonPrimitive?.contentOrNull?.startsWith("254,") == true
                    }
                    .flatMap { p -> (p["val"] as? JsonArray).orEmpty().map { it.jsonObject } }
                    .mapNotNull { v ->
                        // rel = 0: MeteoHub's own check rejected the value.
                        if (v["rel"]?.jsonPrimitive?.intOrNull == 0) return@mapNotNull null
                        val k = v["val"]?.jsonPrimitive?.doubleOrNull ?: return@mapNotNull null
                        val t = runCatching { LocalDateTime.parse(v["ref"]!!.jsonPrimitive.content).toEpochSecond(ZoneOffset.UTC) }.getOrNull() ?: return@mapNotNull null
                        t to k - 273.15
                    }
                    .maxByOrNull { it.first } ?: return@mapNotNull null
                LiveStationReading(
                    id = "mh_${net}_${sLat}_$sLon",
                    name = name,
                    kind = if (volunteers) LiveStationKind.CITIZEN_CLUSTER else LiveStationKind.ITALIAN_ARPA,
                    lat = sLat,
                    lon = sLon,
                    elevationM = height,
                    distanceKm = CalibrationEngine.haversineKm(lat, lon, sLat, sLon),
                    observedAtEpochSec = latest.first,
                    temperatureC = latest.second,
                )
            }
        }
    }
}
