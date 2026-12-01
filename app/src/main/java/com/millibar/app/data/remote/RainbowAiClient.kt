package com.millibar.app.data.remote

import com.millibar.app.domain.model.ApiKeyTestResult
import com.millibar.app.domain.model.RainbowNowcastPoint
import com.millibar.app.domain.model.RainbowNowcastSummary
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import java.util.Locale

/**
 * Optional BYOK client for Rainbow.ai 1 km AI Precipitation Nowcast API (0–4 hours, 1-minute resolution).
 *
 * Official specification verified against doc.rainbow.ai:
 * - Endpoint: GET https://api.rainbow.ai/nowcast/v1/precip-global/{longitude}/{latitude} (LON first, LAT second!)
 * - Auth header: Ocp-Apim-Subscription-Key: <API_KEY>
 * - Units: precipRate is instantaneous rate in mm/h; timestampBegin/End are UTC epoch seconds (60s intervals).
 * - Free tier: 10,000 calls/month; /tiles/v1/snapshot is excluded from monthly quota.
 */
class RainbowAiClient(
    private val httpClient: OkHttpClient,
    private val json: Json,
) {
    data class FetchOutcome(
        val points: List<RainbowNowcastPoint>,
        val intensitySummary: String?,
        val callsMade: Int,
    )

    suspend fun fetch4hNowcast(
        lat: Double,
        lon: Double,
        apiKey: String,
    ): FetchOutcome = withContext(Dispatchers.IO) {
        val trimmed = apiKey.trim()
        if (trimmed.isEmpty()) return@withContext FetchOutcome(emptyList(), null, 0)

        val url = "https://api.rainbow.ai/nowcast/v1/precip-global/" +
            "${"%.5f".format(Locale.US, lon)}/${"%.5f".format(Locale.US, lat)}"

        val (code, body) = executeGet(url, trimmed)
        if (code !in 200..299 || body == null) {
            return@withContext FetchOutcome(emptyList(), null, 1)
        }
        val (pts, intensity) = parseNowcastResponse(json, body)
        FetchOutcome(pts, intensity, 1)
    }

    /**
     * Validates the user's Rainbow.ai subscription key.
     * Step 1: Checks /tiles/v1/snapshot (0 monthly quota used!) to verify key validity.
     * Step 2: Queries /nowcast/v1/precip-global/{lon}/{lat} (1 call) to verify live nowcast coverage.
     */
    suspend fun testApiKey(
        apiKey: String,
        lat: Double,
        lon: Double,
    ): Pair<ApiKeyTestResult, Int> = withContext(Dispatchers.IO) {
        val trimmed = apiKey.trim()
        if (trimmed.isEmpty()) {
            return@withContext ApiKeyTestResult(false, null, "Paste a Rainbow.ai API key first.") to 0
        }

        // Step 1: Zero-quota auth check via snapshot endpoint
        val (snapCode, _) = executeGet("https://api.rainbow.ai/tiles/v1/snapshot", trimmed)
        if (snapCode == 401 || snapCode == 403) {
            return@withContext ApiKeyTestResult(
                false,
                snapCode,
                "HTTP $snapCode: Key rejected — verify active Free/Pro subscription in Rainbow portal.",
            ) to 0
        }
        if (snapCode == null) {
            return@withContext ApiKeyTestResult(false, null, "Network error — could not reach api.rainbow.ai.") to 0
        }

        // Step 2: Live 4h nowcast check (1 call)
        val url = "https://api.rainbow.ai/nowcast/v1/precip-global/" +
            "${"%.5f".format(Locale.US, lon)}/${"%.5f".format(Locale.US, lat)}"
        val (code, body) = executeGet(url, trimmed)
        when {
            code in 200..299 && body != null -> {
                val (pts, intensity) = parseNowcastResponse(json, body)
                if (pts.isNotEmpty()) {
                    val peak = pts.maxOf { it.precipRateMmH }
                    val status = if (peak < 0.05) "Dry skies (0.0 mm/h)" else "Peak ${"%.1f".format(Locale.US, peak)} mm/h"
                    ApiKeyTestResult(
                        true,
                        code,
                        "Connected · ${pts.size} min forecast · $status" +
                            (intensity?.let { " ($it)" } ?: ""),
                    ) to 1
                } else {
                    ApiKeyTestResult(true, code, "Key valid, but empty forecast array returned.") to 1
                }
            }
            code == 401 -> ApiKeyTestResult(false, code, "HTTP 401: Invalid Rainbow.ai subscription key.") to 0
            code == 404 -> ApiKeyTestResult(false, code, "HTTP 404: Key valid, but no radar coverage at this point.") to 1
            code == 429 -> ApiKeyTestResult(false, code, "HTTP 429: Monthly Rainbow.ai quota exceeded.") to 0
            else -> ApiKeyTestResult(false, code, "HTTP ${code ?: "error"} from Rainbow.ai Nowcast API.") to 1
        }
    }

    private fun executeGet(url: String, apiKey: String): Pair<Int?, String?> {
        val req = Request.Builder()
            .url(url)
            .cacheControl(NO_STORE_CACHE)
            .header("Ocp-Apim-Subscription-Key", apiKey)
            .header("User-Agent", "MillibarAndroid/1.2 (personal-weather-app)")
            .build()
        return runCatching {
            httpClient.newCall(req).execute().use { resp ->
                resp.code to resp.body?.string()
            }
        }.getOrElse { null to null }
    }

    companion object {
        private val NO_STORE_CACHE = okhttp3.CacheControl.Builder().noStore().build()
        fun parseNowcastResponse(json: Json, body: String): Pair<List<RainbowNowcastPoint>, String?> {
            val root = runCatching { json.parseToJsonElement(body).jsonObject }.getOrNull()
                ?: return emptyList<RainbowNowcastPoint>() to null
            val forecast = root["forecast"]?.jsonArray
                ?: return emptyList<RainbowNowcastPoint>() to null
            val intensity = root["summary"]?.jsonObject?.get("intensity")?.jsonPrimitive?.contentOrNull

            val points = forecast.mapNotNull { el ->
                val obj = el.jsonObject
                val ts = obj["timestampBegin"]?.jsonPrimitive?.longOrNull ?: return@mapNotNull null
                val rate = obj["precipRate"]?.jsonPrimitive?.doubleOrNull?.coerceAtLeast(0.0) ?: return@mapNotNull null
                val type = obj["precipType"]?.jsonPrimitive?.contentOrNull?.lowercase() ?: "rain"
                RainbowNowcastPoint(
                    epochSec = ts,
                    precipRateMmH = rate,
                    precipType = type,
                )
            }.sortedBy { it.epochSec }

            return points to intensity
        }

        fun buildSummary(
            points: List<RainbowNowcastPoint>,
            intensitySummary: String?,
            nowEpochSec: Long,
            fetchedAtEpochSec: Long,
        ): RainbowNowcastSummary? {
            val future = points.filter { it.epochSec >= nowEpochSec - 120L }.sortedBy { it.epochSec }
            if (future.isEmpty()) return null

            val maxRate = future.maxOf { it.precipRateMmH }
            // Each point is a 1-minute interval at mm/h rate -> divide by 60 for mm accumulated
            val total4hMm = future.sumOf { it.precipRateMmH / 60.0 }
            val firstWetIdx = future.indexOfFirst { it.precipRateMmH >= 0.12 }
            val firstWetMins = if (firstWetIdx >= 0) {
                ((future[firstWetIdx].epochSec - future.first().epochSec) / 60L).toInt().coerceAtLeast(0)
            } else {
                null
            }

            val wetTypeLabel = when (future.getOrNull(firstWetIdx.coerceAtLeast(0))?.precipType) {
                "snow" -> com.millibar.app.domain.i18n.tr("Snow", "Schnee", "Neve")
                "mixed", "sleet" -> com.millibar.app.domain.i18n.tr("Sleet/Mix", "Schneeregen", "Mista/Nevischio")
                else -> com.millibar.app.domain.i18n.tr("Rain", "Regen", "Pioggia")
            }

            val hoursAhead = (future.size / 60).coerceAtLeast(1)
            val headline = when {
                firstWetMins == null || maxRate < 0.12 -> com.millibar.app.domain.i18n.tr(
                    "Dry for the next ${hoursAhead}h (0.0 mm/h)",
                    "Trocken für die nächsten ${hoursAhead}h (0.0 mm/h)",
                    "Asciutto per le prossime ${hoursAhead}h (0.0 mm/h)",
                )
                firstWetMins <= 3 -> {
                    val stopIdx = future.drop(firstWetIdx).indexOfFirst { it.precipRateMmH < 0.08 }
                    if (stopIdx in 5..180) {
                        com.millibar.app.domain.i18n.tr(
                            "$wetTypeLabel ongoing · Clearing in ~$stopIdx min (peak ${"%.1f".format(Locale.US, maxRate)} mm/h)",
                            "$wetTypeLabel aktuell · Nachlassend in ~$stopIdx Min. (Spitze ${"%.1f".format(Locale.US, maxRate)} mm/h)",
                            "$wetTypeLabel in corso · Cessa tra ~$stopIdx min (picco ${"%.1f".format(Locale.US, maxRate)} mm/h)",
                        )
                    } else {
                        com.millibar.app.domain.i18n.tr(
                            "$wetTypeLabel continuing · Peak ${"%.1f".format(Locale.US, maxRate)} mm/h",
                            "$wetTypeLabel hält an · Spitze ${"%.1f".format(Locale.US, maxRate)} mm/h",
                            "$wetTypeLabel persistente · Picco ${"%.1f".format(Locale.US, maxRate)} mm/h",
                        )
                    }
                }
                else -> com.millibar.app.domain.i18n.tr(
                    "$wetTypeLabel arriving in +$firstWetMins min · Peak ${"%.1f".format(Locale.US, maxRate)} mm/h",
                    "$wetTypeLabel in +$firstWetMins Min. · Spitze ${"%.1f".format(Locale.US, maxRate)} mm/h",
                    "$wetTypeLabel in arrivo tra +$firstWetMins min · Picco ${"%.1f".format(Locale.US, maxRate)} mm/h",
                )
            }

            return RainbowNowcastSummary(
                fetchedAtEpochSec = fetchedAtEpochSec,
                intensitySummary = intensitySummary ?: if (maxRate < 0.12) "none" else "active",
                headline = headline,
                maxRateMmH = maxRate,
                total4hMm = total4hMm,
                firstWetMinutes = firstWetMins,
                points = future,
            )
        }
    }
}
