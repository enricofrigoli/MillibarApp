package com.millibar.app.data.remote

import com.millibar.app.domain.CalibrationEngine
import com.millibar.app.domain.WeatherFusionEngine
import com.millibar.app.domain.model.ArpaStationInfo
import com.millibar.app.domain.model.GroundTruthSourceType
import com.millibar.app.domain.model.LiveStationKind
import com.millibar.app.domain.model.LiveStationReading
import com.millibar.app.domain.model.RawHourlyPoint
import com.millibar.app.domain.model.StationConstants
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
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
import java.time.OffsetDateTime
import java.time.ZoneId
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.util.concurrent.ConcurrentHashMap

/**
 * Credential-free Italian regional ARPA ground-truth & live station client covering 7 regions:
 * 1. ARPA Lombardia (dati.lombardia.it Socrata — batched multi-station queries + snow depth)
 * 2. Meteo Alto Adige / Südtirol (mobility.api.opendatahub.com)
 * 3. MeteoTrentino (dati.meteotrentino.it XML)
 * 4. Meteo 3R Consortium — 674 stations across ARPA Piemonte, ARPA Liguria & Regione Valle d'Aosta
 *    (staticm3r.arpa.piemonte.it JSON)
 * 5. ARPAV Veneto (arpa.veneto.it Ultime48ore.xml — Veneto & Dolomites)
 *
 * Enforces a strict <= 40.0 km radius so distant stations are never displayed.
 */
class ItalianArpaClient(
    private val httpClient: OkHttpClient,
    private val json: Json,
) {
    private val romeZone = ZoneId.of("Europe/Rome")

    /**
     * ARPA Lombardia's open data are labelled UTC+1 all year, not Italian local time: the dev app measured it (radiation at
     * Montichiari matched the sun best at 60 min, 0.977 against 0.930 at 120 min, May to September). Read as local time,
     * every summer reading was placed an hour early.
     */
    private val lombardiaOffset = ZoneOffset.ofHours(1)
    private val iso88591 = Charset.forName("ISO-8859-1")

    private val catalogCache = ConcurrentHashMap<GroundTruthSourceType, List<ArpaStationInfo>>()

    @Volatile
    private var arpavSeriesCache: Map<String, List<ArpavPoint>> = emptyMap()

    @Volatile
    private var arpavFetchedAtSec: Long = 0L

    /**
     * Discovers live Italian regional ARPA stations within [maxDistanceKm] (default 40 km),
     * querying only the regional catalogs whose geographic bounding boxes overlap (lat, lon).
     */
    /** The id this station's live readings carry (and the station archive and checks use). */
    fun readingIdOf(st: ArpaStationInfo): String = when (st.network) {
        GroundTruthSourceType.ARPA_LOMBARDIA -> "arpa_lom_${st.stationId}"
        GroundTruthSourceType.ARPA_METEO3R -> "m3r_${st.stationId}"
        GroundTruthSourceType.ARPA_VENETO -> "arpav_${st.stationId}"
        else -> "arpa_${st.network.name}_${st.stationId}"
    }

    suspend fun discoverNearbyStations(
        lat: Double,
        lon: Double,
        maxDistanceKm: Double = StationConstants.MAX_STATION_DISTANCE_KM,
    ): List<ArpaStationInfo> = withContext(Dispatchers.IO) {
        val relevantNetworks = buildList {
            if (lat in 44.3..46.9 && lon in 8.1..11.8) add(GroundTruthSourceType.ARPA_LOMBARDIA)
            if (lat in 45.9..47.4 && lon in 10.0..12.8) add(GroundTruthSourceType.ARPA_ALTO_ADIGE)
            if (lat in 45.4..46.8 && lon in 10.1..12.3) add(GroundTruthSourceType.ARPA_TRENTINO)
            if (lat in 43.4..46.7 && lon in 6.4..10.6) add(GroundTruthSourceType.ARPA_METEO3R)
            if (lat in 44.5..46.9 && lon in 10.3..13.5) add(GroundTruthSourceType.ARPA_VENETO)
        }
        if (relevantNetworks.isEmpty()) return@withContext emptyList()

        val all = coroutineScope {
            relevantNetworks.map { net ->
                async { loadNetworkCatalog(net) }
            }.flatMap { it.await() }
        }

        all.map { st ->
            st.copy(distanceKm = CalibrationEngine.haversineKm(lat, lon, st.lat, st.lon))
        }
            .filter { it.distanceKm <= maxDistanceKm }
            .sortedBy { it.distanceKm }
            .take(40)
    }

    /**
     * Fetches hourly ground-truth observations over the last 48-72 hours for self-calibration.
     */
    suspend fun fetchStationObservations(station: ArpaStationInfo): List<RawHourlyPoint> =
        withContext(Dispatchers.IO) {
            when (station.network) {
                GroundTruthSourceType.ARPA_LOMBARDIA -> fetchLombardiaObservations(station)
                GroundTruthSourceType.ARPA_ALTO_ADIGE -> fetchAltoAdigeObservations(station)
                GroundTruthSourceType.ARPA_TRENTINO -> fetchTrentinoObservations(station)
                GroundTruthSourceType.ARPA_METEO3R -> fetchMeteo3RObservations(station)
                GroundTruthSourceType.ARPA_VENETO -> fetchVenetoObservations(station)
                else -> emptyList()
            }
        }

    /**
     * Pulls the freshest live readings from up to 3 nearby regional ARPA stations strictly <= 40 km.
     * Batches ARPA Lombardia sensor queries into a single HTTP request so Alpine valley stations
     * (e.g. Bienno Piazze / Gianico / Lozio near Piancogno) resolve reliably even when individual
     * hydrological stations transmit on 6-hour cellular schedules.
     */
    suspend fun fetchLiveNearbyReadings(
        lat: Double,
        lon: Double,
        pinnedStation: ArpaStationInfo? = null,
    ): List<LiveStationReading> = withContext(Dispatchers.IO) {
        val candidates = buildList {
            if (pinnedStation != null) {
                val d = CalibrationEngine.haversineKm(lat, lon, pinnedStation.lat, pinnedStation.lon)
                if (d <= StationConstants.MAX_STATION_DISTANCE_KM) {
                    add(pinnedStation.copy(distanceKm = d))
                }
            }
            addAll(discoverNearbyStations(lat, lon, maxDistanceKm = StationConstants.MAX_STATION_DISTANCE_KM).take(6))
        }.distinctBy { "${it.network}_${it.stationId}" }.take(6)

        if (candidates.isEmpty()) return@withContext emptyList()
        val nowSec = System.currentTimeMillis() / 1000L

        val lombardiaCandidates = candidates.filter { it.network == GroundTruthSourceType.ARPA_LOMBARDIA }
        val otherCandidates = candidates.filter { it.network != GroundTruthSourceType.ARPA_LOMBARDIA }.take(4)

        val readings = coroutineScope {
            val lomDef = async {
                if (lombardiaCandidates.isNotEmpty()) {
                    runCatching { fetchLombardiaLiveBatch(lombardiaCandidates, nowSec) }.getOrDefault(emptyList())
                } else {
                    emptyList()
                }
            }
            val otherDefs = otherCandidates.map { st ->
                async { runCatching { fetchSingleStationLiveReading(st, nowSec) }.getOrNull() }
            }
            lomDef.await() + otherDefs.mapNotNull { it.await() }
        }

        // Prefer stations with readings < 3h old, then sort by proximity, cap at 3 stations <= 40 km
        readings
            .filter { it.distanceKm <= StationConstants.MAX_STATION_DISTANCE_KM }
            .sortedWith(
                compareBy<LiveStationReading> { (nowSec - it.observedAtEpochSec) > 3 * 3600L }
                    .thenBy { it.distanceKm },
            )
            .take(3)
    }

    private suspend fun fetchSingleStationLiveReading(
        st: ArpaStationInfo,
        nowSec: Long,
    ): LiveStationReading? {
        if (st.network == GroundTruthSourceType.ARPA_METEO3R) {
            return fetchMeteo3RLiveReading(st, nowSec)
        }
        if (st.network == GroundTruthSourceType.ARPA_VENETO) {
            return fetchVenetoLiveReading(st, nowSec)
        }
        val obs = fetchStationObservations(st)
        val recent = obs.lastOrNull { it.temperature2m != null && (nowSec - it.epochHour) <= 6 * 3600L }
            ?: return null
        return LiveStationReading(
            id = "arpa_${st.network.name}_${st.stationId}",
            name = "${st.name} (${st.province})",
            kind = LiveStationKind.ITALIAN_ARPA,
            lat = st.lat,
            lon = st.lon,
            elevationM = st.elevationM,
            distanceKm = st.distanceKm,
            observedAtEpochSec = recent.epochHour,
            temperatureC = recent.temperature2m,
            dewPointC = recent.dewPoint2m,
            relativeHumidityPct = recent.relativeHumidity2m,
            windSpeedKmh = recent.windSpeed10mKmh,
            windDirectionDeg = recent.windDirection10mDeg,
            windGustKmh = recent.windGusts10mKmh,
            snowDepthCm = recent.snowDepthCm,
        )
    }

    private fun loadNetworkCatalog(network: GroundTruthSourceType): List<ArpaStationInfo> {
        if (network == GroundTruthSourceType.ARPA_VENETO) {
            return ensureVenetoLoaded()
        }
        catalogCache[network]?.let { return it }
        val loaded = runCatching {
            when (network) {
                GroundTruthSourceType.ARPA_LOMBARDIA -> fetchLombardiaCatalog()
                GroundTruthSourceType.ARPA_ALTO_ADIGE -> fetchAltoAdigeCatalog()
                GroundTruthSourceType.ARPA_TRENTINO -> fetchTrentinoCatalog()
                GroundTruthSourceType.ARPA_METEO3R -> fetchMeteo3RCatalog()
                else -> emptyList()
            }
        }.getOrDefault(emptyList())
        if (loaded.isNotEmpty()) {
            catalogCache[network] = loaded
        }
        return loaded
    }

    // --- 1. ARPA LOMBARDIA (Batched Socrata + Snow Depth) ---

    private fun fetchLombardiaCatalog(): List<ArpaStationInfo> {
        val url = "https://www.dati.lombardia.it/resource/nf78-nj6b.json".toHttpUrl().newBuilder()
            .addQueryParameter("\$where", "storico='N'")
            .addQueryParameter("\$limit", "5000")
            .build()
        val body = executeGet(url.toString()) ?: return emptyList()
        val arr = runCatching { json.parseToJsonElement(body).jsonArray }.getOrNull() ?: return emptyList()

        data class MutableStation(
            val id: String,
            val name: String,
            val province: String,
            val lat: Double,
            val lon: Double,
            val elev: Double,
            var tempSensor: String? = null,
            var precipSensor: String? = null,
            var windSensor: String? = null,
            var rhSensor: String? = null,
            var snowSensor: String? = null,
        )

        val byId = LinkedHashMap<String, MutableStation>()
        for (el in arr) {
            val o = el.jsonObject
            val sid = o["idstazione"]?.jsonPrimitive?.contentOrNull ?: continue
            val sensorId = o["idsensore"]?.jsonPrimitive?.contentOrNull ?: continue
            val tipo = o["tipologia"]?.jsonPrimitive?.contentOrNull ?: continue
            val lat = o["lat"]?.jsonPrimitive?.contentOrNull?.toDoubleOrNull() ?: continue
            val lon = o["lng"]?.jsonPrimitive?.contentOrNull?.toDoubleOrNull() ?: continue
            val elev = o["quota"]?.jsonPrimitive?.contentOrNull?.toDoubleOrNull() ?: 0.0
            val name = o["nomestazione"]?.jsonPrimitive?.contentOrNull ?: "ARPA #$sid"
            val prov = o["provincia"]?.jsonPrimitive?.contentOrNull ?: "LO"

            val st = byId.getOrPut(sid) { MutableStation(sid, name, prov, lat, lon, elev) }
            when {
                tipo.equals("Temperatura", ignoreCase = true) -> st.tempSensor = sensorId
                tipo.contains("Precipitazione", ignoreCase = true) -> st.precipSensor = sensorId
                tipo.contains("Velocità Vento", ignoreCase = true) ||
                    tipo.contains("Velocita Vento", ignoreCase = true) -> st.windSensor = sensorId
                tipo.contains("Umidità", ignoreCase = true) ||
                    tipo.contains("Umidita", ignoreCase = true) -> st.rhSensor = sensorId
                tipo.contains("Altezza Neve", ignoreCase = true) -> st.snowSensor = sensorId
            }
        }

        return byId.values
            .filter { it.tempSensor != null }
            .map {
                ArpaStationInfo(
                    network = GroundTruthSourceType.ARPA_LOMBARDIA,
                    stationId = it.id,
                    name = it.name,
                    province = it.province,
                    lat = it.lat,
                    lon = it.lon,
                    elevationM = it.elev,
                    tempSensorId = it.tempSensor,
                    precipSensorId = it.precipSensor,
                    windSensorId = it.windSensor,
                    humiditySensorId = it.rhSensor,
                    snowSensorId = it.snowSensor,
                )
            }
    }

    private fun fetchLombardiaLiveBatch(
        stations: List<ArpaStationInfo>,
        nowSec: Long,
    ): List<LiveStationReading> {
        val allSensorIds = stations.flatMap {
            listOfNotNull(it.tempSensorId, it.humiditySensorId, it.windSensorId, it.snowSensorId)
        }.distinct()
        if (allSensorIds.isEmpty()) return emptyList()

        val sinceIso = LocalDateTime.now(lombardiaOffset).minusHours(8)
            .format(DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm:ss"))
        val inClause = allSensorIds.joinToString(",") { "'$it'" }
        val url = "https://www.dati.lombardia.it/resource/647i-nhxk.json".toHttpUrl().newBuilder()
            .addQueryParameter("\$where", "idsensore in($inClause) AND data >= '$sinceIso'")
            .addQueryParameter("\$order", "data DESC")
            .addQueryParameter("\$limit", "2500")
            .build()

        val body = executeGet(url.toString()) ?: return emptyList()
        val arr = runCatching { json.parseToJsonElement(body).jsonArray }.getOrNull() ?: return emptyList()

        // Keep newest valid (epochSec, value) per sensorId
        val newestBySensor = HashMap<String, Pair<Long, Double>>()
        for (el in arr) {
            val o = el.jsonObject
            val sid = o["idsensore"]?.jsonPrimitive?.contentOrNull ?: continue
            if (newestBySensor.containsKey(sid)) continue
            val valNum = o["valore"]?.jsonPrimitive?.contentOrNull?.toDoubleOrNull() ?: continue
            if (valNum <= -900.0) continue
            val dateStr = o["data"]?.jsonPrimitive?.contentOrNull ?: continue
            val epochSec = runCatching {
                LocalDateTime.parse(dateStr.take(19)).toEpochSecond(lombardiaOffset)
            }.getOrNull() ?: continue
            if ((nowSec - epochSec) <= 8 * 3600L) {
                newestBySensor[sid] = epochSec to valNum
            }
        }

        return stations.mapNotNull { st ->
            val tempPair = st.tempSensorId?.let { newestBySensor[it] } ?: return@mapNotNull null
            val rhVal = st.humiditySensorId?.let { newestBySensor[it]?.second }?.coerceIn(1.0, 100.0)
            val windValKmh = st.windSensorId?.let { newestBySensor[it]?.second }?.times(3.6)
            val snowCm = st.snowSensorId?.let { newestBySensor[it]?.second }?.takeIf { it in 0.0..600.0 }
            val td = if (rhVal != null) {
                WeatherFusionEngine.dewPointFromTempRh(tempPair.second, rhVal)
            } else {
                null
            }
            LiveStationReading(
                id = "arpa_lom_${st.stationId}",
                name = "${st.name} (${st.province})",
                kind = LiveStationKind.ITALIAN_ARPA,
                lat = st.lat,
                lon = st.lon,
                elevationM = st.elevationM,
                distanceKm = st.distanceKm,
                observedAtEpochSec = tempPair.first,
                temperatureC = tempPair.second,
                dewPointC = td,
                relativeHumidityPct = rhVal,
                windSpeedKmh = windValKmh,
                snowDepthCm = snowCm,
            )
        }
    }

    private fun fetchLombardiaObservations(station: ArpaStationInfo): List<RawHourlyPoint> {
        val sensorIds = listOfNotNull(
            station.tempSensorId,
            station.precipSensorId,
            station.windSensorId,
            station.humiditySensorId,
            station.snowSensorId,
        )
        if (sensorIds.isEmpty()) return emptyList()

        val sinceIso = LocalDateTime.now(lombardiaOffset).minusHours(72)
            .format(DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm:ss"))
        val inClause = sensorIds.joinToString(",") { "'$it'" }
        val url = "https://www.dati.lombardia.it/resource/647i-nhxk.json".toHttpUrl().newBuilder()
            .addQueryParameter("\$where", "idsensore in($inClause) AND data >= '$sinceIso'")
            .addQueryParameter("\$order", "data ASC")
            .addQueryParameter("\$limit", "5000")
            .build()

        val body = executeGet(url.toString()) ?: return emptyList()
        val arr = runCatching { json.parseToJsonElement(body).jsonArray }.getOrNull() ?: return emptyList()

        val tempBuckets = HashMap<Long, MutableList<Double>>()
        val precipBuckets = HashMap<Long, Double>()
        val windBuckets = HashMap<Long, MutableList<Double>>()
        val rhBuckets = HashMap<Long, MutableList<Double>>()
        val snowBuckets = HashMap<Long, MutableList<Double>>()

        for (el in arr) {
            val o = el.jsonObject
            val sid = o["idsensore"]?.jsonPrimitive?.contentOrNull ?: continue
            val valNum = o["valore"]?.jsonPrimitive?.contentOrNull?.toDoubleOrNull() ?: continue
            if (valNum <= -900.0) continue
            val dateStr = o["data"]?.jsonPrimitive?.contentOrNull ?: continue
            val epochSec = runCatching {
                LocalDateTime.parse(dateStr.take(19)).toEpochSecond(lombardiaOffset)
            }.getOrNull() ?: continue
            val hour = (epochSec / 3600L) * 3600L

            when (sid) {
                station.tempSensorId -> tempBuckets.getOrPut(hour) { mutableListOf() }.add(valNum)
                station.precipSensorId -> precipBuckets[hour] = (precipBuckets[hour] ?: 0.0) + valNum.coerceAtLeast(0.0)
                station.windSensorId -> windBuckets.getOrPut(hour) { mutableListOf() }.add(valNum * 3.6)
                station.humiditySensorId -> rhBuckets.getOrPut(hour) { mutableListOf() }.add(valNum.coerceIn(1.0, 100.0))
                station.snowSensorId -> if (valNum >= 0.0) snowBuckets.getOrPut(hour) { mutableListOf() }.add(valNum)
            }
        }

        val hours = (tempBuckets.keys + precipBuckets.keys + windBuckets.keys).sorted()
        return hours.map { h ->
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
                snowDepthCm = snowBuckets[h]?.average(),
            )
        }
    }

    // --- 2. METEO ALTO ADIGE / BOLZANO (OpenDataHub) ---

    private fun fetchAltoAdigeCatalog(): List<ArpaStationInfo> {
        val url = "https://mobility.api.opendatahub.com/v2/flat/MeteoStation?where=sactive.eq.true&limit=300"
        val body = executeGet(url) ?: return emptyList()
        val root = runCatching { json.parseToJsonElement(body).jsonObject }.getOrNull() ?: return emptyList()
        val data = root["data"]?.jsonArray ?: return emptyList()

        return data.mapNotNull { el ->
            val o = el.jsonObject
            val code = o["scode"]?.jsonPrimitive?.contentOrNull ?: return@mapNotNull null
            val name = o["sname"]?.jsonPrimitive?.contentOrNull ?: code
            val coord = o["scoordinate"]?.jsonObject ?: return@mapNotNull null
            val lon = coord["x"]?.jsonPrimitive?.doubleOrNull ?: return@mapNotNull null
            val lat = coord["y"]?.jsonPrimitive?.doubleOrNull ?: return@mapNotNull null
            val elev = o["smetadata"]?.jsonObject?.get("altitude")?.jsonPrimitive?.doubleOrNull ?: 0.0
            ArpaStationInfo(
                network = GroundTruthSourceType.ARPA_ALTO_ADIGE,
                stationId = code,
                name = name,
                province = "BZ",
                lat = lat,
                lon = lon,
                elevationM = elev,
            )
        }
    }

    private fun fetchAltoAdigeObservations(station: ArpaStationInfo): List<RawHourlyPoint> {
        val now = Instant.now()
        val from = now.minusSeconds(72 * 3600L)
        val fmt = DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm:ss'Z'").withZone(ZoneOffset.UTC)
        val url = "https://mobility.api.opendatahub.com/v2/flat/MeteoStation/" +
            "air-temperature,precipitation,wind-speed,air-humidity/" +
            "${fmt.format(from)}/${fmt.format(now)}?where=scode.eq.${station.stationId}&limit=4500"

        val body = executeGet(url) ?: return emptyList()
        val root = runCatching { json.parseToJsonElement(body).jsonObject }.getOrNull() ?: return emptyList()
        val data = root["data"]?.jsonArray ?: return emptyList()

        val tempBuckets = HashMap<Long, MutableList<Double>>()
        val precipBuckets = HashMap<Long, Double>()
        val windBuckets = HashMap<Long, MutableList<Double>>()
        val rhBuckets = HashMap<Long, MutableList<Double>>()

        for (el in data) {
            val o = el.jsonObject
            val tname = o["tname"]?.jsonPrimitive?.contentOrNull ?: continue
            val mval = o["mvalue"]?.jsonPrimitive?.doubleOrNull ?: continue
            val tsStr = o["mvalidtime"]?.jsonPrimitive?.contentOrNull ?: continue
            val epochSec = parseOpenDataHubTimestamp(tsStr) ?: continue
            val hour = (epochSec / 3600L) * 3600L

            when (tname) {
                "air-temperature" -> tempBuckets.getOrPut(hour) { mutableListOf() }.add(mval)
                "precipitation" -> precipBuckets[hour] = (precipBuckets[hour] ?: 0.0) + mval.coerceAtLeast(0.0)
                "wind-speed" -> windBuckets.getOrPut(hour) { mutableListOf() }.add(mval * 3.6)
                "air-humidity" -> rhBuckets.getOrPut(hour) { mutableListOf() }.add(mval.coerceIn(1.0, 100.0))
            }
        }

        val hours = (tempBuckets.keys + precipBuckets.keys + windBuckets.keys).sorted()
        return hours.map { h ->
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
            )
        }
    }

    // --- 3. METEOTRENTINO ---

    private fun fetchTrentinoCatalog(): List<ArpaStationInfo> {
        val body = executeGet("https://dati.meteotrentino.it/service.asmx/listaStazioni") ?: return emptyList()
        val blockRegex = Regex("<anagrafica>(.*?)</anagrafica>", RegexOption.DOT_MATCHES_ALL)
        return blockRegex.findAll(body).mapNotNull { match ->
            val xml = match.groupValues[1]
            val code = xmlTag(xml, "codice") ?: return@mapNotNull null
            val name = xmlTag(xml, "nomebreve") ?: xmlTag(xml, "nome") ?: code
            val lat = xmlTag(xml, "latitudine")?.toDoubleOrNull() ?: return@mapNotNull null
            val lon = xmlTag(xml, "longitudine")?.toDoubleOrNull() ?: return@mapNotNull null
            val elev = xmlTag(xml, "quota")?.toDoubleOrNull() ?: 0.0
            ArpaStationInfo(
                network = GroundTruthSourceType.ARPA_TRENTINO,
                stationId = code,
                name = name,
                province = "TN",
                lat = lat,
                lon = lon,
                elevationM = elev,
            )
        }.toList()
    }

    private fun fetchTrentinoObservations(station: ArpaStationInfo): List<RawHourlyPoint> {
        val body = executeGet(
            "https://dati.meteotrentino.it/service.asmx/ultimiDatiStazione?codice=${station.stationId}",
        ) ?: return emptyList()

        val tempBuckets = HashMap<Long, MutableList<Double>>()
        val precipBuckets = HashMap<Long, Double>()
        val windBuckets = HashMap<Long, MutableList<Double>>()

        parseTrentinoSeries(body, "temperatura_aria", "temperatura") { hour, v ->
            tempBuckets.getOrPut(hour) { mutableListOf() }.add(v)
        }
        parseTrentinoSeries(body, "precipitazione", "pioggia") { hour, v ->
            precipBuckets[hour] = (precipBuckets[hour] ?: 0.0) + v.coerceAtLeast(0.0)
        }
        parseTrentinoSeries(body, "vento_al_suolo", "v") { hour, v ->
            windBuckets.getOrPut(hour) { mutableListOf() }.add(v * 3.6)
        }

        val hours = (tempBuckets.keys + precipBuckets.keys + windBuckets.keys).sorted()
        return hours.map { h ->
            RawHourlyPoint(
                epochHour = h,
                temperature2m = tempBuckets[h]?.average(),
                precipitationMm = precipBuckets[h],
                windSpeed10mKmh = windBuckets[h]?.average(),
            )
        }
    }

    private fun parseTrentinoSeries(
        xml: String,
        itemTag: String,
        valueTag: String,
        onPoint: (Long, Double) -> Unit,
    ) {
        val regex = Regex("<$itemTag\\b[^>]*>(.*?)</$itemTag>", RegexOption.DOT_MATCHES_ALL)
        for (m in regex.findAll(xml)) {
            val block = m.groupValues[1]
            val dateStr = xmlTag(block, "data") ?: continue
            val value = xmlTag(block, valueTag)?.toDoubleOrNull() ?: continue
            val epochSec = runCatching {
                OffsetDateTime.parse(dateStr).toEpochSecond()
            }.recoverCatching {
                LocalDateTime.parse(dateStr.take(19)).atZone(romeZone).toEpochSecond()
            }.getOrNull() ?: continue
            onPoint((epochSec / 3600L) * 3600L, value)
        }
    }

    // --- 4. METEO 3R (674 Official Stations: ARPA Piemonte + ARPA Liguria + Valle d'Aosta) ---

    private fun fetchMeteo3RCatalog(): List<ArpaStationInfo> {
        val body = executeGet("https://staticm3r.arpa.piemonte.it/meteo3r_production/misure/misureAnagrafica.json")
            ?: return emptyList()
        val arr = runCatching { json.parseToJsonElement(body).jsonArray }.getOrNull() ?: return emptyList()
        return arr.mapNotNull { el ->
            val o = el.jsonObject
            val tipo = o["TIPO"]?.jsonPrimitive?.contentOrNull ?: ""
            // Only keep stations equipped with an air thermometer ("T" in TIPO)
            if (!tipo.contains("T", ignoreCase = true)) return@mapNotNull null
            val code = o["IDRETE_CODSTAZ"]?.jsonPrimitive?.contentOrNull ?: return@mapNotNull null
            val name = o["DENOMINAZIONE"]?.jsonPrimitive?.contentOrNull ?: code
            val lat = o["LAT"]?.jsonPrimitive?.doubleOrNull ?: return@mapNotNull null
            val lon = o["LON"]?.jsonPrimitive?.doubleOrNull ?: return@mapNotNull null
            val elev = o["QUOTA"]?.jsonPrimitive?.doubleOrNull ?: 0.0
            val prov = o["SIGLA_PROVINCIA"]?.jsonPrimitive?.contentOrNull
                ?: o["IDRETE"]?.jsonPrimitive?.contentOrNull ?: "NW"
            ArpaStationInfo(
                network = GroundTruthSourceType.ARPA_METEO3R,
                stationId = code,
                name = name,
                province = prov,
                lat = lat,
                lon = lon,
                elevationM = elev,
            )
        }
    }

    private fun fetchMeteo3RLiveReading(st: ArpaStationInfo, nowSec: Long): LiveStationReading? {
        val url = "https://staticm3r.arpa.piemonte.it/meteo3r_production/misure/misure_${st.stationId}.json"
        val body = executeGet(url) ?: return null
        val dati = runCatching { json.parseToJsonElement(body).jsonObject["DATI"]?.jsonObject }.getOrNull()
            ?: return null
        val times = dati["DATA_ORA"]?.jsonArray ?: return null
        val temps = dati["T"]?.jsonArray ?: return null
        val rhs = dati["RH"]?.jsonArray
        val winds = dati["VV"]?.jsonArray
        val windDirs = dati["DD"]?.jsonArray
        val gusts = dati["VVR"]?.jsonArray
        val snows = dati["HS"]?.jsonArray

        val fmt = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm")
        for (i in (times.size - 1) downTo 0) {
            val tVal = temps.getOrNull(i)?.jsonPrimitive?.doubleOrNull ?: continue
            val tsRaw = times.getOrNull(i)?.jsonPrimitive?.contentOrNull ?: continue
            val epochSec = runCatching {
                LocalDateTime.parse(tsRaw.trim(), fmt).atZone(romeZone).toEpochSecond()
            }.getOrNull() ?: continue
            if ((nowSec - epochSec) > 6 * 3600L) return null

            val rh = rhs?.getOrNull(i)?.jsonPrimitive?.doubleOrNull?.coerceIn(1.0, 100.0)
            val td = if (rh != null) WeatherFusionEngine.dewPointFromTempRh(tVal, rh) else null
            // Meteo 3R publishes VV (wind) and VVR (gust) already in km/h (NOT m/s)
            val wspdKmh = winds?.getOrNull(i)?.jsonPrimitive?.doubleOrNull?.coerceAtLeast(0.0)
            val wdir = windDirs?.getOrNull(i)?.jsonPrimitive?.doubleOrNull
            val wgstKmh = gusts?.getOrNull(i)?.jsonPrimitive?.doubleOrNull?.coerceAtLeast(0.0)
            val hsCm = snows?.getOrNull(i)?.jsonPrimitive?.doubleOrNull?.takeIf { it in 0.0..600.0 }

            return LiveStationReading(
                id = "m3r_${st.stationId}",
                name = "${st.name} (${st.province})",
                kind = LiveStationKind.ITALIAN_ARPA,
                lat = st.lat,
                lon = st.lon,
                elevationM = st.elevationM,
                distanceKm = st.distanceKm,
                observedAtEpochSec = epochSec,
                temperatureC = tVal,
                dewPointC = td,
                relativeHumidityPct = rh,
                windSpeedKmh = wspdKmh,
                windDirectionDeg = wdir,
                windGustKmh = wgstKmh,
                snowDepthCm = hsCm,
            )
        }
        return null
    }

    private fun fetchMeteo3RObservations(station: ArpaStationInfo): List<RawHourlyPoint> {
        val url = "https://staticm3r.arpa.piemonte.it/meteo3r_production/misure/misure_${station.stationId}.json"
        val body = executeGet(url) ?: return emptyList()
        val dati = runCatching { json.parseToJsonElement(body).jsonObject["DATI"]?.jsonObject }.getOrNull()
            ?: return emptyList()
        val times = dati["DATA_ORA"]?.jsonArray ?: return emptyList()
        val temps = dati["T"]?.jsonArray
        val rhs = dati["RH"]?.jsonArray
        val precs1h = dati["P_1H"]?.jsonArray
        val winds = dati["VV"]?.jsonArray
        val gusts = dati["VVR"]?.jsonArray
        val snows = dati["HS"]?.jsonArray

        val fmt = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm")
        val byHour = LinkedHashMap<Long, RawHourlyPoint>()

        for (i in times.indices) {
            val tsRaw = times[i].jsonPrimitive.contentOrNull ?: continue
            // Pick on-the-hour ":00" readings so P_1H is exact 1-hour accumulation without double counting ":30"
            if (!tsRaw.endsWith(":00")) continue
            val epochHour = runCatching {
                LocalDateTime.parse(tsRaw.trim(), fmt).atZone(romeZone).toEpochSecond()
            }.getOrNull()?.let { (it / 3600L) * 3600L } ?: continue

            val t = temps.doubleAt(i)
            val rh = rhs.doubleAt(i)?.coerceIn(1.0, 100.0)
            val td = if (t != null && rh != null) WeatherFusionEngine.dewPointFromTempRh(t, rh) else null
            val p = precs1h.doubleAt(i)?.coerceAtLeast(0.0)
            // Meteo 3R VV and VVR are already in km/h
            val w = winds.doubleAt(i)?.coerceAtLeast(0.0)
            val g = gusts.doubleAt(i)?.coerceAtLeast(0.0)
            val hs = snows.doubleAt(i)?.takeIf { it >= 0.0 }
            if (t == null && p == null && w == null) continue

            byHour[epochHour] = RawHourlyPoint(
                epochHour = epochHour,
                temperature2m = t,
                dewPoint2m = td,
                relativeHumidity2m = rh,
                precipitationMm = p,
                windSpeed10mKmh = w,
                windGusts10mKmh = g,
                snowDepthCm = hs,
            )
        }
        return byHour.values.sortedBy { it.epochHour }
    }

    private fun JsonArray?.doubleAt(idx: Int): Double? =
        this?.getOrNull(idx)?.jsonPrimitive?.doubleOrNull

    // --- 5. ARPAV VENETO (Streaming SAX Parser for Ultime48ore.xml — Veneto & Dolomites) ---

    @Synchronized
    private fun ensureVenetoLoaded(): List<ArpaStationInfo> {
        val nowSec = System.currentTimeMillis() / 1000L
        val existing = catalogCache[GroundTruthSourceType.ARPA_VENETO]
        if (existing != null && (nowSec - arpavFetchedAtSec) < 900L) {
            return existing
        }

        val req = Request.Builder()
            .url("https://www.arpa.veneto.it/api/risorse/data-meteo/xml/Ultime48ore.xml")
            .header("User-Agent", "MillibarAndroid/1.2 (personal-weather-app)")
            .build()

        val parsed = runCatching {
            httpClient.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) return@use null
                val stream = resp.body?.byteStream() ?: return@use null
                parseVenetoXmlStream(java.io.InputStreamReader(stream, iso88591))
            }
        }.getOrNull() ?: return existing.orEmpty()

        val (stations, seriesByStation) = parsed
        if (stations.isNotEmpty()) {
            catalogCache[GroundTruthSourceType.ARPA_VENETO] = stations
            arpavSeriesCache = seriesByStation
            arpavFetchedAtSec = nowSec
        }
        return stations
    }

    private fun fetchVenetoLiveReading(st: ArpaStationInfo, nowSec: Long): LiveStationReading? {
        ensureVenetoLoaded()
        val pts = arpavSeriesCache[st.stationId] ?: return null
        val latest = pts.lastOrNull { it.tempC != null && (nowSec - it.epochSec) <= 6 * 3600L } ?: return null
        val td = if (latest.tempC != null && latest.rhPct != null) {
            WeatherFusionEngine.dewPointFromTempRh(latest.tempC, latest.rhPct)
        } else {
            null
        }
        return LiveStationReading(
            id = "arpav_${st.stationId}",
            name = "${st.name} (${st.province})",
            kind = LiveStationKind.ITALIAN_ARPA,
            lat = st.lat,
            lon = st.lon,
            elevationM = st.elevationM,
            distanceKm = st.distanceKm,
            observedAtEpochSec = latest.epochSec,
            temperatureC = latest.tempC,
            dewPointC = td,
            relativeHumidityPct = latest.rhPct,
            windSpeedKmh = latest.windKmh,
            windDirectionDeg = latest.windDirDeg,
            snowDepthCm = latest.snowDepthCm,
        )
    }

    private fun fetchVenetoObservations(station: ArpaStationInfo): List<RawHourlyPoint> {
        ensureVenetoLoaded()
        val pts = arpavSeriesCache[station.stationId] ?: return emptyList()
        return pts.groupBy { (it.epochSec / 3600L) * 3600L }
            .entries
            .sortedBy { it.key }
            .map { (hour, list) ->
                val t = list.mapNotNull { it.tempC }.takeIf { it.isNotEmpty() }?.average()
                val rh = list.mapNotNull { it.rhPct }.takeIf { it.isNotEmpty() }?.average()
                val td = if (t != null && rh != null) WeatherFusionEngine.dewPointFromTempRh(t, rh) else null
                RawHourlyPoint(
                    epochHour = hour,
                    temperature2m = t,
                    dewPoint2m = td,
                    relativeHumidity2m = rh,
                    precipitationMm = list.mapNotNull { it.precipMm }.takeIf { it.isNotEmpty() }?.sum(),
                    windSpeed10mKmh = list.mapNotNull { it.windKmh }.takeIf { it.isNotEmpty() }?.average(),
                    snowDepthCm = list.mapNotNull { it.snowDepthCm }.takeIf { it.isNotEmpty() }?.average(),
                )
            }
    }

    private fun xmlTag(xml: String, tag: String): String? =
        Regex("<$tag>(.*?)</$tag>", RegexOption.DOT_MATCHES_ALL)
            .find(xml)?.groupValues?.getOrNull(1)?.trim()

    private fun parseOpenDataHubTimestamp(raw: String): Long? {
        val normalized = raw.replace(" ", "T").replace(Regex("\\+(\\d{2})(\\d{2})$"), "+$1:$2")
        return runCatching { OffsetDateTime.parse(normalized).toEpochSecond() }.getOrNull()
    }

    private fun executeGet(url: String, charset: Charset = Charsets.UTF_8): String? {
        val req = Request.Builder()
            .url(url)
            .header("User-Agent", "MillibarAndroid/1.2 (personal-weather-app)")
            .build()
        return runCatching {
            httpClient.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) return@use null
                val bytes = resp.body?.bytes() ?: return@use null
                String(bytes, charset)
            }
        }.getOrNull()
    }

    internal data class ArpavPoint(
        val epochSec: Long,
        val tempC: Double? = null,
        val rhPct: Double? = null,
        val precipMm: Double? = null,
        val windKmh: Double? = null,
        val windDirDeg: Double? = null,
        val snowDepthCm: Double? = null,
    )

    companion object {
        private val ARPAV_SOLAR_OFFSET = ZoneOffset.ofHours(1)
        private val ARPAV_TS_FMT = DateTimeFormatter.ofPattern("yyyyMMddHHmm")
        private val SUPPORTED_ARPAV_SENSORS = setOf("TEMP", "UMID", "PRECCUM", "VVENTO", "DVENTO", "LIVNEVE")

        /**
         * Streaming SAX parser for ARPAV Veneto's ~3.3 MB `Ultime48ore.xml`.
         * Avoids allocating the entire multi-megabyte XML string and nested regex matchers on the heap.
         */
        internal fun parseVenetoXmlStream(
            reader: java.io.Reader,
        ): Pair<List<ArpaStationInfo>, Map<String, List<ArpavPoint>>> {
            val stations = mutableListOf<ArpaStationInfo>()
            val seriesByStation = HashMap<String, List<ArpavPoint>>()

            val factory = javax.xml.parsers.SAXParserFactory.newInstance()
            runCatching { factory.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true) }
            runCatching { factory.setFeature("http://xml.org/sax/features/external-general-entities", false) }
            runCatching { factory.setFeature("http://xml.org/sax/features/external-parameter-entities", false) }

            val parser = factory.newSAXParser()
            val textBuf = StringBuilder(64)

            val handler = object : org.xml.sax.helpers.DefaultHandler() {
                var inStation = false
                var inSensor = false
                var idStaz = ""
                var nome = ""
                var tipoStaz = ""
                var xLon: Double? = null
                var yLat: Double? = null
                var quota = 0.0
                var prov = "VN"
                var sensorType = ""
                var currentIstante = ""
                var byEpoch = HashMap<Long, ArpavPoint>()

                override fun startElement(
                    uri: String?,
                    localName: String?,
                    qName: String?,
                    attributes: org.xml.sax.Attributes?,
                ) {
                    val tag = (qName ?: localName ?: "").uppercase()
                    textBuf.setLength(0)
                    when (tag) {
                        "STAZIONE" -> {
                            inStation = true
                            inSensor = false
                            idStaz = ""
                            nome = ""
                            tipoStaz = ""
                            xLon = null
                            yLat = null
                            quota = 0.0
                            prov = "VN"
                            byEpoch = HashMap()
                        }
                        "SENSORE" -> {
                            inSensor = true
                            sensorType = ""
                        }
                        "DATI" -> {
                            currentIstante = attributes?.getValue("ISTANTE").orEmpty()
                        }
                    }
                }

                override fun characters(ch: CharArray, start: Int, length: Int) {
                    if (inStation) {
                        textBuf.append(ch, start, length)
                    }
                }

                override fun endElement(uri: String?, localName: String?, qName: String?) {
                    val tag = (qName ?: localName ?: "").uppercase()
                    val value = textBuf.toString().trim()
                    when (tag) {
                        "IDSTAZ" -> if (!inSensor) idStaz = value
                        "NOME" -> if (!inSensor) nome = value
                        "TIPOSTAZ" -> if (!inSensor) tipoStaz = value
                        "X" -> if (!inSensor) xLon = value.toDoubleOrNull()
                        "Y" -> if (!inSensor) yLat = value.toDoubleOrNull()
                        "QUOTA" -> if (!inSensor) quota = value.toDoubleOrNull() ?: 0.0
                        "PROVINCIA" -> if (!inSensor) prov = value.ifEmpty { "VN" }
                        "TYPE" -> if (inSensor) sensorType = value
                        "VM" -> {
                            if (inSensor &&
                                (tipoStaz == "METEO" || tipoStaz == "IDRMET") &&
                                sensorType in SUPPORTED_ARPAV_SENSORS &&
                                currentIstante.length == 12
                            ) {
                                val num = value.toDoubleOrNull()
                                if (num != null && num > -900.0) {
                                    val epochSec = runCatching {
                                        LocalDateTime.parse(currentIstante, ARPAV_TS_FMT)
                                            .toEpochSecond(ARPAV_SOLAR_OFFSET)
                                    }.getOrNull()
                                    if (epochSec != null) {
                                        val cur = byEpoch[epochSec] ?: ArpavPoint(epochSec = epochSec)
                                        byEpoch[epochSec] = when (sensorType) {
                                            "TEMP" -> cur.copy(tempC = num)
                                            "UMID" -> cur.copy(rhPct = num.coerceIn(1.0, 100.0))
                                            "PRECCUM" -> cur.copy(precipMm = num.coerceAtLeast(0.0))
                                            "VVENTO" -> cur.copy(windKmh = num * 3.6)
                                            "DVENTO" -> cur.copy(windDirDeg = num)
                                            "LIVNEVE" -> cur.copy(snowDepthCm = num.takeIf { it in 0.0..600.0 })
                                            else -> cur
                                        }
                                    }
                                }
                            }
                        }
                        "SENSORE" -> inSensor = false
                        "STAZIONE" -> {
                            val lon = xLon
                            val lat = yLat
                            if ((tipoStaz == "METEO" || tipoStaz == "IDRMET") &&
                                idStaz.isNotEmpty() &&
                                lon != null &&
                                lat != null &&
                                byEpoch.values.any { it.tempC != null }
                            ) {
                                stations += ArpaStationInfo(
                                    network = GroundTruthSourceType.ARPA_VENETO,
                                    stationId = idStaz,
                                    name = nome.ifEmpty { idStaz },
                                    province = prov,
                                    lat = lat,
                                    lon = lon,
                                    elevationM = quota,
                                )
                                // Keep only the most recent 72h sorted slice per station
                                seriesByStation[idStaz] = byEpoch.values.sortedBy { it.epochSec }.takeLast(96)
                            }
                            inStation = false
                        }
                    }
                    textBuf.setLength(0)
                }
            }

            parser.parse(org.xml.sax.InputSource(reader), handler)
            return stations to seriesByStation
        }
    }
}
