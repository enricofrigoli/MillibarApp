package com.millibar.app.ui.components

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.MyLocation
import androidx.compose.material.icons.rounded.OpenInFull
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Remove
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableDoubleStateOf
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.millibar.app.data.remote.RadarMapClient
import com.millibar.app.domain.i18n.tr
import com.millibar.app.domain.model.LiveStationReading
import com.millibar.app.domain.model.RadarFrame
import com.millibar.app.domain.model.RadarMapMetadata
import com.millibar.app.domain.model.SavedLocation
import com.millibar.app.ui.theme.AmberWarm
import com.millibar.app.ui.theme.EmeraldOk
import com.millibar.app.ui.theme.SkyAccent
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.ceil
import kotlin.math.roundToInt

private val legendGradientBrush = Brush.horizontalGradient(
    listOf(
        Color(0xFF38BDF8),
        Color(0xFF22C55E),
        Color(0xFFFACC15),
        Color(0xFFF97316),
        Color(0xFFEF4444),
        Color(0xFFD946EF),
    ),
)

/**
 * Embedded Live Precipitation Radar Map card for the Now tab:
 * - Zero main-thread decoding: reads pre-decoded RGB_565 dark-slate OSM + ARGB_8888 RainViewer bitmaps
 *   from RadarMapClient's persistent LruCache using FilterQuality.Low (no Skia mipmap stalls).
 */
@Composable
fun EmbeddedLiveRadarMap(
    location: SavedLocation,
    nearbyStations: List<LiveStationReading>,
    radarMetadata: RadarMapMetadata?,
    radarMapClient: RadarMapClient,
    onExpandFullScreen: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val frames = radarMetadata?.frames.orEmpty()
    val hasRainbowFrames = remember(frames) { frames.any { it.isRainbowAi } }
    val defaultFrameIdx = remember(frames.size, hasRainbowFrames) {
        frames.indexOfLast { !it.isNowcast }.takeIf { it >= 0 } ?: (frames.size - 1).coerceAtLeast(0)
    }
    var frameIndex by remember(frames.size, hasRainbowFrames) {
        mutableIntStateOf(defaultFrameIdx)
    }
    var isPlaying by remember { mutableStateOf(false) }
    var zoom by remember(location.id) { mutableIntStateOf(7) }

    LaunchedEffect(isPlaying, frames.size) {
        if (!isPlaying || frames.size < 2) return@LaunchedEffect
        while (isPlaying) {
            delay(700L)
            frameIndex = (frameIndex + 1) % frames.size
        }
    }

    val safeIndex = frameIndex.coerceIn(0, (frames.size - 1).coerceAtLeast(0))
    val activeFrame = frames.getOrNull(safeIndex)
    val prefetchFrames = if (!isPlaying || frames.size < 2) {
        emptyList()
    } else if (hasRainbowFrames) {
        listOfNotNull(
            frames.getOrNull((safeIndex + 1) % frames.size),
            frames.getOrNull((safeIndex + 2) % frames.size),
        )
    } else {
        frames
    }

    Column(
        modifier = modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(228.dp)
                .clip(RoundedCornerShape(16.dp))
                .background(Color(0xFF0E1626)),
        ) {
            SlippyRadarCanvas(
                centerLat = location.lat,
                centerLon = location.lon,
                targetLat = location.lat,
                targetLon = location.lon,
                zoom = zoom,
                subZoomScale = 1f,
                host = radarMetadata?.host ?: "https://tilecache.rainviewer.com",
                activeFrame = activeFrame,
                allFramesForPrefetch = prefetchFrames,
                nearbyStations = nearbyStations,
                radarMapClient = radarMapClient,
                modifier = Modifier.fillMaxSize(),
            )

            activeFrame?.let { frame ->
                val relMin = ((frame.epochSec - System.currentTimeMillis() / 1000L) / 60L).toInt()
                val relText = formatFrameRelativeTag(relMin, frame.isRainbowAi)
                Row(
                    modifier = Modifier
                        .align(Alignment.TopStart)
                        .padding(10.dp)
                        .clip(RoundedCornerShape(50))
                        .background(Color(0xCC0F172A))
                        .padding(horizontal = 10.dp, vertical = 5.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Box(
                        modifier = Modifier
                            .size(7.dp)
                            .clip(CircleShape)
                            .background(if (frame.isNowcast) AmberWarm else EmeraldOk),
                    )
                    Text(
                        text = "${formatLocalHour(frame.epochSec)} · $relText",
                        style = MaterialTheme.typography.labelSmall,
                        color = Color.White,
                        fontWeight = FontWeight.SemiBold,
                    )
                }
            }

            Column(
                modifier = Modifier
                    .align(Alignment.TopEnd)
                    .padding(10.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                MapMiniButton(icon = Icons.Rounded.OpenInFull, desc = "Expand radar", onClick = onExpandFullScreen)
                MapMiniButton(
                    icon = Icons.Rounded.Add,
                    desc = "Zoom in",
                    onClick = { zoom = (zoom + 1).coerceIn(5, 12) },
                )
                MapMiniButton(
                    icon = Icons.Rounded.Remove,
                    desc = "Zoom out",
                    onClick = { zoom = (zoom - 1).coerceIn(5, 12) },
                )
            }

            Text(
                text = if (hasRainbowFrames) "© OpenStreetMap · RainViewer · Rainbow.ai" else "© OpenStreetMap · RainViewer",
                style = MaterialTheme.typography.labelSmall,
                color = Color.White.copy(alpha = 0.65f),
                modifier = Modifier
                    .align(Alignment.BottomEnd)
                    .padding(horizontal = 8.dp, vertical = 4.dp),
            )
        }

        if (frames.size >= 2) {
            val hasFutureFrames = remember(frames) { frames.any { it.isNowcast } }
            val startRelMin = ((frames.first().epochSec - System.currentTimeMillis() / 1000L) / 60L).toInt()
            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    FilledTonalIconButton(
                        onClick = { isPlaying = !isPlaying },
                        modifier = Modifier.size(36.dp),
                    ) {
                        Icon(
                            imageVector = if (isPlaying) Icons.Rounded.Pause else Icons.Rounded.PlayArrow,
                            contentDescription = if (isPlaying) "Pause" else "Play",
                            modifier = Modifier.size(18.dp),
                        )
                    }
                    Text(
                        text = "${startRelMin}m",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Slider(
                        value = safeIndex.toFloat(),
                        onValueChange = {
                            isPlaying = false
                            frameIndex = it.roundToInt().coerceIn(0, frames.lastIndex)
                        },
                        valueRange = 0f..(frames.lastIndex.toFloat()),
                        modifier = Modifier.weight(1f),
                    )
                    Text(
                        text = when {
                            hasRainbowFrames -> "+4h AI"
                            hasFutureFrames -> "+Nowcast"
                            else -> "LIVE"
                        },
                        style = MaterialTheme.typography.labelSmall,
                        color = if (hasFutureFrames) AmberWarm else EmeraldOk,
                        fontWeight = FontWeight.SemiBold,
                    )
                }
                if (hasRainbowFrames) {
                    Text(
                        text = tr(
                            "Scrub right or press Play for Rainbow.ai 1 km future radar (+10m → +4h)",
                            "Nach rechts ziehen oder Play drücken für Rainbow.ai 1-km-Prognoseradar (+10m → +4h)",
                            "Trascina a destra o premi Play per il radar IA futuro a 1 km (+10m → +4h)",
                        ),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                } else if (!hasFutureFrames) {
                    Text(
                        text = tr(
                            "Observed radar scans (past 2h → live) · Forward 0–6h forecast shown in nowcast curves below",
                            "Beobachtete Radarscans (letzte 2h → Live) · 0–6h-Vorhersage in den Nowcast-Kurven darunter",
                            "Scansioni radar osservate (ultime 2h → live) · Previsione 0–6h nelle curve nowcast sottostanti",
                        ),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }

        RadarDbzLegendBar()
    }
}

/**
 * Full-screen interactive Live Radar Map dialog with smooth GPU sub-zoom scaling, pan, and animation.
 */
@Composable
fun FullScreenRadarMapDialog(
    location: SavedLocation,
    nearbyStations: List<LiveStationReading>,
    radarMetadata: RadarMapMetadata?,
    radarMapClient: RadarMapClient,
    onDismiss: () -> Unit,
) {
    val frames = radarMetadata?.frames.orEmpty()
    val hasRainbowFrames = remember(frames) { frames.any { it.isRainbowAi } }
    val defaultFrameIdx = remember(frames.size, hasRainbowFrames) {
        frames.indexOfLast { !it.isNowcast }.takeIf { it >= 0 } ?: (frames.size - 1).coerceAtLeast(0)
    }
    var frameIndex by remember(frames.size, hasRainbowFrames) {
        mutableIntStateOf(defaultFrameIdx)
    }
    var isPlaying by remember { mutableStateOf(false) }
    var centerLat by remember(location.id) { mutableDoubleStateOf(location.lat) }
    var centerLon by remember(location.id) { mutableDoubleStateOf(location.lon) }
    var zoom by remember(location.id) { mutableIntStateOf(8) }
    var pinchScale by remember { mutableFloatStateOf(1f) }

    LaunchedEffect(isPlaying, frames.size) {
        if (!isPlaying || frames.size < 2) return@LaunchedEffect
        while (isPlaying) {
            delay(700L)
            frameIndex = (frameIndex + 1) % frames.size
        }
    }

    val safeIndex = frameIndex.coerceIn(0, (frames.size - 1).coerceAtLeast(0))
    val activeFrame = frames.getOrNull(safeIndex)
    val prefetchFrames = if (!isPlaying || frames.size < 2) {
        emptyList()
    } else if (hasRainbowFrames) {
        listOfNotNull(
            frames.getOrNull((safeIndex + 1) % frames.size),
            frames.getOrNull((safeIndex + 2) % frames.size),
        )
    } else {
        frames
    }

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false),
    ) {
        Surface(
            modifier = Modifier.fillMaxSize(),
            color = Color(0xFF0E1626),
        ) {
            Box(modifier = Modifier.fillMaxSize()) {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .pointerInput(Unit) {
                            detectTransformGestures { _, pan, gestureZoom, _ ->
                                val z = zoom
                                val effectivePanScale = pinchScale.coerceIn(0.65f, 1.6f)
                                val (curPx, curPy) = RadarMapClient.latLonToGlobalPixel(centerLat, centerLon, z)
                                val (newLat, newLon) = RadarMapClient.globalPixelToLatLon(
                                    curPx - pan.x / effectivePanScale,
                                    curPy - pan.y / effectivePanScale,
                                    z,
                                )
                                centerLat = newLat
                                centerLon = newLon

                                val nextScale = (pinchScale * gestureZoom).coerceIn(0.6f, 1.75f)
                                if (nextScale >= 1.45f && z < 12) {
                                    zoom = z + 1
                                    pinchScale = nextScale / 2f + 0.5f
                                } else if (nextScale <= 0.68f && z > 5) {
                                    zoom = z - 1
                                    pinchScale = 1f
                                } else {
                                    pinchScale = if (gestureZoom == 1f) {
                                        // Gently relax sub-zoom toward 1.0 when not pinching
                                        1f + (nextScale - 1f) * 0.92f
                                    } else {
                                        nextScale
                                    }
                                }
                            }
                        },
                ) {
                    SlippyRadarCanvas(
                        centerLat = centerLat,
                        centerLon = centerLon,
                        targetLat = location.lat,
                        targetLon = location.lon,
                        zoom = zoom,
                        subZoomScale = pinchScale,
                        host = radarMetadata?.host ?: "https://tilecache.rainviewer.com",
                        activeFrame = activeFrame,
                        allFramesForPrefetch = prefetchFrames,
                        nearbyStations = nearbyStations,
                        radarMapClient = radarMapClient,
                        showStationLabels = true,
                        modifier = Modifier.fillMaxSize(),
                    )
                }

                // Top header bar
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .align(Alignment.TopCenter)
                        .padding(16.dp)
                        .clip(RoundedCornerShape(16.dp))
                        .background(Color(0xDD0F172A))
                        .padding(horizontal = 14.dp, vertical = 10.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "${location.name} — ${tr("Live Radar", "Live-Radar", "Radar live")}",
                            style = MaterialTheme.typography.titleMedium,
                            color = Color.White,
                        )
                        Text(
                            text = activeFrame?.let {
                                val relMin = ((it.epochSec - System.currentTimeMillis() / 1000L) / 60L).toInt()
                                val tag = formatFrameRelativeTag(relMin, it.isRainbowAi)
                                "${formatLocalHour(it.epochSec)} ($tag) · Zoom $zoom"
                            } ?: tr("Loading radar composite...", "Lade Radarkomposit...", "Caricamento mosaico radar..."),
                            style = MaterialTheme.typography.labelSmall,
                            color = SkyAccent,
                        )
                    }
                    IconButton(onClick = onDismiss) {
                        Icon(Icons.Rounded.Close, contentDescription = tr("Close", "Schließen", "Chiudi"), tint = Color.White)
                    }
                }

                // Right floating controls (Recenter + Zoom)
                Column(
                    modifier = Modifier
                        .align(Alignment.CenterEnd)
                        .padding(end = 16.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    MapMiniButton(
                        icon = Icons.Rounded.MyLocation,
                        desc = tr("Recenter on ${location.name}", "Zentrieren auf ${location.name}", "Centra su ${location.name}"),
                        onClick = {
                            centerLat = location.lat
                            centerLon = location.lon
                            pinchScale = 1f
                        },
                    )
                    MapMiniButton(
                        icon = Icons.Rounded.Add,
                        desc = tr("Zoom in", "Vergrößern", "Ingrandisci"),
                        onClick = {
                            zoom = (zoom + 1).coerceIn(5, 12)
                            pinchScale = 1f
                        },
                    )
                    MapMiniButton(
                        icon = Icons.Rounded.Remove,
                        desc = tr("Zoom out", "Verkleinern", "Riduci"),
                        onClick = {
                            zoom = (zoom - 1).coerceIn(5, 12)
                            pinchScale = 1f
                        },
                    )
                }

                // Bottom playback panel
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .align(Alignment.BottomCenter)
                        .padding(16.dp)
                        .clip(RoundedCornerShape(18.dp))
                        .background(Color(0xDD0F172A))
                        .padding(14.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    if (frames.size >= 2) {
                        val hasFutureFrames = remember(frames) { frames.any { it.isNowcast } }
                        val startRelMin = ((frames.first().epochSec - System.currentTimeMillis() / 1000L) / 60L).toInt()
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            FilledTonalIconButton(onClick = { isPlaying = !isPlaying }) {
                                Icon(
                                    imageVector = if (isPlaying) Icons.Rounded.Pause else Icons.Rounded.PlayArrow,
                                    contentDescription = if (isPlaying) tr("Pause", "Pause", "Pausa") else tr("Play", "Abspielen", "Riproduci"),
                                )
                            }
                            Text(
                                text = "${startRelMin}m",
                                style = MaterialTheme.typography.labelSmall,
                                color = Color.White.copy(alpha = 0.75f),
                            )
                            Slider(
                                value = safeIndex.toFloat(),
                                onValueChange = {
                                    isPlaying = false
                                    frameIndex = it.roundToInt().coerceIn(0, frames.lastIndex)
                                },
                                valueRange = 0f..(frames.lastIndex.toFloat()),
                                modifier = Modifier.weight(1f),
                            )
                            Text(
                                text = when {
                                    hasRainbowFrames -> "+4h AI"
                                    hasFutureFrames -> "+Nowcast"
                                    else -> "LIVE"
                                },
                                style = MaterialTheme.typography.labelSmall,
                                color = if (hasFutureFrames) AmberWarm else EmeraldOk,
                                fontWeight = FontWeight.SemiBold,
                            )
                        }
                    }
                    RadarDbzLegendBar()
                    Text(
                        text = if (hasRainbowFrames) {
                            tr(
                                "© OpenStreetMap · RainViewer · Rainbow.ai · Scrub right for +4h AI forecast",
                                "© OpenStreetMap · RainViewer · Rainbow.ai · Rechts ziehen für +4h-KI-Prognose",
                                "© OpenStreetMap · RainViewer · Rainbow.ai · Trascina a destra per +4h IA",
                            )
                        } else {
                            "© OpenStreetMap · RainViewer"
                        },
                        style = MaterialTheme.typography.labelSmall,
                        color = Color.White.copy(alpha = 0.6f),
                    )
                }
            }
        }
    }
}

private fun formatFrameRelativeTag(relMin: Int, isRainbowAi: Boolean): String = when {
    isRainbowAi && relMin >= 60 -> {
        val h = relMin / 60
        val m = relMin % 60
        if (m == 0) "+${h}h AI" else "+${h}h${m}m AI"
    }
    isRainbowAi && relMin > 2 -> "+${relMin}m AI"
    relMin > 2 -> tr("+${relMin}m Forecast", "+${relMin}m Prognose", "+${relMin}m Previsione")
    relMin >= -4 -> "Live"
    else -> tr("${-relMin}m ago", "vor ${-relMin}m", "${-relMin}m fa")
}

@Composable
private fun SlippyRadarCanvas(
    centerLat: Double,
    centerLon: Double,
    targetLat: Double,
    targetLon: Double,
    zoom: Int,
    subZoomScale: Float,
    host: String,
    activeFrame: RadarFrame?,
    allFramesForPrefetch: List<RadarFrame>,
    nearbyStations: List<LiveStationReading>,
    radarMapClient: RadarMapClient,
    showStationLabels: Boolean = false,
    modifier: Modifier = Modifier,
    pins: List<MapPin>? = null,
    selectedPinId: String? = null,
) {
    var viewportSize by remember { mutableStateOf(IntSize.Zero) }
    var tileRevision by remember { mutableIntStateOf(0) }
    val dirtyFlag = remember { AtomicBoolean(false) }

    val widthPx = viewportSize.width.toDouble()
    val heightPx = viewportSize.height.toDouble()
    val (centerGlobalX, centerGlobalY) = RadarMapClient.latLonToGlobalPixel(centerLat, centerLon, zoom)

    val topLeftX = centerGlobalX - widthPx / 2.0
    val topLeftY = centerGlobalY - heightPx / 2.0

    val minTileX = RadarMapClient.floorTile(topLeftX)
    val maxTileX = ceil((topLeftX + widthPx) / RadarMapClient.TILE_SIZE_PX).toInt()
    val maxTileIdx = (1 shl zoom) - 1
    val minTileY = RadarMapClient.floorTile(topLeftY).coerceIn(0, maxTileIdx)
    val maxTileY = ceil((topLeftY + heightPx) / RadarMapClient.TILE_SIZE_PX).toInt().coerceIn(0, maxTileIdx)

    // Coalesce async tile completions to at most ~25 redraws/sec instead of 1 recomposition per tile
    LaunchedEffect(Unit) {
        while (true) {
            delay(40L)
            if (dirtyFlag.compareAndSet(true, false)) {
                tileRevision++
            }
        }
    }

    LaunchedEffect(minTileX, maxTileX, minTileY, maxTileY, zoom, activeFrame?.path, allFramesForPrefetch.isNotEmpty()) {
        if (viewportSize.width <= 0 || viewportSize.height <= 0) return@LaunchedEffect

        val baseUrls = LinkedHashSet<String>()
        val radarUrls = LinkedHashSet<String>()
        for (ty in minTileY..maxTileY) {
            for (tx in minTileX..maxTileX) {
                baseUrls += RadarMapClient.baseTileUrl(zoom, tx, ty)
                if (activeFrame != null) {
                    radarUrls += RadarMapClient.buildRadarTileRequest(host, activeFrame.path, zoom, tx, ty).url
                }
            }
        }

        baseUrls.filter { radarMapClient.peekCachedBitmap(it) == null }.forEach { url ->
            launch {
                if (radarMapClient.loadTileBitmap(url, isBaseMap = true) != null) {
                    dirtyFlag.set(true)
                }
            }
        }
        radarUrls.filter { radarMapClient.peekCachedBitmap(it) == null }.forEach { url ->
            launch {
                if (radarMapClient.loadTileBitmap(url, isBaseMap = false) != null) {
                    dirtyFlag.set(true)
                }
            }
        }

        // Background pre-warm remaining animation frames only while Play is active
        if (allFramesForPrefetch.isNotEmpty()) {
            launch {
                for (frame in allFramesForPrefetch) {
                    for (ty in minTileY..maxTileY) {
                        for (tx in minTileX..maxTileX) {
                            val u = RadarMapClient.buildRadarTileRequest(host, frame.path, zoom, tx, ty).url
                            if (radarMapClient.peekCachedBitmap(u) == null) {
                                radarMapClient.loadTileBitmap(u, isBaseMap = false)
                            }
                        }
                    }
                }
            }
        }
    }

    Box(
        modifier = modifier
            .clipToBounds()
            .onSizeChanged { viewportSize = it },
    ) {
        Canvas(
            modifier = Modifier
                .fillMaxSize()
                .graphicsLayer {
                    scaleX = subZoomScale
                    scaleY = subZoomScale
                },
        ) {
            // Read tileRevision so DrawScope invalidates cleanly when background tiles finish decoding
            val rev = tileRevision
            if (rev < 0 || size.width <= 0f || size.height <= 0f) return@Canvas
            val tilePx = RadarMapClient.TILE_SIZE_PX

            // 1. Pre-tinted RGB_565 OSM base tiles + Overzoom Radar ARGB_8888 overlay tiles
            // FilterQuality.Low uses single-pass hardware bilinear sampling without Skia mipmap stalls!
            for (ty in minTileY..maxTileY) {
                for (tx in minTileX..maxTileX) {
                    val dstX = (tx * tilePx - topLeftX).roundToInt()
                    val dstY = (ty * tilePx - topLeftY).roundToInt()
                    val dstOffset = IntOffset(dstX, dstY)
                    val dstSize = IntSize(tilePx + 1, tilePx + 1)

                    val baseUrl = RadarMapClient.baseTileUrl(zoom, tx, ty)
                    radarMapClient.peekCachedBitmap(baseUrl)?.let { baseBmp ->
                        drawImage(
                            image = baseBmp,
                            srcOffset = IntOffset.Zero,
                            srcSize = IntSize(baseBmp.width, baseBmp.height),
                            dstOffset = dstOffset,
                            dstSize = dstSize,
                            filterQuality = FilterQuality.Low,
                        )
                    }

                    if (activeFrame != null) {
                        val req = RadarMapClient.buildRadarTileRequest(host, activeFrame.path, zoom, tx, ty)
                        radarMapClient.peekCachedBitmap(req.url)?.let { radarBmp ->
                            val scaleFactor = radarBmp.width.toFloat() / tilePx.toFloat()
                            val sx = (req.srcX * scaleFactor).roundToInt().coerceIn(0, radarBmp.width - 1)
                            val sy = (req.srcY * scaleFactor).roundToInt().coerceIn(0, radarBmp.height - 1)
                            val sw = (req.srcSize * scaleFactor).roundToInt().coerceIn(1, radarBmp.width - sx)
                            val sh = (req.srcSize * scaleFactor).roundToInt().coerceIn(1, radarBmp.height - sy)
                            drawImage(
                                image = radarBmp,
                                srcOffset = IntOffset(sx, sy),
                                srcSize = IntSize(sw, sh),
                                dstOffset = dstOffset,
                                dstSize = dstSize,
                                alpha = 0.78f,
                                filterQuality = FilterQuality.Low,
                            )
                        }
                    }
                }
            }

            // 2a. Coloured pins (the Models tab's station overview), the selected one ringed
            pins?.forEach { pin ->
                val (sx, sy) = RadarMapClient.latLonToGlobalPixel(pin.lat, pin.lon, zoom)
                val px = (sx - topLeftX).toFloat()
                val py = (sy - topLeftY).toFloat()
                if (px in -30f..(size.width + 30f) && py in -30f..(size.height + 30f)) {
                    val c = Offset(px, py)
                    if (pin.id == selectedPinId) drawCircle(color = Color.White, radius = pin.radiusPx + 9f, center = c, style = Stroke(width = 3f))
                    drawCircle(color = Color(0xCC0F172A), radius = pin.radiusPx + 3.5f, center = c)
                    if (pin.hollow) {
                        drawCircle(color = pin.color, radius = pin.radiusPx - 1f, center = c, style = Stroke(width = 2.5f))
                    } else {
                        drawCircle(color = pin.color, radius = pin.radiusPx, center = c)
                    }
                }
            }

            // 2. Plot live <= 40 km stations
            if (pins == null) nearbyStations.forEach { st ->
                val (sx, sy) = RadarMapClient.latLonToGlobalPixel(st.lat, st.lon, zoom)
                val px = (sx - topLeftX).toFloat()
                val py = (sy - topLeftY).toFloat()
                if (px in -20f..(size.width + 20f) && py in -20f..(size.height + 20f)) {
                    val dotColor = if (st.kind.isOfficialReference) EmeraldOk else AmberWarm
                    drawCircle(color = Color(0xCC0F172A), radius = 10f, center = Offset(px, py))
                    drawCircle(color = dotColor, radius = 6.5f, center = Offset(px, py))
                }
            }

            // 3. Plot target city reticle
            val (tx, ty) = RadarMapClient.latLonToGlobalPixel(targetLat, targetLon, zoom)
            val cpx = (tx - topLeftX).toFloat()
            val cpy = (ty - topLeftY).toFloat()
            drawCircle(
                color = SkyAccent.copy(alpha = 0.25f),
                radius = 24f,
                center = Offset(cpx, cpy),
            )
            drawCircle(
                color = SkyAccent,
                radius = 12f,
                center = Offset(cpx, cpy),
                style = Stroke(width = 3f),
            )
            drawCircle(
                color = Color.White,
                radius = 4.5f,
                center = Offset(cpx, cpy),
            )
        }

        if (showStationLabels && viewportSize.width > 0) {
            val validStations = remember(nearbyStations) {
                nearbyStations.filter { it.temperatureC != null }.take(4)
            }
            if (validStations.isNotEmpty()) {
                Column(
                    modifier = Modifier
                        .align(Alignment.TopStart)
                        .padding(start = 16.dp, top = 84.dp)
                        .clip(RoundedCornerShape(12.dp))
                        .background(Color(0xCC0F172A))
                        .padding(horizontal = 10.dp, vertical = 8.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    Text(
                        text = tr("Stations plotted (≤ 40 km)", "Stationen auf Karte (≤ 40 km)", "Stazioni sulla mappa (≤ 40 km)"),
                        style = MaterialTheme.typography.labelSmall,
                        color = SkyAccent,
                    )
                    validStations.forEach { st ->
                        Text(
                            text = "• ${st.name.take(20)}: ${"%.1f".format(st.temperatureC)}°C (${"%.0f".format(st.distanceKm)} km)",
                            style = MaterialTheme.typography.labelSmall,
                            color = Color.White,
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun MapMiniButton(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    desc: String,
    onClick: () -> Unit,
) {
    Surface(
        onClick = onClick,
        shape = RoundedCornerShape(10.dp),
        color = Color(0xCC0F172A),
        modifier = Modifier.size(34.dp),
    ) {
        Box(contentAlignment = Alignment.Center) {
            Icon(icon, contentDescription = desc, tint = Color.White, modifier = Modifier.size(18.dp))
        }
    }
}

@Composable
private fun RadarDbzLegendBar() {
    Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(6.dp)
                .clip(RoundedCornerShape(3.dp))
                .background(legendGradientBrush),
        )
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Text(tr("Light", "Leicht", "Debole"), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Text(tr("Moderate", "Mäßig", "Moderata"), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Text(tr("Heavy", "Stark", "Forte"), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Text(tr("Hail / Severe", "Hagel / Unwetter", "Grandine / Nubifragio"), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

/** A station drawn on [StationOverviewMap]. [radiusPx] is the dot's radius in pixels; [hollow] draws a ring. */
data class MapPin(val id: String, val lat: Double, val lon: Double, val color: Color, val radiusPx: Float = 6.5f, val hollow: Boolean = false)

/**
 * The OpenStreetMap base of the radar maps with coloured station pins and no radar layer (the Models tab's station
 * overview). Centred on the place; zoom with the buttons; a tap selects the nearest pin within reach, or clears.
 */
@Composable
fun StationOverviewMap(
    location: SavedLocation,
    pins: List<MapPin>,
    radarMapClient: RadarMapClient,
    selectedPinId: String?,
    onSelect: (String?) -> Unit,
    modifier: Modifier = Modifier,
    contentDescription: String? = null,
) {
    var zoom by remember(location.id) { mutableIntStateOf(9) }
    Box(
        modifier = modifier
            .clip(RoundedCornerShape(16.dp))
            .background(Color(0xFF0E1626))
            .then(if (contentDescription != null) Modifier.semantics { this.contentDescription = contentDescription } else Modifier),
    ) {
        SlippyRadarCanvas(
            centerLat = location.lat,
            centerLon = location.lon,
            targetLat = location.lat,
            targetLon = location.lon,
            zoom = zoom,
            subZoomScale = 1f,
            host = "",
            activeFrame = null,
            allFramesForPrefetch = emptyList(),
            nearbyStations = emptyList(),
            radarMapClient = radarMapClient,
            pins = pins,
            selectedPinId = selectedPinId,
            modifier = Modifier
                .fillMaxSize()
                .pointerInput(pins, zoom) {
                    detectTapGestures { tap ->
                        val (cx, cy) = RadarMapClient.latLonToGlobalPixel(location.lat, location.lon, zoom)
                        val left = cx - size.width / 2.0
                        val top = cy - size.height / 2.0
                        val hit = pins.map { p ->
                            val (gx, gy) = RadarMapClient.latLonToGlobalPixel(p.lat, p.lon, zoom)
                            val dx = gx - left - tap.x
                            val dy = gy - top - tap.y
                            p to (dx * dx + dy * dy)
                        }.filter { it.second <= 34.0 * 34.0 }.minByOrNull { it.second }
                        onSelect(hit?.first?.id)
                    }
                },
        )
        Column(
            modifier = Modifier.align(Alignment.TopEnd).padding(8.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            MapMiniButton(Icons.Rounded.Add, tr("Zoom in", "Vergrößern", "Ingrandisci")) { if (zoom < 12) zoom++ }
            MapMiniButton(Icons.Rounded.Remove, tr("Zoom out", "Verkleinern", "Riduci")) { if (zoom > 7) zoom-- }
        }
        Text(
            text = "© OpenStreetMap",
            style = MaterialTheme.typography.labelSmall,
            color = Color.White.copy(alpha = 0.7f),
            modifier = Modifier.align(Alignment.BottomEnd).padding(6.dp),
        )
    }
}
