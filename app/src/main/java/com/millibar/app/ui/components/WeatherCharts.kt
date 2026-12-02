package com.millibar.app.ui.components

import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.millibar.app.domain.i18n.tr
import com.millibar.app.domain.model.AstronomySummary
import com.millibar.app.domain.model.HourlyConsensusPoint
import com.millibar.app.domain.model.HyperShortNowcastSummary
import com.millibar.app.domain.model.ModelId
import com.millibar.app.domain.model.PreviousRunHourlyPoint
import com.millibar.app.domain.model.RadarNowcastPoint
import com.millibar.app.domain.model.WeatherVariable
import com.millibar.app.ui.theme.AmberWarm
import com.millibar.app.ui.theme.EmeraldOk
import com.millibar.app.ui.theme.SkyAccent
import kotlin.math.PI
import kotlin.math.max
import kotlin.math.roundToInt
import kotlin.math.sin

private val consensusDashEffect = PathEffect.dashPathEffect(floatArrayOf(12f, 6f), 0f)
private val prev24DashEffect = PathEffect.dashPathEffect(floatArrayOf(12f, 7f), 0f)
private val prev48DashEffect = PathEffect.dashPathEffect(floatArrayOf(5f, 6f), 0f)
private val horizonDashEffect = PathEffect.dashPathEffect(floatArrayOf(8f, 6f), 0f)

/**
 * Glanceable 36-hour Temperature + Shaded p10..p90 Confidence Ribbon + Rain Bars.
 * Uses drawWithCache so Path geometry is built once and zero allocations occur during 90Hz LazyColumn flings.
 */
@Composable
fun EverydayConfidenceChart(
    hourly: List<HourlyConsensusPoint>,
    modifier: Modifier = Modifier,
) {
    val slice = remember(hourly) { hourly.take(36) }
    if (slice.size < 2) return

    val lineColor = MaterialTheme.colorScheme.primary
    val bandColor = lineColor.copy(alpha = 0.22f)
    val rainBarColor = Color(0xFF38BDF8).copy(alpha = 0.65f)
    val peakBarColor = Color(0xFF38BDF8).copy(alpha = 0.22f)
    val gridColor = MaterialTheme.colorScheme.outline.copy(alpha = 0.35f)
    val textColor = MaterialTheme.colorScheme.onSurfaceVariant

    val stats = remember(slice) {
        val minT = slice.minOf { it.tempP10C } - 1.5
        val maxT = slice.maxOf { it.tempP90C } + 1.5
        val tSpan = (maxT - minT).coerceAtLeast(4.0)
        val maxRain = max(3.0, slice.maxOf { it.precipPeakMm })
        val header = "Max ${slice.maxOf { it.tempC }.roundToInt()}° · Min ${slice.minOf { it.tempC }.roundToInt()}°"
        val axisLabels = listOf(0, 9, 18, 27, slice.lastIndex).distinct().map { formatLocalHour(slice[it].epochHour) }
        ConfidenceStats(minT, tSpan, maxRain, header, axisLabels)
    }

    Column(modifier = modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(bottom = 4.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Text(text = stats.header, style = MaterialTheme.typography.labelSmall, color = textColor)
            Text(
                text = tr("Shaded = p10–p90 model spread", "Schattiert = p10–p90 Modellspanne", "Fascia = dispersione p10–p90"),
                style = MaterialTheme.typography.labelSmall,
                color = textColor,
            )
        }

        Spacer(
            modifier = Modifier
                .fillMaxWidth()
                .height(150.dp)
                .drawWithCache {
                    val w = size.width
                    val h = size.height
                    val tempZoneH = h * 0.68f
                    val rainZoneTop = h * 0.74f
                    val rainZoneH = h * 0.24f
                    val stepX = w / (slice.size - 1).toFloat()

                    fun tempY(t: Double): Float {
                        val norm = ((t - stats.minT) / stats.tSpan).toFloat().coerceIn(0f, 1f)
                        return tempZoneH - norm * (tempZoneH - 12f) + 6f
                    }

                    val bandPath = Path().apply {
                        moveTo(0f, tempY(slice.first().tempP90C))
                        for (i in 1 until slice.size) lineTo(i * stepX, tempY(slice[i].tempP90C))
                        for (i in slice.lastIndex downTo 0) lineTo(i * stepX, tempY(slice[i].tempP10C))
                        close()
                    }
                    val tempPath = Path().apply {
                        moveTo(0f, tempY(slice.first().tempC))
                        for (i in 1 until slice.size) lineTo(i * stepX, tempY(slice[i].tempC))
                    }
                    val tempStroke = Stroke(width = 5f, cap = StrokeCap.Round, join = StrokeJoin.Round)
                    val barWidth = (stepX * 0.62f).coerceAtLeast(3f)
                    val barRadius = CornerRadius(3f, 3f)

                    onDrawBehind {
                        for (g in 0..2) {
                            val y = tempZoneH * (g / 2f) + 6f
                            drawLine(gridColor, Offset(0f, y), Offset(w, y), strokeWidth = 1f)
                        }
                        drawPath(bandPath, color = bandColor)
                        drawPath(path = tempPath, color = lineColor, style = tempStroke)

                        for (idx in slice.indices) {
                            val pt = slice[idx]
                            val x = idx * stepX - barWidth / 2f
                            if (pt.precipPeakMm > 0.05) {
                                val peakH = ((pt.precipPeakMm / stats.maxRain).toFloat().coerceIn(0f, 1f)) * rainZoneH
                                drawRoundRect(
                                    color = peakBarColor,
                                    topLeft = Offset(x, rainZoneTop + rainZoneH - peakH),
                                    size = Size(barWidth, peakH),
                                    cornerRadius = barRadius,
                                )
                            }
                            if (pt.precipConditionalMm > 0.05) {
                                val expH = ((pt.precipConditionalMm / stats.maxRain).toFloat().coerceIn(0f, 1f)) * rainZoneH
                                drawRoundRect(
                                    color = rainBarColor,
                                    topLeft = Offset(x, rainZoneTop + rainZoneH - expH),
                                    size = Size(barWidth, expH),
                                    cornerRadius = barRadius,
                                )
                            }
                        }
                    }
                },
        )

        Row(
            modifier = Modifier.fillMaxWidth().padding(top = 4.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            stats.axisLabels.forEach { lbl ->
                Text(text = lbl, style = MaterialTheme.typography.labelSmall, color = textColor)
            }
        }
    }
}

private class ConfidenceStats(
    val minT: Double,
    val tSpan: Double,
    val maxRain: Double,
    val header: String,
    val axisLabels: List<String>,
)

/**
 * Interactive 6-Hour Hyper-Short Nowcast Curve (24 x 15-minute steps):
 * Caches cubic Bezier curves with drawWithCache so dragging the scrubber only redraws the 2-dot crosshair.
 */
@Composable
fun HyperShortNowcastChart(
    nowcast: HyperShortNowcastSummary,
    modifier: Modifier = Modifier,
) {
    val pts = nowcast.points
    if (pts.size < 2) return
    var selectedIdx by remember(pts) { mutableIntStateOf(0) }
    val clampedIdx = selectedIdx.coerceIn(0, pts.lastIndex)
    val active = pts[clampedIdx]

    val isSnowAny = remember(pts) { pts.any { it.isSnow } }
    val precipColor = if (isSnowAny) Color(0xFFC4B5FD) else SkyAccent
    val maxBandColor = precipColor.copy(alpha = 0.16f)
    val fillColor = precipColor.copy(alpha = 0.34f)
    val tempColor = AmberWarm
    val gridColor = MaterialTheme.colorScheme.outline.copy(alpha = 0.30f)
    val crosshairColor = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.5f)
    val nowLabel = tr("Now", "Jetzt", "Ora")

    val bounds = remember(pts, nowLabel) {
        val maxR = max(2.5, pts.maxOf { max(it.precipRateMmH, it.precipRateMaxMmH) } * 1.15)
        val minT = pts.minOf { it.tempC } - 1.0
        val maxT = pts.maxOf { it.tempC } + 1.0
        val spanT = (maxT - minT).coerceAtLeast(2.5)
        val hasMaxBand = pts.any { it.precipRateMaxMmH > 0.08 }
        val labels = listOf(0, 4, 8, 12, 16, 20, pts.lastIndex)
            .filter { it < pts.size }
            .distinct()
            .map { if (it == 0) nowLabel else formatLocalHour(pts[it].epochSec) }
        NowcastBounds(maxR, minT, spanT, hasMaxBand, labels)
    }

    val gustWord = tr("Gust", "Böen", "Raffica")
    Column(modifier = modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Text(
                text = "${formatLocalHour(active.epochSec)} · ${"%.1f".format(active.tempC)}°C · " +
                    "${"%.1f".format(active.precipRateMmH)} mm/h · $gustWord ${active.windGustKmh.roundToInt()} km/h",
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurface,
                fontWeight = FontWeight.SemiBold,
            )
            if (active.isRadarObserved) {
                Text(
                    text = tr("Live Radar", "Live-Radar", "Radar live"),
                    style = MaterialTheme.typography.labelSmall,
                    color = EmeraldOk,
                    fontWeight = FontWeight.SemiBold,
                )
            }
        }

        Spacer(
            modifier = Modifier
                .fillMaxWidth()
                .height(135.dp)
                .pointerInput(pts.size) {
                    detectTapGestures { offset ->
                        selectedIdx = ((offset.x / size.width) * (pts.size - 1)).roundToInt()
                            .coerceIn(0, pts.lastIndex)
                    }
                }
                .pointerInput(pts.size) {
                    detectHorizontalDragGestures { change, _ ->
                        change.consume()
                        selectedIdx = ((change.position.x / size.width) * (pts.size - 1)).roundToInt()
                            .coerceIn(0, pts.lastIndex)
                    }
                }
                .drawWithCache {
                    val w = size.width
                    val h = size.height
                    val stepX = w / (pts.size - 1).toFloat()
                    val baseY = h - 8f

                    fun rateY(r: Double): Float {
                        val norm = (r / bounds.maxRate).toFloat().coerceIn(0f, 1f)
                        return baseY - norm * (h - 20f)
                    }

                    fun tempY(t: Double): Float {
                        val norm = ((t - bounds.minT) / bounds.spanT).toFloat().coerceIn(0f, 1f)
                        return (h * 0.72f) - norm * (h * 0.56f)
                    }

                    val maxPath = if (bounds.hasMaxBand) {
                        Path().apply {
                            moveTo(0f, baseY)
                            pts.forEachIndexed { i, p -> lineTo(i * stepX, rateY(p.precipRateMaxMmH)) }
                            lineTo((pts.size - 1) * stepX, baseY)
                            close()
                        }
                    } else null

                    val precipFill = Path().apply {
                        moveTo(0f, baseY)
                        pts.forEachIndexed { i, p -> lineTo(i * stepX, rateY(p.precipRateMmH)) }
                        lineTo((pts.size - 1) * stepX, baseY)
                        close()
                    }
                    val precipStroke = Path().apply {
                        moveTo(0f, rateY(pts.first().precipRateMmH))
                        for (i in 1 until pts.size) {
                            val x0 = (i - 1) * stepX
                            val y0 = rateY(pts[i - 1].precipRateMmH)
                            val x1 = i * stepX
                            val y1 = rateY(pts[i].precipRateMmH)
                            val cx = (x0 + x1) / 2f
                            cubicTo(cx, y0, cx, y1, x1, y1)
                        }
                    }
                    val tempStroke = Path().apply {
                        moveTo(0f, tempY(pts.first().tempC))
                        for (i in 1 until pts.size) {
                            val x0 = (i - 1) * stepX
                            val y0 = tempY(pts[i - 1].tempC)
                            val x1 = i * stepX
                            val y1 = tempY(pts[i].tempC)
                            val cx = (x0 + x1) / 2f
                            cubicTo(cx, y0, cx, y1, x1, y1)
                        }
                    }
                    val pStyle = Stroke(width = 4.5f, cap = StrokeCap.Round, join = StrokeJoin.Round)
                    val tStyle = Stroke(width = 3.5f, cap = StrokeCap.Round, join = StrokeJoin.Round)

                    onDrawBehind {
                        for (g in 0..2) {
                            val y = 8f + (h - 16f) * (g / 2f)
                            drawLine(gridColor, Offset(0f, y), Offset(w, y), strokeWidth = 1f)
                        }
                        if (maxPath != null) drawPath(maxPath, color = maxBandColor)
                        drawPath(precipFill, color = fillColor)
                        drawPath(precipStroke, color = precipColor, style = pStyle)
                        drawPath(tempStroke, color = tempColor, style = tStyle)

                        val sx = clampedIdx * stepX
                        val cur = pts[clampedIdx]
                        drawLine(crosshairColor, Offset(sx, 4f), Offset(sx, baseY), strokeWidth = 2f)
                        drawCircle(color = tempColor, radius = 5.5f, center = Offset(sx, tempY(cur.tempC)))
                        drawCircle(color = precipColor, radius = 5.5f, center = Offset(sx, rateY(cur.precipRateMmH)))
                    }
                },
        )

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            bounds.labels.forEach { lbl ->
                Text(text = lbl, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    }
}

private class NowcastBounds(
    val maxRate: Double,
    val minT: Double,
    val spanT: Double,
    val hasMaxBand: Boolean,
    val labels: List<String>,
)

/**
 * 72-Hour Run-to-Run Forecast Evolution ("dProg/dt") Chart cached via drawWithCache.
 */
@Composable
fun ForecastTrendComparisonChart(
    points: List<PreviousRunHourlyPoint>,
    modifier: Modifier = Modifier,
) {
    val slice = remember(points) { points.take(72) }
    if (slice.size < 4) return

    val curColor = SkyAccent
    val prev24Color = AmberWarm
    val prev48Color = Color(0xFF94A3B8)
    val gridColor = MaterialTheme.colorScheme.outline.copy(alpha = 0.32f)

    val meta = remember(slice) {
        val allTemps = slice.flatMap { listOfNotNull(it.currentTempC, it.prev24hTempC, it.prev48hTempC) }
        if (allTemps.isEmpty()) null
        else {
            val minT = allTemps.min() - 1.5
            val maxT = allTemps.max() + 1.5
            val spanT = (maxT - minT).coerceAtLeast(4.0)
            val maxRain = max(3.0, slice.maxOf { max(it.currentPrecipMm ?: 0.0, it.prev24hPrecipMm ?: 0.0) })
            val has48 = slice.any { it.prev48hTempC != null }
            val labels = listOf(0, 24, 48, slice.lastIndex)
                .filter { it < slice.size }
                .distinct()
                .map { formatLocalDayHour(slice[it].epochHour) }
            TrendChartMeta(minT, spanT, maxRain, has48, labels)
        }
    } ?: return

    Column(modifier = modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Text(tr("Solid Blue = Current Run", "Blau = Aktueller Lauf", "Blu = Run attuale"), style = MaterialTheme.typography.labelSmall, color = curColor)
            Text(tr("Dashed Amber = -24h Run", "Gestrichelt = -24h-Lauf", "Tratteggiato = Run -24h"), style = MaterialTheme.typography.labelSmall, color = prev24Color)
            if (meta.has48) {
                Text(tr("Dotted = -48h", "Gepunktet = -48h", "Puntinato = -48h"), style = MaterialTheme.typography.labelSmall, color = prev48Color)
            }
        }

        Spacer(
            modifier = Modifier
                .fillMaxWidth()
                .height(165.dp)
                .drawWithCache {
                    val w = size.width
                    val h = size.height
                    val tempH = h * 0.68f
                    val rainTop = h * 0.74f
                    val rainH = h * 0.23f
                    val stepX = w / (slice.size - 1).toFloat()

                    fun tempY(t: Double): Float {
                        val norm = ((t - meta.minT) / meta.spanT).toFloat().coerceIn(0f, 1f)
                        return tempH - norm * (tempH - 12f) + 4f
                    }

                    fun buildCurve(selector: (PreviousRunHourlyPoint) -> Double?): Path {
                        val p = Path()
                        var started = false
                        slice.forEachIndexed { idx, pt ->
                            val v = selector(pt)
                            if (v != null) {
                                val x = idx * stepX
                                val y = tempY(v)
                                if (!started) {
                                    p.moveTo(x, y)
                                    started = true
                                } else {
                                    p.lineTo(x, y)
                                }
                            } else {
                                started = false
                            }
                        }
                        return p
                    }

                    val path48 = if (meta.has48) buildCurve { it.prev48hTempC } else null
                    val path24 = buildCurve { it.prev24hTempC }
                    val pathCur = buildCurve { it.currentTempC }
                    val stroke48 = Stroke(width = 3f, pathEffect = prev48DashEffect)
                    val stroke24 = Stroke(width = 4f, cap = StrokeCap.Round, pathEffect = prev24DashEffect)
                    val strokeCur = Stroke(width = 5f, cap = StrokeCap.Round, join = StrokeJoin.Round)
                    val barW = (stepX * 0.65f).coerceAtLeast(2.5f)
                    val r2 = CornerRadius(2f, 2f)

                    onDrawBehind {
                        for (g in 0..2) {
                            val y = 6f + (tempH - 12f) * (g / 2f)
                            drawLine(gridColor, Offset(0f, y), Offset(w, y), strokeWidth = 1f)
                        }
                        if (path48 != null) drawPath(path48, color = prev48Color.copy(alpha = 0.75f), style = stroke48)
                        drawPath(path24, color = prev24Color, style = stroke24)
                        drawPath(pathCur, color = curColor, style = strokeCur)

                        for (idx in slice.indices) {
                            val pt = slice[idx]
                            val x = idx * stepX - barW / 2f
                            val prevP = pt.prev24hPrecipMm ?: 0.0
                            val curP = pt.currentPrecipMm ?: 0.0
                            if (prevP > 0.08) {
                                val bh = ((prevP / meta.maxRain).toFloat().coerceIn(0f, 1f)) * rainH
                                drawRoundRect(
                                    color = prev24Color.copy(alpha = 0.40f),
                                    topLeft = Offset(x, rainTop + rainH - bh),
                                    size = Size(barW, bh),
                                    cornerRadius = r2,
                                )
                            }
                            if (curP > 0.08) {
                                val bh = ((curP / meta.maxRain).toFloat().coerceIn(0f, 1f)) * rainH
                                drawRoundRect(
                                    color = curColor.copy(alpha = 0.78f),
                                    topLeft = Offset(x, rainTop + rainH - bh),
                                    size = Size(barW * 0.68f, bh),
                                    cornerRadius = r2,
                                )
                            }
                        }
                    }
                },
        )

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            meta.labels.forEach { lbl ->
                Text(text = lbl, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    }
}

private class TrendChartMeta(
    val minT: Double,
    val spanT: Double,
    val maxRain: Double,
    val has48: Boolean,
    val labels: List<String>,
)

/**
 * Astronomical Solar Horizon Arc cached via drawWithCache.
 */
@Composable
fun SolarHorizonArcChart(
    astronomy: AstronomySummary,
    modifier: Modifier = Modifier,
) {
    val horizonColor = MaterialTheme.colorScheme.outline.copy(alpha = 0.55f)
    val arcDayColor = AmberWarm
    val arcNightColor = Color(0xFF64748B)

    Spacer(
        modifier = modifier
            .fillMaxWidth()
            .height(92.dp)
            .drawWithCache {
                val w = size.width
                val h = size.height
                val horizonY = h * 0.70f
                val padX = 16f
                val usableW = w - 2f * padX
                val amp = h * 0.52f

                fun pointAt(frac: Float): Offset {
                    val angle = (frac - 0.12f) / 0.76f * PI.toFloat()
                    val y = horizonY - sin(angle.toDouble()).toFloat() * amp
                    return Offset(padX + frac * usableW, y.coerceIn(8f, h - 6f))
                }

                val nightLeft = Path().apply {
                    moveTo(padX, pointAt(0f).y)
                    for (i in 1..12) {
                        val p = pointAt(i / 100f)
                        lineTo(p.x, p.y)
                    }
                }
                val dayArc = Path().apply {
                    val p0 = pointAt(0.12f)
                    moveTo(p0.x, p0.y)
                    for (i in 13..88) {
                        val p = pointAt(i / 100f)
                        lineTo(p.x, p.y)
                    }
                }
                val nightRight = Path().apply {
                    val p0 = pointAt(0.88f)
                    moveTo(p0.x, p0.y)
                    for (i in 89..100) {
                        val p = pointAt(i / 100f)
                        lineTo(p.x, p.y)
                    }
                }
                val markerFrac = if (astronomy.isSunUp) {
                    0.12f + astronomy.sunArcProgress.coerceIn(0f, 1f) * 0.76f
                } else {
                    if (astronomy.currentSunAzimuthDeg < 180.0) 0.05f else 0.95f
                }
                val sunPos = pointAt(markerFrac)
                val orbColor = if (astronomy.isSunUp) AmberWarm else SkyAccent
                val nightStroke = Stroke(width = 3.5f, cap = StrokeCap.Round)
                val dayStroke = Stroke(width = 4.5f, cap = StrokeCap.Round)

                onDrawBehind {
                    drawLine(
                        color = horizonColor,
                        start = Offset(padX, horizonY),
                        end = Offset(w - padX, horizonY),
                        strokeWidth = 2f,
                        pathEffect = horizonDashEffect,
                    )
                    drawPath(nightLeft, color = arcNightColor, style = nightStroke)
                    drawPath(dayArc, color = arcDayColor, style = dayStroke)
                    drawPath(nightRight, color = arcNightColor, style = nightStroke)
                    drawCircle(color = SkyAccent, radius = 4f, center = Offset(padX + 0.12f * usableW, horizonY))
                    drawCircle(color = SkyAccent, radius = 4f, center = Offset(padX + 0.88f * usableW, horizonY))
                    drawCircle(color = orbColor.copy(alpha = 0.26f), radius = 15f, center = sunPos)
                    drawCircle(color = orbColor, radius = 7.5f, center = sunPos)
                }
            },
    )
}

/**
 * DWD 1 km 5-minute precipitation radar nowcast bar chart.
 * Converts 5-minute radar accumulations to instantaneous rainfall rate (mm/h = mm_5min * 12)
 * so light/moderate rain (0.3–1.5 mm/h) is clearly legible, and explicitly indicates when skies are dry.
 */
@Composable
fun DwdRadarNowcastBar(
    frames: List<RadarNowcastPoint>,
    modifier: Modifier = Modifier,
) {
    if (frames.isEmpty()) return
    val stats = remember(frames) {
        val ratesMmH = DoubleArray(frames.size) { frames[it].precipMm5Min * 12.0 }
        val total2hMm = frames.sumOf { it.precipMm5Min }
        var peakRate = 0.0
        var peakIdx = 0
        for (i in ratesMmH.indices) {
            if (ratesMmH[i] > peakRate) {
                peakRate = ratesMmH[i]
                peakIdx = i
            }
        }
        val firstWetIdx = ratesMmH.indexOfFirst { it >= 0.10 }
        val maxScale = max(1.5, peakRate * 1.15)
        DwdRadarStats(
            ratesMmH = ratesMmH,
            total2hMm = total2hMm,
            peakRateMmH = peakRate,
            peakMinutes = peakIdx * 5,
            firstWetMinutes = if (firstWetIdx >= 0) firstWetIdx * 5 else null,
            maxScaleMmH = maxScale,
        )
    }

    val isDry = stats.total2hMm < 0.02 && stats.peakRateMmH < 0.10
    val trackColor = MaterialTheme.colorScheme.outline.copy(alpha = 0.22f)

    Column(
        modifier = modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = if (isDry) {
                    tr(
                        "No radar echoes over next 2h · Dry skies (0.0 mm/h)",
                        "Keine Radarechos in den nächsten 2h · Trocken (0.0 mm/h)",
                        "Nessun eco radar nelle prossime 2h · Asciutto (0.0 mm/h)",
                    )
                } else if (stats.firstWetMinutes != null && stats.firstWetMinutes > 5) {
                    tr(
                        "Echoes arriving in +${stats.firstWetMinutes} min · Peak ${"%.1f".format(stats.peakRateMmH)} mm/h",
                        "Echos in +${stats.firstWetMinutes} Min. · Spitze ${"%.1f".format(stats.peakRateMmH)} mm/h",
                        "Echi in arrivo tra +${stats.firstWetMinutes} min · Picco ${"%.1f".format(stats.peakRateMmH)} mm/h",
                    )
                } else {
                    tr(
                        "Active echoes · Peak ${"%.1f".format(stats.peakRateMmH)} mm/h (+${stats.peakMinutes}m)",
                        "Aktive Echos · Spitze ${"%.1f".format(stats.peakRateMmH)} mm/h (+${stats.peakMinutes}m)",
                        "Echi attivi · Picco ${"%.1f".format(stats.peakRateMmH)} mm/h (+${stats.peakMinutes}m)",
                    )
                },
                style = MaterialTheme.typography.bodyMedium,
                color = if (isDry) EmeraldOk else SkyAccent,
                fontWeight = FontWeight.SemiBold,
            )
            Text(
                text = tr("2h sum: ${"%.2f".format(stats.total2hMm)} mm", "2h-Summe: ${"%.2f".format(stats.total2hMm)} mm", "Somma 2h: ${"%.2f".format(stats.total2hMm)} mm"),
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }

        Spacer(
            modifier = Modifier
                .fillMaxWidth()
                .height(if (isDry) 24.dp else 52.dp)
                .drawWithCache {
                    val n = stats.ratesMmH.size
                    val gap = 3.5f
                    val barW = ((size.width - gap * (n - 1)) / n).coerceAtLeast(3f)
                    val cr = CornerRadius(4f, 4f)
                    onDrawBehind {
                        for (idx in 0 until n) {
                            val rate = stats.ratesMmH[idx]
                            val x = idx * (barW + gap)
                            drawRoundRect(
                                color = trackColor,
                                topLeft = Offset(x, 0f),
                                size = Size(barW, size.height),
                                cornerRadius = cr,
                            )
                            if (rate >= 0.05) {
                                val h = ((rate / stats.maxScaleMmH).toFloat().coerceIn(0.14f, 1f)) * size.height
                                val c = when {
                                    rate < 1.0 -> SkyAccent
                                    rate < 4.0 -> EmeraldOk
                                    else -> AmberWarm
                                }
                                drawRoundRect(
                                    color = c,
                                    topLeft = Offset(x, size.height - h),
                                    size = Size(barW, h),
                                    cornerRadius = cr,
                                )
                            }
                        }
                    }
                },
        )
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Text(tr("Now", "Jetzt", "Ora"), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Text("+30m", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Text("+60m", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Text("+90m", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Text("+120m", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

/**
 * Italy: the Civil Protection radar's last hour at the place (Radar-DPC SRI), one bar per picture (every ten minutes),
 * in the same style as the DWD point radar. Measured only; not used in any forecast.
 */
@Composable
fun DpcRadarBar(
    summary: com.millibar.app.domain.model.DpcRadarSummary,
    modifier: Modifier = Modifier,
) {
    if (summary.steps.isEmpty()) return
    val rates = remember(summary) { summary.steps.map { it.rateMmH } }
    val maxScale = remember(rates) { max(1.5, (rates.maxOrNull() ?: 0.0) * 1.15) }
    val newest = summary.steps.last()
    val wetHere = newest.rateMmH >= com.millibar.app.data.remote.DpcRadarClient.WET_MM_H
    val headline = when {
        wetHere -> tr(
            "Rain on the radar here now · ${"%.1f".format(newest.rateMmH)} mm/h",
            "Hier zeigt das Radar gerade Regen · ${"%.1f".format(newest.rateMmH)} mm/h",
            "Il radar mostra pioggia qui adesso · ${"%.1f".format(newest.rateMmH)} mm/h",
        )
        summary.nearestKm != null -> {
            val km = summary.nearestKm.roundToInt().coerceAtLeast(1)
            val dir = compassLabel(summary.nearestBearingDeg)
            tr("Rain on the radar about $km km away ($dir)", "Regen auf dem Radar in etwa $km km ($dir)", "Pioggia sul radar a circa $km km ($dir)")
        }
        else -> tr(
            "No rain on the radar within ${summary.reachKm} km",
            "Kein Regen auf dem Radar im Umkreis von ${summary.reachKm} km",
            "Nessuna pioggia sul radar entro ${summary.reachKm} km",
        )
    }
    val trackColor = MaterialTheme.colorScheme.outline.copy(alpha = 0.22f)
    val anyRain = rates.any { it >= 0.05 }

    Column(
        modifier = modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Text(
            text = headline,
            style = MaterialTheme.typography.bodyMedium,
            color = if (wetHere) SkyAccent else EmeraldOk,
            fontWeight = FontWeight.SemiBold,
        )
        Spacer(
            modifier = Modifier
                .fillMaxWidth()
                .height(if (anyRain) 52.dp else 24.dp)
                .drawWithCache {
                    val n = rates.size
                    val gap = 3.5f
                    val barW = ((size.width - gap * (n - 1)) / n).coerceAtLeast(3f)
                    val cr = CornerRadius(4f, 4f)
                    onDrawBehind {
                        for (idx in 0 until n) {
                            val rate = rates[idx]
                            val x = idx * (barW + gap)
                            drawRoundRect(color = trackColor, topLeft = Offset(x, 0f), size = Size(barW, size.height), cornerRadius = cr)
                            if (rate >= 0.05) {
                                val h = ((rate / maxScale).toFloat().coerceIn(0.14f, 1f)) * size.height
                                val c = when {
                                    rate < 1.0 -> SkyAccent
                                    rate < 4.0 -> EmeraldOk
                                    else -> AmberWarm
                                }
                                drawRoundRect(color = c, topLeft = Offset(x, size.height - h), size = Size(barW, h), cornerRadius = cr)
                            }
                        }
                    }
                },
        )
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Text(formatLocalHour(summary.steps.first().epochSec), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Text(formatLocalHour(newest.epochSec), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Text(
            text = tr(
                "Measured, no forecast · newest picture ${formatLocalHour(summary.pictureEpochSec)} · ${com.millibar.app.data.remote.DpcRadarClient.CREDIT}",
                "Gemessen, keine Vorhersage · neuestes Bild ${formatLocalHour(summary.pictureEpochSec)} · ${com.millibar.app.data.remote.DpcRadarClient.CREDIT}",
                "Misurato, nessuna previsione · immagine più recente ${formatLocalHour(summary.pictureEpochSec)} · ${com.millibar.app.data.remote.DpcRadarClient.CREDIT}",
            ),
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

private class DwdRadarStats(
    val ratesMmH: DoubleArray,
    val total2hMm: Double,
    val peakRateMmH: Double,
    val peakMinutes: Int,
    val firstWetMinutes: Int?,
    val maxScaleMmH: Double,
)

/**
 * Rainbow.ai 1 km AI Precipitation Nowcast bar chart (0–4h, minute-by-minute binned to 48 x 5-min bars)
 * with rain vs. snow coloring and explicit dry-sky readout.
 */
@Composable
fun RainbowNowcastBar(
    summary: com.millibar.app.domain.model.RainbowNowcastSummary,
    modifier: Modifier = Modifier,
) {
    if (summary.points.isEmpty()) return
    val bins = remember(summary) {
        // Bin 1-minute samples into 5-minute buckets (up to 48 bars = 4h) for crisp pixel alignment
        val startSec = summary.points.first().epochSec
        val bucketCount = ((summary.points.last().epochSec - startSec) / 300L).toInt().coerceIn(1, 48)
        val rates = DoubleArray(bucketCount)
        val isSnow = BooleanArray(bucketCount)
        val counts = IntArray(bucketCount)
        for (pt in summary.points) {
            val b = ((pt.epochSec - startSec) / 300L).toInt().coerceIn(0, bucketCount - 1)
            rates[b] += pt.precipRateMmH
            counts[b]++
            if (pt.precipType == "snow") isSnow[b] = true
        }
        var maxR = 0.0
        for (i in 0 until bucketCount) {
            if (counts[i] > 0) rates[i] /= counts[i].toDouble()
            if (rates[i] > maxR) maxR = rates[i]
        }
        Triple(rates, isSnow, max(1.5, maxR * 1.15))
    }

    val isDry = summary.total4hMm < 0.02 && summary.maxRateMmH < 0.12
    val trackColor = MaterialTheme.colorScheme.outline.copy(alpha = 0.22f)
    val snowColor = Color(0xFF7DD3FC)

    Column(
        modifier = modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = summary.headline,
                style = MaterialTheme.typography.bodyMedium,
                color = if (isDry) EmeraldOk else SkyAccent,
                fontWeight = FontWeight.SemiBold,
                modifier = Modifier.weight(1f),
            )
            Text(
                text = tr("4h sum: ${"%.2f".format(summary.total4hMm)} mm", "4h-Summe: ${"%.2f".format(summary.total4hMm)} mm", "Somma 4h: ${"%.2f".format(summary.total4hMm)} mm"),
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }

        Spacer(
            modifier = Modifier
                .fillMaxWidth()
                .height(if (isDry) 24.dp else 54.dp)
                .drawWithCache {
                    val (rates, isSnow, maxScale) = bins
                    val n = rates.size
                    val gap = 2.5f
                    val barW = ((size.width - gap * (n - 1)) / n).coerceAtLeast(2.5f)
                    val cr = CornerRadius(3f, 3f)
                    onDrawBehind {
                        for (i in 0 until n) {
                            val r = rates[i]
                            val x = i * (barW + gap)
                            drawRoundRect(
                                color = trackColor,
                                topLeft = Offset(x, size.height - 4f),
                                size = Size(barW, 4f),
                                cornerRadius = cr,
                            )
                            if (r >= 0.08) {
                                val bh = ((r / maxScale).toFloat().coerceIn(0.10f, 1f)) * (size.height - 4f)
                                val col = when {
                                    isSnow[i] -> snowColor
                                    r >= 4.0 -> AmberWarm
                                    r >= 1.2 -> EmeraldOk
                                    else -> SkyAccent
                                }
                                drawRoundRect(
                                    color = col,
                                    topLeft = Offset(x, size.height - bh),
                                    size = Size(barW, bh),
                                    cornerRadius = cr,
                                )
                            }
                        }
                    }
                },
        )

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Text(tr("Now", "Jetzt", "Ora"), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Text("+1h", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Text("+2h", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Text("+3h", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Text("+4h", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

/**
 * Interactive Power-User Spaghetti Chart:
 * Precomputes all per-model series & Paths once in remember/drawWithCache so scrubbing at 90Hz
 * allocates ZERO HashMaps or Paths per touch event.
 * Optionally renders Google Weather as an independent dashed emerald benchmark line (never blended into consensus).
 */
@Composable
fun PowerUserSpaghettiChart(
    hourly: List<HourlyConsensusPoint>,
    variable: WeatherVariable,
    hiddenModels: Set<ModelId>,
    selectedIndex: Int,
    onSelectIndex: (Int) -> Unit,
    googleBenchmark: com.millibar.app.domain.model.GoogleBenchmarkSummary? = null,
    showGoogleBenchmark: Boolean = true,
    modifier: Modifier = Modifier,
) {
    val slice = remember(hourly) { hourly.take(72) }
    if (slice.size < 2) return
    val clampedIdx = selectedIndex.coerceIn(0, slice.lastIndex)
    val rangeWord = tr("Range", "Spanne", "Intervallo")

    val precomputed = remember(slice, variable, hiddenModels, googleBenchmark, showGoogleBenchmark, rangeWord) {
        fun rawMap(pt: HourlyConsensusPoint): Map<ModelId, Double> = when (variable) {
            WeatherVariable.TEMPERATURE -> pt.perModelTemp
            WeatherVariable.PRECIPITATION -> pt.perModelPrecip
            WeatherVariable.WIND_SPEED -> pt.perModelWind
            WeatherVariable.WIND_GUSTS -> pt.perModelGusts
            WeatherVariable.DEW_POINT -> pt.perModelDewPoint
            WeatherVariable.CLOUD_COVER -> pt.perModelClouds
            WeatherVariable.SOLAR_RADIATION -> pt.perModelSolar
            WeatherVariable.FREEZING_LEVEL -> pt.perModelFreezingLvl
        }

        fun extractConsensus(pt: HourlyConsensusPoint): Double? = when (variable) {
            WeatherVariable.TEMPERATURE -> pt.tempC
            WeatherVariable.PRECIPITATION -> pt.precipConditionalMm
            WeatherVariable.WIND_SPEED -> pt.windSpeedKmh
            WeatherVariable.WIND_GUSTS -> pt.windGustMedianKmh
            WeatherVariable.DEW_POINT -> pt.dewPointC
            WeatherVariable.CLOUD_COVER -> pt.cloudCoverPct
            WeatherVariable.SOLAR_RADIATION -> pt.solarRadiationWm2
            WeatherVariable.FREEZING_LEVEL -> pt.freezingLevelM
        }

        fun extractGoogle(pt: com.millibar.app.domain.model.RawHourlyPoint): Double? = when (variable) {
            WeatherVariable.TEMPERATURE -> pt.temperature2m
            WeatherVariable.PRECIPITATION -> pt.precipitationMm
            WeatherVariable.WIND_SPEED -> pt.windSpeed10mKmh
            WeatherVariable.WIND_GUSTS -> pt.windGusts10mKmh
            WeatherVariable.DEW_POINT -> pt.dewPoint2m
            WeatherVariable.CLOUD_COVER -> pt.cloudCoverPct
            WeatherVariable.SOLAR_RADIATION -> pt.solarRadiationWm2
            WeatherVariable.FREEZING_LEVEL -> pt.freezingLevelM
        }

        val googleByHour = if (showGoogleBenchmark && googleBenchmark != null) {
            googleBenchmark.hourlyPoints.associateBy { it.epochHour }
        } else {
            emptyMap()
        }

        val consensusArr = DoubleArray(slice.size) { Double.NaN }
        val googleArr = DoubleArray(slice.size) { Double.NaN }
        val modelsSet = LinkedHashSet<ModelId>()
        var minSeen = Double.POSITIVE_INFINITY
        var maxSeen = Double.NEGATIVE_INFINITY
        var hasGoogleData = false

        slice.forEachIndexed { i, pt ->
            extractConsensus(pt)?.let { c ->
                consensusArr[i] = c
                if (c < minSeen) minSeen = c
                if (c > maxSeen) maxSeen = c
            }
            googleByHour[pt.epochHour]?.let(::extractGoogle)?.let { g ->
                googleArr[i] = g
                hasGoogleData = true
                if (g < minSeen) minSeen = g
                if (g > maxSeen) maxSeen = g
            }
            rawMap(pt).forEach { (m, v) ->
                if (m !in hiddenModels) {
                    modelsSet += m
                    if (v < minSeen) minSeen = v
                    if (v > maxSeen) maxSeen = v
                }
            }
        }

        if (!minSeen.isFinite()) return@remember null

        val seriesByModel = modelsSet.map { m ->
            m to DoubleArray(slice.size) { idx -> rawMap(slice[idx])[m] ?: Double.NaN }
        }

        val minVal = if (variable == WeatherVariable.PRECIPITATION ||
            variable == WeatherVariable.WIND_SPEED ||
            variable == WeatherVariable.WIND_GUSTS ||
            variable == WeatherVariable.CLOUD_COVER ||
            variable == WeatherVariable.SOLAR_RADIATION
        ) 0.0 else minSeen - 1.5

        val maxVal = when (variable) {
            WeatherVariable.CLOUD_COVER -> 100.0
            WeatherVariable.PRECIPITATION -> max(2.5, maxSeen * 1.15)
            else -> maxSeen + max(1.5, (maxSeen - minVal) * 0.08)
        }
        val span = (maxVal - minVal).coerceAtLeast(1.0)
        val rangeLabel = "$rangeWord: ${"%.1f".format(minVal)} – ${"%.1f".format(maxVal)} ${variable.unit}"
        val axisLabels = listOf(0, 24, 48, slice.lastIndex)
            .filter { it < slice.size }
            .distinct()
            .map { formatLocalDayHour(slice[it].epochHour) }

        SpaghettiPrecomputed(
            minVal = minVal,
            span = span,
            consensusArr = consensusArr,
            googleArr = if (hasGoogleData) googleArr else null,
            seriesByModel = seriesByModel,
            rangeLabel = rangeLabel,
            axisLabels = axisLabels,
        )
    } ?: return

    val gridColor = MaterialTheme.colorScheme.outline.copy(alpha = 0.35f)
    val consensusColor = MaterialTheme.colorScheme.onSurface
    val googleColor = Color(ModelId.GOOGLE_WEATHER.colorHex)
    val crosshairColor = MaterialTheme.colorScheme.primary
    val activeDayHour = formatLocalDayHour(slice[clampedIdx].epochHour)

    Column(modifier = modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(bottom = 4.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Text(
                text = precomputed.rangeLabel,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Text(
                text = tr(
                    "Drag chart to scrub ($activeDayHour)",
                    "Ziehen zum Ablesen ($activeDayHour)",
                    "Trascina per esplorare ($activeDayHour)",
                ),
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.primary,
            )
        }

        Spacer(
            modifier = Modifier
                .fillMaxWidth()
                .height(210.dp)
                .pointerInput(slice.size) {
                    detectTapGestures { offset ->
                        val idx = ((offset.x / size.width) * (slice.size - 1)).roundToInt()
                            .coerceIn(0, slice.lastIndex)
                        onSelectIndex(idx)
                    }
                }
                .pointerInput(slice.size) {
                    detectHorizontalDragGestures { change, _ ->
                        change.consume()
                        val idx = ((change.position.x / size.width) * (slice.size - 1)).roundToInt()
                            .coerceIn(0, slice.lastIndex)
                        onSelectIndex(idx)
                    }
                }
                .drawWithCache {
                    val w = size.width
                    val h = size.height
                    val stepX = w / (slice.size - 1).toFloat()

                    fun yFor(v: Double): Float {
                        val norm = ((v - precomputed.minVal) / precomputed.span).toFloat().coerceIn(0f, 1f)
                        return h - 10f - norm * (h - 20f)
                    }

                    fun buildPath(arr: DoubleArray): Path = Path().apply {
                        var started = false
                        for (idx in arr.indices) {
                            val v = arr[idx]
                            if (!v.isNaN()) {
                                val x = idx * stepX
                                val y = yFor(v)
                                if (!started) {
                                    moveTo(x, y)
                                    started = true
                                } else {
                                    lineTo(x, y)
                                }
                            } else {
                                started = false
                            }
                        }
                    }

                    val modelPaths = precomputed.seriesByModel.map { (model, arr) ->
                        Color(model.colorHex).copy(alpha = 0.85f) to buildPath(arr)
                    }
                    val consPath = buildPath(precomputed.consensusArr)
                    val googlePath = precomputed.googleArr?.let(::buildPath)

                    val modelStroke = Stroke(width = 3.2f, cap = StrokeCap.Round, join = StrokeJoin.Round)
                    val googleStroke = Stroke(
                        width = 4.6f,
                        cap = StrokeCap.Round,
                        join = StrokeJoin.Round,
                        pathEffect = prev24DashEffect,
                    )
                    val consStroke = Stroke(
                        width = 5.5f,
                        cap = StrokeCap.Round,
                        join = StrokeJoin.Round,
                        pathEffect = consensusDashEffect,
                    )

                    onDrawBehind {
                        for (g in 0..3) {
                            val y = 10f + (h - 20f) * (g / 3f)
                            drawLine(gridColor, Offset(0f, y), Offset(w, y), strokeWidth = 1f)
                        }
                        for ((col, path) in modelPaths) {
                            drawPath(path = path, color = col, style = modelStroke)
                        }
                        if (googlePath != null) {
                            drawPath(path = googlePath, color = googleColor, style = googleStroke)
                        }
                        drawPath(path = consPath, color = consensusColor, style = consStroke)

                        val cx = clampedIdx * stepX
                        drawLine(
                            color = crosshairColor.copy(alpha = 0.7f),
                            start = Offset(cx, 0f),
                            end = Offset(cx, h),
                            strokeWidth = 2.5f,
                        )
                        val activeVal = precomputed.consensusArr[clampedIdx]
                        if (!activeVal.isNaN()) {
                            drawCircle(color = crosshairColor, radius = 7f, center = Offset(cx, yFor(activeVal)))
                        }
                        val gVal = precomputed.googleArr?.getOrNull(clampedIdx)
                        if (gVal != null && !gVal.isNaN()) {
                            drawCircle(color = googleColor, radius = 6f, center = Offset(cx, yFor(gVal)))
                        }
                    }
                },
        )

        Row(
            modifier = Modifier.fillMaxWidth().padding(top = 4.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            precomputed.axisLabels.forEach { lbl ->
                Text(text = lbl, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    }
}

private class SpaghettiPrecomputed(
    val minVal: Double,
    val span: Double,
    val consensusArr: DoubleArray,
    val googleArr: DoubleArray?,
    val seriesByModel: List<Pair<ModelId, DoubleArray>>,
    val rangeLabel: String,
    val axisLabels: List<String>,
)

/**
 * 24-Hour Total Solar Radiation (W/m²) & UV Index curve cached via drawWithCache.
 */
@Composable
fun RadiationAndUvChart(
    hourlyTotalWm2: List<Pair<Long, Double>>,
    hourlyUv: List<Triple<Long, Double, Double>>,
    modifier: Modifier = Modifier,
) {
    if (hourlyTotalWm2.size < 2) return
    val solarColor = Color(0xFFF59E0B)
    val solarFill = solarColor.copy(alpha = 0.20f)
    val uvColor = SkyAccent
    val gridColor = MaterialTheme.colorScheme.outline.copy(alpha = 0.30f)
    val textColor = MaterialTheme.colorScheme.onSurfaceVariant

    val radData = remember(hourlyTotalWm2, hourlyUv) {
        val maxRad = max(250.0, hourlyTotalWm2.maxOf { it.second })
        val uvByHour = hourlyUv.associate { it.first to it.second }
        val maxUv = max(4.0, (hourlyUv.maxOfOrNull { max(it.second, it.third) } ?: 4.0))
        val axis = listOf(0, 6, 12, 18, hourlyTotalWm2.lastIndex)
            .filter { it < hourlyTotalWm2.size }
            .distinct()
            .map { formatLocalHour(hourlyTotalWm2[it].first) }
        RadPrecomputed(maxRad, uvByHour, maxUv, axis)
    }

    Column(modifier = modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(bottom = 4.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Text(
                text = tr("Next 24h Forecast · Solar (W/m²)", "Nächste 24h · Strahlung (W/m²)", "Prossime 24h · Solare (W/m²)"),
                style = MaterialTheme.typography.labelSmall,
                color = solarColor,
            )
            Text(
                text = tr("Blue = UV Index", "Blau = UV-Index", "Blu = Indice UV"),
                style = MaterialTheme.typography.labelSmall,
                color = uvColor,
            )
        }

        Spacer(
            modifier = Modifier
                .fillMaxWidth()
                .height(125.dp)
                .drawWithCache {
                    val w = size.width
                    val h = size.height
                    val stepX = w / (hourlyTotalWm2.size - 1).toFloat()

                    fun radY(v: Double): Float {
                        val norm = (v / radData.maxRad).toFloat().coerceIn(0f, 1f)
                        return h - 8f - norm * (h - 16f)
                    }

                    fun uvY(v: Double): Float {
                        val norm = (v / radData.maxUv).toFloat().coerceIn(0f, 1f)
                        return h - 8f - norm * (h - 16f)
                    }

                    val fillPath = Path().apply {
                        moveTo(0f, h - 8f)
                        hourlyTotalWm2.forEachIndexed { idx, (_, rad) -> lineTo(idx * stepX, radY(rad)) }
                        lineTo((hourlyTotalWm2.size - 1) * stepX, h - 8f)
                        close()
                    }
                    val radStroke = Path().apply {
                        moveTo(0f, radY(hourlyTotalWm2.first().second))
                        for (i in 1 until hourlyTotalWm2.size) lineTo(i * stepX, radY(hourlyTotalWm2[i].second))
                    }
                    val uvPath = if (radData.uvByHour.isNotEmpty()) {
                        Path().apply {
                            var started = false
                            hourlyTotalWm2.forEachIndexed { idx, (epoch, _) ->
                                val uv = radData.uvByHour[epoch]
                                if (uv != null) {
                                    val x = idx * stepX
                                    val y = uvY(uv)
                                    if (!started) {
                                        moveTo(x, y)
                                        started = true
                                    } else {
                                        lineTo(x, y)
                                    }
                                }
                            }
                        }
                    } else null

                    val rStyle = Stroke(width = 4.5f, cap = StrokeCap.Round, join = StrokeJoin.Round)
                    val uStyle = Stroke(width = 3.5f, cap = StrokeCap.Round, join = StrokeJoin.Round)

                    onDrawBehind {
                        for (g in 0..2) {
                            val y = 8f + (h - 16f) * (g / 2f)
                            drawLine(gridColor, Offset(0f, y), Offset(w, y), strokeWidth = 1f)
                        }
                        drawPath(fillPath, color = solarFill)
                        drawPath(radStroke, color = solarColor, style = rStyle)
                        if (uvPath != null) drawPath(uvPath, color = uvColor, style = uStyle)
                    }
                },
        )

        Row(
            modifier = Modifier.fillMaxWidth().padding(top = 4.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            radData.axisLabels.forEach { lbl ->
                Text(text = lbl, style = MaterialTheme.typography.labelSmall, color = textColor)
            }
        }
    }
}

private class RadPrecomputed(
    val maxRad: Double,
    val uvByHour: Map<Long, Double>,
    val maxUv: Double,
    val axisLabels: List<String>,
)

enum class Past24hMetric(val unit: String) {
    TEMP("°C"),
    RAIN("mm/h"),
    HUMIDITY("%"),
    SOLAR("W/m²"),
    WIND_GUSTS("km/h");

    val label: String
        get() = when (this) {
            TEMP -> tr("Temp", "Temp.", "Temp.")
            RAIN -> tr("Rain", "Regen", "Pioggia")
            HUMIDITY -> tr("Humidity", "Feuchte", "Umidità")
            SOLAR -> tr("Solar", "Strahlung", "Solare")
            WIND_GUSTS -> tr("Wind & Gusts", "Wind & Böen", "Vento e raffiche")
        }
}

/**
 * Interactive Past 24-Hour Historical Telemetry Chart for the Now tab.
 * Supports tap/horizontal-drag scrubbing at 90Hz with zero per-frame allocations (drawWithCache):
 * - Rain: hourly bar chart
 * - Wind & Gusts: dual-series (solid wind + dashed gust)
 * - Temp / Humidity / Solar: smooth curve with area fill
 */
@Composable
fun Past24hHistoryChart(
    points: List<com.millibar.app.domain.model.Past24hHourlyPoint>,
    metric: Past24hMetric,
    modifier: Modifier = Modifier,
) {
    if (points.size < 2) return
    // Opens on the newest hour that has a value: a station that reports late ends before "Now".
    var selectedIdx by remember(points, metric) {
        mutableIntStateOf(
            points.indexOfLast {
                when (metric) {
                    Past24hMetric.TEMP -> it.tempC
                    Past24hMetric.RAIN -> it.precipMm
                    Past24hMetric.HUMIDITY -> it.relativeHumidityPct
                    Past24hMetric.SOLAR -> it.solarRadiationWm2
                    Past24hMetric.WIND_GUSTS -> it.windSpeedKmh ?: it.windGustKmh
                } != null
            }.takeIf { it >= 0 } ?: points.lastIndex,
        )
    }
    val clampedIdx = selectedIdx.coerceIn(0, points.lastIndex)
    val nowLabel = tr("Now", "Jetzt", "Ora")

    val pre = remember(points, metric, nowLabel) {
        val n = points.size
        val primary = DoubleArray(n) { Double.NaN }
        val secondary = DoubleArray(n) { Double.NaN }
        var minSeen = Double.POSITIVE_INFINITY
        var maxSeen = Double.NEGATIVE_INFINITY

        for (i in 0 until n) {
            val pt = points[i]
            val p1 = when (metric) {
                Past24hMetric.TEMP -> pt.tempC
                Past24hMetric.RAIN -> pt.precipMm
                Past24hMetric.HUMIDITY -> pt.relativeHumidityPct
                Past24hMetric.SOLAR -> pt.solarRadiationWm2
                Past24hMetric.WIND_GUSTS -> pt.windSpeedKmh
            }
            val p2 = if (metric == Past24hMetric.WIND_GUSTS) pt.windGustKmh else null
            if (p1 != null) {
                primary[i] = p1
                if (p1 < minSeen) minSeen = p1
                if (p1 > maxSeen) maxSeen = p1
            }
            if (p2 != null) {
                secondary[i] = p2
                if (p2 < minSeen) minSeen = p2
                if (p2 > maxSeen) maxSeen = p2
            }
        }

        if (!minSeen.isFinite()) return@remember null

        val minVal = when (metric) {
            Past24hMetric.TEMP -> minSeen - 1.2
            Past24hMetric.HUMIDITY -> 0.0
            Past24hMetric.RAIN, Past24hMetric.SOLAR, Past24hMetric.WIND_GUSTS -> 0.0
        }
        val maxVal = when (metric) {
            Past24hMetric.TEMP -> maxSeen + 1.2
            Past24hMetric.HUMIDITY -> 100.0
            Past24hMetric.RAIN -> max(2.0, maxSeen * 1.20)
            Past24hMetric.SOLAR -> max(200.0, maxSeen * 1.12)
            Past24hMetric.WIND_GUSTS -> max(25.0, maxSeen * 1.15)
        }
        val span = (maxVal - minVal).coerceAtLeast(1.0)
        val axisLabels = listOf(0, n / 4, n / 2, (n * 3) / 4, n - 1)
            .filter { it in 0 until n }
            .distinct()
            .map { idx ->
                if (idx == n - 1) nowLabel else formatLocalHour(points[idx].epochHour)
            }
        Past24hPrecomputed(primary, secondary, minVal, maxVal, span, axisLabels)
    }

    if (pre == null) {
        Text(
            text = tr(
                "No past 24h ${metric.label.lowercase()} data available for this location.",
                "Keine 24h-${metric.label}-Daten für diesen Ort verfügbar.",
                "Nessun dato ultime 24h (${metric.label.lowercase()}) disponibile per questa località.",
            ),
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        return
    }

    val primaryColor = when (metric) {
        Past24hMetric.TEMP -> Color(0xFFFB7185)
        Past24hMetric.RAIN -> SkyAccent
        Past24hMetric.HUMIDITY -> EmeraldOk
        Past24hMetric.SOLAR -> AmberWarm
        Past24hMetric.WIND_GUSTS -> SkyAccent
    }
    val gustColor = AmberWarm
    val gridColor = MaterialTheme.colorScheme.outline.copy(alpha = 0.28f)
    val crosshairColor = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.55f)
    val textColor = MaterialTheme.colorScheme.onSurfaceVariant

    val activePt = points[clampedIdx]
    val p1Val = pre.primary[clampedIdx]
    val p2Val = pre.secondary[clampedIdx]
    val windWord = tr("Wind", "Wind", "Vento")
    val gustWord = tr("Gust", "Böen", "Raffica")
    val activeReadout = buildString {
        append(if (clampedIdx == points.lastIndex) nowLabel else formatLocalHour(activePt.epochHour))
        append(" · ")
        when (metric) {
            Past24hMetric.TEMP -> append(if (!p1Val.isNaN()) "${"%.1f".format(p1Val)}°C" else "—")
            Past24hMetric.RAIN -> append(if (!p1Val.isNaN()) "${"%.1f".format(p1Val)} mm" else "—")
            Past24hMetric.HUMIDITY -> append(if (!p1Val.isNaN()) "${p1Val.roundToInt()}%" else "—")
            Past24hMetric.SOLAR -> append(if (!p1Val.isNaN()) "${p1Val.roundToInt()} W/m²" else "—")
            Past24hMetric.WIND_GUSTS -> {
                append(if (!p1Val.isNaN()) "$windWord ${p1Val.roundToInt()}" else "$windWord —")
                if (!p2Val.isNaN()) append(" · $gustWord ${p2Val.roundToInt()}")
                append(" km/h")
            }
        }
    }

    Column(
        modifier = modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = activeReadout,
                style = MaterialTheme.typography.labelMedium,
                color = primaryColor,
                fontWeight = FontWeight.SemiBold,
            )
            Text(
                text = if (metric == Past24hMetric.WIND_GUSTS) {
                    tr("Solid = Wind · Dashed = Gust", "Durchgezogen = Wind · Gestrichelt = Böen", "Continua = Vento · Tratteggiata = Raffica")
                } else {
                    tr("Drag to inspect −24h → Now", "Ziehen für −24h → Jetzt", "Trascina per −24h → Ora")
                },
                style = MaterialTheme.typography.labelSmall,
                color = textColor,
            )
        }

        Spacer(
            modifier = Modifier
                .fillMaxWidth()
                .height(132.dp)
                .pointerInput(points.size, metric) {
                    detectTapGestures { offset ->
                        selectedIdx = ((offset.x / size.width) * (points.size - 1)).roundToInt()
                            .coerceIn(0, points.lastIndex)
                    }
                }
                .pointerInput(points.size, metric) {
                    detectHorizontalDragGestures { change, _ ->
                        change.consume()
                        selectedIdx = ((change.position.x / size.width) * (points.size - 1)).roundToInt()
                            .coerceIn(0, points.lastIndex)
                    }
                }
                .drawWithCache {
                    val w = size.width
                    val h = size.height
                    val n = pre.primary.size
                    val stepX = w / (n - 1).toFloat()
                    val padTop = 10f
                    val padBot = 10f
                    val usableH = h - padTop - padBot

                    fun yFor(v: Double): Float {
                        val norm = ((v - pre.minVal) / pre.span).toFloat().coerceIn(0f, 1f)
                        return h - padBot - norm * usableH
                    }

                    val linePath = if (metric != Past24hMetric.RAIN) {
                        Path().apply {
                            var started = false
                            for (i in 0 until n) {
                                val v = pre.primary[i]
                                if (!v.isNaN()) {
                                    val x = i * stepX
                                    val y = yFor(v)
                                    if (!started) {
                                        moveTo(x, y)
                                        started = true
                                    } else {
                                        lineTo(x, y)
                                    }
                                } else {
                                    started = false
                                }
                            }
                        }
                    } else null

                    val fillPath = if (metric != Past24hMetric.RAIN && metric != Past24hMetric.WIND_GUSTS) {
                        Path().apply {
                            var firstX = -1f
                            var lastX = -1f
                            for (i in 0 until n) {
                                val v = pre.primary[i]
                                if (!v.isNaN()) {
                                    val x = i * stepX
                                    val y = yFor(v)
                                    if (firstX < 0f) {
                                        firstX = x
                                        moveTo(x, h - padBot)
                                        lineTo(x, y)
                                    } else {
                                        lineTo(x, y)
                                    }
                                    lastX = x
                                }
                            }
                            if (firstX >= 0f && lastX >= firstX) {
                                lineTo(lastX, h - padBot)
                                close()
                            }
                        }
                    } else null

                    val gustPath = if (metric == Past24hMetric.WIND_GUSTS) {
                        Path().apply {
                            var started = false
                            for (i in 0 until n) {
                                val v = pre.secondary[i]
                                if (!v.isNaN()) {
                                    val x = i * stepX
                                    val y = yFor(v)
                                    if (!started) {
                                        moveTo(x, y)
                                        started = true
                                    } else {
                                        lineTo(x, y)
                                    }
                                } else {
                                    started = false
                                }
                            }
                        }
                    } else null

                    val lineStroke = Stroke(width = 4.5f, cap = StrokeCap.Round, join = StrokeJoin.Round)
                    val gustStroke = Stroke(
                        width = 3.5f,
                        cap = StrokeCap.Round,
                        join = StrokeJoin.Round,
                        pathEffect = prev24DashEffect,
                    )
                    val barW = (stepX * 0.68f).coerceIn(4f, 18f)
                    val barCorner = CornerRadius(4f, 4f)
                    val fillTint = primaryColor.copy(alpha = 0.18f)

                    onDrawBehind {
                        for (g in 0..2) {
                            val y = padTop + usableH * (g / 2f)
                            drawLine(gridColor, Offset(0f, y), Offset(w, y), strokeWidth = 1f)
                        }

                        if (metric == Past24hMetric.RAIN) {
                            for (i in 0 until n) {
                                val v = pre.primary[i]
                                if (!v.isNaN() && v >= 0.05) {
                                    val bh = ((v / pre.span).toFloat().coerceIn(0.08f, 1f)) * usableH
                                    val x = (i * stepX - barW / 2f).coerceIn(0f, w - barW)
                                    drawRoundRect(
                                        color = if (i == clampedIdx) primaryColor else primaryColor.copy(alpha = 0.72f),
                                        topLeft = Offset(x, h - padBot - bh),
                                        size = Size(barW, bh),
                                        cornerRadius = barCorner,
                                    )
                                }
                            }
                        } else {
                            if (fillPath != null) drawPath(fillPath, color = fillTint)
                            if (gustPath != null) drawPath(gustPath, color = gustColor, style = gustStroke)
                            if (linePath != null) drawPath(linePath, color = primaryColor, style = lineStroke)
                        }

                        // Scrubbing crosshair & dot
                        val cx = clampedIdx * stepX
                        drawLine(
                            color = crosshairColor,
                            start = Offset(cx, 0f),
                            end = Offset(cx, h),
                            strokeWidth = 2f,
                        )
                        val v1 = pre.primary[clampedIdx]
                        if (!v1.isNaN()) {
                            drawCircle(color = primaryColor, radius = 6.5f, center = Offset(cx, yFor(v1)))
                        }
                        val v2 = pre.secondary[clampedIdx]
                        if (metric == Past24hMetric.WIND_GUSTS && !v2.isNaN()) {
                            drawCircle(color = gustColor, radius = 5.5f, center = Offset(cx, yFor(v2)))
                        }
                    }
                },
        )

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            pre.axisLabels.forEach { lbl ->
                Text(text = lbl, style = MaterialTheme.typography.labelSmall, color = textColor)
            }
        }
    }
}

private class Past24hPrecomputed(
    val primary: DoubleArray,
    val secondary: DoubleArray,
    val minVal: Double,
    val maxVal: Double,
    val span: Double,
    val axisLabels: List<String>,
)
