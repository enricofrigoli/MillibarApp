package com.millibar.app.data.remote

import com.millibar.app.domain.trust.TrustVariable
import com.millibar.app.domain.model.CurrentObservation
import com.millibar.app.domain.model.LiveStationKind
import com.millibar.app.domain.model.LiveStationReading
import com.millibar.app.domain.model.ModelId
import com.millibar.app.domain.model.RadarNowcastPoint
import com.millibar.app.domain.model.RawHourlyPoint
import com.millibar.app.domain.model.RawModelForecast
import com.millibar.app.domain.model.WeatherAlert
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import java.time.Instant
import java.time.LocalDate
import java.time.OffsetDateTime
import java.time.ZoneOffset
import java.util.Locale

/**
 * Bright Sky JSON gateway for Deutscher Wetterdienst (DWD) Open Data:
 * - Live SYNOP station observations (Germany)
 * - DWD MOSMIX statistically post-processed hourly forecasts
 * - Verified past SYNOP observations for the self-calibration loop
 * - Official DWD weather alerts
 * - DWD 1 km 5-minute precipitation radar nowcast (2 hours)
 */
class BrightSkyClient(
    private val httpClient: OkHttpClient,
    private val json: Json,
) {
    suspend fun fetchCurrentObservation(lat: Double, lon: Double): CurrentObservation? =
        withContext(Dispatchers.IO) {
            val url = "https://api.brightsky.dev/current_weather".toHttpUrl().newBuilder()
                .addQueryParameter("lat", "%.4f".format(Locale.US, lat))
                .addQueryParameter("lon", "%.4f".format(Locale.US, lon))
                .addQueryParameter("max_dist", "40000")
                .build()

            val body = executeGet(url.toString()) ?: return@withContext null
            val root = runCatching { json.parseToJsonElement(body).jsonObject }.getOrNull() ?: return@withContext null
            val weather = root["weather"]?.jsonObject ?: return@withContext null
            val source = root["sources"]?.jsonArray?.firstOrNull()?.jsonObject

            val distKm = source?.get("distance")?.jsonPrimitive?.doubleOrNull?.div(1000.0)
            if (distKm != null && distKm > com.millibar.app.domain.model.StationConstants.MAX_STATION_DISTANCE_KM) {
                return@withContext null
            }

            val temp = weather["temperature"]?.jsonPrimitive?.doubleOrNull ?: return@withContext null
            val ts = parseEpochSec(weather["timestamp"]?.jsonPrimitive?.contentOrNull) ?: (System.currentTimeMillis() / 1000L)

            CurrentObservation(
                sourceLabel = "DWD SYNOP (Bright Sky)",
                stationName = source?.get("station_name")?.jsonPrimitive?.contentOrNull ?: "DWD Station",
                stationDistanceKm = distKm,
                stationElevationM = source?.get("height")?.jsonPrimitive?.doubleOrNull,
                observedAtEpochSec = ts,
                temperatureC = temp,
                dewPointC = weather["dew_point"]?.jsonPrimitive?.doubleOrNull,
                relativeHumidityPct = weather["relative_humidity"]?.jsonPrimitive?.doubleOrNull,
                windSpeedKmh = weather["wind_speed_10"]?.jsonPrimitive?.doubleOrNull
                    ?: weather["wind_speed_30"]?.jsonPrimitive?.doubleOrNull,
                windDirectionDeg = weather["wind_direction_10"]?.jsonPrimitive?.doubleOrNull
                    ?: weather["wind_direction_30"]?.jsonPrimitive?.doubleOrNull,
                windGustKmh = weather["wind_gust_speed_10"]?.jsonPrimitive?.doubleOrNull
                    ?: weather["wind_gust_speed_60"]?.jsonPrimitive?.doubleOrNull,
                pressureMslHpa = weather["pressure_msl"]?.jsonPrimitive?.doubleOrNull,
                cloudCoverPct = weather["cloud_cover"]?.jsonPrimitive?.doubleOrNull,
                visibilityM = weather["visibility"]?.jsonPrimitive?.doubleOrNull,
            )
        }

    suspend fun fetchMosmixForecast(lat: Double, lon: Double): RawModelForecast? =
        withContext(Dispatchers.IO) {
            val today = LocalDate.now(ZoneOffset.UTC)
            val lastDate = today.plusDays(9)
            val url = "https://api.brightsky.dev/weather".toHttpUrl().newBuilder()
                .addQueryParameter("lat", "%.4f".format(Locale.US, lat))
                .addQueryParameter("lon", "%.4f".format(Locale.US, lon))
                .addQueryParameter("date", today.toString())
                .addQueryParameter("last_date", lastDate.toString())
                .addQueryParameter("tz", "Etc/UTC")
                .build()

            val body = executeGet(url.toString()) ?: return@withContext null
            val root = runCatching { json.parseToJsonElement(body).jsonObject }.getOrNull() ?: return@withContext null
            val weatherArr = root["weather"]?.jsonArray ?: return@withContext null
            val sources = root["sources"]?.jsonArray.orEmpty()
            val stationElev = sources.firstOrNull()?.jsonObject?.get("height")?.jsonPrimitive?.doubleOrNull
            val nowSec = System.currentTimeMillis() / 1000L

            val points = weatherArr.mapNotNull { el ->
                val obj = el.jsonObject
                val ts = parseEpochSec(obj["timestamp"]?.jsonPrimitive?.contentOrNull) ?: return@mapNotNull null
                val epochHour = (ts / 3600L) * 3600L
                val solarKwhM2 = obj["solar"]?.jsonPrimitive?.doubleOrNull
                RawHourlyPoint(
                    epochHour = epochHour,
                    temperature2m = obj["temperature"]?.jsonPrimitive?.doubleOrNull,
                    dewPoint2m = obj["dew_point"]?.jsonPrimitive?.doubleOrNull,
                    relativeHumidity2m = obj["relative_humidity"]?.jsonPrimitive?.doubleOrNull,
                    precipitationMm = obj["precipitation"]?.jsonPrimitive?.doubleOrNull,
                    precipitationProbPct = obj["precipitation_probability"]?.jsonPrimitive?.doubleOrNull,
                    windSpeed10mKmh = obj["wind_speed"]?.jsonPrimitive?.doubleOrNull,
                    windDirection10mDeg = obj["wind_direction"]?.jsonPrimitive?.doubleOrNull,
                    windGusts10mKmh = obj["wind_gust_speed"]?.jsonPrimitive?.doubleOrNull,
                    cloudCoverPct = obj["cloud_cover"]?.jsonPrimitive?.doubleOrNull,
                    // Bright Sky solar arrives in kWh/m2 per hour -> multiply by 1000 for W/m2
                    solarRadiationWm2 = solarKwhM2?.times(1000.0),
                    pressureMslHpa = obj["pressure_msl"]?.jsonPrimitive?.doubleOrNull,
                    isDay = (solarKwhM2 ?: 0.0) > 0.01,
                )
            }
            if (points.isEmpty()) null
            else RawModelForecast(
                modelId = ModelId.DWD_MOSMIX,
                fetchedAtEpochSec = nowSec,
                stationElevationM = stationElev,
                points = points,
            )
        }

    /**
     * Fetches actual past DWD SYNOP station measurements (excluding MOSMIX forecast rows)
     * for verified ground-truth calibration in Germany.
     */
    suspend fun fetchPastSynopGroundTruth(
        lat: Double,
        lon: Double,
        /** Bright Sky's own default is 50 km; the automatic ground truth asks for 20 (StationConstants.OWN_STATION_MAX_KM). */
        maxDistKm: Double = 50.0,
    ): Pair<Double?, List<RawHourlyPoint>> = withContext(Dispatchers.IO) {
        val today = LocalDate.now(ZoneOffset.UTC)
        val start = today.minusDays(3)
        val url = "https://api.brightsky.dev/weather".toHttpUrl().newBuilder()
            .addQueryParameter("lat", "%.4f".format(Locale.US, lat))
            .addQueryParameter("lon", "%.4f".format(Locale.US, lon))
            .addQueryParameter("date", start.toString())
            .addQueryParameter("last_date", today.toString())
            .addQueryParameter("max_dist", "%.0f".format(Locale.US, maxDistKm * 1000))
            .addQueryParameter("tz", "Etc/UTC")
            .build()

        val body = executeGet(url.toString()) ?: return@withContext (null to emptyList())
        val root = runCatching { json.parseToJsonElement(body).jsonObject }.getOrNull()
            ?: return@withContext (null to emptyList())
        val sourcesById = root["sources"]?.jsonArray.orEmpty().associate { el ->
            val o = el.jsonObject
            val id = o["id"]?.jsonPrimitive?.intOrNull ?: -1
            val obsType = o["observation_type"]?.jsonPrimitive?.contentOrNull ?: ""
            val height = o["height"]?.jsonPrimitive?.doubleOrNull
            id to (obsType to height)
        }
        val obsSourceIds = sourcesById.filterValues { (t, _) -> t == "synop" || t == "historical" || t == "current" }.keys
        val primaryHeight = sourcesById.entries.firstOrNull { it.key in obsSourceIds }?.value?.second
        val nowHour = (System.currentTimeMillis() / 1000L / 3600L) * 3600L

        val points = root["weather"]?.jsonArray.orEmpty().mapNotNull { el ->
            val obj = el.jsonObject
            val sid = obj["source_id"]?.jsonPrimitive?.intOrNull ?: return@mapNotNull null
            if (sid !in obsSourceIds) return@mapNotNull null
            val ts = parseEpochSec(obj["timestamp"]?.jsonPrimitive?.contentOrNull) ?: return@mapNotNull null
            val hour = (ts / 3600L) * 3600L
            if (hour > nowHour) return@mapNotNull null
            val solarKwhM2 = obj["solar"]?.jsonPrimitive?.doubleOrNull
            RawHourlyPoint(
                epochHour = hour,
                temperature2m = obj["temperature"]?.jsonPrimitive?.doubleOrNull,
                dewPoint2m = obj["dew_point"]?.jsonPrimitive?.doubleOrNull,
                precipitationMm = obj["precipitation"]?.jsonPrimitive?.doubleOrNull,
                windSpeed10mKmh = obj["wind_speed"]?.jsonPrimitive?.doubleOrNull,
                windGusts10mKmh = obj["wind_gust_speed"]?.jsonPrimitive?.doubleOrNull,
                solarRadiationWm2 = solarKwhM2?.times(1000.0),
            )
        }
        primaryHeight to points
    }

    /**
     * Fetches actual past 24-hour hourly DWD SYNOP station observations (strictly <= 40 km)
     * for Temperature, Rain, Humidity, Solar Radiation, Wind & Gusts in the Now tab.
     */
    /** The past 24 hours of the DWD stations that stand for the place (StationConstants.standsForPlace). */
    suspend fun fetchPast24hSynopHistory(
        lat: Double,
        lon: Double,
        placeElevationM: Double,
    ): Triple<String?, Double?, List<com.millibar.app.domain.model.Past24hHourlyPoint>> =
        withContext(Dispatchers.IO) {
            val nowInst = Instant.now().truncatedTo(java.time.temporal.ChronoUnit.HOURS)
            val startInst = nowInst.minusSeconds(24 * 3600L)
            val url = "https://api.brightsky.dev/weather".toHttpUrl().newBuilder()
                .addQueryParameter("lat", "%.4f".format(Locale.US, lat))
                .addQueryParameter("lon", "%.4f".format(Locale.US, lon))
                .addQueryParameter("date", startInst.toString())
                .addQueryParameter("last_date", nowInst.toString())
                .addQueryParameter("max_dist", "%.0f".format(Locale.US, com.millibar.app.domain.model.StationConstants.OWN_STATION_MAX_KM * 1000))
                .addQueryParameter("tz", "Etc/UTC")
                .build()

            val body = executeGet(url.toString()) ?: return@withContext Triple(null, null, emptyList())
            val root = runCatching { json.parseToJsonElement(body).jsonObject }.getOrNull()
                ?: return@withContext Triple(null, null, emptyList())

            data class SourceMeta(val name: String, val height: Double?, val distKm: Double)
            val obsSources = HashMap<Int, SourceMeta>()
            root["sources"]?.jsonArray.orEmpty().forEach { el ->
                val o = el.jsonObject
                val obsType = o["observation_type"]?.jsonPrimitive?.contentOrNull ?: ""
                if (obsType != "synop" && obsType != "historical" && obsType != "current") return@forEach
                val distKm = (o["distance"]?.jsonPrimitive?.doubleOrNull ?: Double.MAX_VALUE) / 1000.0
                val id = o["id"]?.jsonPrimitive?.intOrNull ?: return@forEach
                val name = o["station_name"]?.jsonPrimitive?.contentOrNull ?: "DWD Station"
                val height = o["height"]?.jsonPrimitive?.doubleOrNull
                if (!com.millibar.app.domain.model.StationConstants.standsForPlace(distKm, height, placeElevationM)) return@forEach
                obsSources[id] = SourceMeta(name, height, distKm)
            }
            if (obsSources.isEmpty()) return@withContext Triple(null, null, emptyList())

            val primary = obsSources.values.minByOrNull { it.distKm }
            val nowHour = nowInst.epochSecond
            val byHour = LinkedHashMap<Long, com.millibar.app.domain.model.Past24hHourlyPoint>()
            root["weather"]?.jsonArray.orEmpty().forEach { el ->
                val obj = el.jsonObject
                val sid = obj["source_id"]?.jsonPrimitive?.intOrNull ?: return@forEach
                if (sid !in obsSources) return@forEach
                val ts = parseEpochSec(obj["timestamp"]?.jsonPrimitive?.contentOrNull) ?: return@forEach
                val hour = (ts / 3600L) * 3600L
                if (hour > nowHour || hour < nowHour - 24 * 3600L) return@forEach
                val solarWm2 = obj["solar"]?.jsonPrimitive?.doubleOrNull?.times(1000.0)?.coerceAtLeast(0.0)
                byHour[hour] = com.millibar.app.domain.model.Past24hHourlyPoint(
                    epochHour = hour,
                    tempC = obj["temperature"]?.jsonPrimitive?.doubleOrNull,
                    precipMm = obj["precipitation"]?.jsonPrimitive?.doubleOrNull?.coerceAtLeast(0.0),
                    relativeHumidityPct = obj["relative_humidity"]?.jsonPrimitive?.doubleOrNull,
                    solarRadiationWm2 = solarWm2,
                    windSpeedKmh = obj["wind_speed"]?.jsonPrimitive?.doubleOrNull,
                    windGustKmh = obj["wind_gust_speed"]?.jsonPrimitive?.doubleOrNull,
                )
            }

            val label = primary?.let { "DWD SYNOP · ${it.name} (${"%.1f".format(it.distKm)} km)" }
            Triple(label, primary?.height, byHour.values.sortedBy { it.epochHour })
        }

    suspend fun fetchAlerts(lat: Double, lon: Double): List<WeatherAlert> = withContext(Dispatchers.IO) {
        val url = "https://api.brightsky.dev/alerts".toHttpUrl().newBuilder()
            .addQueryParameter("lat", "%.4f".format(Locale.US, lat))
            .addQueryParameter("lon", "%.4f".format(Locale.US, lon))
            .build()

        val body = executeGet(url.toString()) ?: return@withContext emptyList()
        val root = runCatching { json.parseToJsonElement(body).jsonObject }.getOrNull()
            ?: return@withContext emptyList()
        root["alerts"]?.jsonArray.orEmpty().mapNotNull { el ->
            val o = el.jsonObject
            val event = o["event_en"]?.jsonPrimitive?.contentOrNull
                ?: o["event_de"]?.jsonPrimitive?.contentOrNull
                ?: return@mapNotNull null
            WeatherAlert(
                id = o["alert_id"]?.jsonPrimitive?.contentOrNull ?: event,
                event = event,
                headline = o["headline_en"]?.jsonPrimitive?.contentOrNull
                    ?: o["headline_de"]?.jsonPrimitive?.contentOrNull ?: event,
                description = o["description_en"]?.jsonPrimitive?.contentOrNull
                    ?: o["description_de"]?.jsonPrimitive?.contentOrNull ?: "",
                severity = o["severity"]?.jsonPrimitive?.contentOrNull ?: "moderate",
                onsetEpochSec = parseEpochSec(o["onset"]?.jsonPrimitive?.contentOrNull),
                expiresEpochSec = parseEpochSec(o["expires"]?.jsonPrimitive?.contentOrNull),
                source = "DWD (Bright Sky)",
            )
        }
    }

    /**
     * Fetches DWD 1 km radar 5-min precipitation nowcast (RADARCOMP RV) for the next 2 hours.
     * Samples a 3x3 km local cell (distance=1500) around the coordinates starting from now - 5 min
     * so single-pixel clutter dropouts or bin boundaries never zero out active showers.
     */
    suspend fun fetchRadarNowcast(lat: Double, lon: Double): List<RadarNowcastPoint> =
        withContext(Dispatchers.IO) {
            if (!supportsDwdRadarGrid(lat, lon)) return@withContext emptyList()
            val start = Instant.now().minusSeconds(300).truncatedTo(java.time.temporal.ChronoUnit.SECONDS)
            val last = start.plusSeconds(7500)
            val url = "https://api.brightsky.dev/radar".toHttpUrl().newBuilder()
                .addQueryParameter("lat", "%.4f".format(Locale.US, lat))
                .addQueryParameter("lon", "%.4f".format(Locale.US, lon))
                .addQueryParameter("distance", "1500")
                .addQueryParameter("format", "plain")
                .addQueryParameter("date", start.toString())
                .addQueryParameter("last_date", last.toString())
                .addQueryParameter("tz", "Etc/UTC")
                .build()

            val body = executeGet(url.toString()) ?: return@withContext emptyList()
            val root = runCatching { json.parseToJsonElement(body).jsonObject }.getOrNull()
                ?: return@withContext emptyList()
            val frames = root["radar"]?.jsonArray ?: return@withContext emptyList()

            val parsed = frames.mapNotNull { el ->
                val frame = el.jsonObject
                val ts = parseEpochSec(frame["timestamp"]?.jsonPrimitive?.contentOrNull) ?: return@mapNotNull null
                val grid = frame["precipitation_5"]?.jsonArray ?: return@mapNotNull null
                if (grid.isEmpty()) return@mapNotNull null

                // precipitation_5 is in 0.01 mm units per 5 min (2D array); < 0 indicates out-of-coverage
                val valid = ArrayList<Double>(9)
                var centerRaw: Double? = null
                val midR = grid.size / 2
                for (r in grid.indices) {
                    val row = grid[r].jsonArray
                    val midC = row.size / 2
                    for (c in row.indices) {
                        val v = row[c].jsonPrimitive.doubleOrNull
                        if (v != null && v >= 0.0) {
                            valid.add(v)
                            if (r == midR && c == midC) centerRaw = v
                        }
                    }
                }
                if (valid.isEmpty()) return@mapNotNull null

                val center = centerRaw ?: valid.average()
                val wet = valid.filter { it > 0.0 }
                val effectiveRaw = when {
                    center > 0.0 -> maxOf(center, wet.average() * 0.85)
                    wet.size >= 2 -> valid.average()
                    else -> 0.0
                }
                RadarNowcastPoint(epochSec = ts, precipMm5Min = effectiveRaw / 100.0)
            }
            parsed
        }

    companion object {
        const val DWD_TEMPERATURE_STATIONS =
            "https://opendata.dwd.de/climate_environment/CDC/observations_germany/climate/10_minutes/air_temperature/now/zehn_now_tu_Beschreibung_Stationen.txt"

        /**
         * DWD's fixed-width list of temperature stations (parser ported from the dev app): id, name, latitude, longitude,
         * height. [activeSince] is a yyyymmdd number; closed stations end before it.
         */
        internal fun parseTemperatureStations(text: String, activeSince: Int): List<DwdTemperatureStation> = text.lineSequence().drop(2).mapNotNull { l ->
            val p = l.trim().split(Regex("\\s+"))
            if (p.size < 7 || (p[2].toIntOrNull() ?: 0) < activeSince) return@mapNotNull null
            val name = l.substring(minOf(61, l.length)).trim().split(Regex("\\s{2,}")).first()
            DwdTemperatureStation(p[0], name, p[4].toDoubleOrNull() ?: return@mapNotNull null, p[5].toDoubleOrNull() ?: return@mapNotNull null, p[3].toDoubleOrNull() ?: return@mapNotNull null)
        }.toList()

        /**
         * Bright Sky's hourly records for one station (dev app BrightSky.parseWeather): temperature at the label, rain and
         * solar energy over the hour before it (kWh/m² in the hour, x1000 = mean W/m²). A value Bright Sky filled in from
         * another station (fallback_source_ids) is left out rather than credited to the wrong one.
         */
        internal fun parseHourlyHistory(body: String, stationId: String): Map<TrustVariable, Map<Long, Double>> {
            val root = kotlinx.serialization.json.Json.parseToJsonElement(body).jsonObject
            val own = root["sources"]?.jsonArray.orEmpty().map { it.jsonObject }
                .filter { it["dwd_station_id"]?.jsonPrimitive?.contentOrNull == stationId && it["observation_type"]?.jsonPrimitive?.contentOrNull != "forecast" }
                .mapNotNull { it["id"]?.jsonPrimitive?.intOrNull }.toSet()
            val out = TrustVariable.entries.associateWith { HashMap<Long, Double>() }
            for (e in root["weather"]?.jsonArray.orEmpty()) {
                val o = e.jsonObject
                if (o["source_id"]?.jsonPrimitive?.intOrNull !in own) continue
                val t = runCatching { java.time.OffsetDateTime.parse(o.getValue("timestamp").jsonPrimitive.content).toEpochSecond() }.getOrNull() ?: continue
                if (t % 3600L != 0L) continue
                val fallback = o["fallback_source_ids"] as? kotlinx.serialization.json.JsonObject
                fun v(key: String) = if (fallback?.containsKey(key) == true) null else o[key]?.jsonPrimitive?.doubleOrNull
                v("temperature")?.let { out.getValue(TrustVariable.TEMPERATURE)[t] = it }
                v("precipitation")?.takeIf { it >= 0.0 }?.let { out.getValue(TrustVariable.RAIN)[t] = it }
                v("solar")?.takeIf { it >= 0.0 }?.let { out.getValue(TrustVariable.RADIATION)[t] = it * 1000.0 }
            }
            return out.filterValues { it.isNotEmpty() }
        }

        /** DWD RADARCOMP RV 1x1 km composite covers Germany, Benelux, Switzerland, Austria & N. Alps. */
        fun supportsDwdRadarGrid(lat: Double, lon: Double): Boolean =
            lat in 46.0..55.5 && lon in 5.5..16.0
    }

    /**
     * Queries up to 3 active nearby DWD SYNOP stations within 30 km so the Now tab
     * can display spatial microclimate gradients across German cities and valleys.
     */
    suspend fun fetchNearbySynopStations(lat: Double, lon: Double): List<LiveStationReading> =
        withContext(Dispatchers.IO) {
            val sourcesUrl = "https://api.brightsky.dev/sources".toHttpUrl().newBuilder()
                .addQueryParameter("lat", "%.4f".format(Locale.US, lat))
                .addQueryParameter("lon", "%.4f".format(Locale.US, lon))
                .addQueryParameter("max_dist", "30000")
                .build()

            val body = executeGet(sourcesUrl.toString()) ?: return@withContext emptyList()
            val root = runCatching { json.parseToJsonElement(body).jsonObject }.getOrNull()
                ?: return@withContext emptyList()
            val nowSec = System.currentTimeMillis() / 1000L

            val activeSources = root["sources"]?.jsonArray.orEmpty()
                .mapNotNull { el ->
                    val o = el.jsonObject
                    val obsType = o["observation_type"]?.jsonPrimitive?.contentOrNull ?: ""
                    if (obsType != "current" && obsType != "synop") return@mapNotNull null
                    val lastRec = parseEpochSec(o["last_record"]?.jsonPrimitive?.contentOrNull) ?: 0L
                    if (nowSec - lastRec > 4 * 3600L) return@mapNotNull null
                    val dwdId = o["dwd_station_id"]?.jsonPrimitive?.contentOrNull ?: return@mapNotNull null
                    val sid = o["id"]?.jsonPrimitive?.intOrNull ?: return@mapNotNull null
                    Triple(dwdId, sid, o)
                }
                .distinctBy { it.first }
                .take(3)

            activeSources.mapNotNull { (dwdId, sid, meta) ->
                val wUrl = "https://api.brightsky.dev/current_weather".toHttpUrl().newBuilder()
                    .addQueryParameter("source_id", sid.toString())
                    .build()
                val wBody = executeGet(wUrl.toString()) ?: return@mapNotNull null
                val wObj = runCatching {
                    json.parseToJsonElement(wBody).jsonObject["weather"]?.jsonObject
                }.getOrNull() ?: return@mapNotNull null

                val temp = wObj["temperature"]?.jsonPrimitive?.doubleOrNull ?: return@mapNotNull null
                val ts = parseEpochSec(wObj["timestamp"]?.jsonPrimitive?.contentOrNull) ?: nowSec
                LiveStationReading(
                    id = "dwd_$dwdId",
                    name = meta["station_name"]?.jsonPrimitive?.contentOrNull ?: "DWD $dwdId",
                    kind = LiveStationKind.DWD_SYNOP,
                    lat = meta["lat"]?.jsonPrimitive?.doubleOrNull ?: lat,
                    lon = meta["lon"]?.jsonPrimitive?.doubleOrNull ?: lon,
                    elevationM = meta["height"]?.jsonPrimitive?.doubleOrNull,
                    distanceKm = (meta["distance"]?.jsonPrimitive?.doubleOrNull ?: 0.0) / 1000.0,
                    observedAtEpochSec = ts,
                    temperatureC = temp,
                    dewPointC = wObj["dew_point"]?.jsonPrimitive?.doubleOrNull,
                    relativeHumidityPct = wObj["relative_humidity"]?.jsonPrimitive?.doubleOrNull,
                    windSpeedKmh = wObj["wind_speed_10"]?.jsonPrimitive?.doubleOrNull
                        ?: wObj["wind_speed_30"]?.jsonPrimitive?.doubleOrNull,
                    windDirectionDeg = wObj["wind_direction_10"]?.jsonPrimitive?.doubleOrNull
                        ?: wObj["wind_direction_30"]?.jsonPrimitive?.doubleOrNull,
                    windGustKmh = wObj["wind_gust_speed_10"]?.jsonPrimitive?.doubleOrNull
                        ?: wObj["wind_gust_speed_60"]?.jsonPrimitive?.doubleOrNull,
                    pressureMslHpa = wObj["pressure_msl"]?.jsonPrimitive?.doubleOrNull,
                )
            }
        }

    @Volatile
    private var temperatureStations: Pair<Long, List<DwdTemperatureStation>>? = null

    private fun temperatureStations(nowSec: Long): List<DwdTemperatureStation> {
        temperatureStations?.takeIf { nowSec - it.first < 7 * 86_400L }?.let { return it.second }
        val req = Request.Builder().url(DWD_TEMPERATURE_STATIONS).header("User-Agent", "MillibarAndroid/1.0 (personal-weather-app)").build()
        val text = runCatching {
            httpClient.newCall(req).execute().use { resp -> if (resp.isSuccessful) resp.body?.bytes()?.toString(Charsets.ISO_8859_1) else null }
        }.getOrNull() ?: return temperatureStations?.second.orEmpty()
        val activeSince = LocalDate.ofEpochDay(Math.floorDiv(nowSec, 86_400L)).minusDays(5).toString().replace("-", "").toInt()
        val list = parseTemperatureStations(text, activeSince)
        if (list.isNotEmpty()) temperatureStations = nowSec to list
        return list
    }

    /**
     * Up to [most] DWD temperature stations within [maxKm], nearest first, with their latest reading. For pooling the
     * stations' current errors (the dev app asks for 16 within 60 km; at least five are needed).
     */
    suspend fun fetchTemperatureStationsNear(lat: Double, lon: Double, maxKm: Double = 60.0, most: Int = 12): List<LiveStationReading> =
        withContext(Dispatchers.IO) {
            val nowSec = System.currentTimeMillis() / 1000L
            val near = temperatureStations(nowSec)
                .map { it to com.millibar.app.domain.CalibrationEngine.haversineKm(lat, lon, it.lat, it.lon) }
                .filter { it.second <= maxKm }
                .sortedBy { it.second }
                .take(most)
            coroutineScope {
                near.map { (st, km) ->
                    async {
                        val url = "https://api.brightsky.dev/current_weather".toHttpUrl().newBuilder().addQueryParameter("dwd_station_id", st.id).build()
                        val w = executeGet(url.toString())?.let { body -> runCatching { json.parseToJsonElement(body).jsonObject["weather"]?.jsonObject }.getOrNull() }
                        val temp = w?.get("temperature")?.jsonPrimitive?.doubleOrNull
                        val ts = parseEpochSec(w?.get("timestamp")?.jsonPrimitive?.contentOrNull)
                        if (temp == null || ts == null) null else LiveStationReading(
                            id = "dwd_${st.id}",
                            name = st.name,
                            kind = LiveStationKind.DWD_SYNOP,
                            lat = st.lat,
                            lon = st.lon,
                            elevationM = st.heightM,
                            distanceKm = km,
                            observedAtEpochSec = ts,
                            temperatureC = temp,
                        )
                    }
                }.awaitAll().filterNotNull()
            }
        }

    /**
     * DWD stations with a temperature sensor within [maxKm], nearest first, for the on-device station checks. Throws when
     * DWD's list cannot be had, so the history collector does not take the period as done.
     */
    internal suspend fun temperatureStationsWithin(lat: Double, lon: Double, maxKm: Double = 60.0, most: Int = 16): List<DwdTemperatureStation> =
        withContext(Dispatchers.IO) {
            temperatureStations(System.currentTimeMillis() / 1000L)
                .ifEmpty { throw java.io.IOException("DWD station list unavailable") }
                .map { it to com.millibar.app.domain.CalibrationEngine.haversineKm(lat, lon, it.lat, it.lon) }
                .filter { it.second <= maxKm }.sortedBy { it.second }.take(most).map { it.first }
        }

    /**
     * Hourly temperature, rain and radiation of one DWD station from Bright Sky's hourly feed, for the station archive
     * (domain/trust). Empty when Bright Sky has nothing; throws when it does not answer, so the gap is asked for again.
     */
    suspend fun fetchHourlyHistory(stationId: String, from: java.time.Instant, to: java.time.Instant): Map<TrustVariable, Map<Long, Double>> =
        withContext(Dispatchers.IO) {
            val url = "https://api.brightsky.dev/weather".toHttpUrl().newBuilder()
                .addQueryParameter("dwd_station_id", stationId)
                .addQueryParameter("date", from.toString())
                .addQueryParameter("last_date", to.toString())
                .addQueryParameter("tz", "UTC")
                .build()
            val req = Request.Builder().url(url).header("User-Agent", "MillibarAndroid/1.0 (personal-weather-app)").build()
            val body = httpClient.newCall(req).execute().use { resp ->
                when {
                    resp.code == 404 -> return@withContext emptyMap()
                    !resp.isSuccessful -> throw java.io.IOException("Bright Sky ${resp.code}")
                    else -> resp.body?.string() ?: throw java.io.IOException("Bright Sky: empty reply")
                }
            }
            parseHourlyHistory(body, stationId)
        }

    private fun executeGet(url: String): String? {
        val req = Request.Builder()
            .url(url)
            .header("User-Agent", "MillibarAndroid/1.0 (personal-weather-app)")
            .build()
        return runCatching {
            httpClient.newCall(req).execute().use { resp ->
                if (resp.isSuccessful) resp.body?.string() else null
            }
        }.getOrNull()
    }

    private fun parseEpochSec(iso: String?): Long? {
        if (iso.isNullOrBlank()) return null
        return runCatching { OffsetDateTime.parse(iso).toEpochSecond() }
            .recoverCatching { Instant.parse(iso).epochSecond }
            .getOrNull()
    }
}

/** A DWD station with a temperature sensor, from DWD's own list (Bright Sky's source list does not say what is measured). */
internal data class DwdTemperatureStation(val id: String, val name: String, val lat: Double, val lon: Double, val heightM: Double)
