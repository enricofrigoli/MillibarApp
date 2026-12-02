package com.millibar.app.ui.screens

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowForward
import androidx.compose.material.icons.automirrored.rounded.TrendingDown
import androidx.compose.material.icons.automirrored.rounded.TrendingUp
import androidx.compose.material.icons.rounded.Sensors
import androidx.compose.material.icons.rounded.Warning
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.millibar.app.domain.i18n.tr
import com.millibar.app.domain.model.DailyConsensusPoint
import com.millibar.app.domain.model.ForecastTrendDirection
import com.millibar.app.domain.model.ForecastTrendSummary
import com.millibar.app.domain.model.FusedForecastBundle
import com.millibar.app.domain.model.HourlyConsensusPoint
import com.millibar.app.domain.model.WeatherAlert
import com.millibar.app.ui.components.ConditionIcon
import com.millibar.app.ui.components.ConfidencePill
import com.millibar.app.ui.components.DwdRadarNowcastBar
import com.millibar.app.ui.components.EverydayConfidenceChart
import com.millibar.app.ui.components.HyperShortNowcastChart
import com.millibar.app.ui.components.MetricHelpButton
import com.millibar.app.ui.components.MetricHelpCatalog
import com.millibar.app.ui.components.MetricHelpTopic
import com.millibar.app.ui.components.RainbowNowcastBar
import com.millibar.app.ui.components.formatLocalDayShort
import com.millibar.app.ui.components.formatLocalHour
import com.millibar.app.ui.theme.AmberWarm
import com.millibar.app.ui.theme.CoralWarn
import com.millibar.app.ui.theme.EmeraldOk
import com.millibar.app.ui.theme.SkyAccent
import java.time.Instant
import java.time.ZoneId
import kotlin.math.abs
import kotlin.math.roundToInt

@Composable
fun EverydayGlanceScreen(
    bundle: FusedForecastBundle,
    onOpenNow: () -> Unit,
    onInspectModels: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val nowPoint = bundle.hourly.firstOrNull() ?: return
    val todayIso = remember(bundle.fetchedAtEpochSec, bundle.timezoneId) {
        val zone = runCatching { ZoneId.of(bundle.timezoneId) }.getOrDefault(ZoneId.systemDefault())
        Instant.ofEpochSecond(bundle.fetchedAtEpochSec).atZone(zone).toLocalDate().toString()
    }
    val todayDaily = remember(bundle.daily, todayIso) {
        bundle.daily.firstOrNull { it.dateIso == todayIso } ?: bundle.daily.firstOrNull()
    }
    val next24 = remember(bundle.hourly) { bundle.hourly.take(24) }
    val activeHyperShort = remember(bundle.hyperShortNowcast) {
        bundle.hyperShortNowcast?.takeIf { it.hasActivePrecip || it.maxGust6hKmh >= 45.0 }
    }
    var showRawRadarDetail by remember(bundle.location.id) { mutableStateOf(false) }

    LazyColumn(
        modifier = modifier.fillMaxSize(),
        contentPadding = PaddingValues(horizontal = 16.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        // 1. Hero Glance Card
        item(key = "hero") {
            HeroSummaryCard(
                bundle = bundle,
                nowPoint = nowPoint,
                todayDaily = todayDaily,
                onOpenNow = onOpenNow,
                onInspectModels = onInspectModels,
            )
        }

        // 2. Official Alerts (DWD / MeteoAlarm)
        if (bundle.alerts.isNotEmpty()) {
            item(key = "alerts") {
                AlertsBannerCard(alerts = bundle.alerts)
            }
        }

        // 3. Run-to-Run Forecast Evolution Banner (shown when forecast shifted vs yesterday's run)
        bundle.forecastTrend?.takeIf { it.direction != ForecastTrendDirection.STABLE }?.let { trend ->
            item(key = "trend_banner") {
                ForecastShiftBanner(trend = trend, onInspectModels = onInspectModels)
            }
        }

        // 4. Contextual Hyper-Short 6h Nowcast Curve (promoted when precip or strong gusts expected in next 6h)
        activeHyperShort?.let { hs ->
            item(key = "hyper_short") {
                val hasRawSubRadar = bundle.radarNowcast.isNotEmpty() || bundle.rainbowNowcast != null
                SurfaceCard(
                    title = tr("Next 6 Hours (15-Min Nowcast)", "Nächste 6 Stunden (15-Min-Nowcast)", "Prossime 6 ore (Nowcast 15 min)"),
                    helpTopic = MetricHelpCatalog.HYPER_SHORT_NOWCAST,
                    actionLabel = tr("Live Radar →", "Live-Radar →", "Radar live →"),
                    onAction = onOpenNow,
                ) {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text(
                            text = hs.headline,
                            style = MaterialTheme.typography.bodyMedium,
                            color = SkyAccent,
                            fontWeight = FontWeight.Medium,
                        )
                        HyperShortNowcastChart(nowcast = hs)
                        if (hasRawSubRadar) {
                            TextButton(
                                onClick = { showRawRadarDetail = !showRawRadarDetail },
                                contentPadding = PaddingValues(horizontal = 4.dp, vertical = 0.dp),
                            ) {
                                Text(
                                    text = if (showRawRadarDetail) {
                                        tr("Hide 1–5 min point radar bars", "1–5-Min-Punktradar ausblenden", "Nascondi barre radar 1–5 min")
                                    } else {
                                        tr("Show 1–5 min point radar bars", "1–5-Min-Punktradar anzeigen", "Mostra barre radar 1–5 min")
                                    },
                                    style = MaterialTheme.typography.labelSmall,
                                )
                            }
                            AnimatedVisibility(visible = showRawRadarDetail) {
                                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                                    if (bundle.radarNowcast.isNotEmpty()) {
                                        DwdRadarNowcastBar(frames = bundle.radarNowcast)
                                    }
                                    bundle.rainbowNowcast?.let { rb ->
                                        RainbowNowcastBar(summary = rb)
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }

        // 5a. DWD 1 km Point Radar Forecast (shown standalone when hyper-short card is not active)
        if (activeHyperShort == null && bundle.radarNowcast.isNotEmpty()) {
            item(key = "dwd_point_radar") {
                SurfaceCard(
                    title = tr("DWD 1 km Point Radar (5-Min Nowcast)", "DWD 1-km-Punktradar (5-Min-Nowcast)", "Radar puntuale DWD 1 km (Nowcast 5 min)"),
                    helpTopic = MetricHelpCatalog.DWD_POINT_RADAR,
                    actionLabel = tr("Radar Map →", "Radarkarte →", "Mappa radar →"),
                    onAction = onOpenNow,
                ) {
                    DwdRadarNowcastBar(frames = bundle.radarNowcast)
                }
            }
        }

        // 5b. Optional BYOK Rainbow.ai 1 km AI Precipitation Nowcast (shown standalone when hyper-short card is not active)
        if (activeHyperShort == null && bundle.rainbowNowcast != null) {
            item(key = "rainbow_nowcast") {
                SurfaceCard(
                    title = tr("Rainbow.ai 1 km AI Radar (0–4h)", "Rainbow.ai 1-km-KI-Radar (0–4h)", "Rainbow.ai Radar IA 1 km (0–4h)"),
                    helpTopic = MetricHelpCatalog.RAINBOW_NOWCAST,
                    actionLabel = tr("Radar Map →", "Radarkarte →", "Mappa radar →"),
                    onAction = onOpenNow,
                ) {
                    RainbowNowcastBar(summary = bundle.rainbowNowcast)
                }
            }
        }

        // 5. Hourly Glance Strip
        item(key = "hourly_strip") {
            SurfaceCard(title = tr("Next 24 Hours", "Nächste 24 Stunden", "Prossime 24 ore")) {
                LazyRow(
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    items(next24, key = { it.epochHour }) { pt ->
                        HourlyPillItem(pt)
                    }
                }
            }
        }

        // 6. 36-Hour Confidence Chart
        item(key = "confidence_chart") {
            SurfaceCard(
                title = tr("36-Hour Temperature & Rain Trend", "36-Stunden-Temperatur- & Regentrend", "Tendenza temperatura e pioggia 36 ore"),
                helpTopic = MetricHelpCatalog.CONFIDENCE_AND_SPREAD,
                actionLabel = tr("Compare models", "Modelle vergleichen", "Confronta modelli"),
                onAction = onInspectModels,
            ) {
                EverydayConfidenceChart(hourly = bundle.hourly)
            }
        }

        // 7. 10-Day Outlook (with snowfall + dProg/dt shift indicators)
        if (bundle.daily.isNotEmpty()) {
            item(key = "daily_outlook") {
                val (weekMin, weekMax) = remember(bundle.daily) {
                    bundle.daily.minOf { it.tempMinC } to bundle.daily.maxOf { it.tempMaxC }
                }
                SurfaceCard(
                    title = tr(
                        "${bundle.daily.size}-Day Outlook",
                        "${bundle.daily.size}-Tage-Trend",
                        "Previsioni a ${bundle.daily.size} giorni",
                    ),
                ) {
                    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        bundle.daily.forEachIndexed { idx, day ->
                            DailyOutlookRow(
                                day = day,
                                isToday = day.dateIso == todayIso,
                                weekMin = weekMin,
                                weekMax = weekMax,
                            )
                            if (idx < bundle.daily.lastIndex) {
                                HorizontalDivider(color = MaterialTheme.colorScheme.outline.copy(alpha = 0.25f))
                            }
                        }
                    }
                }
            }
        }

        item(key = "bottom_spacer") { Spacer(Modifier.height(16.dp)) }
    }
}

@Composable
private fun HeroSummaryCard(
    bundle: FusedForecastBundle,
    nowPoint: HourlyConsensusPoint,
    todayDaily: DailyConsensusPoint?,
    onOpenNow: () -> Unit,
    onInspectModels: () -> Unit,
) {
    Card(
        shape = RoundedCornerShape(24.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(modifier = Modifier.padding(20.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.Top,
            ) {
                Column {
                    Text(
                        text = "${nowPoint.tempC.roundToInt()}°",
                        style = MaterialTheme.typography.displayLarge,
                        color = MaterialTheme.colorScheme.onSurface,
                    )
                    Text(
                        text = nowPoint.condition.label +
                            if (nowPoint.cloudBimodalFogRisk) {
                                tr(" · Fog/stratus uncertain", " · Nebel/Hochnebel unsicher", " · Nebbia/strati incerti")
                            } else {
                                ""
                            },
                        style = MaterialTheme.typography.titleMedium,
                        color = MaterialTheme.colorScheme.onSurface,
                    )
                    Spacer(Modifier.height(2.dp))
                    Text(
                        text = buildString {
                            append(
                                tr(
                                    "Feels ${nowPoint.apparentTempC.roundToInt()}°",
                                    "Gefühlt ${nowPoint.apparentTempC.roundToInt()}°",
                                    "Percepita ${nowPoint.apparentTempC.roundToInt()}°",
                                ),
                            )
                            if (todayDaily != null) {
                                append(
                                    tr(
                                        "  ·  H ${todayDaily.tempMaxC.roundToInt()}°  L ${todayDaily.tempMinC.roundToInt()}°",
                                        "  ·  H ${todayDaily.tempMaxC.roundToInt()}°  T ${todayDaily.tempMinC.roundToInt()}°",
                                        "  ·  Max ${todayDaily.tempMaxC.roundToInt()}°  Min ${todayDaily.tempMinC.roundToInt()}°",
                                    ),
                                )
                            }
                        },
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                ConditionIcon(condition = nowPoint.condition, size = 56.dp)
            }

            Spacer(Modifier.height(14.dp))

            // Nearest station's reading (within 20 km and 250 m of height, StationConstants.standsForPlace; tappable to open Now). Shown for reference only: the forecast is
            // corrected from at least five stations together (CurrentAdjustment), never from this one alone.
            bundle.currentObservation?.let { obs ->
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    modifier = Modifier
                        .padding(bottom = 10.dp)
                        .clickable(onClick = onOpenNow),
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Sensors,
                        contentDescription = null,
                        tint = EmeraldOk,
                        modifier = Modifier.size(14.dp),
                    )
                    val distStr = obs.stationDistanceKm?.let { " (${"%.1f".format(it)} km)" } ?: ""
                    Text(
                        text = tr(
                            "Station ${obs.stationName}$distStr · ${"%.1f".format(obs.temperatureC)}°C measured →",
                            "Station ${obs.stationName}$distStr · ${"%.1f".format(obs.temperatureC)}°C Messwert →",
                            "Stazione ${obs.stationName}$distStr · ${"%.1f".format(obs.temperatureC)}°C misurati →",
                        ),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                ConfidencePill(
                    confidenceScore = nowPoint.confidenceScore,
                    agreeingModels = nowPoint.agreeingModels,
                    totalModels = nowPoint.totalModels,
                )
                TextButton(onClick = onInspectModels) {
                    Text(tr("Inspect models", "Modelle prüfen", "Esplora modelli"))
                    Spacer(Modifier.width(4.dp))
                    Icon(Icons.AutoMirrored.Rounded.ArrowForward, contentDescription = null, modifier = Modifier.size(16.dp))
                }
            }
        }
    }
}

@Composable
private fun ForecastShiftBanner(
    trend: ForecastTrendSummary,
    onInspectModels: () -> Unit,
) {
    val isUp = trend.direction == ForecastTrendDirection.WARMER || trend.direction == ForecastTrendDirection.WETTER
    val accent = when (trend.direction) {
        ForecastTrendDirection.WARMER -> AmberWarm
        ForecastTrendDirection.COOLER -> SkyAccent
        ForecastTrendDirection.WETTER -> SkyAccent
        ForecastTrendDirection.DRIER -> EmeraldOk
        ForecastTrendDirection.STABLE -> EmeraldOk
    }

    Surface(
        shape = RoundedCornerShape(18.dp),
        color = accent.copy(alpha = 0.14f),
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onInspectModels),
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 14.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Icon(
                imageVector = if (isUp) Icons.AutoMirrored.Rounded.TrendingUp else Icons.AutoMirrored.Rounded.TrendingDown,
                contentDescription = null,
                tint = accent,
                modifier = Modifier.size(22.dp),
            )
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = trend.headline,
                    style = MaterialTheme.typography.bodyMedium,
                    color = accent,
                    fontWeight = FontWeight.SemiBold,
                )
                Text(
                    text = tr(
                        "Tap to inspect 72h run-to-run evolution in Models →",
                        "Tippen für 72h-Laufvergleich unter Modelle →",
                        "Tocca per confrontare i run a 72h in Modelli →",
                    ),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            MetricHelpButton(topic = MetricHelpCatalog.DPROG_DT_TREND)
        }
    }
}

@Composable
private fun AlertsBannerCard(alerts: List<WeatherAlert>) {
    var expanded by remember { mutableStateOf(false) }
    val primary = alerts.first()
    val accent = if (primary.severity.contains("extreme", true) || primary.severity.contains("severe", true)) {
        CoralWarn
    } else {
        AmberWarm
    }

    Card(
        shape = RoundedCornerShape(18.dp),
        colors = CardDefaults.cardColors(containerColor = accent.copy(alpha = 0.14f)),
        modifier = Modifier
            .fillMaxWidth()
            .clickable { expanded = !expanded },
    ) {
        Column(modifier = Modifier.padding(14.dp)) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Icon(Icons.Rounded.Warning, contentDescription = null, tint = accent, modifier = Modifier.size(20.dp))
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = primary.event + if (alerts.size > 1) " (+${alerts.size - 1})" else "",
                        style = MaterialTheme.typography.titleMedium,
                        color = accent,
                    )
                    Text(
                        text = if (expanded) {
                            tr("${primary.source} · Tap to collapse", "${primary.source} · Tippen zum Einklappen", "${primary.source} · Tocca per chiudere")
                        } else {
                            tr("${primary.source} · Tap to read", "${primary.source} · Tippen zum Lesen", "${primary.source} · Tocca per leggere")
                        },
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
            AnimatedVisibility(visible = expanded) {
                Column(
                    modifier = Modifier.padding(top = 10.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    alerts.forEach { a ->
                        Text(
                            text = a.headline,
                            style = MaterialTheme.typography.labelMedium,
                            fontWeight = FontWeight.SemiBold,
                        )
                        if (a.description.isNotBlank()) {
                            Text(
                                text = a.description,
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun HourlyPillItem(pt: HourlyConsensusPoint) {
    Column(
        modifier = Modifier
            .clip(RoundedCornerShape(14.dp))
            .background(MaterialTheme.colorScheme.surface)
            .padding(horizontal = 12.dp, vertical = 10.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Text(
            text = formatLocalHour(pt.epochHour),
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        ConditionIcon(condition = pt.condition, size = 22.dp)
        Text(
            text = "${pt.tempC.roundToInt()}°",
            style = MaterialTheme.typography.titleMedium,
        )
        Text(
            text = if (pt.precipProbPct >= 15) "${pt.precipProbPct}%" else "—",
            style = MaterialTheme.typography.labelSmall,
            color = if (pt.precipProbPct >= 35) SkyAccent else MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

@Composable
private fun DailyOutlookRow(
    day: DailyConsensusPoint,
    isToday: Boolean,
    weekMin: Double,
    weekMax: Double,
) {
    val span = (weekMax - weekMin).coerceAtLeast(1.0)
    val startFrac = ((day.tempMinC - weekMin) / span).toFloat().coerceIn(0f, 1f)
    val endFrac = ((day.tempMaxC - weekMin) / span).toFloat().coerceIn(startFrac + 0.05f, 1f)

    val significantTempTrend = day.tempTrend24hDeltaC?.takeIf { abs(it) >= 1.2 }
    val significantRainTrend = day.precipTrend24hDeltaMm?.takeIf { abs(it) >= 3.0 }

    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text(
                text = if (isToday) tr("Today", "Heute", "Oggi") else formatLocalDayShort(day.dayEpochSec),
                style = MaterialTheme.typography.bodyMedium,
                fontWeight = if (isToday) FontWeight.SemiBold else FontWeight.Normal,
                modifier = Modifier.width(64.dp),
            )
            ConditionIcon(condition = day.condition, size = 22.dp)
            Text(
                text = if (day.precipProbMaxPct >= 20) "${day.precipProbMaxPct}%" else "",
                style = MaterialTheme.typography.labelSmall,
                color = SkyAccent,
                modifier = Modifier.width(34.dp),
            )
            Text(
                text = "${day.tempMinC.roundToInt()}°",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.width(30.dp),
            )
            Box(
                modifier = Modifier
                    .weight(1f)
                    .height(6.dp)
                    .clip(RoundedCornerShape(3.dp))
                    .background(MaterialTheme.colorScheme.outline.copy(alpha = 0.25f)),
            ) {
                Row(modifier = Modifier.fillMaxSize()) {
                    if (startFrac > 0f) Spacer(Modifier.weight(startFrac))
                    Box(
                        modifier = Modifier
                            .weight((endFrac - startFrac).coerceAtLeast(0.06f))
                            .height(6.dp)
                            .clip(RoundedCornerShape(3.dp))
                            .background(MaterialTheme.colorScheme.primary),
                    )
                    if (endFrac < 1f) Spacer(Modifier.weight((1f - endFrac).coerceAtLeast(0.001f)))
                }
            }
            Text(
                text = "${day.tempMaxC.roundToInt()}°",
                style = MaterialTheme.typography.bodyMedium,
                fontWeight = FontWeight.SemiBold,
                modifier = Modifier.width(30.dp),
            )
            if (day.highDisagreement) {
                Box(
                    modifier = Modifier
                        .size(8.dp)
                        .clip(CircleShape)
                        .background(AmberWarm),
                )
            } else {
                Spacer(Modifier.width(8.dp))
            }
        }

        val hasSubRow = day.disagreementNote != null ||
            day.sunshineHours != null ||
            day.precipExpectedSumMm >= 0.5 ||
            day.snowfallSumCm >= 0.5 ||
            significantTempTrend != null ||
            significantRainTrend != null

        if (hasSubRow) {
            Row(
                modifier = Modifier.fillMaxWidth().padding(start = 72.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                // Hours of sunshine, corrected for the models' known excess (domain/engine/Sunshine).
                day.sunshineHours?.let { h ->
                    Text(
                        text = if (h < 1.0) "☀ <1 h" else "☀ ${h.roundToInt()} h",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                if (day.snowfallSumCm >= 0.5) {
                    Text(
                        text = "❄ ${"%.0f".format(day.snowfallSumCm)} cm",
                        style = MaterialTheme.typography.labelSmall,
                        color = SkyAccent,
                    )
                } else if (day.precipExpectedSumMm >= 0.5) {
                    Text(
                        text = "${"%.1f".format(day.precipExpectedSumMm)} mm" +
                            if (day.precipPeakSumMm > day.precipExpectedSumMm + 1.5) {
                                tr(
                                    " (up to ${"%.0f".format(day.precipPeakSumMm)} mm)",
                                    " (bis ${"%.0f".format(day.precipPeakSumMm)} mm)",
                                    " (fino a ${"%.0f".format(day.precipPeakSumMm)} mm)",
                                )
                            } else {
                                ""
                            },
                        style = MaterialTheme.typography.labelSmall,
                        color = SkyAccent,
                    )
                }
                significantTempTrend?.let { dt ->
                    val arrow = if (dt > 0) "↑ +" else "↓ "
                    Text(
                        text = tr(
                            "${arrow}${"%.1f".format(dt)}° vs yday",
                            "${arrow}${"%.1f".format(dt)}° ggü. gestern",
                            "${arrow}${"%.1f".format(dt)}° vs ieri",
                        ),
                        style = MaterialTheme.typography.labelSmall,
                        color = if (dt > 0) AmberWarm else SkyAccent,
                    )
                } ?: significantRainTrend?.let { dr ->
                    val lbl = if (dr > 0) {
                        tr("+${"%.0f".format(dr)} mm wetter", "+${"%.0f".format(dr)} mm nasser", "+${"%.0f".format(dr)} mm più pioggia")
                    } else {
                        tr("${"%.0f".format(dr)} mm drier", "${"%.0f".format(dr)} mm trockener", "${"%.0f".format(dr)} mm più asciutto")
                    }
                    Text(
                        text = lbl,
                        style = MaterialTheme.typography.labelSmall,
                        color = if (dr > 0) SkyAccent else EmeraldOk,
                    )
                }
                day.disagreementNote?.let { note ->
                    Text(
                        text = "· $note",
                        style = MaterialTheme.typography.labelSmall,
                        color = AmberWarm,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        }
    }
}

@Composable
fun SurfaceCard(
    title: String,
    helpTopic: MetricHelpTopic? = null,
    actionLabel: String? = null,
    onAction: (() -> Unit)? = null,
    content: @Composable () -> Unit,
) {
    Card(
        shape = RoundedCornerShape(20.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(modifier = Modifier.padding(16.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth().padding(bottom = 10.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    modifier = Modifier.weight(1f),
                ) {
                    Text(
                        text = title,
                        style = MaterialTheme.typography.titleMedium,
                        color = MaterialTheme.colorScheme.onSurface,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f, fill = false),
                    )
                    if (helpTopic != null) {
                        MetricHelpButton(topic = helpTopic)
                    }
                }
                if (actionLabel != null && onAction != null) {
                    Spacer(Modifier.width(8.dp))
                    Text(
                        text = actionLabel,
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.clickable(onClick = onAction),
                    )
                }
            }
            content()
        }
    }
}
