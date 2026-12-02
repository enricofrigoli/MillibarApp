package com.millibar.app.data.remote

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
                ?: return@withContext emptyList()
            parseLatest(body, json, lat, lon).filter { it.distanceKm <= radiusKm }.sortedBy { it.distanceKm }
        }

    companion object {
        private const val RESOURCE = "/com/millibar/app/data/remote/meteohub-heights.csv"

        /** MeteoHub gives no heights: the dev app's list from the Copernicus 30 m terrain model (4,310 stations). */
        private val heights: Map<Pair<Double, Double>, Double> by lazy {
            MeteoHubClient::class.java.getResourceAsStream(RESOURCE)!!.bufferedReader().useLines { lines ->
                lines.mapNotNull { l -> l.split(",").mapNotNull { it.toDoubleOrNull() }.takeIf { it.size == 3 }?.let { (it[0] to it[1]) to it[2] } }.toMap()
            }
        }

        fun heightOf(lat: Double, lon: Double): Double? = heights[lat to lon]

        /** One reading per official station: its latest 2 m temperature that MeteoHub marks reliable. */
        fun parseLatest(body: String, json: Json, lat: Double, lon: Double): List<LiveStationReading> {
            val data = runCatching { json.parseToJsonElement(body).jsonObject["data"]?.jsonArray }.getOrNull() ?: return emptyList()
            return data.mapNotNull { e ->
                val st = e.jsonObject["stat"]?.jsonObject ?: return@mapNotNull null
                val net = st["net"]?.jsonPrimitive?.contentOrNull ?: return@mapNotNull null
                if (net == "mnw") return@mapNotNull null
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
                    kind = LiveStationKind.ITALIAN_ARPA,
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
