package com.millibar.app.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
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
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.Key
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.millibar.app.domain.i18n.plural
import com.millibar.app.domain.i18n.tr
import com.millibar.app.domain.model.ForecastTrendDirection
import com.millibar.app.domain.model.ForecaBenchmark
import com.millibar.app.domain.model.FusedForecastBundle
import com.millibar.app.domain.model.GoogleBenchmarkSummary
import com.millibar.app.domain.model.HourlyConsensusPoint
import com.millibar.app.domain.model.ModelCalibrationSummary
import com.millibar.app.domain.model.ModelId
import com.millibar.app.domain.model.WeatherVariable
import com.millibar.app.ui.components.ForecastTrendComparisonChart
import com.millibar.app.ui.components.MetricHelpCatalog
import com.millibar.app.ui.components.PowerUserSpaghettiChart
import com.millibar.app.ui.components.formatLocalDayHour
import com.millibar.app.ui.components.formatLocalHour
import com.millibar.app.ui.theme.AmberWarm
import com.millibar.app.ui.theme.EmeraldOk
import com.millibar.app.ui.theme.SkyAccent
import kotlin.math.abs
import kotlin.math.roundToInt

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun PowerUserScreen(
    bundle: FusedForecastBundle,
    selectedVariable: WeatherVariable,
    hiddenModels: Set<ModelId>,
    showGoogleBenchmark: Boolean,
    applyCalibration: Boolean,
    pendingSnapshotsCount: Int,
    isVerifying: Boolean,
    verificationBanner: String?,
    onSelectVariable: (WeatherVariable) -> Unit,
    onToggleModel: (ModelId) -> Unit,
    onToggleGoogleBenchmark: () -> Unit,
    onToggleCalibration: (Boolean) -> Unit,
    onVerifyNow: () -> Unit,
    onResetCalibration: () -> Unit,
    onOpenGroundTruthPicker: () -> Unit,
    onOpenApiKeysSettings: () -> Unit,
    modifier: Modifier = Modifier,
    radarMapClient: com.millibar.app.data.remote.RadarMapClient? = null,
    focusStations: Boolean = false,
    onStationsFocused: () -> Unit = {},
) {
    val listState = androidx.compose.foundation.lazy.rememberLazyListState()
    // Opened from the Now tab's link: scroll to the station overview (its index depends on the optional cards above it).
    androidx.compose.runtime.LaunchedEffect(focusStations) {
        if (focusStations) {
            val index = 3 + (if (bundle.googleBenchmark != null) 1 else 0) + (if (bundle.forecaBenchmark != null) 1 else 0) +
                (if (bundle.forecastTrend != null) 1 else 0)
            listState.animateScrollToItem(index)
            onStationsFocused()
        }
    }
    var scrubbedIndex by remember(bundle.location.id) { mutableIntStateOf(0) }
    val slice = remember(bundle.hourly) { bundle.hourly.take(72) }
    val activePoint = slice.getOrNull(scrubbedIndex.coerceIn(0, (slice.size - 1).coerceAtLeast(0)))

    LazyColumn(
        state = listState,
        modifier = modifier.fillMaxSize(),
        contentPadding = PaddingValues(horizontal = 16.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        // 1. Variable selector strip
        item(key = "var_selector") {
            LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                items(WeatherVariable.entries, key = { it.name }) { variable ->
                    FilterChip(
                        selected = variable == selectedVariable,
                        onClick = { onSelectVariable(variable) },
                        label = { Text(variable.label) },
                    )
                }
            }
        }

        // 2. Interactive Spaghetti Chart + Toggleable Model Legend
        item(key = "spaghetti_card") {
            SurfaceCard(
                title = tr(
                    "${selectedVariable.label} — Multi-Model Comparison (72h)",
                    "${selectedVariable.label} — Modellvergleich (72h)",
                    "${selectedVariable.label} — Confronto multi-modello (72h)",
                ),
            ) {
                Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    PowerUserSpaghettiChart(
                        hourly = bundle.hourly,
                        variable = selectedVariable,
                        hiddenModels = hiddenModels,
                        selectedIndex = scrubbedIndex,
                        onSelectIndex = { scrubbedIndex = it },
                        googleBenchmark = bundle.googleBenchmark,
                        showGoogleBenchmark = showGoogleBenchmark,
                    )

                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        bundle.rawModels.forEach { raw ->
                            val m = raw.modelId
                            val visible = m !in hiddenModels
                            val chipColor = Color(m.colorHex)
                            Row(
                                modifier = Modifier
                                    .clip(RoundedCornerShape(50))
                                    .background(
                                        if (visible) chipColor.copy(alpha = 0.18f)
                                        else MaterialTheme.colorScheme.surface,
                                    )
                                    .border(
                                        width = 1.dp,
                                        color = if (visible) chipColor else MaterialTheme.colorScheme.outline.copy(alpha = 0.4f),
                                        shape = RoundedCornerShape(50),
                                    )
                                    .clickable { onToggleModel(m) }
                                    .padding(horizontal = 10.dp, vertical = 5.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                            ) {
                                Box(
                                    modifier = Modifier
                                        .size(8.dp)
                                        .clip(CircleShape)
                                        .background(if (visible) chipColor else Color.Gray),
                                )
                                Text(
                                    text = "${m.shortName} · ${formatRes(m.resolutionKm)}",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = if (visible) MaterialTheme.colorScheme.onSurface
                                    else MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                        }

                        // Independent Google Weather benchmark overlay chip (kept separate from consensus)
                        if (bundle.googleBenchmark != null) {
                            val gColor = Color(ModelId.GOOGLE_WEATHER.colorHex)
                            Row(
                                modifier = Modifier
                                    .clip(RoundedCornerShape(50))
                                    .background(
                                        if (showGoogleBenchmark) gColor.copy(alpha = 0.18f)
                                        else MaterialTheme.colorScheme.surface,
                                    )
                                    .border(
                                        width = 1.dp,
                                        color = if (showGoogleBenchmark) gColor else MaterialTheme.colorScheme.outline.copy(alpha = 0.4f),
                                        shape = RoundedCornerShape(50),
                                    )
                                    .clickable(onClick = onToggleGoogleBenchmark)
                                    .padding(horizontal = 10.dp, vertical = 5.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                            ) {
                                Box(
                                    modifier = Modifier
                                        .size(8.dp)
                                        .clip(CircleShape)
                                        .background(if (showGoogleBenchmark) gColor else Color.Gray),
                                )
                                Text(
                                    text = "Google · Benchmark",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = if (showGoogleBenchmark) MaterialTheme.colorScheme.onSurface
                                    else MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                        }
                    }

                    if (activePoint != null) {
                        HorizontalDivider(color = MaterialTheme.colorScheme.outline.copy(alpha = 0.25f))
                        ScrubbedHourReadout(
                            point = activePoint,
                            variable = selectedVariable,
                            hiddenModels = hiddenModels,
                            googleBenchmark = if (showGoogleBenchmark) bundle.googleBenchmark else null,
                        )
                    }
                }
            }
        }

        // 2b. Independent Google Weather Benchmark Comparison Card (only shown when user has configured a key)
        bundle.googleBenchmark?.let { gBench ->
            item(key = "google_benchmark") {
                GoogleBenchmarkCard(
                    benchmark = gBench,
                    millibarNowTempC = bundle.hourly.firstOrNull()?.tempC,
                )
            }
        }

        // 2c. Foreca's chance of rain next to Millibar's (only with the user's own Foreca key; never blended)
        bundle.forecaBenchmark?.let { foreca ->
            item(key = "foreca_benchmark") {
                ForecaBenchmarkCard(benchmark = foreca, hourly = bundle.hourly)
            }
        }

        // 3. Run-to-Run Forecast Trend ("dProg/dt") Card
        bundle.forecastTrend?.let { trend ->
            item(key = "dprog_trend") {
                val badgeColor = when (trend.direction) {
                    ForecastTrendDirection.WARMER -> AmberWarm
                    ForecastTrendDirection.COOLER -> SkyAccent
                    ForecastTrendDirection.WETTER -> SkyAccent
                    ForecastTrendDirection.DRIER -> EmeraldOk
                    ForecastTrendDirection.STABLE -> EmeraldOk
                }
                SurfaceCard(
                    title = tr("Run-to-Run Forecast Evolution (dProg/dt)", "Lauf-zu-Lauf-Prognoseentwicklung (dProg/dt)", "Evoluzione tra i run modellistici (dProg/dt)"),
                    helpTopic = MetricHelpCatalog.DPROG_DT_TREND,
                ) {
                    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(12.dp))
                                .background(badgeColor.copy(alpha = 0.14f))
                                .padding(12.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
                                Text(
                                    text = trend.headline,
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = badgeColor,
                                    fontWeight = FontWeight.SemiBold,
                                )
                                Text(
                                    text = trend.detail,
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                        }
                        ForecastTrendComparisonChart(points = trend.points)
                        Text(
                            text = tr("Source: ${trend.sourceLabel}", "Quelle: ${trend.sourceLabel}", "Fonte: ${trend.sourceLabel}"),
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }
        }

        // 4. Model Disagreement Highlights
        item(key = "disagreements") {
            SurfaceCard(
                title = tr("Model Disagreement Highlights (Next 72h)", "Modell-Abweichungen (Nächste 72h)", "Principali divergenze tra modelli (72h)"),
                helpTopic = MetricHelpCatalog.CONFIDENCE_AND_SPREAD,
            ) {
                if (bundle.disagreements.isEmpty()) {
                    Text(
                        text = tr(
                            "Models are in strong agreement over the next 72 hours — no major divergence windows detected.",
                            "Hohe Übereinstimmung aller Modelle in den nächsten 72 Stunden — keine größeren Abweichungen.",
                            "Forte accordo tra i modelli nelle prossime 72 ore — nessuna divergenza significativa rilevata.",
                        ),
                        style = MaterialTheme.typography.bodyMedium,
                        color = EmeraldOk,
                    )
                } else {
                    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        bundle.disagreements.forEach { d ->
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(12.dp))
                                    .background(AmberWarm.copy(alpha = 0.12f))
                                    .padding(12.dp),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        text = "${d.title} · ${formatLocalDayHour(d.epochHour)}",
                                        style = MaterialTheme.typography.labelMedium,
                                        color = AmberWarm,
                                        fontWeight = FontWeight.SemiBold,
                                    )
                                    Text(
                                        text = d.detail,
                                        style = MaterialTheme.typography.bodyMedium,
                                        color = MaterialTheme.colorScheme.onSurface,
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }

        // 5b. Every station around and what it does (built by the live refresh; nothing new is fetched)
        val stationNow = bundle.nowSummary
        val stationOverview = stationNow?.stationOverview
        if (stationNow != null && stationOverview != null && radarMapClient != null) {
            item(key = "stations") {
                StationOverviewCard(
                    location = bundle.location,
                    now = stationNow,
                    overview = stationOverview,
                    radarMapClient = radarMapClient,
                )
            }
        }

        // 5c. On-Device Self-Calibration (after the stations) & Ground-Truth Loop Card
        item(key = "calibration") {
            SurfaceCard(
                title = tr("On-Device Self-Calibration (SQLite Loop)", "Lokale Selbstkalibrierung (SQLite)", "Auto-calibrazione locale (SQLite)"),
                helpTopic = MetricHelpCatalog.SELF_CALIBRATION,
                actionLabel = tr("Ground Truth", "Referenz", "Riferimento"),
                onAction = onOpenGroundTruthPicker,
            ) {
                Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(12.dp))
                            .background(MaterialTheme.colorScheme.surface)
                            .clickable(onClick = onOpenGroundTruthPicker)
                            .padding(12.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = tr("Verification Ground Truth", "Referenzquelle für Überprüfung", "Fonte di verifica reale"),
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                            Text(
                                text = bundle.activeGroundTruthLabel,
                                style = MaterialTheme.typography.bodyMedium,
                                fontWeight = FontWeight.SemiBold,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            Text(
                                text = tr(
                                    "${bundle.location.regionTag.label} · $pendingSnapshotsCount queued +24h/+48h ${plural(pendingSnapshotsCount, "snapshot", "snapshots")}",
                                    "${bundle.location.regionTag.label} · $pendingSnapshotsCount ${plural(pendingSnapshotsCount, "gespeicherter +24h/+48h-Snapshot", "gespeicherte +24h/+48h-Snapshots")}",
                                    "${bundle.location.regionTag.label} · $pendingSnapshotsCount snapshot +24h/+48h in coda",
                                ),
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        Icon(
                            imageVector = Icons.Rounded.Tune,
                            contentDescription = tr("Configure ground truth", "Referenzquelle wählen", "Configura riferimento"),
                            tint = MaterialTheme.colorScheme.primary,
                        )
                    }

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = tr("Apply Nearby Station Correction", "Stationskorrektur aus der Umgebung anwenden", "Applica correzione dalle stazioni vicine"),
                                style = MaterialTheme.typography.bodyMedium,
                                fontWeight = FontWeight.Medium,
                            )
                            Text(
                                text = if (applyCalibration) {
                                    tr(
                                        "Shifting now and the next 12 h by the current errors of ≥ 5 stations within 60 km",
                                        "Verschiebt jetzt und die nächsten 12 h um die aktuellen Fehler von ≥ 5 Stationen im 60-km-Umkreis",
                                        "Corregge ora e le prossime 12 h con gli errori attuali di ≥ 5 stazioni entro 60 km",
                                    )
                                } else {
                                    tr(
                                        "Showing the measured model blend without station correction",
                                        "Zeigt die gemessene Modellmischung ohne Stationskorrektur",
                                        "Mostra la combinazione misurata dei modelli senza correzione dalle stazioni",
                                    )
                                },
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        Switch(
                            checked = applyCalibration,
                            onCheckedChange = onToggleCalibration,
                        )
                    }

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Button(
                            onClick = onVerifyNow,
                            enabled = !isVerifying,
                            modifier = Modifier.weight(1f),
                        ) {
                            if (isVerifying) {
                                CircularProgressIndicator(
                                    modifier = Modifier.size(16.dp),
                                    strokeWidth = 2.dp,
                                    color = MaterialTheme.colorScheme.onPrimary,
                                )
                            } else {
                                Icon(Icons.Rounded.Refresh, contentDescription = null, modifier = Modifier.size(16.dp))
                            }
                            Spacer(Modifier.width(6.dp))
                            Text(tr("Verify Now", "Jetzt prüfen", "Verifica ora"))
                        }
                        OutlinedButton(onClick = onResetCalibration) {
                            Icon(Icons.Rounded.DeleteOutline, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(Modifier.width(4.dp))
                            Text(tr("Reset", "Reset", "Azzera"))
                        }
                    }

                    if (verificationBanner != null) {
                        Text(
                            text = verificationBanner,
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.primary,
                        )
                    }

                    HorizontalDivider(color = MaterialTheme.colorScheme.outline.copy(alpha = 0.25f))

                    val calRowsForVar = remember(bundle.calibrationSummaries, selectedVariable) {
                        bundle.calibrationSummaries
                            .filter { it.variable == selectedVariable }
                            .ifEmpty { bundle.calibrationSummaries.filter { it.variable == WeatherVariable.TEMPERATURE } }
                    }
                    CalibrationTable(
                        summaries = calRowsForVar,
                        variable = selectedVariable,
                    )

                    HorizontalDivider(color = MaterialTheme.colorScheme.outline.copy(alpha = 0.25f))

                    // Settings, Encrypted Backup & Optional BYOK API Feeds shortcut
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(12.dp))
                            .background(MaterialTheme.colorScheme.surface)
                            .clickable(onClick = onOpenApiKeysSettings)
                            .padding(12.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            modifier = Modifier.weight(1f),
                        ) {
                            Icon(Icons.Rounded.Key, contentDescription = null, tint = SkyAccent, modifier = Modifier.size(18.dp))
                            Column {
                                Text(
                                    text = tr(
                                        "Language, Updates, Backup & Personal APIs",
                                        "Sprache, Updates, Backup & Eigene APIs",
                                        "Lingua, aggiornamenti, backup e API personali",
                                    ),
                                    style = MaterialTheme.typography.bodyMedium,
                                    fontWeight = FontWeight.Medium,
                                )
                                Text(
                                    text = tr(
                                        "Switch language (EN/DE/IT), check GitHub updates, export .mbar backups & configure optional APIs",
                                        "Sprache wechseln (EN/DE/IT), GitHub-Updates prüfen, .mbar-Backup & optionale APIs",
                                        "Cambia lingua (EN/DE/IT), controlla aggiornamenti GitHub, backup .mbar e API opzionali",
                                    ),
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                        }
                    }
                }
            }
        }

        // 6. Open Data Sources & Licenses (CC-BY 4.0 compliance)
        item(key = "attribution") {
            SurfaceCard(title = tr("Open Data Sources & Licenses", "Offene Datenquellen & Lizenzen", "Fonti dati aperte e licenze")) {
                Text(
                    text = "Weather models & terrain via Open-Meteo.com (CC-BY 4.0) integrating DWD (ICON-D2, ICON-EU, MOSMIX, Bright Sky), ItaliaMeteo–ARPAE (ICON-2I), MeteoSwiss (ICON-CH1/CH2, SwissMetNet), GeoSphere Austria (C-LAEF, TAWES), Météo-France (AROME, ARPEGE), KNMI & DMI (HARMONIE), ECMWF (IFS, AIFS, CAMS), UK Met Office (Global), Environment and Climate Change Canada (GEM), NOAA (GFS), EUMETSAT Meteosat & Copernicus DEM. Official warnings via EUMETNET MeteoAlarm & DWD. Italian rain radar: Radar-DPC (SRI) © Dipartimento della Protezione Civile, CC BY-SA 4.0. Regional stations & avalanche bulletins via Agenzia ItaliaMeteo MeteoHub (CC-BY; volunteer stations shown for information © MeteoNetwork), ARPA Lombardia, Provincia Autonoma di Bolzano & Trento, Meteo3R, ARPAV Veneto, LWD Bayern & EUREGIO/AINEVA Avalanche.report. Air quality & aviation via Umweltbundesamt, Sensor.Community & NOAA AviationWeather. Radar & map tiles © RainViewer, © OpenStreetMap contributors (ODbL), and optional BYOK Google Weather, Rainbow.ai & Foreca.",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }

        item { Spacer(Modifier.height(16.dp)) }
    }
}

@Composable
private fun GoogleBenchmarkCard(
    benchmark: GoogleBenchmarkSummary,
    millibarNowTempC: Double?,
) {
    val gColor = Color(ModelId.GOOGLE_WEATHER.colorHex)
    SurfaceCard(
        title = tr(
            "Millibar vs. Google Weather (Independent Benchmark)",
            "Millibar vs. Google Weather (Unabhängiger Benchmark)",
            "Millibar vs. Google Weather (Benchmark indipendente)",
        ),
        helpTopic = MetricHelpCatalog.GOOGLE_BENCHMARK,
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Column(
                    modifier = Modifier
                        .weight(1f)
                        .clip(RoundedCornerShape(12.dp))
                        .background(MaterialTheme.colorScheme.surface)
                        .padding(12.dp),
                    verticalArrangement = Arrangement.spacedBy(3.dp),
                ) {
                    Text(
                        text = tr("Google Right Now", "Google aktuell", "Google adesso"),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Text(
                        text = benchmark.currentTempC?.let { "${"%.1f".format(it)}°C" } ?: "—",
                        style = MaterialTheme.typography.titleLarge,
                        color = gColor,
                        fontWeight = FontWeight.Bold,
                    )
                    Text(
                        text = buildString {
                            benchmark.currentCondition?.let { append(it) }
                            benchmark.currentDeltaVsMillibarC?.let { d ->
                                if (isNotEmpty()) append(" · ")
                                val sign = if (d >= 0.0) "+" else ""
                                append("Δ $sign${"%.1f".format(d)}° vs Millibar")
                            }
                        },
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }

                Column(
                    modifier = Modifier
                        .weight(1f)
                        .clip(RoundedCornerShape(12.dp))
                        .background(MaterialTheme.colorScheme.surface)
                        .padding(12.dp),
                    verticalArrangement = Arrangement.spacedBy(3.dp),
                ) {
                    Text(
                        text = tr("Next 24h Comparison", "24h-Vergleich", "Confronto prossime 24h"),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Text(
                        text = benchmark.next24hMeanAbsTempDeltaC?.let { "±${"%.1f".format(it)}°C" }
                            ?: millibarNowTempC?.let { "Ref ${"%.1f".format(it)}°" } ?: "—",
                        style = MaterialTheme.typography.titleLarge,
                        color = SkyAccent,
                        fontWeight = FontWeight.Bold,
                    )
                    Text(
                        text = buildString {
                            if (benchmark.next24hPrecipSumMm != null && benchmark.millibar24hPrecipSumMm != null) {
                                append(
                                    tr(
                                        "24h Rain: G ${"%.1f".format(benchmark.next24hPrecipSumMm)} mm vs M ${"%.1f".format(benchmark.millibar24hPrecipSumMm)} mm",
                                        "24h Regen: G ${"%.1f".format(benchmark.next24hPrecipSumMm)} mm vs M ${"%.1f".format(benchmark.millibar24hPrecipSumMm)} mm",
                                        "Pioggia 24h: G ${"%.1f".format(benchmark.next24hPrecipSumMm)} mm vs M ${"%.1f".format(benchmark.millibar24hPrecipSumMm)} mm",
                                    ),
                                )
                            } else {
                                append(tr("Not blended into Millibar consensus", "Nicht im Millibar-Konsens enthalten", "Separato dal consenso Millibar"))
                            }
                        },
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }

            if (benchmark.verifiedSampleCount > 0 && benchmark.verifiedEwmaMae != null) {
                val biasStr = benchmark.verifiedEwmaBias?.let { b ->
                    "${if (b >= 0) "+" else ""}${"%.2f".format(b)}°C"
                } ?: "—"
                Text(
                    text = tr(
                        "Local SQLite Ground-Truth Score (${benchmark.verifiedSampleCount} ${plural(benchmark.verifiedSampleCount, "verified sample", "verified samples")}): Bias $biasStr · MAE ${"%.2f".format(benchmark.verifiedEwmaMae)}°C",
                        "Lokale SQLite-Bewertung (${benchmark.verifiedSampleCount} ${plural(benchmark.verifiedSampleCount, "Messpunkt", "Messpunkte")}): Bias $biasStr · MAE ${"%.2f".format(benchmark.verifiedEwmaMae)}°C",
                        "Punteggio reale SQLite (${benchmark.verifiedSampleCount} ${plural(benchmark.verifiedSampleCount, "campione verificato", "campioni verificati")}): Bias $biasStr · MAE ${"%.2f".format(benchmark.verifiedEwmaMae)}°C",
                    ),
                    style = MaterialTheme.typography.labelSmall,
                    color = EmeraldOk,
                    fontWeight = FontWeight.Medium,
                )
            } else {
                Text(
                    text = tr(
                        "Kept separate from Millibar's weighted average · +24h/+48h snapshots are queued automatically to benchmark Google against your local station.",
                        "Vom Millibar-Konsens getrennt · +24h/+48h-Snapshots werden automatisch gegen deine lokale Wetterstation geprüft.",
                        "Mantenuto separato dalla media Millibar · gli snapshot +24h/+48h vengono accodati per confrontare Google con la tua stazione locale.",
                    ),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

@Composable
private fun ForecaBenchmarkCard(
    benchmark: ForecaBenchmark,
    hourly: List<HourlyConsensusPoint>,
) {
    val fColor = AmberWarm
    val now = benchmark.fetchedAtEpochSec
    val quarters = benchmark.quarterHours.filter { it.epochSec > now && it.epochSec <= now + 3 * 3600 }
    val forecaTop = quarters.mapNotNull { it.precipProbPct }.maxOrNull()
    val firstRain = quarters.firstOrNull { (it.precipRateMmH ?: 0.0) >= 0.1 }
    val millibarHours = hourly.filter { it.epochHour > now }
    val millibarTop = millibarHours.filter { it.epochHour <= now + 3 * 3600 }.maxOfOrNull { it.precipProbPct }
    val forecaByHour = benchmark.hours.associateBy { it.epochSec }
    val rows = millibarHours.take(12)

    SurfaceCard(
        title = tr("Millibar vs. Foreca: Chance of Rain", "Millibar vs. Foreca: Regenwahrscheinlichkeit", "Millibar vs. Foreca: probabilità di pioggia"),
        helpTopic = MetricHelpCatalog.FORECA_BENCHMARK,
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Column(
                    modifier = Modifier
                        .weight(1f)
                        .clip(RoundedCornerShape(12.dp))
                        .background(MaterialTheme.colorScheme.surface)
                        .padding(12.dp),
                    verticalArrangement = Arrangement.spacedBy(3.dp),
                ) {
                    Text(
                        text = tr("Foreca, next 3 hours", "Foreca, nächste 3 Stunden", "Foreca, prossime 3 ore"),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Text(
                        text = forecaTop?.let { "$it%" } ?: "—",
                        style = MaterialTheme.typography.titleLarge,
                        color = fColor,
                        fontWeight = FontWeight.Bold,
                    )
                    Text(
                        text = when {
                            quarters.isEmpty() -> tr("No 15-minute steps", "Keine 15-Minuten-Schritte", "Nessun passo da 15 minuti")
                            firstRain != null -> tr(
                                "Rain from ${formatLocalHour(firstRain.epochSec)}",
                                "Regen ab ${formatLocalHour(firstRain.epochSec)}",
                                "Pioggia dalle ${formatLocalHour(firstRain.epochSec)}",
                            )
                            else -> tr("No rain expected", "Kein Regen erwartet", "Nessuna pioggia prevista")
                        },
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                Column(
                    modifier = Modifier
                        .weight(1f)
                        .clip(RoundedCornerShape(12.dp))
                        .background(MaterialTheme.colorScheme.surface)
                        .padding(12.dp),
                    verticalArrangement = Arrangement.spacedBy(3.dp),
                ) {
                    Text(
                        text = tr("Millibar, next 3 hours", "Millibar, nächste 3 Stunden", "Millibar, prossime 3 ore"),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Text(
                        text = millibarTop?.let { "$it%" } ?: "—",
                        style = MaterialTheme.typography.titleLarge,
                        color = SkyAccent,
                        fontWeight = FontWeight.Bold,
                    )
                    Text(
                        text = tr("Highest hourly chance", "Höchste Stundenwahrscheinlichkeit", "Probabilità oraria più alta"),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }

            if (rows.isNotEmpty()) {
                // Next 12 hours in two blocks of six: hour, Millibar's chance, Foreca's chance.
                rows.chunked(6).forEach { block ->
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(12.dp))
                            .background(MaterialTheme.colorScheme.surface)
                            .padding(horizontal = 10.dp, vertical = 8.dp),
                        verticalArrangement = Arrangement.spacedBy(2.dp),
                    ) {
                        @Composable
                        fun line(label: String, color: Color, cell: (HourlyConsensusPoint) -> String) {
                            Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                                Text(
                                    text = label,
                                    style = MaterialTheme.typography.labelSmall,
                                    color = color,
                                    fontWeight = FontWeight.SemiBold,
                                    modifier = Modifier.width(64.dp),
                                    maxLines = 1,
                                )
                                block.forEach { h ->
                                    Text(
                                        text = cell(h),
                                        style = MaterialTheme.typography.labelSmall,
                                        color = color,
                                        modifier = Modifier.weight(1f),
                                        textAlign = androidx.compose.ui.text.style.TextAlign.Center,
                                        maxLines = 1,
                                    )
                                }
                            }
                        }
                        line(tr("Hour", "Stunde", "Ora"), MaterialTheme.colorScheme.onSurfaceVariant) { formatLocalHour(it.epochHour) }
                        line("Millibar", SkyAccent) { "${it.precipProbPct}%" }
                        line("Foreca", fColor) { h -> forecaByHour[h.epochHour]?.precipProbPct?.let { "$it%" } ?: "—" }
                    }
                }
            }

            Text(
                text = tr(
                    "Weather data: Foreca · fetched ${formatLocalHour(now)} · not blended into Millibar's forecast",
                    "Wetterdaten: Foreca · abgerufen ${formatLocalHour(now)} · nicht in Millibars Prognose eingerechnet",
                    "Dati meteo: Foreca · scaricati alle ${formatLocalHour(now)} · non inclusi nella previsione di Millibar",
                ),
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

@Composable
private fun ScrubbedHourReadout(
    point: HourlyConsensusPoint,
    variable: WeatherVariable,
    hiddenModels: Set<ModelId>,
    googleBenchmark: GoogleBenchmarkSummary? = null,
) {
    val consensus = when (variable) {
        WeatherVariable.TEMPERATURE -> point.tempC
        WeatherVariable.PRECIPITATION -> point.precipConditionalMm
        WeatherVariable.WIND_SPEED -> point.windSpeedKmh
        WeatherVariable.WIND_GUSTS -> point.windGustMedianKmh
        WeatherVariable.DEW_POINT -> point.dewPointC
        WeatherVariable.CLOUD_COVER -> point.cloudCoverPct
        WeatherVariable.SOLAR_RADIATION -> point.solarRadiationWm2
        WeatherVariable.FREEZING_LEVEL -> point.freezingLevelM
    }
    val map = when (variable) {
        WeatherVariable.TEMPERATURE -> point.perModelTemp
        WeatherVariable.PRECIPITATION -> point.perModelPrecip
        WeatherVariable.WIND_SPEED -> point.perModelWind
        WeatherVariable.WIND_GUSTS -> point.perModelGusts
        WeatherVariable.DEW_POINT -> point.perModelDewPoint
        WeatherVariable.CLOUD_COVER -> point.perModelClouds
        WeatherVariable.SOLAR_RADIATION -> point.perModelSolar
        WeatherVariable.FREEZING_LEVEL -> point.perModelFreezingLvl
    }.filterKeys { it !in hiddenModels }

    val googleVal = remember(googleBenchmark, point.epochHour, variable) {
        val gpt = googleBenchmark?.hourlyPoints?.firstOrNull { abs(it.epochHour - point.epochHour) <= 1800L }
            ?: return@remember null
        when (variable) {
            WeatherVariable.TEMPERATURE -> gpt.temperature2m
            WeatherVariable.PRECIPITATION -> gpt.precipitationMm
            WeatherVariable.WIND_SPEED -> gpt.windSpeed10mKmh
            WeatherVariable.WIND_GUSTS -> gpt.windGusts10mKmh
            WeatherVariable.DEW_POINT -> gpt.dewPoint2m
            WeatherVariable.CLOUD_COVER -> gpt.cloudCoverPct
            WeatherVariable.SOLAR_RADIATION -> gpt.solarRadiationWm2
            WeatherVariable.FREEZING_LEVEL -> gpt.freezingLevelM
        }
    }

    val consWord = tr("Consensus", "Konsens", "Consenso")
    val peakWord = tr("Peak", "Spitze", "Picco")
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Text(
                text = formatLocalDayHour(point.epochHour),
                style = MaterialTheme.typography.titleMedium,
            )
            Text(
                text = "$consWord: ${consensus?.let { "%.1f".format(it) } ?: "—"} ${variable.unit}" +
                    if (variable == WeatherVariable.PRECIPITATION) " (PoP ${point.precipProbPct}%, $peakWord ${"%.1f".format(point.precipPeakMm)})" else "",
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.primary,
                fontWeight = FontWeight.SemiBold,
            )
        }
        googleVal?.let { gv ->
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(8.dp))
                    .background(Color(ModelId.GOOGLE_WEATHER.colorHex).copy(alpha = 0.12f))
                    .padding(horizontal = 8.dp, vertical = 4.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Text(
                    text = "Google Weather (Benchmark)",
                    style = MaterialTheme.typography.labelSmall,
                    color = Color(ModelId.GOOGLE_WEATHER.colorHex),
                    fontWeight = FontWeight.SemiBold,
                )
                Text(
                    text = "${"%.1f".format(gv)} ${variable.unit}",
                    style = MaterialTheme.typography.labelSmall,
                    color = Color(ModelId.GOOGLE_WEATHER.colorHex),
                    fontWeight = FontWeight.Bold,
                )
            }
        }
        map.entries.sortedByDescending { it.value }.forEach { (model, value) ->
            val delta = consensus?.let { value - it }
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Box(
                        modifier = Modifier
                            .size(9.dp)
                            .clip(CircleShape)
                            .background(Color(model.colorHex)),
                    )
                    Text(
                        text = model.displayName,
                        style = MaterialTheme.typography.bodyMedium,
                    )
                }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        text = "${"%.1f".format(value)} ${variable.unit}",
                        style = MaterialTheme.typography.bodyMedium,
                        fontWeight = FontWeight.SemiBold,
                    )
                    if (delta != null) {
                        Text(
                            text = "(${if (delta >= 0) "+" else ""}${"%.1f".format(delta)})",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.width(46.dp),
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun CalibrationTable(
    summaries: List<ModelCalibrationSummary>,
    variable: WeatherVariable,
) {
    val shortUnit = when (variable) {
        WeatherVariable.TEMPERATURE, WeatherVariable.DEW_POINT -> "°"
        WeatherVariable.PRECIPITATION -> "mm"
        WeatherVariable.WIND_SPEED, WeatherVariable.WIND_GUSTS -> ""
        WeatherVariable.CLOUD_COVER -> "%"
        WeatherVariable.SOLAR_RADIATION -> ""
        WeatherVariable.FREEZING_LEVEL -> "m"
    }
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Text(
            text = tr(
                "Weights & Verified Skill — ${variable.label} (${variable.unit})",
                "Gewichte & Geprüfte Güte — ${variable.label} (${variable.unit})",
                "Pesi e accuratezza verificata — ${variable.label} (${variable.unit})",
            ),
            style = MaterialTheme.typography.labelSmall,
            color = SkyAccent,
            fontWeight = FontWeight.SemiBold,
        )
        Row(modifier = Modifier.fillMaxWidth()) {
            Text(tr("Model", "Modell", "Modello"), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.weight(1.4f))
            Text(tr("Weight", "Gewicht", "Peso"), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.weight(0.8f))
            Text("Bias", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.weight(0.75f))
            Text("MAE", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.weight(0.75f))
            Text("N", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.weight(0.42f))
        }
        summaries.forEach { row ->
            val isBench = row.modelId.isBenchmarkOnly
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Row(
                    modifier = Modifier.weight(1.4f),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Box(
                        modifier = Modifier
                            .size(8.dp)
                            .clip(CircleShape)
                            .background(Color(row.modelId.colorHex)),
                    )
                    Text(
                        text = row.modelId.shortName,
                        style = MaterialTheme.typography.bodyMedium,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                Text(
                    text = if (isBench) "Bench" else "${(row.effectiveWeight * 100).roundToInt()}%",
                    style = MaterialTheme.typography.bodyMedium,
                    color = if (isBench) Color(row.modelId.colorHex) else MaterialTheme.colorScheme.onSurface,
                    fontWeight = FontWeight.SemiBold,
                    modifier = Modifier.weight(0.8f),
                )
                Text(
                    text = if (row.sampleCount > 0) "${if (row.ewmaBias >= 0) "+" else ""}${"%.1f".format(row.ewmaBias)}$shortUnit" else "—",
                    style = MaterialTheme.typography.bodyMedium,
                    modifier = Modifier.weight(0.75f),
                )
                Text(
                    text = if (row.sampleCount > 0) "${"%.1f".format(row.ewmaMae)}$shortUnit" else "—",
                    style = MaterialTheme.typography.bodyMedium,
                    modifier = Modifier.weight(0.75f),
                )
                Text(
                    text = "${row.sampleCount}",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.weight(0.42f),
                )
            }
        }
    }
}

private fun formatRes(km: Double): String =
    if (km % 1.0 == 0.0) "${km.toInt()}km" else "${"%.1f".format(km)}km"
