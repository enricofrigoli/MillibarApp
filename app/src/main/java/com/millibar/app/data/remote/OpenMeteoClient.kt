package com.millibar.app.data.remote

import com.millibar.app.domain.RegionResolver
import com.millibar.app.domain.model.AirQualityHourlyPoint
import com.millibar.app.domain.model.AirQualitySnapshot
import com.millibar.app.domain.engine.Merge
import com.millibar.app.domain.model.EnsembleSpreadPoint
import com.millibar.app.domain.model.ModelId
import com.millibar.app.domain.model.PreviousRunHourlyPoint
import com.millibar.app.domain.model.RawHourlyPoint
import com.millibar.app.domain.model.RawMinutely15ModelSeries
import com.millibar.app.domain.model.RawMinutely15Point
import com.millibar.app.domain.model.RawModelForecast
import com.millibar.app.domain.model.RawPreviousRunsSeries
import com.millibar.app.domain.model.SatelliteRadiationPoint
import com.millibar.app.domain.model.SavedLocation
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import java.util.Locale
import kotlin.math.min

class OpenMeteoClient(
    private val httpClient: OkHttpClient,
    private val json: Json,
) {
    // Not requested since the accuracy port: precipitation_probability (the hourly chance is the share of models) and is_day
    // (day and night come from the sun's position). Every variable costs quota for each of the ~22 model names.
    private val hourlyVars = listOf(
        "temperature_2m",
        "dew_point_2m",
        "relative_humidity_2m",
        "precipitation",
        "snowfall",
        "snow_depth",
        "wind_speed_10m",
        "wind_direction_10m",
        "wind_gusts_10m",
        "cloud_cover",
        "shortwave_radiation",
        "freezing_level_height",
        "pressure_msl",
        "cape",
    ).joinToString(",")

    suspend fun fetchMultiModelForecast(
        lat: Double,
        lon: Double,
        models: List<ModelId>,
        forecastDays: Int = 10,
        elevationM: Double? = null,
    ): List<RawModelForecast> = withContext(Dispatchers.IO) {
        val omModels = models.filter { it.openMeteoNames.isNotEmpty() }
        if (omModels.isEmpty()) return@withContext emptyList()
        val names = omModels.flatMap { it.openMeteoNames }.distinct()
        require(names.none { it == "best_match" || it == "icon_d2" || it.endsWith("_seamless") }) { "mixtures are never requested" }

        val builder = "https://api.open-meteo.com/v1/forecast".toHttpUrl().newBuilder()
            .addQueryParameter("latitude", "%.4f".format(Locale.US, lat))
            .addQueryParameter("longitude", "%.4f".format(Locale.US, lon))
            .addQueryParameter("hourly", hourlyVars)
            .addQueryParameter("models", names.joinToString(","))
            .addQueryParameter("past_hours", "24")
            .addQueryParameter("forecast_days", forecastDays.toString())
            .addQueryParameter("timeformat", "unixtime")
            .addQueryParameter("timezone", "auto")
        if (elevationM != null && elevationM > -400.0) {
            builder.addQueryParameter("elevation", kotlin.math.round(elevationM).toInt().toString())
        }

        val body = executeGet(builder.build().toString()) ?: return@withContext emptyList()
        val root = runCatching { json.parseToJsonElement(body).jsonObject }.getOrNull()
            ?: return@withContext emptyList()
        if (root["error"]?.jsonPrimitive?.contentOrNull == "true") {
            return@withContext emptyList()
        }
        val hourly = root["hourly"]?.jsonObject ?: return@withContext emptyList()
        val hourlyUnits = root["hourly_units"]?.jsonObject
        val times = hourly["time"]?.jsonArray?.mapNotNull { it.jsonPrimitive.longOrNull }
            ?: return@withContext emptyList()
        val elevation = root["elevation"]?.jsonPrimitive?.doubleOrNull
        val timezoneId = root["timezone"]?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() && it != "GMT" }
        val nowSec = System.currentTimeMillis() / 1000L

        val byName: Map<String, List<RawHourlyPoint>> = names.mapNotNull { name ->
            val suffix = if (names.size > 1) "_$name" else ""
            val temps = readDoubleArray(hourly, "temperature_2m$suffix")
                ?: if (names.size == 1) readDoubleArray(hourly, "temperature_2m") else null
            if (temps == null) return@mapNotNull null

            val dewPoints = readDoubleArray(hourly, "dew_point_2m$suffix")
            val rhs = readDoubleArray(hourly, "relative_humidity_2m$suffix")
            val precips = readDoubleArray(hourly, "precipitation$suffix")
            val pops = readDoubleArray(hourly, "precipitation_probability$suffix")
            val snowfalls = readDoubleArray(hourly, "snowfall$suffix")
            val snowDepthsRaw = readDoubleArray(hourly, "snow_depth$suffix")
            val snowDepthUnit = hourlyUnits?.get("snow_depth$suffix")?.jsonPrimitive?.contentOrNull
                ?: hourlyUnits?.get("snow_depth")?.jsonPrimitive?.contentOrNull ?: "m"
            val snowDepthScale = if (snowDepthUnit == "m") 100.0 else 1.0

            val winds = readDoubleArray(hourly, "wind_speed_10m$suffix")
            val windDirs = readDoubleArray(hourly, "wind_direction_10m$suffix")
            val gusts = readDoubleArray(hourly, "wind_gusts_10m$suffix")
            val clouds = readDoubleArray(hourly, "cloud_cover$suffix")
            val solar = readDoubleArray(hourly, "shortwave_radiation$suffix")
            val freezing = readDoubleArray(hourly, "freezing_level_height$suffix")
            val pressure = readDoubleArray(hourly, "pressure_msl$suffix")
            val cape = readDoubleArray(hourly, "cape$suffix")
            val isDayArr = readDoubleArray(hourly, "is_day$suffix") ?: readDoubleArray(hourly, "is_day")

            val points = times.indices.mapNotNull { idx ->
                val t = temps.getOrNull(idx)
                val p = precips?.getOrNull(idx)
                val w = winds?.getOrNull(idx)
                if (t == null && p == null && w == null) return@mapNotNull null
                RawHourlyPoint(
                    epochHour = times[idx],
                    temperature2m = t,
                    dewPoint2m = dewPoints?.getOrNull(idx),
                    relativeHumidity2m = rhs?.getOrNull(idx),
                    precipitationMm = p,
                    precipitationProbPct = pops?.getOrNull(idx),
                    snowfallCm = snowfalls?.getOrNull(idx),
                    snowDepthCm = snowDepthsRaw?.getOrNull(idx)?.times(snowDepthScale),
                    windSpeed10mKmh = w,
                    windDirection10mDeg = windDirs?.getOrNull(idx),
                    windGusts10mKmh = gusts?.getOrNull(idx),
                    cloudCoverPct = clouds?.getOrNull(idx),
                    solarRadiationWm2 = solar?.getOrNull(idx),
                    freezingLevelM = freezing?.getOrNull(idx),
                    pressureMslHpa = pressure?.getOrNull(idx),
                    capeJKg = cape?.getOrNull(idx),
                    isDay = (isDayArr?.getOrNull(idx) ?: 1.0) >= 0.5,
                )
            }
            if (points.isEmpty()) null else name to points
        }.toMap()

        omModels.mapNotNull { model ->
            val parts = model.openMeteoNames.mapNotNull { byName[it] }
            val points = mergeNames(parts)
            if (points.none { it.temperature2m != null }) null
            else RawModelForecast(
                modelId = model,
                fetchedAtEpochSec = nowSec,
                stationElevationM = elevation,
                timezoneId = timezoneId,
                points = points,
            )
        }
    }

    /**
     * Temperature of each model at each station's own position and height, for the stations' current errors
     * (domain/engine/StationErrors). One request for all stations; the last few hours and the next two.
     */
    suspend fun fetchTemperatureAtStations(
        stations: List<Triple<Double, Double, Double>>,
        models: List<ModelId>,
    ): List<Map<ModelId, Map<Long, Double>>> = withContext(Dispatchers.IO) {
        if (stations.isEmpty() || models.isEmpty()) return@withContext emptyList()
        val names = models.flatMap { it.openMeteoNames }.distinct()
        val url = "https://api.open-meteo.com/v1/forecast".toHttpUrl().newBuilder()
            .addQueryParameter("latitude", stations.joinToString(",") { "%.4f".format(Locale.US, it.first) })
            .addQueryParameter("longitude", stations.joinToString(",") { "%.4f".format(Locale.US, it.second) })
            .addQueryParameter("elevation", stations.joinToString(",") { kotlin.math.round(it.third).toInt().toString() })
            .addQueryParameter("hourly", "temperature_2m")
            .addQueryParameter("models", names.joinToString(","))
            .addQueryParameter("past_hours", "4")
            .addQueryParameter("forecast_hours", "2")
            .addQueryParameter("timeformat", "unixtime")
            .addQueryParameter("timezone", "UTC")
            .build()
        val body = executeGet(url.toString()) ?: return@withContext emptyList()
        val root = runCatching { json.parseToJsonElement(body) }.getOrNull() ?: return@withContext emptyList()
        val locations = (root as? JsonArray)?.map { it.jsonObject } ?: listOf(root.jsonObject)
        if (locations.size != stations.size) return@withContext emptyList()
        locations.map { loc ->
            val hourly = loc["hourly"]?.jsonObject ?: return@map emptyMap()
            val times = hourly["time"]?.jsonArray?.mapNotNull { it.jsonPrimitive.longOrNull } ?: return@map emptyMap()
            models.mapNotNull { m ->
                val parts = m.openMeteoNames.mapNotNull { n ->
                    readDoubleArray(hourly, if (names.size > 1) "temperature_2m_$n" else "temperature_2m")
                }
                if (parts.isEmpty()) return@mapNotNull null
                val series = times.indices.mapNotNull { i -> parts.firstNotNullOfOrNull { it.getOrNull(i) }?.let { times[i] to it } }.toMap()
                if (series.isEmpty()) null else m to series
            }.toMap()
        }
    }

    companion object {
        /** AROME HD lacks clouds, pressure and radiation that plain AROME has; ICON global continues ICON-EU after 120 h. */
        fun mergeNames(parts: List<List<RawHourlyPoint>>): List<RawHourlyPoint> = Merge.points(parts)
    }

    /**
     * Fetches 15-minute hyper-short nowcast series (next 6 hours = 24 steps)
     * across convection-permitting high-res models (ICON-D2, ICON-2I, AROME, ICON-CH1).
     */
    suspend fun fetchMinutely15Nowcast(
        lat: Double,
        lon: Double,
        models: List<ModelId>,
        elevationM: Double? = null,
    ): List<RawMinutely15ModelSeries> = withContext(Dispatchers.IO) {
        val m15Models = models.filter { it.supportsMinutely15 && it.minutely15Param != null }
        val builder = "https://api.open-meteo.com/v1/forecast".toHttpUrl().newBuilder()
            .addQueryParameter("latitude", "%.4f".format(Locale.US, lat))
            .addQueryParameter("longitude", "%.4f".format(Locale.US, lon))
            .addQueryParameter(
                "minutely_15",
                "temperature_2m,precipitation,snowfall,wind_speed_10m,wind_gusts_10m,shortwave_radiation",
            )
            .addQueryParameter("forecast_minutely_15", "24")
            .addQueryParameter("timeformat", "unixtime")
            .addQueryParameter("timezone", "UTC")
        if (elevationM != null && elevationM > -400.0) {
            builder.addQueryParameter("elevation", kotlin.math.round(elevationM).toInt().toString())
        }

        if (m15Models.isNotEmpty()) {
            builder.addQueryParameter("models", m15Models.mapNotNull { it.minutely15Param }.joinToString(","))
        }

        val body = executeGet(builder.build().toString()) ?: return@withContext emptyList()
        val root = runCatching { json.parseToJsonElement(body).jsonObject }.getOrNull()
            ?: return@withContext emptyList()
        if (root["error"]?.jsonPrimitive?.contentOrNull == "true") return@withContext emptyList()
        val m15 = root["minutely_15"]?.jsonObject ?: return@withContext emptyList()
        val times = m15["time"]?.jsonArray?.mapNotNull { it.jsonPrimitive.longOrNull }
            ?: return@withContext emptyList()

        if (m15Models.isEmpty()) {
            val temps = readDoubleArray(m15, "temperature_2m")
            val precs = readDoubleArray(m15, "precipitation")
            val snows = readDoubleArray(m15, "snowfall")
            val winds = readDoubleArray(m15, "wind_speed_10m")
            val gusts = readDoubleArray(m15, "wind_gusts_10m")
            val solars = readDoubleArray(m15, "shortwave_radiation")
            val pts = times.indices.mapNotNull { i ->
                val t = temps?.getOrNull(i)
                val p = precs?.getOrNull(i)
                if (t == null && p == null) return@mapNotNull null
                RawMinutely15Point(
                    epochSec = times[i],
                    tempC = t,
                    precipMm15m = p,
                    snowfallCm15m = snows?.getOrNull(i),
                    windSpeedKmh = winds?.getOrNull(i),
                    windGustKmh = gusts?.getOrNull(i),
                    solarWm2 = solars?.getOrNull(i),
                )
            }
            return@withContext if (pts.isEmpty()) emptyList()
            else listOf(RawMinutely15ModelSeries(ModelId.ECMWF_IFS, pts))
        }

        m15Models.mapNotNull { model ->
            val suffix = if (m15Models.size > 1) "_${model.minutely15Param}" else ""
            val temps = readDoubleArray(m15, "temperature_2m$suffix")
                ?: if (m15Models.size == 1) readDoubleArray(m15, "temperature_2m") else null
            val precs = readDoubleArray(m15, "precipitation$suffix")
                ?: if (m15Models.size == 1) readDoubleArray(m15, "precipitation") else null
            val snows = readDoubleArray(m15, "snowfall$suffix")
            val winds = readDoubleArray(m15, "wind_speed_10m$suffix")
            val gusts = readDoubleArray(m15, "wind_gusts_10m$suffix")
            val solars = readDoubleArray(m15, "shortwave_radiation$suffix")

            val pts = times.indices.mapNotNull { i ->
                val t = temps?.getOrNull(i)
                val p = precs?.getOrNull(i)
                if (t == null && p == null) return@mapNotNull null
                RawMinutely15Point(
                    epochSec = times[i],
                    tempC = t,
                    precipMm15m = p,
                    snowfallCm15m = snows?.getOrNull(i),
                    windSpeedKmh = winds?.getOrNull(i),
                    windGustKmh = gusts?.getOrNull(i),
                    solarWm2 = solars?.getOrNull(i),
                )
            }
            if (pts.isEmpty()) null else RawMinutely15ModelSeries(model, pts)
        }
    }

    /**
     * Queries Open-Meteo's Previous Runs API to retrieve run-to-run ("dProg/dt")
     * evolution comparing today's run against runs issued 24h and 48h ago.
     */
    suspend fun fetchPreviousRunsTrend(
        lat: Double,
        lon: Double,
        forecastDays: Int = 5,
        elevationM: Double? = null,
    ): RawPreviousRunsSeries? = withContext(Dispatchers.IO) {
        val urlBuilder = "https://previous-runs-api.open-meteo.com/v1/forecast".toHttpUrl().newBuilder()
            .addQueryParameter("latitude", "%.4f".format(Locale.US, lat))
            .addQueryParameter("longitude", "%.4f".format(Locale.US, lon))
            .addQueryParameter(
                "hourly",
                "temperature_2m,temperature_2m_previous_day1,temperature_2m_previous_day2," +
                    "precipitation,precipitation_previous_day1,precipitation_previous_day2," +
                    "wind_speed_10m,wind_speed_10m_previous_day1",
            )
            .addQueryParameter("forecast_days", forecastDays.toString())
            .addQueryParameter("timeformat", "unixtime")
            .addQueryParameter("timezone", "UTC")
        if (elevationM != null && elevationM > -400.0) {
            urlBuilder.addQueryParameter("elevation", kotlin.math.round(elevationM).toInt().toString())
        }

        val body = executeGet(urlBuilder.build().toString()) ?: return@withContext null
        val root = runCatching { json.parseToJsonElement(body).jsonObject }.getOrNull()
            ?: return@withContext null
        if (root["error"]?.jsonPrimitive?.contentOrNull == "true") return@withContext null
        val hourly = root["hourly"]?.jsonObject ?: return@withContext null
        val times = hourly["time"]?.jsonArray?.mapNotNull { it.jsonPrimitive.longOrNull }
            ?: return@withContext null

        val t0 = readDoubleArray(hourly, "temperature_2m")
        val t1 = readDoubleArray(hourly, "temperature_2m_previous_day1")
        val t2 = readDoubleArray(hourly, "temperature_2m_previous_day2")
        val p0 = readDoubleArray(hourly, "precipitation")
        val p1 = readDoubleArray(hourly, "precipitation_previous_day1")
        val p2 = readDoubleArray(hourly, "precipitation_previous_day2")
        val w0 = readDoubleArray(hourly, "wind_speed_10m")
        val w1 = readDoubleArray(hourly, "wind_speed_10m_previous_day1")

        val points = times.indices.mapNotNull { i ->
            val curT = t0?.getOrNull(i)
            val prevT = t1?.getOrNull(i)
            if (curT == null && prevT == null) return@mapNotNull null
            PreviousRunHourlyPoint(
                epochHour = times[i],
                currentTempC = curT,
                prev24hTempC = prevT,
                prev48hTempC = t2?.getOrNull(i),
                currentPrecipMm = p0?.getOrNull(i),
                prev24hPrecipMm = p1?.getOrNull(i),
                prev48hPrecipMm = p2?.getOrNull(i),
                currentWindKmh = w0?.getOrNull(i),
                prev24hWindKmh = w1?.getOrNull(i),
            )
        }
        if (points.isEmpty()) null
        else RawPreviousRunsSeries(
            fetchedAtEpochSec = System.currentTimeMillis() / 1000L,
            sourceLabel = "Open-Meteo Previous Runs (-24h / -48h)",
            points = points,
        )
    }

    /**
     * Fetches multi-scale ensemble members:
     * - Inside Central Europe / Alps: DWD ICON-D2-EPS (2.2 km, 20 members, 0–48h) +
     *   ECMWF IFS (51 members) + ECMWF AIFS-ENS (51 AI members)
     * - Outside ICON-D2 domain: ECMWF IFS + ECMWF AIFS-ENS
     * Computes blended p10/p90 temperature bands and precipitation probabilities.
     */
    suspend fun fetchEnsembleSpread(
        lat: Double,
        lon: Double,
        forecastDays: Int = 10,
        elevationM: Double? = null,
    ): Map<Long, EnsembleSpreadPoint> = withContext(Dispatchers.IO) {
        val inIconD2Domain = lat in 44.0..56.0 && lon in 4.0..17.5
        val primaryModels = if (inIconD2Domain) {
            "icon_d2,ecmwf_ifs025,ecmwf_aifs025"
        } else {
            "ecmwf_ifs025,ecmwf_aifs025"
        }
        val parsed = fetchEnsembleInternal(lat, lon, forecastDays, primaryModels, elevationM)
        if (parsed.isNotEmpty()) return@withContext parsed
        // Graceful fallback to pure ECMWF IFS if multi-model ensemble request fails
        fetchEnsembleInternal(lat, lon, forecastDays, "ecmwf_ifs025", elevationM)
    }

    private fun fetchEnsembleInternal(
        lat: Double,
        lon: Double,
        forecastDays: Int,
        modelsParam: String,
        elevationM: Double? = null,
    ): Map<Long, EnsembleSpreadPoint> {
        val builder = "https://ensemble-api.open-meteo.com/v1/ensemble".toHttpUrl().newBuilder()
            .addQueryParameter("latitude", "%.4f".format(Locale.US, lat))
            .addQueryParameter("longitude", "%.4f".format(Locale.US, lon))
            .addQueryParameter("hourly", "temperature_2m,precipitation")
            .addQueryParameter("models", modelsParam)
            .addQueryParameter("forecast_days", forecastDays.toString())
            .addQueryParameter("timeformat", "unixtime")
            .addQueryParameter("timezone", "UTC")
        if (elevationM != null && elevationM > -400.0) {
            builder.addQueryParameter("elevation", kotlin.math.round(elevationM).toInt().toString())
        }

        val body = executeGet(builder.build().toString()) ?: return emptyMap()
        val root = runCatching { json.parseToJsonElement(body).jsonObject }.getOrNull()
            ?: return emptyMap()
        if (root["error"]?.jsonPrimitive?.contentOrNull == "true") return emptyMap()

        val hourly = root["hourly"]?.jsonObject ?: return emptyMap()
        val times = hourly["time"]?.jsonArray?.mapNotNull { it.jsonPrimitive.longOrNull }
            ?: return emptyMap()

        val d2TempMembers = mutableListOf<List<Double?>>()
        val globalTempMembers = mutableListOf<List<Double?>>()
        val d2PrecipMembers = mutableListOf<List<Double?>>()
        val globalPrecipMembers = mutableListOf<List<Double?>>()

        for ((key, el) in hourly.entries) {
            when {
                key.startsWith("temperature_2m") -> {
                    val arr = parseArray(el.jsonArray)
                    if (key.contains("icon_d2")) d2TempMembers += arr else globalTempMembers += arr
                }
                key.startsWith("precipitation") -> {
                    val arr = parseArray(el.jsonArray)
                    if (key.contains("icon_d2")) d2PrecipMembers += arr else globalPrecipMembers += arr
                }
            }
        }

        if (d2TempMembers.isEmpty() && globalTempMembers.isEmpty() &&
            d2PrecipMembers.isEmpty() && globalPrecipMembers.isEmpty()
        ) {
            return emptyMap()
        }

        val result = HashMap<Long, EnsembleSpreadPoint>(times.size)
        for (i in times.indices) {
            val d2T = d2TempMembers.mapNotNull { it.getOrNull(i) }.sorted()
            val globT = globalTempMembers.mapNotNull { it.getOrNull(i) }.sorted()
            val d2P = d2PrecipMembers.mapNotNull { it.getOrNull(i) }.sorted()
            val globP = globalPrecipMembers.mapNotNull { it.getOrNull(i) }.sorted()

            if (d2T.isEmpty() && globT.isEmpty() && d2P.isEmpty() && globP.isEmpty()) continue

            val tempP10 = blendQuantile(d2T, globT, 0.10)
            val tempP90 = blendQuantile(d2T, globT, 0.90)
            val precipProb = blendPrecipProb(d2P, globP)
            val precipP90 = blendQuantile(d2P, globP, 0.90)

            result[times[i]] = EnsembleSpreadPoint(
                epochHour = times[i],
                tempP10 = tempP10,
                tempP90 = tempP90,
                precipProbPct = precipProb,
                precipP90Mm = precipP90,
            )
        }
        return result
    }

    private fun blendQuantile(d2Sorted: List<Double>, globSorted: List<Double>, q: Double): Double? {
        val hasD2 = d2Sorted.size >= 5
        val hasGlob = globSorted.size >= 3
        return when {
            hasD2 && hasGlob -> 0.60 * quantileSorted(d2Sorted, q) + 0.40 * quantileSorted(globSorted, q)
            hasD2 -> quantileSorted(d2Sorted, q)
            hasGlob -> quantileSorted(globSorted, q)
            else -> (d2Sorted + globSorted).sorted().takeIf { it.size >= 3 }?.let { quantileSorted(it, q) }
        }
    }

    private fun blendPrecipProb(d2Sorted: List<Double>, globSorted: List<Double>): Double? {
        val hasD2 = d2Sorted.size >= 5
        val hasGlob = globSorted.size >= 3
        val d2Pop = if (hasD2) (d2Sorted.count { it >= 0.2 }.toDouble() / d2Sorted.size) * 100.0 else null
        val globPop = if (hasGlob) (globSorted.count { it >= 0.2 }.toDouble() / globSorted.size) * 100.0 else null
        return when {
            d2Pop != null && globPop != null -> 0.60 * d2Pop + 0.40 * globPop
            d2Pop != null -> d2Pop
            globPop != null -> globPop
            else -> {
                val all = d2Sorted + globSorted
                all.takeIf { it.isNotEmpty() }?.let { (it.count { mm -> mm >= 0.2 }.toDouble() / it.size) * 100.0 }
            }
        }
    }

    /**
     * Samples Open-Meteo's keyless 30 m Copernicus DEM (/v1/elevation) once per city
     * along 24 azimuth rays (every 15°) × 3 radii (1.5 km, 4.0 km, 9.5 km) = 73 points
     * in a single HTTP request to build a 360° mountain horizon skyline.
     */
    suspend fun fetchTerrainHorizonProfile(
        lat: Double,
        lon: Double,
        fallbackElevationM: Double,
    ): com.millibar.app.domain.model.TerrainHorizonProfile? = withContext(Dispatchers.IO) {
        val radiiKm = doubleArrayOf(1.5, 4.0, 9.5)
        val rayCount = 24
        val lats = ArrayList<String>(1 + rayCount * radiiKm.size)
        val lons = ArrayList<String>(1 + rayCount * radiiKm.size)
        lats += "%.4f".format(Locale.US, lat)
        lons += "%.4f".format(Locale.US, lon)

        val cosLat = kotlin.math.cos(Math.toRadians(lat)).coerceAtLeast(0.1)
        for (ray in 0 until rayCount) {
            val azRad = Math.toRadians(ray * (360.0 / rayCount))
            val cosAz = kotlin.math.cos(azRad)
            val sinAz = kotlin.math.sin(azRad)
            for (rKm in radiiKm) {
                val pLat = (lat + (rKm * cosAz) / 111.32).coerceIn(-89.9, 89.9)
                val pLon = lon + (rKm * sinAz) / (111.32 * cosLat)
                lats += "%.4f".format(Locale.US, pLat)
                lons += "%.4f".format(Locale.US, pLon)
            }
        }

        val url = "https://api.open-meteo.com/v1/elevation".toHttpUrl().newBuilder()
            .addQueryParameter("latitude", lats.joinToString(","))
            .addQueryParameter("longitude", lons.joinToString(","))
            .build()

        val body = executeGet(url.toString()) ?: return@withContext null
        val root = runCatching { json.parseToJsonElement(body).jsonObject }.getOrNull() ?: return@withContext null
        val elevs = root["elevation"]?.jsonArray?.map { it.jsonPrimitive.doubleOrNull } ?: return@withContext null
        if (elevs.size < 1 + rayCount * radiiKm.size) return@withContext null

        val centerElev = elevs[0] ?: fallbackElevationM
        val angles = ArrayList<Double>(rayCount)
        var idx = 1
        for (ray in 0 until rayCount) {
            var maxAngleDeg = 0.0
            for (rKm in radiiKm) {
                val ringElev = elevs[idx++]
                if (ringElev != null) {
                    val distM = rKm * 1000.0
                    // Standard Earth curvature minus atmospheric refraction (0.87 factor)
                    val curvDropM = (distM * distM) / (2.0 * 6_371_000.0) * 0.87
                    val angleDeg = Math.toDegrees(kotlin.math.atan2(ringElev - centerElev - curvDropM, distM))
                    if (angleDeg > maxAngleDeg) maxAngleDeg = angleDeg
                }
            }
            angles += maxAngleDeg.coerceIn(0.0, 75.0)
        }

        com.millibar.app.domain.model.TerrainHorizonProfile(
            fetchedAtEpochSec = System.currentTimeMillis() / 1000L,
            centerElevationM = centerElev,
            horizonAnglesDeg = angles,
        )
    }

    /** Copernicus CAMS European 11 km Air Quality, Gases, Dust, UV, and 6 Pollens. */
    suspend fun fetchAirQuality(lat: Double, lon: Double): AirQualitySnapshot? = withContext(Dispatchers.IO) {
        val url = "https://air-quality-api.open-meteo.com/v1/air-quality".toHttpUrl().newBuilder()
            .addQueryParameter("latitude", "%.4f".format(Locale.US, lat))
            .addQueryParameter("longitude", "%.4f".format(Locale.US, lon))
            .addQueryParameter(
                "hourly",
                "european_aqi,pm2_5,pm10,nitrogen_dioxide,ozone,sulphur_dioxide,carbon_monoxide," +
                    "ammonia,dust,aerosol_optical_depth,uv_index,uv_index_clear_sky," +
                    "alder_pollen,birch_pollen,grass_pollen,mugwort_pollen,olive_pollen,ragweed_pollen",
            )
            .addQueryParameter("forecast_days", "2")
            .addQueryParameter("timeformat", "unixtime")
            .addQueryParameter("timezone", "UTC")
            .build()

        val body = executeGet(url.toString()) ?: return@withContext null
        val root = runCatching { json.parseToJsonElement(body).jsonObject }.getOrNull() ?: return@withContext null
        val hourly = root["hourly"]?.jsonObject ?: return@withContext null
        val times = hourly["time"]?.jsonArray?.mapNotNull { it.jsonPrimitive.longOrNull } ?: return@withContext null
        val nowSec = System.currentTimeMillis() / 1000L
        val idx = times.indices.minByOrNull { kotlin.math.abs(times[it] - nowSec) } ?: return@withContext null

        val aqiArr = readDoubleArray(hourly, "european_aqi")
        val pm25Arr = readDoubleArray(hourly, "pm2_5")
        val pm10Arr = readDoubleArray(hourly, "pm10")
        val no2Arr = readDoubleArray(hourly, "nitrogen_dioxide")
        val o3Arr = readDoubleArray(hourly, "ozone")
        val so2Arr = readDoubleArray(hourly, "sulphur_dioxide")
        val coArr = readDoubleArray(hourly, "carbon_monoxide")
        val nh3Arr = readDoubleArray(hourly, "ammonia")
        val dustArr = readDoubleArray(hourly, "dust")
        val aodArr = readDoubleArray(hourly, "aerosol_optical_depth")
        val uvArr = readDoubleArray(hourly, "uv_index")
        val uvClearArr = readDoubleArray(hourly, "uv_index_clear_sky")
        val alderArr = readDoubleArray(hourly, "alder_pollen")
        val birchArr = readDoubleArray(hourly, "birch_pollen")
        val grassArr = readDoubleArray(hourly, "grass_pollen")
        val mugwortArr = readDoubleArray(hourly, "mugwort_pollen")
        val oliveArr = readDoubleArray(hourly, "olive_pollen")
        val ragweedArr = readDoubleArray(hourly, "ragweed_pollen")

        val series = times.indices
            .filter { times[it] >= (nowSec / 3600L) * 3600L }
            .take(24)
            .map { i ->
                AirQualityHourlyPoint(
                    epochHour = times[i],
                    europeanAqi = aqiArr?.getOrNull(i)?.toInt(),
                    uvIndex = uvArr?.getOrNull(i),
                    uvClearSky = uvClearArr?.getOrNull(i),
                    pm25 = pm25Arr?.getOrNull(i),
                    pm10 = pm10Arr?.getOrNull(i),
                )
            }

        AirQualitySnapshot(
            europeanAqi = aqiArr?.getOrNull(idx)?.toInt(),
            pm25 = pm25Arr?.getOrNull(idx),
            pm10 = pm10Arr?.getOrNull(idx),
            no2 = no2Arr?.getOrNull(idx),
            ozone = o3Arr?.getOrNull(idx),
            so2 = so2Arr?.getOrNull(idx),
            co = coArr?.getOrNull(idx),
            ammonia = nh3Arr?.getOrNull(idx),
            dust = dustArr?.getOrNull(idx),
            aerosolOpticalDepth = aodArr?.getOrNull(idx),
            uvIndex = uvArr?.getOrNull(idx),
            uvIndexClearSky = uvClearArr?.getOrNull(idx),
            alderPollen = alderArr?.getOrNull(idx),
            birchPollen = birchArr?.getOrNull(idx),
            grassPollen = grassArr?.getOrNull(idx),
            mugwortPollen = mugwortArr?.getOrNull(idx),
            olivePollen = oliveArr?.getOrNull(idx),
            ragweedPollen = ragweedArr?.getOrNull(idx),
            hourlySeries = series,
        )
    }

    /** EUMETSAT Meteosat observed total shortwave solar radiation (W/m²) over Europe. */
    suspend fun fetchSatelliteTotalRadiation(
        lat: Double,
        lon: Double,
    ): List<SatelliteRadiationPoint> = withContext(Dispatchers.IO) {
        val url = "https://satellite-api.open-meteo.com/v1/archive".toHttpUrl().newBuilder()
            .addQueryParameter("latitude", "%.4f".format(Locale.US, lat))
            .addQueryParameter("longitude", "%.4f".format(Locale.US, lon))
            .addQueryParameter("hourly", "shortwave_radiation")
            .addQueryParameter("past_days", "1")
            .addQueryParameter("forecast_days", "1")
            .addQueryParameter("timeformat", "unixtime")
            .addQueryParameter("timezone", "UTC")
            .build()

        val body = executeGet(url.toString()) ?: return@withContext emptyList()
        val root = runCatching { json.parseToJsonElement(body).jsonObject }.getOrNull()
            ?: return@withContext emptyList()
        if (root["error"]?.jsonPrimitive?.contentOrNull == "true") return@withContext emptyList()
        val hourly = root["hourly"]?.jsonObject ?: return@withContext emptyList()
        val times = hourly["time"]?.jsonArray?.mapNotNull { it.jsonPrimitive.longOrNull }
            ?: return@withContext emptyList()
        val rad = readDoubleArray(hourly, "shortwave_radiation") ?: return@withContext emptyList()

        times.indices.mapNotNull { i ->
            val v = rad.getOrNull(i) ?: return@mapNotNull null
            SatelliteRadiationPoint(epochHour = times[i], shortwaveWm2 = v.coerceAtLeast(0.0))
        }
    }

    /**
     * Fetches the past 24 hours of stitched high-resolution initial analysis hours from Open-Meteo
     * (Temp, Rain, Humidity, Solar Radiation, Wind & Gusts) for the Now tab's Past 24h History card.
     */
    suspend fun fetchPast24hAnalysis(
        lat: Double,
        lon: Double,
        elevationM: Double? = null,
    ): List<com.millibar.app.domain.model.Past24hHourlyPoint> = withContext(Dispatchers.IO) {
        val builder = "https://api.open-meteo.com/v1/forecast".toHttpUrl().newBuilder()
            .addQueryParameter("latitude", "%.4f".format(Locale.US, lat))
            .addQueryParameter("longitude", "%.4f".format(Locale.US, lon))
            .addQueryParameter(
                "hourly",
                "temperature_2m,relative_humidity_2m,precipitation,shortwave_radiation,wind_speed_10m,wind_gusts_10m",
            )
            .addQueryParameter("past_hours", "24")
            .addQueryParameter("forecast_hours", "1")
            .addQueryParameter("timeformat", "unixtime")
            .addQueryParameter("timezone", "UTC")
        if (elevationM != null && elevationM > -400.0) {
            builder.addQueryParameter("elevation", kotlin.math.round(elevationM).toInt().toString())
        }

        val body = executeGet(builder.build().toString()) ?: return@withContext emptyList()
        val root = runCatching { json.parseToJsonElement(body).jsonObject }.getOrNull()
            ?: return@withContext emptyList()
        if (root["error"]?.jsonPrimitive?.contentOrNull == "true") return@withContext emptyList()
        val hourly = root["hourly"]?.jsonObject ?: return@withContext emptyList()
        val times = hourly["time"]?.jsonArray?.mapNotNull { it.jsonPrimitive.longOrNull }
            ?: return@withContext emptyList()

        val temps = readDoubleArray(hourly, "temperature_2m")
        val rhs = readDoubleArray(hourly, "relative_humidity_2m")
        val precs = readDoubleArray(hourly, "precipitation")
        val rads = readDoubleArray(hourly, "shortwave_radiation")
        val winds = readDoubleArray(hourly, "wind_speed_10m")
        val gusts = readDoubleArray(hourly, "wind_gusts_10m")

        val nowHour = (System.currentTimeMillis() / 1000L / 3600L) * 3600L
        times.indices.mapNotNull { i ->
            val h = times[i]
            if (h > nowHour) return@mapNotNull null
            com.millibar.app.domain.model.Past24hHourlyPoint(
                epochHour = h,
                tempC = temps?.getOrNull(i),
                precipMm = precs?.getOrNull(i)?.coerceAtLeast(0.0),
                relativeHumidityPct = rhs?.getOrNull(i),
                solarRadiationWm2 = rads?.getOrNull(i)?.coerceAtLeast(0.0),
                windSpeedKmh = winds?.getOrNull(i),
                windGustKmh = gusts?.getOrNull(i),
            )
        }
    }

    /**
     * Fetches the past 3 days of stitched highest-resolution initial analysis hours
     * from Open-Meteo as the fallback ground truth when no physical station exists within 40 km.
     */
    suspend fun fetchPastAnalysisGroundTruth(
        lat: Double,
        lon: Double,
        elevationM: Double? = null,
    ): List<RawHourlyPoint> = withContext(Dispatchers.IO) {
        val builder = "https://api.open-meteo.com/v1/forecast".toHttpUrl().newBuilder()
            .addQueryParameter("latitude", "%.4f".format(Locale.US, lat))
            .addQueryParameter("longitude", "%.4f".format(Locale.US, lon))
            .addQueryParameter(
                "hourly",
                "temperature_2m,dew_point_2m,precipitation,wind_speed_10m,wind_gusts_10m,shortwave_radiation",
            )
            .addQueryParameter("past_days", "3")
            .addQueryParameter("forecast_days", "1")
            .addQueryParameter("timeformat", "unixtime")
            .addQueryParameter("timezone", "UTC")
        if (elevationM != null && elevationM > -400.0) {
            builder.addQueryParameter("elevation", kotlin.math.round(elevationM).toInt().toString())
        }

        val body = executeGet(builder.build().toString()) ?: return@withContext emptyList()
        val root = runCatching { json.parseToJsonElement(body).jsonObject }.getOrNull()
            ?: return@withContext emptyList()
        val hourly = root["hourly"]?.jsonObject ?: return@withContext emptyList()
        val times = hourly["time"]?.jsonArray?.mapNotNull { it.jsonPrimitive.longOrNull }
            ?: return@withContext emptyList()
        val nowHour = (System.currentTimeMillis() / 1000L / 3600L) * 3600L

        val temps = readDoubleArray(hourly, "temperature_2m")
        val tds = readDoubleArray(hourly, "dew_point_2m")
        val precs = readDoubleArray(hourly, "precipitation")
        val winds = readDoubleArray(hourly, "wind_speed_10m")
        val gusts = readDoubleArray(hourly, "wind_gusts_10m")
        val solar = readDoubleArray(hourly, "shortwave_radiation")

        times.indices.mapNotNull { i ->
            if (times[i] > nowHour) return@mapNotNull null
            RawHourlyPoint(
                epochHour = times[i],
                temperature2m = temps?.getOrNull(i),
                dewPoint2m = tds?.getOrNull(i),
                precipitationMm = precs?.getOrNull(i),
                windSpeed10mKmh = winds?.getOrNull(i),
                windGusts10mKmh = gusts?.getOrNull(i),
                solarRadiationWm2 = solar?.getOrNull(i),
            )
        }
    }

    suspend fun searchCities(query: String): List<SavedLocation> = withContext(Dispatchers.IO) {
        if (query.trim().length < 2) return@withContext emptyList()
        val url = "https://geocoding-api.open-meteo.com/v1/search".toHttpUrl().newBuilder()
            .addQueryParameter("name", query.trim())
            .addQueryParameter("count", "12")
            .addQueryParameter("language", com.millibar.app.domain.i18n.I18n.activeLang.isoCode)
            .addQueryParameter("format", "json")
            .build()

        val body = executeGet(url.toString()) ?: return@withContext emptyList()
        val root = runCatching { json.parseToJsonElement(body).jsonObject }.getOrNull()
            ?: return@withContext emptyList()
        val results = root["results"]?.jsonArray ?: return@withContext emptyList()

        results.mapNotNull { el ->
            val obj = el.jsonObject
            val name = obj["name"]?.jsonPrimitive?.contentOrNull ?: return@mapNotNull null
            val lat = obj["latitude"]?.jsonPrimitive?.doubleOrNull ?: return@mapNotNull null
            val lon = obj["longitude"]?.jsonPrimitive?.doubleOrNull ?: return@mapNotNull null
            val cc = obj["country_code"]?.jsonPrimitive?.contentOrNull ?: ""
            val admin = obj["admin1"]?.jsonPrimitive?.contentOrNull ?: ""
            val elev = obj["elevation"]?.jsonPrimitive?.doubleOrNull ?: 0.0
            SavedLocation(
                name = name,
                adminRegion = admin,
                countryCode = cc,
                lat = lat,
                lon = lon,
                elevationM = elev,
                regionTag = RegionResolver.resolveRegion(lat, lon, cc),
            )
        }
    }

    private fun executeGet(url: String): String? {
        val req = Request.Builder()
            .url(url)
            .header("User-Agent", "MillibarAndroid/1.1 (personal-weather-app)")
            .build()
        return runCatching {
            httpClient.newCall(req).execute().use { resp ->
                if (resp.isSuccessful) resp.body?.string() else null
            }
        }.getOrNull()
    }

    private fun readDoubleArray(obj: JsonObject, key: String): List<Double?>? {
        val arr = obj[key]?.jsonArray ?: return null
        return parseArray(arr)
    }

    private fun parseArray(arr: JsonArray): List<Double?> =
        arr.map { it.jsonPrimitive.doubleOrNull }

    private fun quantileSorted(sorted: List<Double>, q: Double): Double {
        val pos = q.coerceIn(0.0, 1.0) * (sorted.size - 1)
        val lo = pos.toInt()
        val hi = min(lo + 1, sorted.size - 1)
        val frac = pos - lo
        return sorted[lo] * (1.0 - frac) + sorted[hi] * frac
    }
}
