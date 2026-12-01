package com.millibar.app.data.remote

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.ColorMatrix
import android.graphics.ColorMatrixColorFilter
import android.graphics.Paint
import android.util.LruCache
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import com.millibar.app.data.local.ApiKeysStore
import com.millibar.app.domain.model.RadarFrame
import com.millibar.app.domain.model.RadarMapMetadata
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import kotlin.math.PI
import kotlin.math.asinh
import kotlin.math.atan
import kotlin.math.floor
import kotlin.math.pow
import kotlin.math.sinh
import kotlin.math.tan

/**
 * Live Precipitation Radar Tile client & Web-Mercator (EPSG:3857) projection helper.
 * - Base map: 100% keyless OpenStreetMap tiles pre-baked off-thread into dark-slate RGB_565 bitmaps.
 * - Observed radar overlay: RainViewer European composite (DWD + DPC Italy + MeteoSwiss + Météo-France).
 * - Optional BYOK Future Radar overlay: Rainbow.ai 1 km AI precipitation forecast tiles (LIVE -> +4h)
 *   when enabled by the user in Settings, with strict per-tile quota tracking and local caching.
 * - Persistent session-wide ImageBitmap LruCache + Semaphore(4) background decoding so zero PNG
 *   decoding or ColorFilter math ever runs on the Android UI thread.
 */
class RadarMapClient(
    private val httpClient: OkHttpClient,
    private val json: Json,
    private val apiKeysStore: ApiKeysStore? = null,
) {
    @Volatile
    private var cachedMeta: RadarMapMetadata? = null

    @Volatile
    private var cachedMetaAtSec: Long = 0L

    private val decodeSemaphore = Semaphore(4)

    // Persistent 20 MB decoded bitmap cache (~160 RGB_565 base tiles + ~120 ARGB_8888 radar tiles)
    private val bitmapCache = object : LruCache<String, Pair<ImageBitmap, Int>>(20 * 1024 * 1024) {
        override fun sizeOf(key: String, value: Pair<ImageBitmap, Int>): Int = value.second.coerceAtLeast(1024)
    }

    // Dark-slate cartographic ColorMatrix baked once onto RGB_565 OSM base tiles off the UI thread:
    // Turns bright beige land into deep slate (#161E2E), water into midnight navy (#0D182C),
    // and city labels/borders into crisp muted silver.
    private val darkMapPaint = Paint(Paint.FILTER_BITMAP_FLAG).apply {
        val cm = ColorMatrix(
            floatArrayOf(
                -0.14f, -0.40f, -0.18f, 0f, 192f,
                -0.15f, -0.39f, -0.16f, 0f, 196f,
                -0.16f, -0.35f, -0.10f, 0f, 208f,
                0f, 0f, 0f, 1f, 0f,
            ),
        )
        colorFilter = ColorMatrixColorFilter(cm)
    }

    fun peekCachedBitmap(url: String): ImageBitmap? = synchronized(bitmapCache) {
        bitmapCache.get(url)?.first
    }

    suspend fun fetchRadarMetadata(forceRefresh: Boolean = false): RadarMapMetadata? =
        withContext(Dispatchers.IO) {
            val nowSec = System.currentTimeMillis() / 1000L
            val wantRainbow = apiKeysStore?.currentSnapshot()?.isRainbowMapTilesActive == true
            val current = cachedMeta
            val currentHasRainbow = current?.frames?.any { it.isRainbowAi } == true
            if (!forceRefresh &&
                current != null &&
                (nowSec - cachedMetaAtSec) < 300L &&
                currentHasRainbow == wantRainbow
            ) {
                return@withContext current
            }

            val req = Request.Builder()
                .url("https://api.rainviewer.com/public/weather-maps.json")
                .header("User-Agent", USER_AGENT)
                .build()

            val body = runCatching {
                httpClient.newCall(req).execute().use { resp ->
                    if (resp.isSuccessful) resp.body?.string() else null
                }
            }.getOrNull()

            var host = "https://tilecache.rainviewer.com"
            var generated = nowSec
            val observedPast = mutableListOf<RadarFrame>()
            val rainViewerNowcast = mutableListOf<RadarFrame>()

            if (body != null) {
                val root = runCatching { json.parseToJsonElement(body).jsonObject }.getOrNull()
                if (root != null) {
                    host = root["host"]?.jsonPrimitive?.contentOrNull ?: host
                    generated = root["generated"]?.jsonPrimitive?.longOrNull ?: nowSec
                    val radarObj = root["radar"]?.jsonObject
                    radarObj?.get("past")?.jsonArray.orEmpty().forEach { el ->
                        val o = el.jsonObject
                        val t = o["time"]?.jsonPrimitive?.longOrNull ?: return@forEach
                        val p = o["path"]?.jsonPrimitive?.contentOrNull ?: return@forEach
                        observedPast += RadarFrame(epochSec = t, path = p, isNowcast = false)
                    }
                    radarObj?.get("nowcast")?.jsonArray.orEmpty().forEach { el ->
                        val o = el.jsonObject
                        val t = o["time"]?.jsonPrimitive?.longOrNull ?: return@forEach
                        val p = o["path"]?.jsonPrimitive?.contentOrNull ?: return@forEach
                        rainViewerNowcast += RadarFrame(epochSec = t, path = p, isNowcast = true)
                    }
                }
            }

            // Optional BYOK Rainbow.ai Future Radar Map Frames (LIVE -> +4h)
            val rainbowFuture = if (wantRainbow) {
                val rKey = apiKeysStore?.getRainbowAiKey()
                if (!rKey.isNullOrBlank()) fetchRainbowForecastFrames(rKey) else emptyList()
            } else {
                emptyList()
            }

            val allFrames = buildList {
                addAll(observedPast.takeLast(10))
                if (rainbowFuture.isNotEmpty()) {
                    addAll(rainbowFuture)
                } else {
                    addAll(rainViewerNowcast.take(4))
                }
            }
            if (allFrames.isEmpty()) return@withContext current

            val meta = RadarMapMetadata(
                host = host,
                generatedEpochSec = generated,
                frames = allFrames,
            )
            cachedMeta = meta
            cachedMetaAtSec = nowSec
            meta
        }

    /**
     * Queries Rainbow.ai's zero-quota snapshot endpoint and constructs forecast frames:
     * 10-min steps from +10m to +2h (12 frames) + 30-min steps from +2h30m to +4h (4 frames).
     */
    private fun fetchRainbowForecastFrames(apiKey: String): List<RadarFrame> {
        val req = Request.Builder()
            .url("https://api.rainbow.ai/tiles/v1/snapshot?layer=precip-global")
            .cacheControl(NO_STORE_CACHE)
            .header("Ocp-Apim-Subscription-Key", apiKey)
            .header("User-Agent", USER_AGENT)
            .build()
        val body = runCatching {
            httpClient.newCall(req).execute().use { resp ->
                if (resp.isSuccessful) resp.body?.string() else null
            }
        }.getOrNull() ?: return emptyList()

        val snapshot = runCatching {
            json.parseToJsonElement(body).jsonObject["snapshot"]?.jsonPrimitive?.longOrNull
        }.getOrNull() ?: return emptyList()

        return buildRainbowForecastFrames(snapshot)
    }

    /**
     * Fetches and decodes a tile completely off the main thread, caching the resulting ImageBitmap.
     * Base map tiles are converted once into dark-slate RGB_565 for 2x faster 90Hz GPU drawing.
     * Rainbow.ai tiles attach Ocp-Apim-Subscription-Key with CacheControl.noStore() (cached only in
     * our 20 MB RAM bitmapCache so personal keys never touch flash http_cache).
     */
    suspend fun loadTileBitmap(url: String, isBaseMap: Boolean): ImageBitmap? {
        peekCachedBitmap(url)?.let { return it }

        val isRainbowTile = url.startsWith(RAINBOW_TILE_HOST)
        val rainbowKey = if (isRainbowTile) {
            val store = apiKeysStore ?: return null
            if (!store.currentSnapshot().isRainbowMapTilesActive || !store.hasRainbowQuotaRemaining(1)) {
                return null
            }
            store.getRainbowAiKey() ?: return null
        } else {
            null
        }

        return decodeSemaphore.withPermit {
            peekCachedBitmap(url)?.let { return@withPermit it }

            val bytes = withContext(Dispatchers.IO) {
                val reqBuilder = Request.Builder()
                    .url(url)
                    .header("User-Agent", USER_AGENT)
                if (rainbowKey != null) {
                    reqBuilder.cacheControl(NO_STORE_CACHE)
                    reqBuilder.header("Ocp-Apim-Subscription-Key", rainbowKey)
                }
                runCatching {
                    httpClient.newCall(reqBuilder.build()).execute().use { resp ->
                        if (isRainbowTile && resp.code in 200..299) {
                            apiKeysStore?.recordRainbowAiCalls(1)
                        }
                        if (resp.isSuccessful) resp.body?.bytes() else null
                    }
                }.getOrNull()
            } ?: return@withPermit null

            // Guard against tiny error payloads
            if (bytes.size < 64) return@withPermit null

            withContext(Dispatchers.Default) {
                val opts = BitmapFactory.Options().apply {
                    inPreferredConfig = if (isBaseMap) Bitmap.Config.RGB_565 else Bitmap.Config.ARGB_8888
                    inMutable = false
                }
                val rawBmp = runCatching {
                    BitmapFactory.decodeByteArray(bytes, 0, bytes.size, opts)
                }.getOrNull() ?: return@withContext null

                val finalBmp = if (isBaseMap) {
                    val darkBmp = Bitmap.createBitmap(rawBmp.width, rawBmp.height, Bitmap.Config.RGB_565)
                    val canvas = Canvas(darkBmp)
                    synchronized(darkMapPaint) {
                        canvas.drawBitmap(rawBmp, 0f, 0f, darkMapPaint)
                    }
                    rawBmp.recycle()
                    darkBmp
                } else {
                    rawBmp
                }

                val byteCount = finalBmp.allocationByteCount
                val imgBmp = finalBmp.asImageBitmap()
                synchronized(bitmapCache) {
                    bitmapCache.put(url, imgBmp to byteCount)
                }
                imgBmp
            }
        }
    }

    companion object {
        private val NO_STORE_CACHE = okhttp3.CacheControl.Builder().noStore().build()
        private const val USER_AGENT = "MillibarWeatherAndroid/1.2 (personal-on-device-app; osm-compliant-cache)"
        private const val RAINBOW_TILE_HOST = "https://api.rainbow.ai/tiles/v1/"
        const val RAINBOW_PATH_PREFIX = "rainbow:"
        const val TILE_SIZE_PX = 256
        const val MAX_NATIVE_RADAR_ZOOM = 7
        const val MAX_RAINBOW_NATIVE_ZOOM = 12

        // Forecast offsets in seconds (step 600s, valid range [0, 14400]):
        // 10-min cadence for first 2h + 30-min cadence for hours 2..4 (16 frames total = full 4h horizon)
        private val RAINBOW_FORECAST_OFFSETS_SEC = longArrayOf(
            600L, 1200L, 1800L, 2400L, 3000L, 3600L,
            4200L, 4800L, 5400L, 6000L, 6600L, 7200L,
            9000L, 10800L, 12600L, 14400L,
        )

        fun buildRainbowForecastFrames(snapshotEpochSec: Long): List<RadarFrame> =
            RAINBOW_FORECAST_OFFSETS_SEC.map { offset ->
                RadarFrame(
                    epochSec = snapshotEpochSec + offset,
                    path = "$RAINBOW_PATH_PREFIX$snapshotEpochSec:$offset",
                    isNowcast = true,
                    isRainbowAi = true,
                )
            }

        /** 100% free, keyless OpenStreetMap tile URL (dark-tinted locally on device). */
        fun baseTileUrl(z: Int, x: Int, y: Int): String {
            val n = 1 shl z
            val wrappedX = ((x % n) + n) % n
            return "https://tile.openstreetmap.org/$z/$wrappedX/$y.png"
        }

        data class OverzoomRadarRequest(
            val url: String,
            val srcX: Int,
            val srcY: Int,
            val srcSize: Int,
        )

        fun buildRadarTileRequest(
            host: String,
            framePath: String,
            z: Int,
            x: Int,
            y: Int,
        ): OverzoomRadarRequest {
            val n = 1 shl z
            val wrappedX = ((x % n) + n) % n

            // Rainbow.ai precip-global forecast tile (native zoom 0..12)
            if (framePath.startsWith(RAINBOW_PATH_PREFIX)) {
                val parts = framePath.removePrefix(RAINBOW_PATH_PREFIX).split(':')
                val snapshot = parts.getOrNull(0) ?: "0"
                val offsetSec = parts.getOrNull(1) ?: "0"
                if (z <= MAX_RAINBOW_NATIVE_ZOOM) {
                    return OverzoomRadarRequest(
                        url = "${RAINBOW_TILE_HOST}precip-global/$snapshot/$offsetSec/$z/$wrappedX/$y",
                        srcX = 0,
                        srcY = 0,
                        srcSize = TILE_SIZE_PX,
                    )
                }
                val diff = z - MAX_RAINBOW_NATIVE_ZOOM
                val scale = 1 shl diff
                val rx = wrappedX shr diff
                val ry = y shr diff
                val subSize = (TILE_SIZE_PX / scale).coerceAtLeast(1)
                val subX = (wrappedX and (scale - 1)) * subSize
                val subY = (y and (scale - 1)) * subSize
                return OverzoomRadarRequest(
                    url = "${RAINBOW_TILE_HOST}precip-global/$snapshot/$offsetSec/$MAX_RAINBOW_NATIVE_ZOOM/$rx/$ry",
                    srcX = subX,
                    srcY = subY,
                    srcSize = subSize,
                )
            }

            // RainViewer observed tile (native zoom 0..7, sub-quadrant overzoom above 7)
            if (z <= MAX_NATIVE_RADAR_ZOOM) {
                return OverzoomRadarRequest(
                    url = "$host$framePath/256/$z/$wrappedX/$y/2/1_1.png",
                    srcX = 0,
                    srcY = 0,
                    srcSize = TILE_SIZE_PX,
                )
            }
            val diff = z - MAX_NATIVE_RADAR_ZOOM
            val scale = 1 shl diff
            val rx = wrappedX shr diff
            val ry = y shr diff
            val subSize = (TILE_SIZE_PX / scale).coerceAtLeast(1)
            val subX = (wrappedX and (scale - 1)) * subSize
            val subY = (y and (scale - 1)) * subSize
            return OverzoomRadarRequest(
                url = "$host$framePath/256/$MAX_NATIVE_RADAR_ZOOM/$rx/$ry/2/1_1.png",
                srcX = subX,
                srcY = subY,
                srcSize = subSize,
            )
        }

        fun latLonToGlobalPixel(lat: Double, lon: Double, z: Int): Pair<Double, Double> {
            val clampedLat = lat.coerceIn(-85.0511, 85.0511)
            val worldPx = TILE_SIZE_PX * 2.0.pow(z.toDouble())
            val x = ((lon + 180.0) / 360.0) * worldPx
            val latRad = Math.toRadians(clampedLat)
            val y = (1.0 - asinh(tan(latRad)) / PI) / 2.0 * worldPx
            return x to y
        }

        fun globalPixelToLatLon(px: Double, py: Double, z: Int): Pair<Double, Double> {
            val worldPx = TILE_SIZE_PX * 2.0.pow(z.toDouble())
            val lon = (px / worldPx) * 360.0 - 180.0
            val n = PI - (2.0 * PI * (py.coerceIn(0.0, worldPx) / worldPx))
            val lat = Math.toDegrees(atan(sinh(n)))
            return lat.coerceIn(-85.0, 85.0) to (((lon + 540.0) % 360.0) - 180.0)
        }

        fun floorTile(coordPx: Double): Int = floor(coordPx / TILE_SIZE_PX).toInt()
    }
}
