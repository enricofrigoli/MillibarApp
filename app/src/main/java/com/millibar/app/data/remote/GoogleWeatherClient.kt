package com.millibar.app.data.remote

import com.millibar.app.domain.model.ApiKeyTestResult
import com.millibar.app.domain.model.GoogleBenchmarkSummary
import com.millibar.app.domain.model.HourlyConsensusPoint
import com.millibar.app.domain.model.RawHourlyPoint
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.CacheControl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import java.time.Instant
import java.util.Locale
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * Optional BYOK client for Google Maps Platform Weather API (WeatherNext / MetNet-3).
 *
 * Kept strictly SEPARATE from Millibar's weighted European model fusion so an already-blended
 * ensemble is never double-counted. Used as an independent benchmark line, delta readout,
 * and SQLite station-verification competitor.
 *
 * Endpoint: GET https://weather.googleapis.com/v1/forecast/hours:lookup
 * Auth: X-Goog-Api-Key header + CacheControl.noStore() so personal keys never enter URL strings or http_cache.
 */
class GoogleWeatherClient(
    private val httpClient: OkHttpClient,
    private val json: Json,
) {
    data class FetchOutcome(
        val summary: GoogleBenchmarkSummary?,
        val callsMade: Int,
    )

    suspend fun fetchHourlyBenchmark(
        lat: Double,
        lon: Double,
        apiKey: String,
        maxPages: Int = 2,
    ): FetchOutcome = withContext(Dispatchers.IO) {
        val trimmedKey = apiKey.trim()
        if (trimmedKey.isEmpty()) return@withContext FetchOutcome(null, 0)

        val collected = mutableListOf<RawHourlyPoint>()
        var currentCondition: String? = null
        var pageToken: String? = null
        var callsMade = 0

        for (page in 0 until maxPages.coerceIn(1, 4)) {
            val req = buildHourlyRequest(
                lat = lat,
                lon = lon,
                apiKey = trimmedKey,
                totalHours = maxPages * 24,
                pageSize = 24,
                pageToken = pageToken,
            )

            callsMade++
            val (code, body) = executeRequest(req)
            if (code !in 200..299 || body == null) break

            val parsed = parseHourlyResponse(json, body)
            if (page == 0) {
                currentCondition = parsed.firstConditionText
            }
            collected += parsed.points
            pageToken = parsed.nextPageToken
            if (pageToken.isNullOrBlank()) break
        }

        if (collected.isEmpty()) {
            return@withContext FetchOutcome(null, callsMade)
        }

        val sorted = collected.distinctBy { it.epochHour }.sortedBy { it.epochHour }
        val first = sorted.first()
        val summary = GoogleBenchmarkSummary(
            fetchedAtEpochSec = System.currentTimeMillis() / 1000L,
            currentCondition = currentCondition,
            currentTempC = first.temperature2m,
            currentPrecipProbPct = first.precipitationProbPct?.roundToInt(),
            currentWindKmh = first.windSpeed10mKmh,
            currentGustKmh = first.windGusts10mKmh,
            hourlyPoints = sorted,
        )
        FetchOutcome(summary, callsMade)
    }

    /**
     * Validates the user's Google Weather API key with a single lightweight request (hours=1, pageSize=1).
     * Never logs, caches to disk, or echoes the key in the returned diagnostic message.
     */
    suspend fun testApiKey(
        apiKey: String,
        lat: Double,
        lon: Double,
    ): ApiKeyTestResult = withContext(Dispatchers.IO) {
        val trimmed = apiKey.trim()
        if (trimmed.isEmpty()) {
            return@withContext ApiKeyTestResult(false, null, "Paste a Google Maps Platform API key first.")
        }
        val req = buildHourlyRequest(
            lat = lat,
            lon = lon,
            apiKey = trimmed,
            totalHours = 1,
            pageSize = 1,
            pageToken = null,
        )

        val (code, body) = executeRequest(req)
        when {
            code in 200..299 && body != null -> {
                val parsed = parseHourlyResponse(json, body)
                val first = parsed.points.firstOrNull()
                if (first != null) {
                    val tempStr = first.temperature2m?.let { "${"%.1f".format(Locale.US, it)}°C" } ?: "—"
                    val windStr = first.windSpeed10mKmh?.let { "${it.roundToInt()} km/h" } ?: "—"
                    val condStr = parsed.firstConditionText ?: "OK"
                    ApiKeyTestResult(true, code, "Connected · $tempStr · $condStr · Wind $windStr")
                } else {
                    ApiKeyTestResult(false, code, "HTTP $code received, but forecastHours array was empty.")
                }
            }
            code == 400 -> ApiKeyTestResult(false, code, "HTTP 400: Invalid API key format or request parameters.")
            code == 401 -> ApiKeyTestResult(false, code, "HTTP 401: Unauthorized — check API key.")
            code == 403 -> ApiKeyTestResult(
                false,
                code,
                "HTTP 403: Ensure 'Weather API' is enabled & billing is linked in Google Cloud Console.",
            )
            code == 429 -> ApiKeyTestResult(false, code, "HTTP 429: Google Weather API quota exceeded.")
            code == null -> ApiKeyTestResult(false, null, "Network error — could not reach weather.googleapis.com.")
            else -> {
                val apiMsg = body?.let { extractGoogleErrorMessage(json, it) }
                ApiKeyTestResult(false, code, "HTTP $code${apiMsg?.let { ": $it" } ?: ""}")
            }
        }
    }

    private fun executeRequest(req: Request): Pair<Int?, String?> {
        return runCatching {
            httpClient.newCall(req).execute().use { resp ->
                resp.code to resp.body?.string()
            }
        }.getOrElse { null to null }
    }

    data class ParsedGoogleHourlyPage(
        val points: List<RawHourlyPoint>,
        val firstConditionText: String?,
        val nextPageToken: String?,
    )

    companion object {
        private val NO_STORE_CACHE = CacheControl.Builder().noStore().build()

        fun buildHourlyRequest(
            lat: Double,
            lon: Double,
            apiKey: String,
            totalHours: Int,
            pageSize: Int,
            pageToken: String? = null,
        ): Request {
            val urlBuilder = "https://weather.googleapis.com/v1/forecast/hours:lookup".toHttpUrl().newBuilder()
                .addQueryParameter("location.latitude", "%.4f".format(Locale.US, lat))
                .addQueryParameter("location.longitude", "%.4f".format(Locale.US, lon))
                .addQueryParameter("hours", totalHours.toString())
                .addQueryParameter("pageSize", pageSize.toString())
                .addQueryParameter("unitsSystem", "METRIC")
            if (!pageToken.isNullOrBlank()) {
                urlBuilder.addQueryParameter("pageToken", pageToken)
            }
            return Request.Builder()
                .url(urlBuilder.build())
                .cacheControl(NO_STORE_CACHE)
                .header("X-Goog-Api-Key", apiKey.trim())
                .header("User-Agent", "MillibarAndroid/1.2 (personal-weather-app)")
                .build()
        }
        /**
         * Pure JSON parser for Google Weather v1 `forecast/hours:lookup` response.
         * Units verified against Google Maps Platform Weather API METRIC specification:
         * - temperature / dewPoint: CELSIUS
         * - precipitation.qpf: MILLIMETERS (liquid water equivalent)
         * - precipitation.snowQpf: MILLIMETERS (unmelted snow depth -> /10.0 for cm)
         * - wind.speed / wind.gust: KILOMETERS_PER_HOUR
         * - airPressure.meanSeaLevelMillibars: hPa (= mbar)
         */
        fun parseHourlyResponse(json: Json, body: String): ParsedGoogleHourlyPage {
            val root = runCatching { json.parseToJsonElement(body).jsonObject }.getOrNull()
                ?: return ParsedGoogleHourlyPage(emptyList(), null, null)
            val arr = root["forecastHours"]?.jsonArray
                ?: return ParsedGoogleHourlyPage(emptyList(), null, null)

            var firstCondition: String? = null
            val points = arr.mapNotNull { el ->
                val obj = el.jsonObject
                val startIso = obj["interval"]?.jsonObject?.get("startTime")?.jsonPrimitive?.contentOrNull
                    ?: return@mapNotNull null
                val epochSec = runCatching { Instant.parse(startIso).epochSecond }.getOrNull()
                    ?: return@mapNotNull null
                val epochHour = (epochSec / 3600L) * 3600L

                if (firstCondition == null) {
                    firstCondition = obj["weatherCondition"]?.jsonObject
                        ?.get("description")?.jsonObject
                        ?.get("text")?.jsonPrimitive?.contentOrNull
                }

                val tempC = readTempCelsius(obj["temperature"]?.jsonObject)
                val dewPtC = readTempCelsius(obj["dewPoint"]?.jsonObject)
                val rhPct = obj["relativeHumidity"]?.jsonPrimitive?.doubleOrNull?.coerceIn(0.0, 100.0)
                val cloudPct = obj["cloudCover"]?.jsonPrimitive?.doubleOrNull?.coerceIn(0.0, 100.0)
                val pressureHpa = obj["airPressure"]?.jsonObject
                    ?.get("meanSeaLevelMillibars")?.jsonPrimitive?.doubleOrNull
                val isDay = obj["isDaytime"]?.jsonPrimitive?.booleanOrNull ?: true

                val precipObj = obj["precipitation"]?.jsonObject
                val popPct = precipObj?.get("probability")?.jsonObject
                    ?.get("percent")?.jsonPrimitive?.doubleOrNull?.coerceIn(0.0, 100.0)
                val qpfMm = readMillimeters(precipObj?.get("qpf")?.jsonObject)
                val snowCm = readMillimeters(precipObj?.get("snowQpf")?.jsonObject)?.div(10.0)

                val windObj = obj["wind"]?.jsonObject
                val windKmh = readSpeedKmh(windObj?.get("speed")?.jsonObject)
                val gustKmh = readSpeedKmh(windObj?.get("gust")?.jsonObject)
                val windDir = windObj?.get("direction")?.jsonObject?.get("degrees")?.jsonPrimitive?.doubleOrNull

                RawHourlyPoint(
                    epochHour = epochHour,
                    temperature2m = tempC,
                    dewPoint2m = dewPtC,
                    relativeHumidity2m = rhPct,
                    precipitationMm = qpfMm?.coerceAtLeast(0.0),
                    precipitationProbPct = popPct,
                    snowfallCm = snowCm?.coerceAtLeast(0.0),
                    windSpeed10mKmh = windKmh?.coerceAtLeast(0.0),
                    windDirection10mDeg = windDir,
                    windGusts10mKmh = gustKmh?.coerceAtLeast(0.0),
                    cloudCoverPct = cloudPct,
                    pressureMslHpa = pressureHpa,
                    isDay = isDay,
                )
            }

            val nextToken = root["nextPageToken"]?.jsonPrimitive?.contentOrNull
            return ParsedGoogleHourlyPage(points, firstCondition, nextToken)
        }

        /**
         * Annotates a cached GoogleBenchmarkSummary with live comparison metrics vs. Millibar's consensus.
         */
        fun annotateComparison(
            raw: GoogleBenchmarkSummary,
            millibarHourly: List<HourlyConsensusPoint>,
            verifiedSampleCount: Int = 0,
            verifiedEwmaBias: Double? = null,
            verifiedEwmaMae: Double? = null,
        ): GoogleBenchmarkSummary {
            if (millibarHourly.isEmpty() || raw.hourlyPoints.isEmpty()) {
                return raw.copy(
                    verifiedSampleCount = verifiedSampleCount,
                    verifiedEwmaBias = verifiedEwmaBias,
                    verifiedEwmaMae = verifiedEwmaMae,
                )
            }
            val googleByHour = raw.hourlyPoints.associateBy { it.epochHour }
            val nowConsensus = millibarHourly.first()
            val curGoogle = googleByHour[nowConsensus.epochHour]
                ?: raw.hourlyPoints.minByOrNull { abs(it.epochHour - nowConsensus.epochHour) }
                    ?.takeIf { abs(it.epochHour - nowConsensus.epochHour) <= 3600L }

            val curDelta = if (curGoogle?.temperature2m != null) {
                curGoogle.temperature2m - nowConsensus.tempC
            } else {
                null
            }

            val next24 = millibarHourly.take(24)
            val tempDeltas = next24.mapNotNull { h ->
                googleByHour[h.epochHour]?.temperature2m?.let { abs(it - h.tempC) }
            }
            val googleRain24 = next24.mapNotNull { googleByHour[it.epochHour]?.precipitationMm }
                .takeIf { it.isNotEmpty() }?.sum()
            val millibarRain24 = next24.sumOf { it.precipConditionalMm }

            return raw.copy(
                currentTempC = curGoogle?.temperature2m ?: raw.currentTempC,
                currentDeltaVsMillibarC = curDelta,
                currentPrecipProbPct = curGoogle?.precipitationProbPct?.roundToInt() ?: raw.currentPrecipProbPct,
                currentWindKmh = curGoogle?.windSpeed10mKmh ?: raw.currentWindKmh,
                currentGustKmh = curGoogle?.windGusts10mKmh ?: raw.currentGustKmh,
                next24hMeanAbsTempDeltaC = tempDeltas.takeIf { it.isNotEmpty() }?.average(),
                next24hPrecipSumMm = googleRain24,
                millibar24hPrecipSumMm = millibarRain24,
                verifiedSampleCount = verifiedSampleCount,
                verifiedEwmaBias = verifiedEwmaBias,
                verifiedEwmaMae = verifiedEwmaMae,
            )
        }

        private fun readTempCelsius(obj: kotlinx.serialization.json.JsonObject?): Double? {
            if (obj == null) return null
            val deg = obj["degrees"]?.jsonPrimitive?.doubleOrNull ?: return null
            val unit = obj["unit"]?.jsonPrimitive?.contentOrNull?.uppercase()
            return if (unit == "FAHRENHEIT") (deg - 32.0) * 5.0 / 9.0 else deg
        }

        private fun readMillimeters(obj: kotlinx.serialization.json.JsonObject?): Double? {
            if (obj == null) return null
            val q = obj["quantity"]?.jsonPrimitive?.doubleOrNull ?: return null
            val unit = obj["unit"]?.jsonPrimitive?.contentOrNull?.uppercase()
            return if (unit == "INCHES") q * 25.4 else q
        }

        private fun readSpeedKmh(obj: kotlinx.serialization.json.JsonObject?): Double? {
            if (obj == null) return null
            val v = obj["value"]?.jsonPrimitive?.doubleOrNull ?: return null
            val unit = obj["unit"]?.jsonPrimitive?.contentOrNull?.uppercase()
            return when (unit) {
                "MILES_PER_HOUR" -> v * 1.60934
                "METERS_PER_SECOND" -> v * 3.6
                else -> v
            }
        }

        private fun extractGoogleErrorMessage(json: Json, body: String): String? =
            runCatching {
                json.parseToJsonElement(body).jsonObject["error"]?.jsonObject
                    ?.get("message")?.jsonPrimitive?.contentOrNull?.take(120)
            }.getOrNull()
    }
}
