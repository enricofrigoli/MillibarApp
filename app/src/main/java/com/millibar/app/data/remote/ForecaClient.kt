package com.millibar.app.data.remote

import com.millibar.app.domain.model.ApiKeyTestResult
import com.millibar.app.domain.model.ForecaBenchmark
import com.millibar.app.domain.model.ForecaPoint
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.OkHttpClient
import okhttp3.Request
import java.time.OffsetDateTime
import java.util.Locale

/**
 * Optional BYOK client for the Foreca Weather API (free Freemium plan: 2,000 calls a day, non-commercial, Foreca named with
 * the data). Its chance of rain is shown next to Millibar's as a benchmark and never blended into Millibar's forecast.
 *
 * - Endpoints: GET https://weatherapi.foreca.net/api/v1/forecast/15minutely/{lon},{lat} and .../hourly/{lon},{lat}
 *   (checked 3 Dec 2026: 15-minute steps carry precipProb and precipRate in mm/h, hourly steps precipProb and precipAccum
 *   in mm for the hour ending at the time).
 * - Auth: Authorization: Bearer <key>, with CacheControl.noStore() so the key never reaches the http cache.
 * - Errors: 401 when the key is refused (Foreca deletes free keys after 30 days unused), 429 when the day's calls are used.
 */
class ForecaClient(
    private val httpClient: OkHttpClient,
    private val json: Json,
) {
    data class FetchOutcome(
        val benchmark: ForecaBenchmark?,
        val callsMade: Int,
        /** The key was refused (401/403): deleted, mistyped or for another Foreca product. */
        val keyRefused: Boolean = false,
    )

    /** Two calls: 15-minute steps for 3 hours and hourly steps for 12 hours. [FetchOutcome.callsMade] counts the successful ones. */
    suspend fun fetchBenchmark(lat: Double, lon: Double, apiKey: String, nowEpochSec: Long): FetchOutcome = withContext(Dispatchers.IO) {
        val key = apiKey.trim()
        if (key.isEmpty()) return@withContext FetchOutcome(null, 0)
        val (qCode, qBody) = executeGet(url("15minutely", lat, lon, QUARTER_STEPS), key)
        if (qCode == 401 || qCode == 403) return@withContext FetchOutcome(null, 0, keyRefused = true)
        val (hCode, hBody) = executeGet(url("hourly", lat, lon, HOUR_STEPS + 1), key)
        val quarters = if (qCode in 200..299 && qBody != null) parseSteps(json, qBody) else emptyList()
        // The first hourly step can be the hour that ended before now.
        val hours = if (hCode in 200..299 && hBody != null) parseSteps(json, hBody).filter { it.epochSec > nowEpochSec }.take(HOUR_STEPS) else emptyList()
        val benchmark = if (quarters.isEmpty() && hours.isEmpty()) null else ForecaBenchmark(nowEpochSec, quarters, hours)
        // Foreca counts only successful calls against the day's 2,000.
        val counted = listOf(qCode, hCode).count { it in 200..299 }
        FetchOutcome(benchmark, counted, keyRefused = hCode == 401 || hCode == 403)
    }

    /** One call. Never logs or echoes the key. */
    suspend fun testApiKey(apiKey: String, lat: Double, lon: Double): Pair<ApiKeyTestResult, Int> = withContext(Dispatchers.IO) {
        val key = apiKey.trim()
        if (key.isEmpty()) return@withContext ApiKeyTestResult(false, null, "Paste a Foreca API key first.") to 0
        val (code, body) = executeGet(url("15minutely", lat, lon, 4), key)
        val result = when {
            code in 200..299 && body != null -> {
                val steps = parseSteps(json, body)
                val top = steps.mapNotNull { it.precipProbPct }.maxOrNull()
                if (steps.isEmpty()) ApiKeyTestResult(true, code, "Key valid, but the forecast came back empty.")
                else ApiKeyTestResult(true, code, "Connected · chance of rain in the next hour up to ${top ?: 0}%")
            }
            code == 401 || code == 403 -> ApiKeyTestResult(
                false, code,
                "HTTP $code: key refused. Check it was copied whole; Foreca deletes free keys after 30 days unused.",
            )
            code == 429 -> ApiKeyTestResult(false, code, "HTTP 429: today's Foreca calls are used up (the count resets at 00:00 UTC).")
            code == null -> ApiKeyTestResult(false, null, "Network error: could not reach weatherapi.foreca.net.")
            else -> ApiKeyTestResult(false, code, "HTTP $code from Foreca.")
        }
        result to (if (code in 200..299) 1 else 0)
    }

    private fun url(kind: String, lat: Double, lon: Double, periods: Int) =
        "$BASE/forecast/$kind/${"%.4f".format(Locale.US, lon)},${"%.4f".format(Locale.US, lat)}?periods=$periods"

    private fun executeGet(url: String, apiKey: String): Pair<Int?, String?> {
        val req = Request.Builder()
            .url(url)
            .cacheControl(NO_STORE_CACHE)
            .header("Authorization", "Bearer $apiKey")
            .header("User-Agent", "MillibarAndroid/1.2 (personal-weather-app)")
            .build()
        return runCatching {
            httpClient.newCall(req).execute().use { resp -> resp.code to resp.body?.string() }
        }.getOrElse { null to null }
    }

    companion object {
        private const val BASE = "https://weatherapi.foreca.net/api/v1"
        const val QUARTER_STEPS = 12
        const val HOUR_STEPS = 12
        private val NO_STORE_CACHE = okhttp3.CacheControl.Builder().noStore().build()

        /** Steps of a 15minutely or hourly reply; times like "2026-12-03T00:45+01:00". */
        fun parseSteps(json: Json, body: String): List<ForecaPoint> {
            val forecast = runCatching { json.parseToJsonElement(body).jsonObject["forecast"]?.jsonArray }.getOrNull() ?: return emptyList()
            return forecast.mapNotNull { el ->
                val o = runCatching { el.jsonObject }.getOrNull() ?: return@mapNotNull null
                val time = o["time"]?.jsonPrimitive?.contentOrNull ?: return@mapNotNull null
                val epoch = runCatching { OffsetDateTime.parse(time).toEpochSecond() }.getOrNull() ?: return@mapNotNull null
                ForecaPoint(
                    epochSec = epoch,
                    precipProbPct = o["precipProb"]?.jsonPrimitive?.doubleOrNull?.let { kotlin.math.round(it).toInt().coerceIn(0, 100) },
                    precipRateMmH = o["precipRate"]?.jsonPrimitive?.doubleOrNull,
                    precipMm = o["precipAccum"]?.jsonPrimitive?.doubleOrNull,
                )
            }.sortedBy { it.epochSec }
        }
    }
}
