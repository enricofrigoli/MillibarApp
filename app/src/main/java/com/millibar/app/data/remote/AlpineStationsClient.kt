package com.millibar.app.data.remote

import com.millibar.app.domain.CalibrationEngine
import com.millibar.app.domain.WeatherFusionEngine
import com.millibar.app.domain.model.LiveStationKind
import com.millibar.app.domain.model.LiveStationReading
import com.millibar.app.domain.model.RawHourlyPoint
import com.millibar.app.domain.model.StationConstants
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import java.nio.charset.Charset
import java.time.Instant
import java.time.LocalDateTime
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import kotlin.math.abs

/**
 * Credential-free cross-border Alpine station client strictly respecting the <= 40 km spatial cutoff:
 * 1. MeteoSwiss SwissMetNet (data.geo.admin.ch VQHA80.csv + ogd-smn_<abbr>_h_recent.csv)
 * 2. GeoSphere Austria TAWES (dataset.api.hub.geosphere.at current & historical tawes-v1-10min)
 */
class AlpineStationsClient(
    private val httpClient: OkHttpClient,
    private val json: Json,
) {
    private val iso88591 = Charset.forName("ISO-8859-1")
    private val swissDateFmt = DateTimeFormatter.ofPattern("yyyyMMddHHmm")
    private val swissHourlyFmt = DateTimeFormatter.ofPattern("dd.MM.yyyy HH:mm")

    private data class SwissStationMeta(
        val abbr: String,
        val name: String,
        val lat: Double,
        val lon: Double,
        val elevationM: Double,
    )

    private data class AustrianStationMeta(
        val id: String,
        val name: String,
        val lat: Double,
        val lon: Double,
        val elevationM: Double?,
    )

    @Volatile
    private var swissCatalogCache: List<SwissStationMeta>? = null

    @Volatile
    private var swissCsvCache: Pair<Long, Map<String, Map<String, String>>>? = null

    @Volatile
    private var austrianCatalogCache: List<AustrianStationMeta>? = null

    suspend fun fetchNearbyStations(
        lat: Double,
        lon: Double,
        targetElevationM: Double,
        maxDistanceKm: Double = StationConstants.MAX_STATION_DISTANCE_KM,
    ): List<LiveStationReading> = coroutineScope {
        val inSwissBox = lat in 45.4..48.2 && lon in 5.6..10.9
        val inAustriaBox = lat in 46.0..49.2 && lon in 9.2..17.4
        if (!inSwissBox && !inAustriaBox) return@coroutineScope emptyList()

        val swissDef = async {
            if (inSwissBox) runCatching { fetchSwissMetNet(lat, lon, targetElevationM, maxDistanceKm) }
                .getOrDefault(emptyList())
            else emptyList()
        }
        val austriaDef = async {
            if (inAustriaBox) runCatching { fetchGeoSphereTawes(lat, lon, targetElevationM, maxDistanceKm) }
                .getOrDefault(emptyList())
            else emptyList()
        }

        (swissDef.await() + austriaDef.await())
            .filter { it.distanceKm <= maxDistanceKm }
            .sortedBy { CalibrationEngine.stationSelectionScore(it.distanceKm, it.elevationM, targetElevationM) }
    }

    /**
     * Fetches real 72-hour hourly ground-truth observations from the best elevation-matched
     * MeteoSwiss or GeoSphere Austria station within 40 km for SQLite self-calibration.
     */
    suspend fun fetchHistoricalGroundTruth(
        lat: Double,
        lon: Double,
        targetElevationM: Double,
        maxDistanceKm: Double = StationConstants.MAX_STATION_DISTANCE_KM,
    ): Triple<String, Double?, List<RawHourlyPoint>>? = withContext(Dispatchers.IO) {
        val inSwissBox = lat in 45.4..48.2 && lon in 5.6..10.9
        val inAustriaBox = lat in 46.0..49.2 && lon in 9.2..17.4
        if (!inSwissBox && !inAustriaBox) return@withContext null

        val bestSwiss = if (inSwissBox) {
            loadSwissCatalog()
                .map { it to CalibrationEngine.haversineKm(lat, lon, it.lat, it.lon) }
                .filter { it.second <= maxDistanceKm }
                .minByOrNull { CalibrationEngine.stationSelectionScore(it.second, it.first.elevationM, targetElevationM) }
        } else null

        val bestAustrian = if (inAustriaBox) {
            loadAustrianCatalog()
                .map { it to CalibrationEngine.haversineKm(lat, lon, it.lat, it.lon) }
                .filter { it.second <= maxDistanceKm }
                .minByOrNull { CalibrationEngine.stationSelectionScore(it.second, it.first.elevationM, targetElevationM) }
        } else null

        val swissScore = bestSwiss?.let {
            CalibrationEngine.stationSelectionScore(it.second, it.first.elevationM, targetElevationM)
        } ?: Double.MAX_VALUE
        val austrianScore = bestAustrian?.let {
            CalibrationEngine.stationSelectionScore(it.second, it.first.elevationM, targetElevationM)
        } ?: Double.MAX_VALUE

        if (swissScore <= austrianScore && bestSwiss != null) {
            fetchSwissHistorical(bestSwiss.first)?.let { return@withContext it }
        }
        if (bestAustrian != null) {
            fetchAustrianHistorical(bestAustrian.first)?.let { return@withContext it }
        }
        if (bestSwiss != null && swissScore > austrianScore) {
            fetchSwissHistorical(bestSwiss.first)?.let { return@withContext it }
        }
        null
    }

    private fun fetchSwissHistorical(meta: SwissStationMeta): Triple<String, Double?, List<RawHourlyPoint>>? {
        val abbrLower = meta.abbr.lowercase()
        val url = "https://data.geo.admin.ch/ch.meteoschweiz.ogd-smn/$abbrLower/ogd-smn_${abbrLower}_h_recent.csv"
        val body = executeGet(url, Charsets.UTF_8) ?: return null
        val allLines = body.lineSequence().filter { it.isNotBlank() }.toList()
        if (allLines.size < 3) return null

        val headers = allLines.first().split(';').map { it.trim() }
        val idxOf = headers.withIndex().associate { it.value to it.index }
        val tsIdx = idxOf["reference_timestamp"] ?: 1
        val tIdx = idxOf["tre200h0"] ?: return null
        val tdIdx = idxOf["tde200h0"]
        val rhIdx = idxOf["ure200h0"]
        val pIdx = idxOf["rre150h0"]
        val wIdx = idxOf["fu3010h0"]
        val gIdx = idxOf["fu3010h1"]
        val radIdx = idxOf["gre000h0"]

        val pts = allLines.drop(1).takeLast(96).mapNotNull { line ->
            val cols = line.split(';')
            val tsRaw = cols.getOrNull(tsIdx)?.trim() ?: return@mapNotNull null
            val epochHour = runCatching {
                LocalDateTime.parse(tsRaw, swissHourlyFmt).toEpochSecond(ZoneOffset.UTC)
            }.getOrNull()?.let { (it / 3600L) * 3600L } ?: return@mapNotNull null

            val t = parseSwissDouble(cols.getOrNull(tIdx))
            val rh = rhIdx?.let { parseSwissDouble(cols.getOrNull(it)) }
            val td = tdIdx?.let { parseSwissDouble(cols.getOrNull(it)) }
                ?: if (t != null && rh != null) WeatherFusionEngine.dewPointFromTempRh(t, rh) else null
            val p = pIdx?.let { parseSwissDouble(cols.getOrNull(it)) }?.coerceAtLeast(0.0)
            val w = wIdx?.let { parseSwissDouble(cols.getOrNull(it)) }?.coerceAtLeast(0.0)
            val g = gIdx?.let { parseSwissDouble(cols.getOrNull(it)) }?.coerceAtLeast(0.0)
            val rad = radIdx?.let { parseSwissDouble(cols.getOrNull(it)) }?.coerceAtLeast(0.0)
            if (t == null && p == null && w == null) return@mapNotNull null

            RawHourlyPoint(
                epochHour = epochHour,
                temperature2m = t,
                dewPoint2m = td,
                relativeHumidity2m = rh,
                precipitationMm = p,
                windSpeed10mKmh = w,
                windGusts10mKmh = g,
                solarRadiationWm2 = rad,
            )
        }
        return if (pts.size < 6) null else Triple("MeteoSwiss: ${meta.name}", meta.elevationM, pts)
    }

    private fun fetchAustrianHistorical(meta: AustrianStationMeta): Triple<String, Double?, List<RawHourlyPoint>>? {
        val now = Instant.now()
        val start = now.minusSeconds(72 * 3600L)
        val fmt = DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm'Z'").withZone(ZoneOffset.UTC)
        val url = "https://dataset.api.hub.geosphere.at/v1/station/historical/tawes-v1-10min".toHttpUrl()
            .newBuilder()
            .addQueryParameter("parameters", "TL,RF,RR,FF,FFX,GLOW")
            .addQueryParameter("station_ids", meta.id)
            .addQueryParameter("start", fmt.format(start))
            .addQueryParameter("end", fmt.format(now))
            .build()

        val body = executeGet(url.toString(), Charsets.UTF_8) ?: return null
        val root = runCatching { json.parseToJsonElement(body).jsonObject }.getOrNull() ?: return null
        val timestamps = root["timestamps"]?.jsonArray?.mapNotNull { tsEl ->
            tsEl.jsonPrimitive.contentOrNull?.let { runCatching { Instant.parse(it).epochSecond }.getOrNull() }
        } ?: return null
        val params = root["features"]?.jsonArray?.firstOrNull()?.jsonObject
            ?.get("properties")?.jsonObject?.get("parameters")?.jsonObject ?: return null

        fun arrOf(k: String) = params[k]?.jsonObject?.get("data")?.jsonArray

        val tlArr = arrOf("TL")
        val rfArr = arrOf("RF")
        val rrArr = arrOf("RR")
        val ffArr = arrOf("FF")
        val ffxArr = arrOf("FFX")
        val glowArr = arrOf("GLOW")

        val tempBuckets = HashMap<Long, MutableList<Double>>()
        val rhBuckets = HashMap<Long, MutableList<Double>>()
        val precipBuckets = HashMap<Long, Double>()
        val windBuckets = HashMap<Long, MutableList<Double>>()
        val gustBuckets = HashMap<Long, MutableList<Double>>()
        val radBuckets = HashMap<Long, MutableList<Double>>()

        for (i in timestamps.indices) {
            val h = (timestamps[i] / 3600L) * 3600L
            tlArr?.getOrNull(i)?.jsonPrimitive?.doubleOrNull?.let { tempBuckets.getOrPut(h) { mutableListOf() }.add(it) }
            rfArr?.getOrNull(i)?.jsonPrimitive?.doubleOrNull?.let { rhBuckets.getOrPut(h) { mutableListOf() }.add(it) }
            rrArr?.getOrNull(i)?.jsonPrimitive?.doubleOrNull?.takeIf { it >= 0.0 }?.let {
                precipBuckets[h] = (precipBuckets[h] ?: 0.0) + it
            }
            ffArr?.getOrNull(i)?.jsonPrimitive?.doubleOrNull?.takeIf { it >= 0.0 }?.let {
                windBuckets.getOrPut(h) { mutableListOf() }.add(it * 3.6)
            }
            ffxArr?.getOrNull(i)?.jsonPrimitive?.doubleOrNull?.takeIf { it >= 0.0 }?.let {
                gustBuckets.getOrPut(h) { mutableListOf() }.add(it * 3.6)
            }
            glowArr?.getOrNull(i)?.jsonPrimitive?.doubleOrNull?.takeIf { it >= 0.0 }?.let {
                radBuckets.getOrPut(h) { mutableListOf() }.add(it)
            }
        }

        val hours = (tempBuckets.keys + precipBuckets.keys + windBuckets.keys).sorted()
        val pts = hours.map { h ->
            val t = tempBuckets[h]?.average()
            val rh = rhBuckets[h]?.average()
            val td = if (t != null && rh != null) WeatherFusionEngine.dewPointFromTempRh(t, rh) else null
            RawHourlyPoint(
                epochHour = h,
                temperature2m = t,
                dewPoint2m = td,
                relativeHumidity2m = rh,
                precipitationMm = precipBuckets[h],
                windSpeed10mKmh = windBuckets[h]?.average(),
                windGusts10mKmh = gustBuckets[h]?.maxOrNull(),
                solarRadiationWm2 = radBuckets[h]?.average(),
            )
        }
        return if (pts.size < 6) null else Triple("GeoSphere AT: ${meta.name}", meta.elevationM, pts)
    }

    private suspend fun fetchSwissMetNet(
        lat: Double,
        lon: Double,
        targetElevationM: Double,
        maxDistanceKm: Double,
    ): List<LiveStationReading> = withContext(Dispatchers.IO) {
        val catalog = loadSwissCatalog()
        if (catalog.isEmpty()) return@withContext emptyList()

        val nearby = catalog.map { st ->
            st to CalibrationEngine.haversineKm(lat, lon, st.lat, st.lon)
        }.filter { it.second <= maxDistanceKm }
        if (nearby.isEmpty()) return@withContext emptyList()

        // Pick up to 3 best elevation-matched stations + up to 1 altitude-contrast station for live dT/dz
        val selected = selectAlpineCandidateSubset(
            candidates = nearby,
            targetElevM = targetElevationM,
            elevOf = { it.elevationM },
            maxTotal = 4,
        )

        val obsByAbbr = loadSwissLiveTable()
        if (obsByAbbr.isEmpty()) return@withContext emptyList()

        selected.mapNotNull { (meta, distKm) ->
            val row = obsByAbbr[meta.abbr] ?: return@mapNotNull null
            val dateStr = row["Date"] ?: return@mapNotNull null
            val epochSec = runCatching {
                LocalDateTime.parse(dateStr.trim(), swissDateFmt).toEpochSecond(ZoneOffset.UTC)
            }.getOrNull() ?: return@mapNotNull null

            val tempC = parseSwissDouble(row["tre200s0"])
            val rhPct = parseSwissDouble(row["ure200s0"])?.coerceIn(1.0, 100.0)
            val dewPt = parseSwissDouble(row["tde200s0"])
                ?: if (tempC != null && rhPct != null) WeatherFusionEngine.dewPointFromTempRh(tempC, rhPct) else null
            // MeteoSwiss VQHA80 fu3010z0 / fu3010z1 are already in km/h (verified against VQHA80_en.txt)
            val windKmh = parseSwissDouble(row["fu3010z0"])?.coerceAtLeast(0.0)
            val gustKmh = parseSwissDouble(row["fu3010z1"])?.coerceAtLeast(0.0)
            val windDir = parseSwissDouble(row["dkl010z0"])
            val pressure = (parseSwissDouble(row["pp0qffs0"]) ?: parseSwissDouble(row["pp0qnhs0"]))
                ?.takeIf { it in 920.0..1070.0 }

            if (tempC == null && windKmh == null) return@mapNotNull null

            LiveStationReading(
                id = "ch_${meta.abbr}",
                name = meta.name,
                kind = LiveStationKind.METEOSWISS,
                lat = meta.lat,
                lon = meta.lon,
                elevationM = meta.elevationM,
                distanceKm = distKm,
                observedAtEpochSec = epochSec,
                temperatureC = tempC,
                dewPointC = dewPt,
                relativeHumidityPct = rhPct,
                windSpeedKmh = windKmh,
                windDirectionDeg = windDir,
                windGustKmh = gustKmh,
                pressureMslHpa = pressure,
            )
        }
    }

    private suspend fun fetchGeoSphereTawes(
        lat: Double,
        lon: Double,
        targetElevationM: Double,
        maxDistanceKm: Double,
    ): List<LiveStationReading> = withContext(Dispatchers.IO) {
        val catalog = loadAustrianCatalog()
        if (catalog.isEmpty()) return@withContext emptyList()

        val nearby = catalog.map { st ->
            st to CalibrationEngine.haversineKm(lat, lon, st.lat, st.lon)
        }.filter { it.second <= maxDistanceKm }
        if (nearby.isEmpty()) return@withContext emptyList()

        val selected = selectAlpineCandidateSubset(
            candidates = nearby,
            targetElevM = targetElevationM,
            elevOf = { it.elevationM },
            maxTotal = 4,
        )
        val byId = selected.associateBy { it.first.id }
        val idsParam = selected.joinToString(",") { it.first.id }

        val url = "https://dataset.api.hub.geosphere.at/v1/station/current/tawes-v1-10min".toHttpUrl()
            .newBuilder()
            .addQueryParameter("parameters", "TL,RF,RR,FF,FFX,DD,PRED,SCHNEE")
            .addQueryParameter("station_ids", idsParam)
            .build()

        val body = executeGet(url.toString(), Charsets.UTF_8) ?: return@withContext emptyList()
        val root = runCatching { json.parseToJsonElement(body).jsonObject }.getOrNull()
            ?: return@withContext emptyList()

        val obsEpochSec = root["timestamps"]?.jsonArray?.firstOrNull()?.jsonPrimitive?.contentOrNull?.let { ts ->
            runCatching { Instant.parse(ts).epochSecond }.getOrNull()
        } ?: (System.currentTimeMillis() / 1000L)

        val features = root["features"]?.jsonArray ?: return@withContext emptyList()
        features.mapNotNull { el ->
            val props = el.jsonObject["properties"]?.jsonObject ?: return@mapNotNull null
            val stId = props["station"]?.jsonPrimitive?.contentOrNull ?: return@mapNotNull null
            val (meta, distKm) = byId[stId] ?: return@mapNotNull null
            val params = props["parameters"]?.jsonObject ?: return@mapNotNull null

            val tempC = readTawesValue(params, "TL")
            val rhPct = readTawesValue(params, "RF")?.coerceIn(1.0, 100.0)
            val dewPt = if (tempC != null && rhPct != null) {
                WeatherFusionEngine.dewPointFromTempRh(tempC, rhPct)
            } else {
                null
            }
            // GeoSphere Austria TAWES FF and FFX are in m/s -> multiply by 3.6 for km/h
            val windKmh = readTawesValue(params, "FF")?.takeIf { it >= 0.0 }?.times(3.6)
            val gustKmh = readTawesValue(params, "FFX")?.takeIf { it >= 0.0 }?.times(3.6)
            val windDir = readTawesValue(params, "DD")
            val pressure = readTawesValue(params, "PRED")?.takeIf { it in 920.0..1070.0 }
            val snowCm = readTawesValue(params, "SCHNEE")?.takeIf { it >= 0.0 }

            if (tempC == null && windKmh == null) return@mapNotNull null

            LiveStationReading(
                id = "at_$stId",
                name = meta.name,
                kind = LiveStationKind.GEOSPHERE_AT,
                lat = meta.lat,
                lon = meta.lon,
                elevationM = meta.elevationM,
                distanceKm = distKm,
                observedAtEpochSec = obsEpochSec,
                temperatureC = tempC,
                dewPointC = dewPt,
                relativeHumidityPct = rhPct,
                windSpeedKmh = windKmh,
                windDirectionDeg = windDir,
                windGustKmh = gustKmh,
                pressureMslHpa = pressure,
                snowDepthCm = snowCm,
            )
        }
    }

    /**
     * Picks up to [maxTotal] stations: prioritizes elevation-matched closest stations, and reserves
     * 1 slot for a contrasting-elevation station (>= 250 m delta) within 40 km so Millibar can compute
     * live valley-vs-ridge lapse rates (dT/dz) and detect cold-air inversions.
     */
    private fun <T> selectAlpineCandidateSubset(
        candidates: List<Pair<T, Double>>,
        targetElevM: Double,
        elevOf: (T) -> Double?,
        maxTotal: Int,
    ): List<Pair<T, Double>> {
        val byScore = candidates.sortedBy { (meta, dist) ->
            CalibrationEngine.stationSelectionScore(dist, elevOf(meta), targetElevM)
        }
        val primary = byScore.take(maxTotal - 1).toMutableList()
        val chosenSet = primary.map { it.first }.toSet()

        val contrast = candidates
            .filter { (meta, _) -> meta !in chosenSet }
            .filter { (meta, _) ->
                val e = elevOf(meta)
                e != null && abs(e - targetElevM) >= 250.0
            }
            .minByOrNull { it.second }

        if (contrast != null) {
            primary += contrast
        } else {
            byScore.firstOrNull { it.first !in chosenSet }?.let { primary += it }
        }
        return primary
    }

    private fun loadSwissCatalog(): List<SwissStationMeta> {
        swissCatalogCache?.let { return it }
        val url = "https://data.geo.admin.ch/ch.meteoschweiz.messnetz-automatisch/" +
            "ch.meteoschweiz.messnetz-automatisch_en.csv"
        val body = executeGet(url, iso88591) ?: return emptyList()
        val lines = body.lineSequence().filter { it.isNotBlank() }.toList()
        if (lines.size < 2) return emptyList()

        val header = splitSemicolonCsv(lines.first()).map { it.lowercase() }
        val nameIdx = header.indexOfFirst { it == "station" }.takeIf { it >= 0 } ?: 0
        val abbrIdx = header.indexOfFirst { it.startsWith("abbr") }.takeIf { it >= 0 } ?: 1
        val elevIdx = header.indexOfFirst { it.contains("height") || it.contains("elevation") }.takeIf { it >= 0 } ?: 6
        val latIdx = header.indexOfFirst { it == "latitude" }.takeIf { it >= 0 } ?: 10
        val lonIdx = header.indexOfFirst { it == "longitude" }.takeIf { it >= 0 } ?: 11

        val parsed = lines.drop(1).mapNotNull { line ->
            val cols = splitSemicolonCsv(line)
            val name = cols.getOrNull(nameIdx)?.takeIf { it.isNotBlank() } ?: return@mapNotNull null
            val abbr = cols.getOrNull(abbrIdx)?.takeIf { it.isNotBlank() } ?: return@mapNotNull null
            val elev = cols.getOrNull(elevIdx)?.replace(',', '.')?.toDoubleOrNull() ?: return@mapNotNull null
            val lat = cols.getOrNull(latIdx)?.replace(',', '.')?.toDoubleOrNull() ?: return@mapNotNull null
            val lon = cols.getOrNull(lonIdx)?.replace(',', '.')?.toDoubleOrNull() ?: return@mapNotNull null
            SwissStationMeta(abbr = abbr, name = name, lat = lat, lon = lon, elevationM = elev)
        }
        if (parsed.isNotEmpty()) {
            swissCatalogCache = parsed
        }
        return parsed
    }

    private fun loadSwissLiveTable(): Map<String, Map<String, String>> {
        val nowSec = System.currentTimeMillis() / 1000L
        swissCsvCache?.takeIf { nowSec - it.first < 300L }?.let { return it.second }

        val url = "https://data.geo.admin.ch/ch.meteoschweiz.messwerte-aktuell/VQHA80.csv"
        val body = executeGet(url, Charsets.UTF_8) ?: return emptyMap()
        val lines = body.lineSequence().filter { it.isNotBlank() }.toList()
        if (lines.size < 2) return emptyMap()

        val headers = lines.first().split(';').map { it.trim() }
        val map = HashMap<String, Map<String, String>>(lines.size)
        for (line in lines.drop(1)) {
            val cols = line.split(';')
            val abbr = cols.firstOrNull()?.trim()?.takeIf { it.isNotBlank() } ?: continue
            val row = HashMap<String, String>(headers.size)
            for (i in headers.indices) {
                cols.getOrNull(i)?.trim()?.let { row[headers[i]] = it }
            }
            map[abbr] = row
        }
        if (map.isNotEmpty()) {
            swissCsvCache = nowSec to map
        }
        return map
    }

    private fun loadAustrianCatalog(): List<AustrianStationMeta> {
        austrianCatalogCache?.let { return it }
        val url = "https://dataset.api.hub.geosphere.at/v1/station/current/tawes-v1-10min/metadata"
        val body = executeGet(url, Charsets.UTF_8) ?: return emptyList()
        val root = runCatching { json.parseToJsonElement(body).jsonObject }.getOrNull() ?: return emptyList()
        val stations = root["stations"]?.jsonArray ?: return emptyList()

        val parsed = stations.mapNotNull { el ->
            val obj = el.jsonObject
            val active = obj["is_active"]?.jsonPrimitive?.booleanOrNull ?: true
            if (!active) return@mapNotNull null
            val id = obj["id"]?.jsonPrimitive?.contentOrNull ?: return@mapNotNull null
            val name = obj["name"]?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() } ?: return@mapNotNull null
            val lat = obj["lat"]?.jsonPrimitive?.doubleOrNull ?: return@mapNotNull null
            val lon = obj["lon"]?.jsonPrimitive?.doubleOrNull ?: return@mapNotNull null
            val alt = obj["altitude"]?.jsonPrimitive?.doubleOrNull
            AustrianStationMeta(id = id, name = name, lat = lat, lon = lon, elevationM = alt)
        }
        if (parsed.isNotEmpty()) {
            austrianCatalogCache = parsed
        }
        return parsed
    }

    private fun readTawesValue(params: kotlinx.serialization.json.JsonObject, key: String): Double? {
        val arr = params[key]?.jsonObject?.get("data")?.jsonArray ?: return null
        return arr.firstOrNull()?.jsonPrimitive?.doubleOrNull
    }

    private fun parseSwissDouble(raw: String?): Double? {
        val s = raw?.trim() ?: return null
        if (s.isEmpty() || s == "-") return null
        return s.toDoubleOrNull()
    }

    private fun splitSemicolonCsv(line: String): List<String> {
        val out = mutableListOf<String>()
        val cur = StringBuilder()
        var inQuotes = false
        for (ch in line) {
            when {
                ch == '"' -> inQuotes = !inQuotes
                ch == ';' && !inQuotes -> {
                    out += cur.toString().trim()
                    cur.setLength(0)
                }
                else -> cur.append(ch)
            }
        }
        out += cur.toString().trim()
        return out
    }

    private fun executeGet(url: String, charset: Charset): String? {
        val req = Request.Builder()
            .url(url)
            .header("User-Agent", "MillibarAndroid/1.1 (personal-weather-app)")
            .build()
        return runCatching {
            httpClient.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) return@use null
                val bytes = resp.body?.bytes() ?: return@use null
                String(bytes, charset)
            }
        }.getOrNull()
    }
}
