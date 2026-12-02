package com.millibar.app.data.remote

import com.millibar.app.domain.CalibrationEngine
import com.millibar.app.domain.WeatherFusionEngine
import com.millibar.app.domain.model.LiveStationKind
import com.millibar.app.domain.model.LiveStationReading
import com.millibar.app.domain.model.OfficialAqStationReading
import com.millibar.app.domain.model.StationConstants
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.roundToInt

/**
 * Fetches live pan-European Airport METAR reports via NOAA/NWS AviationWeather.gov.
 * Enforces a strict <= 40.0 km radius so distant lowland airports (e.g. Bergamo 49 km from Piancogno)
 * are never displayed.
 */
class MetarClient(
    private val httpClient: OkHttpClient,
    private val json: Json,
) {
    suspend fun fetchNearbyMetars(
        lat: Double,
        lon: Double,
        maxDistanceKm: Double = StationConstants.MAX_STATION_DISTANCE_KM,
    ): List<LiveStationReading> = withContext(Dispatchers.IO) {
        val dLat = 0.42
        val dLon = (0.42 / cos(Math.toRadians(lat.coerceIn(-75.0, 75.0)))).coerceAtMost(1.0)
        val bbox = String.format(
            Locale.US,
            "%.3f,%.3f,%.3f,%.3f",
            lat - dLat,
            lon - dLon,
            lat + dLat,
            lon + dLon,
        )
        val url = "https://aviationweather.gov/api/data/metar".toHttpUrl().newBuilder()
            .addQueryParameter("bbox", bbox)
            .addQueryParameter("format", "json")
            .build()

        val req = Request.Builder()
            .url(url)
            .header("User-Agent", "MillibarAndroid/1.1 (personal-weather-app)")
            .build()

        val body = runCatching {
            httpClient.newCall(req).execute().use { resp ->
                if (resp.isSuccessful) resp.body?.string() else null
            }
        }.getOrNull() ?: return@withContext emptyList()

        val arr = runCatching { json.parseToJsonElement(body).jsonArray }.getOrNull()
            ?: return@withContext emptyList()

        val nowSec = System.currentTimeMillis() / 1000L

        arr.mapNotNull { el ->
            val o = el.jsonObject
            val icao = o["icaoId"]?.jsonPrimitive?.contentOrNull ?: return@mapNotNull null
            val stLat = o["lat"]?.jsonPrimitive?.doubleOrNull ?: return@mapNotNull null
            val stLon = o["lon"]?.jsonPrimitive?.doubleOrNull ?: return@mapNotNull null
            val distKm = CalibrationEngine.haversineKm(lat, lon, stLat, stLon)
            if (distKm > maxDistanceKm) return@mapNotNull null

            val obsTime = o["obsTime"]?.jsonPrimitive?.longOrNull ?: return@mapNotNull null
            if (abs(nowSec - obsTime) > 4 * 3600L) return@mapNotNull null
            val tempC = o["temp"]?.jsonPrimitive?.doubleOrNull
            val dewpC = o["dewp"]?.jsonPrimitive?.doubleOrNull
            val rhPct = if (tempC != null && dewpC != null) {
                WeatherFusionEngine.relativeHumidityFromTempDewPoint(tempC, dewpC)
            } else {
                null
            }
            // METAR wspd/wgst are in knots -> 1 kt = 1.852 km/h
            val wspdKmh = o["wspd"]?.jsonPrimitive?.doubleOrNull?.times(1.852)
            val wgstKmh = o["wgst"]?.jsonPrimitive?.doubleOrNull?.times(1.852)
            val wdirDeg = o["wdir"]?.jsonPrimitive?.doubleOrNull
            val pressureHpa = o["slp"]?.jsonPrimitive?.doubleOrNull
                ?: o["altim"]?.jsonPrimitive?.doubleOrNull

            val ceilingFt = o["clouds"]?.takeIf { it is JsonArray }
                ?.jsonArray?.mapNotNull { c ->
                    val co = c.jsonObject
                    val cover = co["cover"]?.jsonPrimitive?.contentOrNull ?: ""
                    if (cover == "BKN" || cover == "OVC" || cover == "OVX") {
                        co["base"]?.jsonPrimitive?.intOrNull
                    } else {
                        null
                    }
                }?.minOrNull()
            val ceilingM = ceilingFt?.let { (it * 0.3048).roundToInt() }

            val rawName = o["name"]?.jsonPrimitive?.contentOrNull?.substringBefore(",") ?: icao
            LiveStationReading(
                id = icao,
                name = "$rawName ($icao)",
                kind = LiveStationKind.AIRPORT_METAR,
                lat = stLat,
                lon = stLon,
                elevationM = o["elev"]?.jsonPrimitive?.doubleOrNull,
                distanceKm = distKm,
                observedAtEpochSec = obsTime,
                temperatureC = tempC,
                dewPointC = dewpC,
                relativeHumidityPct = rhPct,
                windSpeedKmh = wspdKmh,
                windDirectionDeg = wdirDeg,
                windGustKmh = wgstKmh,
                pressureMslHpa = pressureHpa,
                cloudCeilingM = ceilingM,
                flightCategory = o["fltCat"]?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() },
                wxSummary = o["wxString"]?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() },
            )
        }
            .sortedBy { it.distanceKm }
            .distinctBy { it.id }
            .take(3)
    }
}

/**
 * Queries outdoor citizen-science street sensors from Sensor.Community (formerly Luftdaten).
 */
class SensorCommunityClient(
    private val httpClient: OkHttpClient,
    private val json: Json,
) {
    private val tsFmt = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss")

    suspend fun fetchStreetCluster(lat: Double, lon: Double): LiveStationReading? =
        withContext(Dispatchers.IO) {
            val primary = queryRadius(lat, lon, radiusKm = 4)
            if (primary != null && primary.sensorCount >= 2) return@withContext primary
            queryRadius(lat, lon, radiusKm = 8) ?: primary
        }

    private fun queryRadius(lat: Double, lon: Double, radiusKm: Int): LiveStationReading? {
        val areaParam = String.format(Locale.US, "%.4f,%.4f,%d", lat, lon, radiusKm)
        val url = "https://data.sensor.community/airrohr/v1/filter/area=$areaParam"
        val req = Request.Builder()
            .url(url)
            .header("User-Agent", "MillibarAndroid/1.1 (personal-weather-app)")
            .build()

        val body = runCatching {
            httpClient.newCall(req).execute().use { resp ->
                if (resp.isSuccessful) resp.body?.string() else null
            }
        }.getOrNull() ?: return null

        val arr = runCatching { json.parseToJsonElement(body).jsonArray }.getOrNull() ?: return null
        val nowSec = System.currentTimeMillis() / 1000L

        val pm25Vals = mutableListOf<Double>()
        val pm10Vals = mutableListOf<Double>()
        val tempVals = mutableListOf<Double>()
        val rhVals = mutableListOf<Double>()
        val altVals = mutableListOf<Double>()
        val dists = mutableListOf<Double>()
        val locationIds = HashSet<Int>()
        var newestTs = 0L

        for (el in arr) {
            val o = el.jsonObject
            val loc = o["location"]?.jsonObject ?: continue
            val indoor = loc["indoor"]?.jsonPrimitive?.intOrNull ?: 0
            if (indoor != 0) continue

            val tsStr = o["timestamp"]?.jsonPrimitive?.contentOrNull
            val tsSec = tsStr?.let {
                runCatching { LocalDateTime.parse(it.take(19), tsFmt).toEpochSecond(ZoneOffset.UTC) }.getOrNull()
            } ?: nowSec
            if (abs(nowSec - tsSec) > 3600L) continue
            if (tsSec > newestTs) newestTs = tsSec

            val sLat = loc["latitude"]?.jsonPrimitive?.contentOrNull?.toDoubleOrNull()
            val sLon = loc["longitude"]?.jsonPrimitive?.contentOrNull?.toDoubleOrNull()
            if (sLat != null && sLon != null) {
                dists += CalibrationEngine.haversineKm(lat, lon, sLat, sLon)
            }
            loc["altitude"]?.jsonPrimitive?.contentOrNull?.toDoubleOrNull()?.let {
                if (it in -50.0..4000.0) altVals += it
            }
            loc["id"]?.jsonPrimitive?.intOrNull?.let { locationIds += it }

            val values = o["sensordatavalues"]?.jsonArray ?: continue
            for (v in values) {
                val vo = v.jsonObject
                val vType = vo["value_type"]?.jsonPrimitive?.contentOrNull ?: continue
                val num = vo["value"]?.jsonPrimitive?.contentOrNull?.toDoubleOrNull() ?: continue
                when (vType) {
                    "P2" -> if (num in 0.1..500.0) pm25Vals += num
                    "P1" -> if (num in 0.1..800.0) pm10Vals += num
                    "temperature" -> if (num in -35.0..52.0) tempVals += num
                    "humidity" -> if (num in 5.0..100.0) rhVals += num
                }
            }
        }

        val uniqueCount = locationIds.size.coerceAtLeast(maxOf(pm25Vals.size, tempVals.size))
        if (uniqueCount == 0 || (pm25Vals.isEmpty() && tempVals.isEmpty())) return null

        val medTemp = robustMedian(tempVals)
        val medRh = robustMedian(rhVals)
        val medPm25 = robustMedian(pm25Vals)
        val medPm10 = robustMedian(pm10Vals)
        val medDew = if (medTemp != null && medRh != null) {
            WeatherFusionEngine.dewPointFromTempRh(medTemp, medRh)
        } else {
            null
        }

        return LiveStationReading(
            id = "sc_${radiusKm}km",
            name = "Street Sensors ($uniqueCount within $radiusKm km)",
            kind = LiveStationKind.CITIZEN_CLUSTER,
            lat = lat,
            lon = lon,
            elevationM = robustMedian(altVals),
            distanceKm = dists.average().takeIf { !it.isNaN() } ?: (radiusKm / 2.0),
            observedAtEpochSec = if (newestTs > 0L) newestTs else nowSec,
            temperatureC = medTemp,
            dewPointC = medDew,
            relativeHumidityPct = medRh,
            pm25 = medPm25,
            pm10 = medPm10,
            sensorCount = uniqueCount,
            humidityHighForPm = (medRh ?: 0.0) > 75.0,
        )
    }

    private fun robustMedian(values: List<Double>): Double? {
        if (values.isEmpty()) return null
        val sorted = values.sorted()
        val trimmed = if (sorted.size >= 5) {
            val cut = (sorted.size * 0.2).toInt().coerceAtLeast(1)
            sorted.subList(cut, sorted.size - cut)
        } else {
            sorted
        }
        val mid = trimmed.size / 2
        return if (trimmed.size % 2 == 1) trimmed[mid] else (trimmed[mid - 1] + trimmed[mid]) / 2.0
    }
}

/**
 * Fetches reference-grade Official Regulatory Air Quality measurements (strictly <= 40 km):
 * - Germany: Federal Umweltbundesamt (UBA Air Data API v4 — luftdaten.umweltbundesamt.de)
 * - Italy: ARPA Lombardia Official NRT Air Quality (9xaz-9vbz & ykhg-b8rs)
 */
class OfficialAirQualityClient(
    private val httpClient: OkHttpClient,
    private val json: Json,
) {

    private data class UbaStationMeta(
        val numericId: String,
        val code: String,
        val name: String,
        val setting: String,
        val lat: Double,
        val lon: Double,
    )

    private data class LomAqStationMeta(
        val id: String,
        val name: String,
        val prov: String,
        val lat: Double,
        val lon: Double,
        val sensors: Map<String, String>, // sensorId -> pollutantKey
    )

    @Volatile
    private var ubaCatalog: List<UbaStationMeta>? = null

    @Volatile
    private var lomAqCatalog: List<LomAqStationMeta>? = null

    suspend fun fetchNearestOfficialAq(
        lat: Double,
        lon: Double,
        countryCode: String,
    ): OfficialAqStationReading? = withContext(Dispatchers.IO) {
        val cc = countryCode.uppercase()
        when {
            cc == "DE" || (lat in 47.2..55.1 && lon in 5.8..15.1) -> fetchGermanUbaNearest(lat, lon)
            cc == "IT" && lat in 44.5..46.7 && lon in 8.3..11.6 -> fetchLombardiaOfficialAq(lat, lon)
            else -> null
        }
    }

    private fun fetchGermanUbaNearest(lat: Double, lon: Double): OfficialAqStationReading? {
        val stations = ubaCatalog ?: loadUbaCatalog().also { if (it.isNotEmpty()) ubaCatalog = it }
        if (stations.isEmpty()) return null

        val nearby = stations
            .map { it to CalibrationEngine.haversineKm(lat, lon, it.lat, it.lon) }
            .filter { it.second <= StationConstants.MAX_STATION_DISTANCE_KM }
            .sortedWith(
                // Prefer urban/suburban background stations when within 15 km over curbside traffic probes
                compareBy<Pair<UbaStationMeta, Double>> {
                    if (it.second <= 15.0 && it.first.setting.contains("background", true)) 0 else 1
                }.thenBy { it.second },
            )
            .take(2)

        val nowSec = System.currentTimeMillis() / 1000L
        val today = LocalDate.now(CET_FIXED)
        val yesterday = today.minusDays(1)

        for ((meta, distKm) in nearby) {
            val url = "https://luftdaten.umweltbundesamt.de/api/air-data/v4/airquality/json".toHttpUrl().newBuilder()
                .addQueryParameter("date_from", yesterday.toString())
                .addQueryParameter("time_from", "1")
                .addQueryParameter("date_to", today.toString())
                .addQueryParameter("time_to", "24")
                .addQueryParameter("station", meta.numericId)
                .build()
            val body = executeGet(url.toString()) ?: continue
            val dataObj = runCatching {
                json.parseToJsonElement(body).jsonObject["data"]?.jsonObject?.get(meta.numericId)?.jsonObject
            }.getOrNull() ?: continue
            if (dataObj.isEmpty()) continue

            val latestKey = dataObj.keys.maxOrNull() ?: continue
            val row = dataObj[latestKey]?.jsonArray ?: continue
            val endStr = row.getOrNull(0)?.jsonPrimitive?.contentOrNull ?: latestKey
            val obsEpoch = parseUbaTimestampEpochSec(endStr) ?: continue
            if (abs(nowSec - obsEpoch) > MAX_OFFICIAL_AQ_AGE_SEC) continue

            var pm10: Double? = null
            var pm25: Double? = null
            var no2: Double? = null
            var o3: Double? = null
            var so2: Double? = null
            var coUg: Double? = null

            for (i in 3 until row.size) {
                val compArr = row[i] as? JsonArray ?: continue
                val compId = compArr.getOrNull(0)?.jsonPrimitive?.intOrNull ?: continue
                val value = compArr.getOrNull(1)?.jsonPrimitive?.doubleOrNull ?: continue
                when (compId) {
                    1 -> pm10 = value
                    9 -> pm25 = value
                    5 -> no2 = value
                    3 -> o3 = value
                    4 -> so2 = value
                    2 -> coUg = value * 1000.0 // UBA CO is in mg/m³ -> convert to µg/m³
                }
            }

            if (pm10 != null || pm25 != null || no2 != null || o3 != null) {
                return OfficialAqStationReading(
                    stationId = meta.code,
                    stationName = meta.name,
                    networkLabel = "UBA Germany",
                    settingLabel = meta.setting,
                    distanceKm = distKm,
                    observedAtEpochSec = obsEpoch,
                    pm25 = pm25,
                    pm10 = pm10,
                    no2 = no2,
                    ozone = o3,
                    so2 = so2,
                    coUgM3 = coUg,
                )
            }
        }
        return null
    }

    private fun loadUbaCatalog(): List<UbaStationMeta> {
        val body = executeGet("https://luftdaten.umweltbundesamt.de/api/air-data/v4/stations/json?use=airquality&lang=en")
            ?: return emptyList()
        val data = runCatching { json.parseToJsonElement(body).jsonObject["data"]?.jsonObject }.getOrNull()
            ?: return emptyList()

        return data.entries.mapNotNull { (numId, el) ->
            val arr = el as? JsonArray ?: return@mapNotNull null
            val activeTo = arr.getOrNull(6)?.jsonPrimitive?.contentOrNull
            if (!activeTo.isNullOrBlank() && activeTo != "null") return@mapNotNull null
            val lon = arr.getOrNull(7)?.jsonPrimitive?.contentOrNull?.toDoubleOrNull() ?: return@mapNotNull null
            val lat = arr.getOrNull(8)?.jsonPrimitive?.contentOrNull?.toDoubleOrNull() ?: return@mapNotNull null
            val code = arr.getOrNull(1)?.jsonPrimitive?.contentOrNull ?: numId
            val name = arr.getOrNull(2)?.jsonPrimitive?.contentOrNull ?: code
            val settingArea = arr.getOrNull(15)?.jsonPrimitive?.contentOrNull ?: ""
            val settingType = arr.getOrNull(16)?.jsonPrimitive?.contentOrNull ?: ""
            UbaStationMeta(
                numericId = numId,
                code = code,
                name = name,
                setting = listOf(settingArea, settingType).filter { it.isNotBlank() }.joinToString(" "),
                lat = lat,
                lon = lon,
            )
        }
    }

    private fun fetchLombardiaOfficialAq(lat: Double, lon: Double): OfficialAqStationReading? {
        val catalog = lomAqCatalog ?: loadLombardiaAqCatalog().also { if (it.isNotEmpty()) lomAqCatalog = it }
        val candidates = catalog
            .map { it to CalibrationEngine.haversineKm(lat, lon, it.lat, it.lon) }
            .filter { it.second <= StationConstants.MAX_STATION_DISTANCE_KM }
            .sortedBy { it.second }
            .take(3)
        if (candidates.isEmpty()) return null

        val nowSec = System.currentTimeMillis() / 1000L
        val allSensorIds = candidates.flatMap { it.first.sensors.keys }.distinct()
        // ARPA Lombardia labels all its data UTC+1 all year (dev app, measured), not Italian local time.
        val sinceIso = LocalDateTime.now(java.time.ZoneOffset.ofHours(1)).minusHours(8)
            .format(DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm:ss"))
        val inClause = allSensorIds.joinToString(",") { "'$it'" }
        val url = "https://www.dati.lombardia.it/resource/ykhg-b8rs.json".toHttpUrl().newBuilder()
            .addQueryParameter("\$where", "idsensore in($inClause) AND data >= '$sinceIso'")
            .addQueryParameter("\$order", "data DESC")
            .addQueryParameter("\$limit", "600")
            .build()

        val body = executeGet(url.toString()) ?: return null
        val arr = runCatching { json.parseToJsonElement(body).jsonArray }.getOrNull() ?: return null

        val newestBySensor = HashMap<String, Pair<Long, Double>>()
        for (el in arr) {
            val o = el.jsonObject
            val sid = o["idsensore"]?.jsonPrimitive?.contentOrNull ?: continue
            if (newestBySensor.containsKey(sid)) continue
            val v = o["valore"]?.jsonPrimitive?.contentOrNull?.toDoubleOrNull() ?: continue
            if (v < 0.0) continue
            val dStr = o["data"]?.jsonPrimitive?.contentOrNull ?: continue
            val ts = runCatching {
                LocalDateTime.parse(dStr.take(19)).toEpochSecond(java.time.ZoneOffset.ofHours(1))
            }.getOrNull() ?: continue
            if (abs(nowSec - ts) <= MAX_OFFICIAL_AQ_AGE_SEC) {
                newestBySensor[sid] = ts to v
            }
        }

        for ((st, distKm) in candidates) {
            var pm25: Double? = null
            var pm10: Double? = null
            var no2: Double? = null
            var o3: Double? = null
            var so2: Double? = null
            var coUg: Double? = null
            var latestTs = 0L

            st.sensors.forEach { (sid, kind) ->
                val pair = newestBySensor[sid] ?: return@forEach
                if (pair.first > latestTs) latestTs = pair.first
                when (kind) {
                    "PM25" -> pm25 = pair.second
                    "PM10" -> pm10 = pair.second
                    "NO2" -> no2 = pair.second
                    "O3" -> o3 = pair.second
                    "SO2" -> so2 = pair.second
                    "CO" -> coUg = pair.second * 1000.0 // mg/m³ -> µg/m³
                }
            }
            if ((pm25 != null || pm10 != null || no2 != null || o3 != null) && latestTs > 0L) {
                return OfficialAqStationReading(
                    stationId = "ARPA_LO_${st.id}",
                    stationName = "${st.name} (${st.prov})",
                    networkLabel = "ARPA Lombardia Official",
                    settingLabel = "regulatory",
                    distanceKm = distKm,
                    observedAtEpochSec = latestTs,
                    pm25 = pm25,
                    pm10 = pm10,
                    no2 = no2,
                    ozone = o3,
                    so2 = so2,
                    coUgM3 = coUg,
                )
            }
        }
        return null
    }

    private fun loadLombardiaAqCatalog(): List<LomAqStationMeta> {
        val body = executeGet("https://www.dati.lombardia.it/resource/9xaz-9vbz.json?\$limit=4000")
            ?: return emptyList()
        val arr = runCatching { json.parseToJsonElement(body).jsonArray }.getOrNull() ?: return emptyList()

        val grouped = LinkedHashMap<String, Pair<LomAqStationMeta, MutableMap<String, String>>>()
        for (el in arr) {
            val o = el.jsonObject
            val stId = o["idstazione"]?.jsonPrimitive?.contentOrNull ?: continue
            val sensId = o["idsensore"]?.jsonPrimitive?.contentOrNull ?: continue
            val tipo = o["nometiposensore"]?.jsonPrimitive?.contentOrNull ?: continue
            val lat = o["lat"]?.jsonPrimitive?.contentOrNull?.toDoubleOrNull() ?: continue
            val lon = o["lng"]?.jsonPrimitive?.contentOrNull?.toDoubleOrNull() ?: continue
            val name = o["nomestazione"]?.jsonPrimitive?.contentOrNull ?: stId
            val prov = o["provincia"]?.jsonPrimitive?.contentOrNull ?: "LO"

            val key = when {
                tipo.contains("PM2.5", true) || tipo.contains("Particelle sospese PM2.5", true) -> "PM25"
                tipo.contains("PM10", true) -> "PM10"
                tipo.contains("Biossido di Azoto", true) -> "NO2"
                tipo.contains("Ozono", true) -> "O3"
                tipo.contains("Biossido di Zolfo", true) -> "SO2"
                tipo.contains("Monossido di Carbonio", true) -> "CO"
                else -> continue
            }

            val entry = grouped.getOrPut(stId) {
                LomAqStationMeta(stId, name, prov, lat, lon, emptyMap()) to HashMap()
            }
            entry.second[sensId] = key
        }
        return grouped.values.map { (meta, map) -> meta.copy(sensors = map) }
    }

    private fun executeGet(url: String): String? {
        val req = Request.Builder()
            .url(url)
            .header("User-Agent", "MillibarAndroid/1.2 (personal-weather-app)")
            .build()
        return runCatching {
            httpClient.newCall(req).execute().use { resp ->
                if (resp.isSuccessful) resp.body?.string() else null
            }
        }.getOrNull()
    }

    companion object {
        private val CET_FIXED = ZoneOffset.ofHours(1) // UBA v4 JSON returns timestamps in CET (UTC+1)
        private val UBA_DT_FMT = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss")
        private const val MAX_OFFICIAL_AQ_AGE_SEC = 6 * 3600L

        /**
         * Parses UBA v4 CET timestamps, including end-of-day `"YYYY-MM-DD 24:00:00"` rows.
         */
        fun parseUbaTimestampEpochSec(raw: String?): Long? {
            val trimmed = raw?.trim()?.take(19) ?: return null
            if (trimmed.length < 19) return null
            if (trimmed.endsWith("24:00:00")) {
                return runCatching {
                    LocalDate.parse(trimmed.take(10))
                        .plusDays(1)
                        .atStartOfDay()
                        .toEpochSecond(CET_FIXED)
                }.getOrNull()
            }
            return runCatching {
                LocalDateTime.parse(trimmed, UBA_DT_FMT).toEpochSecond(CET_FIXED)
            }.getOrNull()
        }
    }
}
