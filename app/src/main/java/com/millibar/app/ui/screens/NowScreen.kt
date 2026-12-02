package com.millibar.app.ui.screens

import com.millibar.app.ui.components.ConditionIcon
import androidx.compose.material3.TextButton
import com.millibar.app.ui.components.DpcRadarBar
import com.millibar.app.domain.trust.TrustLevel
import com.millibar.app.domain.trust.TrustCheck
import com.millibar.app.domain.trust.Trust
import com.millibar.app.domain.trust.Outcome
import com.millibar.app.domain.trust.Evidence
import androidx.compose.foundation.background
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
import androidx.compose.material.icons.rounded.Air
import androidx.compose.material.icons.rounded.Flight
import androidx.compose.material.icons.rounded.Landscape
import androidx.compose.material.icons.rounded.NightsStay
import androidx.compose.material.icons.rounded.Sensors
import androidx.compose.material.icons.rounded.Verified
import androidx.compose.material.icons.rounded.Warning
import androidx.compose.material.icons.rounded.WbSunny
import androidx.compose.material.icons.rounded.WbTwilight
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.foundation.clickable
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.millibar.app.data.remote.RadarMapClient
import com.millibar.app.domain.i18n.plural
import com.millibar.app.domain.i18n.tr
import com.millibar.app.domain.model.AirQualityNowSummary
import com.millibar.app.domain.model.AlpineRegionalSummary
import com.millibar.app.domain.model.AstronomySummary
import com.millibar.app.domain.model.FusedForecastBundle
import com.millibar.app.domain.model.HourlyConsensusPoint
import com.millibar.app.domain.model.LiveModelResidual
import com.millibar.app.domain.model.LiveStationKind
import com.millibar.app.domain.model.LiveStationReading
import com.millibar.app.domain.model.NowSituationalSummary
import com.millibar.app.domain.model.Past24hHistorySummary
import com.millibar.app.domain.model.RadarMapMetadata
import com.millibar.app.domain.model.RadiationNowSummary
import com.millibar.app.domain.model.StationConstants
import com.millibar.app.ui.components.EmbeddedLiveRadarMap
import com.millibar.app.ui.components.GoodToBadLegendStrip
import com.millibar.app.ui.components.HyperShortNowcastChart
import com.millibar.app.ui.components.MetricHelpButton
import com.millibar.app.ui.components.MetricHelpCatalog
import com.millibar.app.ui.components.MetricHelpTopic
import com.millibar.app.ui.components.Past24hHistoryChart
import com.millibar.app.ui.components.Past24hMetric
import com.millibar.app.ui.components.PollutantRangeRow
import com.millibar.app.ui.components.PollutantScales
import com.millibar.app.ui.components.RadiationAndUvChart
import com.millibar.app.ui.components.RainbowNowcastBar
import com.millibar.app.ui.components.SolarHorizonArcChart
import com.millibar.app.ui.components.compassLabel
import com.millibar.app.ui.components.formatLocalHour
import com.millibar.app.ui.theme.AmberWarm
import com.millibar.app.ui.theme.CoralWarn
import com.millibar.app.ui.theme.EmeraldOk
import com.millibar.app.ui.theme.SkyAccent
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.roundToInt

private val UvBandLabels: List<String>
    get() = listOf(
        tr("Low", "Niedrig", "Basso"),
        tr("Moderate", "Mäßig", "Moderato"),
        tr("High", "Hoch", "Alto"),
        tr("Very High", "Sehr hoch", "Molto alto"),
        tr("Extreme", "Extrem", "Estremo"),
    )

@Composable
fun NowScreen(
    bundle: FusedForecastBundle,
    radarMetadata: RadarMapMetadata?,
    radarMapClient: RadarMapClient,
    onExpandRadar: () -> Unit,
    modifier: Modifier = Modifier,
    stationHistoryDownloading: Boolean = false,
    onDownloadStationHistory: () -> Unit = {},
    onOpenStationOverview: () -> Unit = {},
) {
    val now = bundle.nowSummary
    val nowPoint = bundle.hourly.firstOrNull()
    if (now == null || nowPoint == null) {
        Box(modifier = modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            Text(
                text = tr("Live telemetry unavailable", "Live-Telemetrie nicht verfügbar", "Telemetria in tempo reale non disponibile"),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        return
    }

    LazyColumn(
        modifier = modifier.fillMaxSize(),
        contentPadding = PaddingValues(horizontal = 16.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        // 0. Today in one line: the same numbers as the top of the Forecast tab (temperature now, sky, feels-like, high/low)
        item(key = "today_line") {
            NowTodayLine(bundle = bundle, nowPoint = nowPoint)
        }

        // 1. Right Now Essentials: Wind, Humidity, Pressure & AQI
        item(key = "current_essentials") {
            CurrentEssentialsGrid(
                nowPoint = nowPoint,
                now = now,
            )
        }

        // 2. Live Precipitation Radar Map (Observed 2h Composite + Station Pins)
        item(key = "radar_map") {
            SurfaceCard(
                title = tr("Live Precipitation Radar Map", "Live-Niederschlagsradar", "Mappa radar precipitazioni live"),
                helpTopic = MetricHelpCatalog.RADAR_MAP_OBSERVED,
                actionLabel = tr("Fullscreen", "Vollbild", "Schermo intero"),
                onAction = onExpandRadar,
            ) {
                EmbeddedLiveRadarMap(
                    location = bundle.location,
                    nearbyStations = now.nearbyStations,
                    radarMetadata = radarMetadata,
                    radarMapClient = radarMapClient,
                    onExpandFullScreen = onExpandRadar,
                )
            }
        }

        // 2a. Italy: the Civil Protection radar's last hour at the place (measured only; not used in any forecast)
        now.dpcRadar?.let { dpc ->
            item(key = "dpc_radar") {
                SurfaceCard(
                    title = tr("Rain Radar Italy (Last Hour)", "Regenradar Italien (letzte Stunde)", "Radar pioggia Italia (ultima ora)"),
                    helpTopic = MetricHelpCatalog.DPC_RADAR,
                ) {
                    DpcRadarBar(summary = dpc)
                }
            }
        }

        // 2b. Optional BYOK Rainbow.ai 1 km AI Radar Nowcast (0-4h minute-by-minute)
        bundle.rainbowNowcast?.let { rb ->
            item(key = "rainbow_nowcast_now") {
                SurfaceCard(
                    title = tr("Rainbow.ai 1 km AI Radar (0–4h)", "Rainbow.ai 1-km-KI-Radar (0–4h)", "Rainbow.ai Radar IA 1 km (0–4h)"),
                    helpTopic = MetricHelpCatalog.RAINBOW_NOWCAST,
                ) {
                    RainbowNowcastBar(summary = rb)
                }
            }
        }

        // 3. Past 24 Hours History (Temp, Rain, Humidity, Solar Radiation, Wind & Gusts)
        now.past24hHistory?.let { history ->
            item(key = "past_24h_history") {
                Past24hHistoryCard(history = history)
            }
        }

        // 4. Hyper-Short 6-Hour Nowcast Curve (15-Minute Resolution)
        bundle.hyperShortNowcast?.let { hs ->
            item(key = "hyper_short_now") {
                SurfaceCard(
                    title = tr("Hyper-Short 6h Nowcast (15-Min Curve)", "6h-Kurzfrist-Nowcast (15-Min-Kurve)", "Nowcast 6h (Curva 15 min)"),
                    helpTopic = MetricHelpCatalog.HYPER_SHORT_NOWCAST,
                ) {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text(
                            text = hs.headline,
                            style = MaterialTheme.typography.bodyMedium,
                            color = SkyAccent,
                            fontWeight = FontWeight.SemiBold,
                        )
                        Text(
                            text = tr(
                                "Source: ${hs.sourceLabel} · 6h total ${"%.1f".format(hs.total6hMm)} mm",
                                "Quelle: ${hs.sourceLabel} · 6h-Summe ${"%.1f".format(hs.total6hMm)} mm",
                                "Fonte: ${hs.sourceLabel} · Totale 6h ${"%.1f".format(hs.total6hMm)} mm",
                            ),
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        HyperShortNowcastChart(nowcast = hs)
                    }
                }
            }
        }

        // 5. Fog (ΔTd), Phase Margin (Wet-Bulb Tw) & Atmospheric Stability
        item(key = "stability") {
            FogPhaseAndStabilityCard(now = now, nowPoint = nowPoint)
        }

        // 6. Modelled vs. Real-Time Reality (strictly <= 40 km)
        item(key = "model_vs_reality") {
            ModelVsRealityCard(bundle = bundle, now = now)
        }

        // 7. Nearby Real-Time Stations (strictly <= 40 km Microclimate Ring)
        if (now.nearbyStations.isNotEmpty()) {
            item(key = "nearby_stations") {
                NearbyStationsCard(
                    stations = now.nearbyStations,
                    microclimateSpreadC = now.microclimateSpreadC,
                    historyOfferMb = now.stationHistoryOfferMb,
                    downloading = stationHistoryDownloading,
                    onDownload = onDownloadStationHistory,
                )
            }
        }
        // Which stations correct the forecast, also where none is listed here (central and southern Italy).
        now.stationOverview?.let { ov ->
            item(key = "station_overview_link") {
                val n = ov.correctionStations
                Text(
                    text = if (ov.correctionShiftC != null && n > 0) {
                        tr(
                            "$n ${plural(n, "station corrects", "stations correct")} this forecast · see all in Models →",
                            "$n ${plural(n, "Station korrigiert", "Stationen korrigieren")} diese Prognose · alle unter Modelle →",
                            "$n ${plural(n, "stazione corregge", "stazioni correggono")} questa previsione · tutte in Modelli →",
                        )
                    } else {
                        tr(
                            "No station correction now · see the stations in Models →",
                            "Derzeit keine Stationskorrektur · Stationen unter Modelle →",
                            "Nessuna correzione dalle stazioni ora · stazioni in Modelli →",
                        )
                    },
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.primary,
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable(onClick = onOpenStationOverview)
                        .padding(horizontal = 4.dp, vertical = 6.dp),
                )
            }
        }

        // 8. 3-Tier Air Quality + Visual Good-to-Bad Pollutant Ranges
        now.airQualityNow?.let { aqNow ->
            item(key = "air_quality") {
                AirQualityDeepCard(aqNow = aqNow)
            }
        }

        // 9. Sun, Daylight & Lunar Phase
        bundle.astronomy?.let { astro ->
            item(key = "astronomy_now") {
                AstronomyAndDaylightCard(astro = astro)
            }
        }

        // 10. Total Solar Radiation & UV Index (Now + Next 24h Forecast + Visual UV Range)
        item(key = "radiation_uv") {
            RadiationAndUvCard(rad = now.radiationNow, astronomy = bundle.astronomy)
        }

        // 11. Contextual Alpine, Snow & Regional Wind (Foehn / Favonio / Bora + Avalanche)
        bundle.alpineSummary?.let { alpine ->
            item(key = "alpine_wind") {
                AlpineAndRegionalWindCard(alpine = alpine)
            }
        }

        item(key = "now_bottom_spacer") { Spacer(Modifier.height(16.dp)) }
    }
}

@Composable
private fun Past24hHistoryCard(history: Past24hHistorySummary) {
    var selectedMetric by remember { mutableStateOf(Past24hMetric.TEMP) }

    val statHeadline = when (selectedMetric) {
        Past24hMetric.TEMP -> {
            val lo = history.tempMinC?.let { "${"%.1f".format(it)}°" } ?: "—"
            val hi = history.tempMaxC?.let { "${"%.1f".format(it)}°" } ?: "—"
            tr("24h Range: $lo to $hi", "24h-Spanne: $lo bis $hi", "Escursione 24h: da $lo a $hi")
        }
        Past24hMetric.RAIN -> {
            if (history.rainTotal24hMm < 0.05) {
                tr("24h Total: 0.0 mm (Dry)", "24h-Summe: 0.0 mm (Trocken)", "Totale 24h: 0.0 mm (Asciutto)")
            } else {
                tr(
                    "24h Total: ${"%.1f".format(history.rainTotal24hMm)} mm · Peak ${"%.1f".format(history.rainPeakMmH)} mm/h",
                    "24h-Summe: ${"%.1f".format(history.rainTotal24hMm)} mm · Spitze ${"%.1f".format(history.rainPeakMmH)} mm/h",
                    "Totale 24h: ${"%.1f".format(history.rainTotal24hMm)} mm · Picco ${"%.1f".format(history.rainPeakMmH)} mm/h",
                )
            }
        }
        Past24hMetric.HUMIDITY -> {
            val lo = history.rhMinPct?.let { "${it.roundToInt()}%" } ?: "—"
            val hi = history.rhMaxPct?.let { "${it.roundToInt()}%" } ?: "—"
            tr("24h Humidity: $lo – $hi", "24h-Luftfeuchte: $lo – $hi", "Umidità 24h: $lo – $hi")
        }
        Past24hMetric.SOLAR -> {
            tr(
                "Peak ${history.solarPeakWm2.roundToInt()} W/m² · Total ${"%.2f".format(history.solarEnergyKwhM2)} kWh/m²",
                "Spitze ${history.solarPeakWm2.roundToInt()} W/m² · Summe ${"%.2f".format(history.solarEnergyKwhM2)} kWh/m²",
                "Picco ${history.solarPeakWm2.roundToInt()} W/m² · Totale ${"%.2f".format(history.solarEnergyKwhM2)} kWh/m²",
            )
        }
        Past24hMetric.WIND_GUSTS -> {
            tr(
                "Max Wind ${history.windMaxKmh.roundToInt()} km/h · Peak Gust ${history.gustMaxKmh.roundToInt()} km/h",
                "Max. Wind ${history.windMaxKmh.roundToInt()} km/h · Spitzenböe ${history.gustMaxKmh.roundToInt()} km/h",
                "Vento max ${history.windMaxKmh.roundToInt()} km/h · Raffica max ${history.gustMaxKmh.roundToInt()} km/h",
            )
        }
    }

    SurfaceCard(
        title = tr("Past 24 Hours History", "Rückblick letzte 24 Stunden", "Storico ultime 24 ore"),
        helpTopic = MetricHelpCatalog.PAST_24H_HISTORY,
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                items(Past24hMetric.entries, key = { it.name }) { metric ->
                    FilterChip(
                        selected = metric == selectedMetric,
                        onClick = { selectedMetric = metric },
                        label = { Text(metric.label) },
                    )
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = statHeadline,
                    style = MaterialTheme.typography.bodyMedium,
                    fontWeight = FontWeight.SemiBold,
                )
            }

            Past24hHistoryChart(
                points = history.points,
                metric = selectedMetric,
            )

            Text(
                text = (if (history.isStationObserved) tr("Observed: ", "Gemessen: ", "Osservato: ") else tr("Source: ", "Quelle: ", "Fonte: ")) + history.sourceLabel,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

@Composable
private fun CurrentEssentialsGrid(
    nowPoint: HourlyConsensusPoint,
    now: NowSituationalSummary,
) {
    val ref = now.referenceStation
    // Wind is Millibar's model wind: a neighbouring station's wind was less accurate than the models at every distance in
    // the replay (Dec 2026: better in 12 of 100 station pairs within 40 km), its exposure counts for too much.
    val windKmh = nowPoint.windSpeedKmh
    val windDir = nowPoint.windDirectionDeg

    val liveRh = ref?.relativeHumidityPct
    val rhPct = liveRh ?: nowPoint.relativeHumidityPct
    val dewPtC = ref?.dewPointC ?: nowPoint.dewPointC

    val aqNow = now.airQualityNow
    val aqiVal = aqNow?.camsSnapshot?.europeanAqi
    val aqiColor = when {
        aqiVal == null -> MaterialTheme.colorScheme.onSurface
        aqiVal <= 25 -> EmeraldOk
        aqiVal <= 50 -> SkyAccent
        aqiVal <= 75 -> AmberWarm
        else -> CoralWarn
    }

    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            NowEssentialTile(
                title = tr("Wind & Gusts", "Wind & Böen", "Vento e raffiche"),
                value = "${windKmh.roundToInt()} km/h",
                subtitle = buildString {
                    append(if (nowPoint.windDirectionVariable) tr("Variable", "Umlaufend", "Variabile") else compassLabel(windDir))
                    append(" · ${tr("Gusts", "Böen", "Raffiche")} ${nowPoint.windGustMedianKmh.roundToInt()}–${nowPoint.windGustPeakKmh.roundToInt()}")
                },
                modifier = Modifier.weight(1f),
            )
            NowEssentialTile(
                title = tr("Humidity & Dew Pt", "Luftfeuchte & Taupunkt", "Umidità e rugiada"),
                value = "${rhPct.roundToInt()}%",
                subtitle = buildString {
                    append("${tr("Dew pt", "Taupunkt", "Rugiada")} ${"%.1f".format(dewPtC)}°C")
                    if (now.dewPointSpreadC < 1.5) append(tr(" · Fog risk", " · Nebelrisiko", " · Rischio nebbia"))
                },
                modifier = Modifier.weight(1f),
            )
        }
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            NowEssentialTile(
                title = tr("Sea-Level Pressure", "Luftdruck (NN)", "Pressione (QNH)"),
                value = now.pressureMslHpa?.let { "${it.roundToInt()} hPa" } ?: "—",
                subtitle = buildString {
                    append(now.pressureTrendLabel)
                    nowPoint.freezingLevelM?.let { append(" · 0°C ${it.roundToInt()} m") }
                },
                modifier = Modifier.weight(1f),
            )
            NowEssentialTile(
                title = tr("Air Quality & UV", "Luftqualität & UV", "Qualità aria e UV"),
                value = aqiVal?.let { "EAQI $it" } ?: "—",
                valueColor = aqiColor,
                subtitle = buildString {
                    aqNow?.let { append("${it.aqiCategory} (${it.dominantPollutant})") }
                    now.radiationNow.uvIndex?.let {
                        if (isNotEmpty()) append(" · ")
                        append("UV ${"%.1f".format(it)}")
                    }
                },
                modifier = Modifier.weight(1f),
            )
        }
    }
}

@Composable
private fun NowEssentialTile(
    title: String,
    value: String,
    subtitle: String,
    valueColor: Color = MaterialTheme.colorScheme.onSurface,
    modifier: Modifier = Modifier,
) {
    Surface(
        shape = RoundedCornerShape(18.dp),
        color = MaterialTheme.colorScheme.surfaceVariant,
        modifier = modifier,
    ) {
        Column(
            modifier = Modifier.padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Text(
                text = title,
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Text(
                text = value,
                style = MaterialTheme.typography.headlineMedium,
                color = valueColor,
            )
            Text(
                text = subtitle,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

@Composable
private fun FogPhaseAndStabilityCard(
    now: NowSituationalSummary,
    nowPoint: HourlyConsensusPoint,
) {
    val fogStatus = when {
        now.dewPointSpreadC < 1.5 -> tr("High fog / mist risk", "Hohes Nebel-/Dunstrisiko", "Alto rischio nebbia/foschia")
        now.dewPointSpreadC < 4.0 -> tr("Humid · valley haze possible", "Feucht · Taldunst möglich", "Umido · possibile foschia")
        else -> tr("Clear dew margin (dry)", "Klarer Abstand (trocken)", "Ampio margine (secco)")
    }
    val fogColor = when {
        now.dewPointSpreadC < 1.5 -> AmberWarm
        now.dewPointSpreadC < 4.0 -> SkyAccent
        else -> EmeraldOk
    }

    val phaseStatus = when {
        now.wetBulbC <= 0.5 -> tr("Solid snow margin (≤ 0.5°C)", "Sichere Schneephase (≤ 0.5°C)", "Margine neve solida (≤ 0.5°C)")
        now.wetBulbC <= 1.5 -> tr("Narrow sleet / wet-snow mix", "Grenzbereich Schneeregen", "Pioggia mista / neve bagnata")
        else -> tr(
            "Rain phase (+${"%.1f".format(now.wetBulbC - 0.5)}° above snow)",
            "Regenphase (+${"%.1f".format(now.wetBulbC - 0.5)}° über Schnee)",
            "Fase pioggia (+${"%.1f".format(now.wetBulbC - 0.5)}° sopra neve)",
        )
    }
    val phaseColor = when {
        now.wetBulbC <= 0.5 -> SkyAccent
        now.wetBulbC <= 1.5 -> AmberWarm
        else -> EmeraldOk
    }

    SurfaceCard(title = tr("Fog (ΔTd), Phase Margin & Stability", "Nebel (ΔTd), Schneephase & Stabilität", "Nebbia (ΔTd), fase neve e stabilità")) {
        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                ComparisonBannerBox(
                    label = tr("ΔTd Fog Spread", "ΔTd Taupunktdiff.", "ΔTd Scarto rugiada"),
                    primary = "${"%.1f".format(now.dewPointSpreadC)}°C",
                    secondary = "${tr("Dew", "Td", "Td")} ${"%.1f".format(nowPoint.dewPointC)}°C · $fogStatus",
                    accent = fogColor,
                    helpTopic = MetricHelpCatalog.DEW_SPREAD_FOG,
                    modifier = Modifier.weight(1f),
                )
                ComparisonBannerBox(
                    label = tr("Phase Margin (Tw)", "Feuchtkugel (Tw)", "Bulbo umido (Tw)"),
                    primary = "${"%.1f".format(now.wetBulbC)}°C",
                    secondary = phaseStatus,
                    accent = phaseColor,
                    helpTopic = MetricHelpCatalog.PHASE_MARGIN_WET_BULB,
                    modifier = Modifier.weight(1f),
                )
            }

            // Live Vertical Lapse Rate (dT/dz) & Valley Cold-Air Inversion Banner
            now.measuredLapseRateCPer100m?.let { rate ->
                val isInv = now.valleyInversionActive
                val lapseColor = if (isInv) AmberWarm else EmeraldOk
                val lapseHeadline = when {
                    rate > 0.0 -> tr(
                        "Valley Inversion Active (${signed(rate, 2)}°C / 100 m)",
                        "Talinversion aktiv (${signed(rate, 2)}°C / 100 m)",
                        "Inversione termica attiva (${signed(rate, 2)}°C / 100 m)",
                    )
                    isInv -> tr(
                        "Weak / Isothermal Lapse (${signed(rate, 2)}°C / 100 m)",
                        "Schwacher / Isothermer Gradient (${signed(rate, 2)}°C / 100 m)",
                        "Gradiente debole / isotermo (${signed(rate, 2)}°C / 100 m)",
                    )
                    else -> tr(
                        "Live Vertical Lapse: ${"%.2f".format(rate)}°C / 100 m",
                        "Vertikaler Gradient: ${"%.2f".format(rate)}°C / 100 m",
                        "Gradiente verticale live: ${"%.2f".format(rate)}°C / 100 m",
                    )
                }
                val lapseDetail = buildString {
                    now.lapseRatePairLabel?.let { append("$it · ") }
                    append(
                        when {
                            rate > 0.0 -> tr("Cold air pooled below warmer ridge air", "Kaltluftsee im Tal unter milder Höhenluft", "Aria fredda intrappolata a valle sotto aria mite")
                            isInv -> tr("Stagnant vertical column · mist / haze trapped", "Stagnierende Luftsäule · Dunst gefangen", "Colonna stagnante · foschia intrappolata")
                            else -> tr("Normal mountain-to-valley mixing", "Normale Durchmischung Berg ↔ Tal", "Rimescolamento verticale regolare")
                        },
                    )
                }
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(12.dp))
                        .background(if (isInv) AmberWarm.copy(alpha = 0.14f) else MaterialTheme.colorScheme.surface)
                        .padding(horizontal = 12.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        modifier = Modifier.weight(1f),
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Landscape,
                            contentDescription = null,
                            tint = lapseColor,
                            modifier = Modifier.size(18.dp),
                        )
                        Column {
                            Text(
                                text = lapseHeadline,
                                style = MaterialTheme.typography.bodyMedium,
                                color = if (isInv) AmberWarm else MaterialTheme.colorScheme.onSurface,
                                fontWeight = FontWeight.Medium,
                            )
                            Text(
                                text = lapseDetail,
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                    MetricHelpButton(topic = MetricHelpCatalog.VALLEY_INVERSION_LAPSE)
                }
            }

            val capeActive = now.maxCapeJKg >= 100.0
            val capeColor = when {
                now.maxCapeJKg >= 1000.0 -> CoralWarn
                capeActive -> AmberWarm
                else -> EmeraldOk
            }
            val capeDesc = when {
                now.maxCapeJKg >= 1500.0 -> tr("Strong convective energy — thunderstorm / hail risk", "Starke Labilität — Gewitter- / Hagelrisiko", "Forte energia convettiva — rischio temporali / grandine")
                now.maxCapeJKg >= 500.0 -> tr("Moderate instability — thunderstorms possible", "Mäßige Labilität — Gewitter möglich", "Instabilità moderata — temporali possibili")
                capeActive -> tr("Weak instability — brief heavy showers possible", "Schwache Labilität — kräftige Schauer möglich", "Debole instabilità — possibili rovesci")
                else -> tr("Stable atmosphere — no thunderstorm energy", "Stabile Schichtung — keine Gewitterenergie", "Atmosfera stabile — nessuna energia temporalesca")
            }

            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(12.dp))
                    .background(if (capeActive) capeColor.copy(alpha = 0.14f) else MaterialTheme.colorScheme.surface)
                    .padding(horizontal = 12.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    modifier = Modifier.weight(1f),
                ) {
                    Icon(Icons.Rounded.Air, contentDescription = null, tint = capeColor, modifier = Modifier.size(18.dp))
                    Column {
                        Text(
                            text = tr(
                                "Convective Energy (6h): CAPE ${now.maxCapeJKg.roundToInt()} J/kg",
                                "Konvektionsenergie (6h): CAPE ${now.maxCapeJKg.roundToInt()} J/kg",
                                "Energia convettiva (6h): CAPE ${now.maxCapeJKg.roundToInt()} J/kg",
                            ),
                            style = MaterialTheme.typography.bodyMedium,
                            color = if (capeActive) capeColor else MaterialTheme.colorScheme.onSurface,
                            fontWeight = FontWeight.Medium,
                        )
                        Text(
                            text = capeDesc,
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
                MetricHelpButton(topic = MetricHelpCatalog.CAPE_CONVECTIVE)
            }
        }
    }
}

@Composable
private fun ModelVsRealityCard(
    bundle: FusedForecastBundle,
    now: NowSituationalSummary,
) {
    val ref = now.referenceStation
    val nowConsensus = bundle.hourly.firstOrNull()
    val maxKm = StationConstants.OWN_STATION_MAX_KM.roundToInt()
    val maxDh = StationConstants.OWN_STATION_MAX_HEIGHT_DIFF_M.roundToInt()

    SurfaceCard(
        title = tr("Modelled vs. Nearby Reality Right Now", "Modell vs. Messstation aktuell", "Modelli vs. stazione reale adesso"),
        helpTopic = MetricHelpCatalog.MODEL_VS_REALITY,
    ) {
        if (ref == null || now.observedTempAdjustedC == null || nowConsensus == null) {
            Text(
                text = tr(
                    "No fresh weather station within $maxKm km and $maxDh m of height of ${bundle.location.name} right now (farther or higher stations were less accurate than the models in testing). Showing fused consensus values.",
                    "Aktuell keine Messstation im Umkreis von $maxKm km und $maxDh m Höhenunterschied um ${bundle.location.name} (weiter entfernte oder höhere Stationen waren im Test ungenauer als die Modelle). Zeige Konsenswerte.",
                    "Nessuna stazione aggiornata entro $maxKm km e $maxDh m di dislivello da ${bundle.location.name} al momento (stazioni più lontane o con più dislivello erano meno precise dei modelli nei test). Mostrati i valori di consenso.",
                ),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        } else {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                val ageMin = ((System.currentTimeMillis() / 1000L - ref.observedAtEpochSec) / 60L).coerceAtLeast(0)
                val elevDelta = ref.elevationM?.let { abs(it - bundle.location.elevationM) } ?: 0.0
                val signedElevDelta = now.referenceStationElevDeltaM ?: 0.0
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "${ref.name} · ${"%.1f".format(ref.distanceKm)} km",
                            style = MaterialTheme.typography.bodyMedium,
                            fontWeight = FontWeight.SemiBold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        Text(
                            text = buildString {
                                append("${ref.kind.badge} · ${tr("${ageMin}m ago", "vor ${ageMin}m", "${ageMin}m fa")}")
                                if (elevDelta > 20.0 && ref.elevationM != null) {
                                    val lapseTag = if (now.measuredLapseRateCPer100m != null) {
                                        tr("live lapse-adj", "Live-Höhenkorr.", "corr. quota live")
                                    } else {
                                        tr("lapse-adj", "höhenkorr.", "corr. quota")
                                    }
                                    append(" · $lapseTag (${ref.elevationM.roundToInt()} m)")
                                    if (elevDelta > 200.0) {
                                        val dir = if (signedElevDelta > 0.0) "+${elevDelta.roundToInt()}m" else "−${elevDelta.roundToInt()}m"
                                        append(" ($dir)")
                                    }
                                }
                            },
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    now.closestModelRightNow?.let { winner ->
                        Row(
                            modifier = Modifier
                                .clip(RoundedCornerShape(50))
                                .background(EmeraldOk.copy(alpha = 0.16f))
                                .padding(horizontal = 10.dp, vertical = 5.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(4.dp),
                        ) {
                            Icon(Icons.Rounded.Verified, contentDescription = null, tint = EmeraldOk, modifier = Modifier.size(14.dp))
                            Text(
                                text = "${tr("Best now", "Aktuell vorn", "Migliore ora")}: ${winner.shortName}",
                                style = MaterialTheme.typography.labelSmall,
                                color = EmeraldOk,
                                fontWeight = FontWeight.SemiBold,
                            )
                        }
                    }
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    ComparisonBannerBox(
                        label = "${tr("Measured", "Gemessen", "Misurato")} (${ref.kind.badge})",
                        primary = "${"%.1f".format(now.observedTempAdjustedC)}°C",
                        secondary = buildString {
                            if (ref.temperatureC != null && abs(ref.temperatureC - now.observedTempAdjustedC) >= 0.2) {
                                append("${tr("Raw", "Roh", "Grezzo")} ${"%.1f".format(ref.temperatureC)}° · ")
                            }
                            append(ref.windSpeedKmh?.let { "${it.roundToInt()} km/h" } ?: tr("Calm", "Windstill", "Calma"))
                        },
                        accent = EmeraldOk,
                        modifier = Modifier.weight(1f),
                    )
                    val cDelta = now.consensusVsObsDeltaC ?: 0.0
                    ComparisonBannerBox(
                        label = tr("Millibar Consensus", "Millibar-Konsens", "Consenso Millibar"),
                        primary = "${"%.1f".format(nowConsensus.tempC)}°C",
                        secondary = "Δ ${signed(cDelta, 1)}°C ${tr("vs station", "ggü. Station", "vs stazione")} · ${nowConsensus.windSpeedKmh.roundToInt()} km/h",
                        accent = SkyAccent,
                        modifier = Modifier.weight(1f),
                    )
                }

                if (now.modelResiduals.isNotEmpty()) {
                    HorizontalDivider(color = MaterialTheme.colorScheme.outline.copy(alpha = 0.25f))
                    Text(
                        text = tr(
                            "Live Model Error vs. Station (Model − Observed)",
                            "Aktuelle Modellabweichung zur Station (Modell − Messung)",
                            "Errore live dei modelli rispetto alla stazione (Modello − Osservato)",
                        ),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    val maxAbsT = max(2.0, now.modelResiduals.maxOf { abs(it.deltaTempC) })
                    Column(verticalArrangement = Arrangement.spacedBy(7.dp)) {
                        now.modelResiduals.forEach { res ->
                            ModelResidualRow(res = res, maxAbsTemp = maxAbsT)
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun ModelResidualRow(
    res: LiveModelResidual,
    maxAbsTemp: Double,
) {
    val absErr = abs(res.deltaTempC)
    val errColor = when {
        absErr <= 0.8 -> EmeraldOk
        absErr <= 2.0 -> AmberWarm
        else -> CoralWarn
    }
    val barFrac = (absErr / maxAbsTemp).toFloat().coerceIn(0.06f, 1f)

    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Box(
            modifier = Modifier
                .size(8.dp)
                .clip(CircleShape)
                .background(Color(res.modelId.colorHex)),
        )
        Text(
            text = res.modelId.shortName,
            style = MaterialTheme.typography.bodyMedium,
            fontWeight = if (res.absErrorRank == 1) FontWeight.SemiBold else FontWeight.Normal,
            modifier = Modifier.width(74.dp),
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        Box(
            modifier = Modifier
                .weight(1f)
                .height(6.dp)
                .clip(RoundedCornerShape(3.dp))
                .background(MaterialTheme.colorScheme.outline.copy(alpha = 0.22f)),
        ) {
            Box(
                modifier = Modifier
                    .fillMaxWidth(barFrac)
                    .height(6.dp)
                    .clip(RoundedCornerShape(3.dp))
                    .background(errColor),
            )
        }
        Text(
            text = "${"%.1f".format(res.modelTempC)}°",
            style = MaterialTheme.typography.bodyMedium,
            modifier = Modifier.width(44.dp),
        )
        Text(
            text = "${signed(res.deltaTempC, 1)}°",
            style = MaterialTheme.typography.labelMedium,
            color = errColor,
            fontWeight = FontWeight.SemiBold,
            modifier = Modifier.width(46.dp),
        )
    }
}

@Composable
private fun NearbyStationsCard(
    stations: List<LiveStationReading>,
    microclimateSpreadC: Double?,
    historyOfferMb: Int? = null,
    downloading: Boolean = false,
    onDownload: () -> Unit = {},
) {
    val subtitle = microclimateSpreadC?.takeIf { it >= 0.4 }?.let {
        tr(
            "${"%.1f".format(it)}°C microclimate spread",
            "${"%.1f".format(it)}°C Mikroklima-Spanne",
            "escursione locale ${"%.1f".format(it)}°C",
        )
    }
    SurfaceCard(
        title = tr("Nearby Live Stations (≤ 40 km)", "Live-Stationen im Umkreis (≤ 40 km)", "Stazioni live vicine (≤ 40 km)") +
            (subtitle?.let { " · $it" } ?: ""),
        helpTopic = MetricHelpCatalog.STATION_TRUST,
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            stations.forEachIndexed { idx, st ->
                val ageMin = ((System.currentTimeMillis() / 1000L - st.observedAtEpochSec) / 60L).coerceAtLeast(0)
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Row(
                        modifier = Modifier.weight(1f),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Icon(
                            imageVector = if (st.kind == LiveStationKind.AIRPORT_METAR) Icons.Rounded.Flight else Icons.Rounded.Sensors,
                            contentDescription = null,
                            tint = if (st.kind.isOfficialReference) SkyAccent else AmberWarm,
                            modifier = Modifier.size(18.dp),
                        )
                        Column {
                            Text(
                                text = st.name,
                                style = MaterialTheme.typography.bodyMedium,
                                fontWeight = FontWeight.Medium,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            Text(
                                text = buildString {
                                    append("${st.kind.badge} · ${"%.1f".format(st.distanceKm)} km")
                                    st.elevationM?.let { append(" · ${it.roundToInt()} m") }
                                    append(" · ${tr("${ageMin}m ago", "vor ${ageMin}m", "${ageMin}m fa")}")
                                    st.snowDepthCm?.takeIf { it >= 1.0 }?.let { append(" · ${tr("Snow", "Schnee", "Neve")} ${it.roundToInt()} cm") }
                                    st.flightCategory?.let { append(" · $it") }
                                    st.cloudCeilingM?.let { append(" (${tr("ceil", "Basis", "base")} ${it}m)") }
                                },
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                            stationTrustText(st)?.let { line ->
                                Text(
                                    text = line,
                                    style = MaterialTheme.typography.labelSmall,
                                    color = if (st.suspect) AmberWarm else MaterialTheme.colorScheme.onSurfaceVariant,
                                    maxLines = 2,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                        }
                    }
                    Column(horizontalAlignment = Alignment.End) {
                        Text(
                            text = st.temperatureC?.let { "${"%.1f".format(it)}°C" }
                                ?: st.pm25?.let { "PM2.5 ${"%.0f".format(it)}" }
                                ?: "—",
                            style = MaterialTheme.typography.titleMedium,
                        )
                        Text(
                            text = buildString {
                                st.relativeHumidityPct?.let { append("${tr("RH", "rF", "UR")} ${it.roundToInt()}%") }
                                st.windSpeedKmh?.let {
                                    if (isNotEmpty()) append(" · ")
                                    append("${it.roundToInt()} km/h ${compassLabel(st.windDirectionDeg)}")
                                }
                                if (isEmpty() && st.pm10 != null) append("PM10 ${"%.0f".format(st.pm10)} µg/m³")
                            },
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
                if (idx < stations.lastIndex) {
                    HorizontalDivider(color = MaterialTheme.colorScheme.outline.copy(alpha = 0.22f))
                }
            }
            // On mobile data the stations' two months of history wait for Wi-Fi; the user may fetch them now instead.
            if (historyOfferMb != null && stations.any { it.trustChecked && (it.trust == null || it.trust.level == TrustLevel.NOT_VERIFIABLE) }) {
                HorizontalDivider(color = MaterialTheme.colorScheme.outline.copy(alpha = 0.22f))
                Text(
                    text = tr(
                        "To check these stations for faults, Millibar compares them with their neighbours over about two months. On Wi-Fi it downloads that history by itself; on mobile data it is about $historyOfferMb MB once, then a few hundred kB per update.",
                        "Um diese Stationen auf Fehler zu prüfen, vergleicht Millibar sie etwa zwei Monate lang mit ihren Nachbarn. Im WLAN lädt es diesen Verlauf selbst; über mobile Daten sind es einmalig etwa $historyOfferMb MB, danach einige hundert kB pro Aktualisierung.",
                        "Per controllare queste stazioni, Millibar le confronta con le vicine su circa due mesi. In Wi-Fi scarica questo storico da sé; con i dati mobili sono circa $historyOfferMb MB una volta, poi qualche centinaio di kB per aggiornamento.",
                    ),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                TextButton(onClick = onDownload, enabled = !downloading) {
                    Text(
                        if (downloading) {
                            tr("Downloading station history…", "Stationsverlauf wird geladen…", "Download dello storico in corso…")
                        } else {
                            tr("Download now (about $historyOfferMb MB)", "Jetzt laden (etwa $historyOfferMb MB)", "Scarica ora (circa $historyOfferMb MB)")
                        },
                    )
                }
            }
        }
    }
}

@Composable
private fun AlpineAndRegionalWindCard(alpine: AlpineRegionalSummary) {
    SurfaceCard(
        title = tr("Alpine, Snow & Regional Wind Diagnostics", "Alpen-, Schnee- & Regionalwind-Diagnose", "Diagnostica alpina, neve e venti regionali"),
        helpTopic = MetricHelpCatalog.SNOW_LINE_AND_FOEHN,
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                ComparisonBannerBox(
                    label = tr("Snowpack & 24h Snow", "Schneehöhe & 24h Neuschnee", "Manto nevoso e neve 24h"),
                    primary = if (alpine.observedStationSnowDepthCm != null) {
                        "${alpine.observedStationSnowDepthCm.roundToInt()} cm ${tr("obs", "Mess.", "oss.")}"
                    } else if (alpine.modelSnowDepthCm >= 0.5) {
                        "${alpine.modelSnowDepthCm.roundToInt()} cm"
                    } else {
                        "0 cm"
                    },
                    secondary = buildString {
                        append("${tr("24h new", "24h neu", "Nuova 24h")}: ${"%.1f".format(alpine.freshSnow24hCm)} cm")
                        alpine.observedSnowStationName?.let { append(" · ${it.take(18)}") }
                    },
                    accent = SkyAccent,
                    modifier = Modifier.weight(1f),
                )
                ComparisonBannerBox(
                    label = tr("Snow Line vs 0°C Level", "Schneefall- vs. 0°C-Grenze", "Quota neve vs. Zero termico"),
                    primary = alpine.snowLineWetBulbM?.let { "${it.roundToInt()} m" }
                        ?: alpine.freezingLevelM?.let { "${it.roundToInt()} m" } ?: "—",
                    secondary = buildString {
                        alpine.freezingLevelM?.let { append("0°C ${it.roundToInt()} m · ") }
                        append("${tr("Gusts", "Böen", "Raffiche")} ${alpine.ridgeWindPeakKmh.roundToInt()} km/h")
                    },
                    accent = EmeraldOk,
                    helpTopic = MetricHelpCatalog.SNOW_LINE_AND_FOEHN,
                    modifier = Modifier.weight(1f),
                )
            }

            // Foehn / Favonio / Bora Regional Pressure-Gradient Regimes
            alpine.regionalWinds.forEach { regime ->
                val col = if (regime.active) AmberWarm else MaterialTheme.colorScheme.onSurfaceVariant
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(12.dp))
                        .background(if (regime.active) AmberWarm.copy(alpha = 0.14f) else MaterialTheme.colorScheme.surface)
                        .padding(12.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            Icon(Icons.Rounded.Air, contentDescription = null, tint = col, modifier = Modifier.size(16.dp))
                            Text(
                                text = "${regime.name} (${regime.gradientPairLabel})",
                                style = MaterialTheme.typography.bodyMedium,
                                fontWeight = FontWeight.SemiBold,
                            )
                        }
                        Text(
                            text = regime.severityLabel,
                            style = MaterialTheme.typography.labelSmall,
                            color = col,
                            fontWeight = FontWeight.SemiBold,
                        )
                    }
                    Text(
                        text = regime.description,
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }

            // Official Avalanche Bulletin (Euregio CAAMLv6 / ARPAV Dolomiti / LWD Bayern)
            alpine.avalanche?.let { av ->
                val avColor = when (av.dangerLevel) {
                    1 -> EmeraldOk
                    2 -> Color(0xFFFACC15)
                    3 -> AmberWarm
                    else -> CoralWarn
                }
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(12.dp))
                        .background(avColor.copy(alpha = 0.14f))
                        .padding(12.dp),
                    verticalArrangement = Arrangement.spacedBy(5.dp),
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                            modifier = Modifier.weight(1f),
                        ) {
                            Icon(Icons.Rounded.Landscape, contentDescription = null, tint = avColor, modifier = Modifier.size(18.dp))
                            Column {
                                Text(
                                    text = "${tr("Avalanche Danger", "Lawinengefahr", "Pericolo valanghe")} ${av.dangerLabel}",
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = avColor,
                                    fontWeight = FontWeight.Bold,
                                )
                                Text(
                                    text = "${av.regionName} · ${av.source}",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                        }
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            av.elevationBand?.let { band ->
                                Text(
                                    text = band,
                                    style = MaterialTheme.typography.labelSmall,
                                    color = avColor,
                                    fontWeight = FontWeight.SemiBold,
                                )
                            }
                            MetricHelpButton(topic = MetricHelpCatalog.AVALANCHE_EAWS)
                        }
                    }
                    val metaLine = listOfNotNull(
                        av.primaryProblem?.let { "${tr("Problem", "Problem", "Problema")}: $it" },
                        av.aspects.takeIf { it.isNotEmpty() }?.let { "${tr("Aspects", "Expositionen", "Esposizioni")}: ${it.joinToString(",")}" },
                    ).joinToString(" · ")
                    if (metaLine.isNotEmpty()) {
                        Text(
                            text = metaLine,
                            style = MaterialTheme.typography.labelMedium,
                            fontWeight = FontWeight.Medium,
                        )
                    }
                    if (av.highlights.isNotBlank()) {
                        Text(
                            text = av.highlights,
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun AirQualityDeepCard(aqNow: AirQualityNowSummary) {
    val snap = aqNow.camsSnapshot
    val off = aqNow.officialStation
    val aqi = snap.europeanAqi ?: 0
    val aqiColor = when {
        aqi <= 25 -> EmeraldOk
        aqi <= 50 -> SkyAccent
        aqi <= 75 -> AmberWarm
        else -> CoralWarn
    }
    val offBadge = tr("Official", "Offiziell", "Ufficiale")

    SurfaceCard(
        title = tr("Air Quality — Pollutants & Good-to-Bad Ranges", "Luftqualität — Schadstoffe & Skalen", "Qualità dell'aria — Inquinanti e fasce"),
        helpTopic = MetricHelpCatalog.AIR_QUALITY_TIERS,
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Box(
                        modifier = Modifier
                            .clip(RoundedCornerShape(14.dp))
                            .background(aqiColor.copy(alpha = 0.18f))
                            .padding(horizontal = 14.dp, vertical = 8.dp),
                    ) {
                        Text(
                            text = "EAQI $aqi",
                            style = MaterialTheme.typography.titleMedium,
                            color = aqiColor,
                            fontWeight = FontWeight.Bold,
                        )
                    }
                    Column {
                        Text(
                            text = "${aqNow.aqiCategory} · ${tr("Driver", "Hauptfaktor", "Inquinante guida")}: ${aqNow.dominantPollutant}",
                            style = MaterialTheme.typography.bodyMedium,
                            fontWeight = FontWeight.SemiBold,
                        )
                        Text(
                            text = "${tr("Best ventilation", "Beste Lüftungszeit", "Finestra migliore ricambio aria")}: ${aqNow.bestVentilationWindow}",
                            style = MaterialTheme.typography.labelSmall,
                            color = EmeraldOk,
                        )
                    }
                }
            }

            // Visual Good-to-Bad 5-band legend + per-pollutant EEA range bars
            GoodToBadLegendStrip()

            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                (off?.pm25 ?: snap.pm25)?.let { v ->
                    PollutantRangeRow(
                        spec = PollutantScales.PM25,
                        value = v,
                        sourceBadge = if (off?.pm25 != null) offBadge else "CAMS",
                    )
                }
                (off?.pm10 ?: snap.pm10)?.let { v ->
                    PollutantRangeRow(
                        spec = PollutantScales.PM10,
                        value = v,
                        sourceBadge = if (off?.pm10 != null) offBadge else "CAMS",
                    )
                }
                (off?.no2 ?: snap.no2)?.let { v ->
                    PollutantRangeRow(
                        spec = PollutantScales.NO2,
                        value = v,
                        sourceBadge = if (off?.no2 != null) offBadge else "CAMS",
                    )
                }
                (off?.ozone ?: snap.ozone)?.let { v ->
                    PollutantRangeRow(
                        spec = PollutantScales.OZONE,
                        value = v,
                        sourceBadge = if (off?.ozone != null) offBadge else "CAMS",
                    )
                }
                (off?.so2 ?: snap.so2)?.let { v ->
                    PollutantRangeRow(
                        spec = PollutantScales.SO2,
                        value = v,
                        sourceBadge = if (off?.so2 != null) offBadge else "CAMS",
                    )
                }
                (off?.coUgM3 ?: snap.co)?.let { v ->
                    PollutantRangeRow(
                        spec = PollutantScales.CO,
                        value = v,
                        sourceBadge = if (off?.coUgM3 != null) offBadge else "CAMS",
                    )
                }
                snap.dust?.let { v ->
                    PollutantRangeRow(
                        spec = PollutantScales.DUST,
                        value = v,
                        sourceBadge = "CAMS",
                    )
                }
                snap.aerosolOpticalDepth?.let { v ->
                    PollutantRangeRow(
                        spec = PollutantScales.AOD,
                        value = v,
                        sourceBadge = "CAMS",
                    )
                }
            }

            // Tier 2: Official Regulatory Ground Station (UBA Germany v4 / ARPA Lombardia Official <= 40 km)
            off?.let { station ->
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(14.dp))
                        .background(MaterialTheme.colorScheme.surface)
                        .padding(12.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    Text(
                        text = "${tr("Official Station", "Offizielle Messstation", "Stazione ufficiale")}: ${station.stationName} (${"%.1f".format(station.distanceKm)} km · ${station.networkLabel})",
                        style = MaterialTheme.typography.labelSmall,
                        color = SkyAccent,
                        fontWeight = FontWeight.SemiBold,
                    )
                    aqNow.deltaPm10OfficialVsCams?.let { d10 ->
                        Text(
                            text = "ΔPM10 vs CAMS 11 km: ${signed(d10, 1)} µg/m³" +
                                if (station.settingLabel.isNotBlank()) " (${station.settingLabel})" else "",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }

            // Tier 3: Street-level Sensor.Community vs CAMS 11 km comparison
            if (aqNow.streetPm25 != null || aqNow.streetPm10 != null) {
                val streetWord = tr("Street", "Straße", "Strada")
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(14.dp))
                        .background(MaterialTheme.colorScheme.surface)
                        .padding(12.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Text(
                        text = tr(
                            "Modelled Background (CAMS 11 km) vs. Local Street (${aqNow.streetSensorCount} ${plural(aqNow.streetSensorCount, "outdoor sensor", "outdoor sensors")})",
                            "Hintergrundmodell (CAMS 11 km) vs. Straßenmessung (${aqNow.streetSensorCount} ${plural(aqNow.streetSensorCount, "Sensor", "Sensoren")})",
                            "Fondo modellato (CAMS 11 km) vs. Sensori stradali (${aqNow.streetSensorCount} ${plural(aqNow.streetSensorCount, "sensore esterno", "sensori esterni")})",
                        ),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Text(
                            text = "PM2.5: CAMS ${snap.pm25?.let { "%.1f".format(it) } ?: "—"} vs $streetWord ${aqNow.streetPm25?.let { "%.1f".format(it) } ?: "—"} µg/m³",
                            style = MaterialTheme.typography.bodyMedium,
                        )
                        aqNow.deltaPm25StreetVsCams?.let { d ->
                            Text(
                                text = "${signed(d, 1)} µg/m³",
                                style = MaterialTheme.typography.labelMedium,
                                color = if (abs(d) <= 5.0) EmeraldOk else AmberWarm,
                                fontWeight = FontWeight.SemiBold,
                            )
                        }
                    }
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Text(
                            text = "PM10:  CAMS ${snap.pm10?.let { "%.1f".format(it) } ?: "—"} vs $streetWord ${aqNow.streetPm10?.let { "%.1f".format(it) } ?: "—"} µg/m³",
                            style = MaterialTheme.typography.bodyMedium,
                        )
                        aqNow.deltaPm10StreetVsCams?.let { d ->
                            Text(
                                text = "${signed(d, 1)} µg/m³",
                                style = MaterialTheme.typography.labelMedium,
                                color = if (abs(d) <= 10.0) EmeraldOk else AmberWarm,
                                fontWeight = FontWeight.SemiBold,
                            )
                        }
                    }
                    if (aqNow.streetHumidityWarning) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            Icon(Icons.Rounded.Warning, contentDescription = null, tint = AmberWarm, modifier = Modifier.size(14.dp))
                            Text(
                                text = tr(
                                    "RH > 75%: low-cost laser PM sensors may over-read humid mist droplets.",
                                    "rF > 75 %: Optische Lasersensoren können feuchte Nebeltröpfchen überschätzen.",
                                    "UR > 75%: i sensori laser economici possono sovrastimare per le goccioline d'umidità.",
                                ),
                                style = MaterialTheme.typography.labelSmall,
                                color = AmberWarm,
                            )
                        }
                    }
                }
            }

            HorizontalDivider(color = MaterialTheme.colorScheme.outline.copy(alpha = 0.22f))
            if (aqNow.activePollens.isEmpty()) {
                Text(
                    text = tr(
                        "Pollen: Inactive (< 5 grains/m³ across all 6 European species)",
                        "Pollenflug: Inaktiv (< 5 Pollen/m³ bei allen 6 Leitarten)",
                        "Pollini: Assenti (< 5 granuli/m³ su tutte le 6 specie europee)",
                    ),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            } else {
                val pollenWord = tr("Pollen", "Pollen", "Polline")
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    aqNow.activePollens.forEach { (name, grains) ->
                        AqMiniPill(
                            label = "$name $pollenWord",
                            value = "${grains.roundToInt()} gr/m³",
                            highlight = grains >= 30.0,
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun AstronomyAndDaylightCard(astro: AstronomySummary) {
    val daylightHours = astro.daylightSeconds / 3600L
    val daylightMins = (astro.daylightSeconds % 3600L) / 60L
    val absDelta = abs(astro.daylightDeltaVsYesterdaySec)
    val dMin = absDelta / 60L
    val dSec = absDelta % 60L
    val deltaSign = if (astro.daylightDeltaVsYesterdaySec >= 0L) "+" else "−"
    val deltaColor = if (astro.daylightDeltaVsYesterdaySec >= 0L) EmeraldOk else AmberWarm

    SurfaceCard(title = tr("Sun, Daylight & Lunar Phase", "Sonne, Tageslänge & Mondphase", "Sole, durata del giorno e fase lunare")) {
        Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
            SolarHorizonArcChart(astronomy = astro)

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                AstroTimeItem(
                    label = tr("Sunrise", "Aufgang", "Alba"),
                    time = astro.sunriseEpochSec?.let { formatLocalHour(it) } ?: "—",
                    sub = astro.civilDawnEpochSec?.let { "${tr("Dawn", "Dämmerung", "Crepuscolo")} ${formatLocalHour(it)}" } ?: "",
                )
                AstroTimeItem(
                    label = tr("Solar Noon", "Sonnenhöchststand", "Mezzogiorno solare"),
                    time = formatLocalHour(astro.solarNoonEpochSec),
                    sub = "Max ${"%.1f".format(astro.maxSunElevationDeg)}°",
                    alignCenter = true,
                )
                AstroTimeItem(
                    label = tr("Sunset", "Untergang", "Tramonto"),
                    time = astro.sunsetEpochSec?.let { formatLocalHour(it) } ?: "—",
                    sub = astro.civilDuskEpochSec?.let { "${tr("Dusk", "Abenddämm.", "Crepuscolo")} ${formatLocalHour(it)}" } ?: "",
                    alignEnd = true,
                )
            }

            // Real 3D Mountain Horizon Direct Sunlight (shown whenever peaks block >= 10 min)
            val tRise = astro.terrainSunriseEpochSec
            val tSet = astro.terrainSunsetEpochSec
            val tDaySec = astro.terrainDaylightSeconds
            val riseDelaySec = if (tRise != null && astro.sunriseEpochSec != null) {
                (tRise - astro.sunriseEpochSec).coerceAtLeast(0L)
            } else 0L
            val setAdvanceSec = if (tSet != null && astro.sunsetEpochSec != null) {
                (astro.sunsetEpochSec - tSet).coerceAtLeast(0L)
            } else 0L
            val totalBlockedSec = if (tDaySec != null) {
                (astro.daylightSeconds - tDaySec).coerceAtLeast(0L)
            } else 0L
            val showAllDayShade = tDaySec == 0L && astro.maxBlockingPeakAngleDeg >= 5.0
            val showMountainHorizon = showAllDayShade ||
                (tRise != null && tSet != null && (riseDelaySec >= 600L || setAdvanceSec >= 600L || totalBlockedSec >= 600L))

            if (showMountainHorizon) {
                val blockedHours = totalBlockedSec / 3600L
                val blockedMins = (totalBlockedSec % 3600L) / 60L
                val blockedLabel = if (blockedHours > 0L) "${blockedHours}h ${blockedMins}m" else "${blockedMins}m"
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(12.dp))
                        .background(AmberWarm.copy(alpha = 0.12f))
                        .padding(horizontal = 12.dp, vertical = 9.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        modifier = Modifier.weight(1f),
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Landscape,
                            contentDescription = null,
                            tint = AmberWarm,
                            modifier = Modifier.size(18.dp),
                        )
                        Column {
                            Text(
                                text = if (showAllDayShade) {
                                    tr("Mountain Horizon: Shaded all day", "Berghorizont: Ganztägig im Schatten", "Orizzonte montano: In ombra tutto il giorno")
                                } else {
                                    "${tr("Mountain Horizon", "Berghorizont", "Sole orografico")}: ${formatLocalHour(tRise!!)} – ${formatLocalHour(tSet!!)}"
                                },
                                style = MaterialTheme.typography.bodyMedium,
                                color = AmberWarm,
                                fontWeight = FontWeight.SemiBold,
                            )
                            Text(
                                text = if (showAllDayShade) {
                                    tr(
                                        "Peaks up to ${astro.maxBlockingPeakAngleDeg.roundToInt()}° block direct sun today",
                                        "Berggipfel bis ${astro.maxBlockingPeakAngleDeg.roundToInt()}° schatten die Sonne heute ganz ab",
                                        "Vette fino a ${astro.maxBlockingPeakAngleDeg.roundToInt()}° bloccano il sole diretto oggi",
                                    )
                                } else {
                                    tr(
                                        "−$blockedLabel direct sun vs flat horizon · peaks up to ${astro.maxBlockingPeakAngleDeg.roundToInt()}°",
                                        "−$blockedLabel direkte Sonne ggü. flachem Horizont · Gipfel bis ${astro.maxBlockingPeakAngleDeg.roundToInt()}°",
                                        "−$blockedLabel di sole diretto rispetto all'orizzonte piatto · vette fino a ${astro.maxBlockingPeakAngleDeg.roundToInt()}°",
                                    )
                                },
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                    MetricHelpButton(topic = MetricHelpCatalog.TERRAIN_HORIZON_SUN)
                }
            }

            HorizontalDivider(color = MaterialTheme.colorScheme.outline.copy(alpha = 0.22f))

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Icon(Icons.Rounded.WbTwilight, contentDescription = null, tint = AmberWarm, modifier = Modifier.size(18.dp))
                    Column {
                        Text(
                            text = "${tr("Daylight", "Tageslänge", "Luce diurna")} ${daylightHours}h ${daylightMins}m",
                            style = MaterialTheme.typography.bodyMedium,
                            fontWeight = FontWeight.SemiBold,
                        )
                        Text(
                            text = tr(
                                "${deltaSign}${dMin}m ${"%02d".format(dSec)}s vs yesterday · Sun ${"%.1f".format(astro.currentSunElevationDeg)}°",
                                "${deltaSign}${dMin}m ${"%02d".format(dSec)}s ggü. gestern · Sonne ${"%.1f".format(astro.currentSunElevationDeg)}°",
                                "${deltaSign}${dMin}m ${"%02d".format(dSec)}s vs ieri · Sole ${"%.1f".format(astro.currentSunElevationDeg)}°",
                            ),
                            style = MaterialTheme.typography.labelSmall,
                            color = deltaColor,
                        )
                    }
                }

                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Icon(Icons.Rounded.NightsStay, contentDescription = null, tint = SkyAccent, modifier = Modifier.size(18.dp))
                    Column(horizontalAlignment = Alignment.End) {
                        Text(
                            text = astro.moon.phaseName,
                            style = MaterialTheme.typography.bodyMedium,
                            fontWeight = FontWeight.Medium,
                        )
                        Text(
                            text = tr(
                                "${astro.moon.illuminationPct}% lit · Day ${"%.1f".format(astro.moon.synodicAgeDays)}",
                                "${astro.moon.illuminationPct}% beleuchtet · Tag ${"%.1f".format(astro.moon.synodicAgeDays)}",
                                "${astro.moon.illuminationPct}% illum. · Giorno ${"%.1f".format(astro.moon.synodicAgeDays)}",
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

@Composable
private fun AstroTimeItem(
    label: String,
    time: String,
    sub: String,
    alignCenter: Boolean = false,
    alignEnd: Boolean = false,
) {
    val alignment = when {
        alignEnd -> Alignment.End
        alignCenter -> Alignment.CenterHorizontally
        else -> Alignment.Start
    }
    Column(horizontalAlignment = alignment) {
        Text(label, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Text(time, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
        if (sub.isNotEmpty()) {
            Text(sub, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

@Composable
private fun RadiationAndUvCard(
    rad: RadiationNowSummary,
    astronomy: AstronomySummary?,
) {
    SurfaceCard(title = tr("Total Solar Radiation & UV (Now + 24h Forecast)", "Globalstrahlung & UV-Index (Jetzt + 24h)", "Radiazione solare globale e UV (Ora + 24h)")) {
        Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                ComparisonBannerBox(
                    label = tr("Total Radiation Now", "Strahlung aktuell", "Radiazione attuale"),
                    primary = "${rad.currentTotalWm2.roundToInt()} W/m²",
                    secondary = buildString {
                        append("${tr("Peak 24h", "24h-Max", "Picco 24h")}: ${rad.maxTodayTotalWm2.roundToInt()} W/m²")
                        astronomy?.let { append(" · ${tr("Sun", "Sonne", "Sole")} ${"%.1f".format(it.currentSunElevationDeg)}°") }
                    },
                    accent = AmberWarm,
                    modifier = Modifier.weight(1f),
                )
                val uv = rad.uvIndex
                ComparisonBannerBox(
                    label = tr("UV Index Now", "UV-Index aktuell", "Indice UV attuale"),
                    primary = uv?.let { "%.1f".format(it) } ?: "—",
                    secondary = buildString {
                        rad.uvClearSky?.let { append("${tr("Clear-sky", "Wolkenlos", "Cielo sereno")} ${"%.1f".format(it)} · ") }
                        append(rad.uvProtectionWindow)
                    },
                    accent = SkyAccent,
                    modifier = Modifier.weight(1f),
                )
            }

            rad.uvIndex?.let { uv ->
                PollutantRangeRow(
                    spec = PollutantScales.UV,
                    value = uv,
                    overrideBandLabels = UvBandLabels,
                )
            }

            if (rad.satelliteObservedWm2 != null && rad.satelliteEpochHour != null) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(12.dp))
                        .background(MaterialTheme.colorScheme.surface)
                        .padding(horizontal = 12.dp, vertical = 9.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        modifier = Modifier.weight(1f),
                    ) {
                        Icon(Icons.Rounded.WbSunny, contentDescription = null, tint = AmberWarm, modifier = Modifier.size(16.dp))
                        Column {
                            Text(
                                text = tr(
                                    "Meteosat Satellite Check (${formatLocalHour(rad.satelliteEpochHour)})",
                                    "Meteosat-Satellitenabgleich (${formatLocalHour(rad.satelliteEpochHour)})",
                                    "Controllo satellitare Meteosat (${formatLocalHour(rad.satelliteEpochHour)})",
                                ),
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                            Text(
                                text = buildString {
                                    append("${tr("Observed", "Gemessen", "Osservato")} ${rad.satelliteObservedWm2.roundToInt()} W/m²")
                                    rad.modelledAtSatelliteHourWm2?.let { mod ->
                                        append(" vs ${tr("Modelled", "Modell", "Modellato")} ${mod.roundToInt()} W/m²")
                                    }
                                },
                                style = MaterialTheme.typography.bodyMedium,
                            )
                        }
                    }
                    rad.modelledAtSatelliteHourWm2?.let { mod ->
                        val diff = mod - rad.satelliteObservedWm2
                        Text(
                            text = "${signed(diff, 0)} W/m²",
                            style = MaterialTheme.typography.labelMedium,
                            color = if (abs(diff) <= 50.0) EmeraldOk else AmberWarm,
                            fontWeight = FontWeight.SemiBold,
                        )
                    }
                }
            }

            RadiationAndUvChart(
                hourlyTotalWm2 = rad.hourlyTotalWm2,
                hourlyUv = rad.hourlyUv,
            )
        }
    }
}

@Composable
private fun ComparisonBannerBox(
    label: String,
    primary: String,
    secondary: String,
    accent: Color,
    helpTopic: MetricHelpTopic? = null,
    modifier: Modifier = Modifier,
) {
    Surface(
        shape = RoundedCornerShape(14.dp),
        color = MaterialTheme.colorScheme.surface,
        modifier = modifier,
    ) {
        Column(
            modifier = Modifier.padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(3.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = label,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
                if (helpTopic != null) {
                    MetricHelpButton(topic = helpTopic)
                }
            }
            Text(
                text = primary,
                style = MaterialTheme.typography.headlineMedium,
                color = accent,
            )
            Text(
                text = secondary,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

@Composable
private fun AqMiniPill(
    label: String,
    value: String,
    highlight: Boolean = false,
) {
    val bg = if (highlight) AmberWarm.copy(alpha = 0.16f) else MaterialTheme.colorScheme.surface
    val fg = if (highlight) AmberWarm else MaterialTheme.colorScheme.onSurface
    Row(
        modifier = Modifier
            .clip(RoundedCornerShape(10.dp))
            .background(bg)
            .padding(horizontal = 10.dp, vertical = 6.dp),
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(text = label, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Text(text = value, style = MaterialTheme.typography.labelMedium, color = fg, fontWeight = FontWeight.SemiBold)
    }
}

private fun signed(value: Double, decimals: Int): String {
    val sign = if (value >= 0.0) "+" else ""
    return "$sign${"%.${decimals}f".format(value)}"
}

/** The on-device checks' verdict on a station's temperature, in a sentence (dev app Format.trustText). Null where the checks do not look. */
private fun stationTrustText(st: LiveStationReading): String? = trustText(st.trust, st.trustChecked)

/** The same sentence for any rating (also the Models tab's station overview). Null where the checks do not look. */
internal fun trustText(trust: com.millibar.app.domain.trust.Rating?, checked: Boolean): String? {
    if (!checked) return null
    val r = trust ?: return tr(
        "Not checked yet. Millibar needs at least a day of its own history.",
        "Noch nicht geprüft. Millibar braucht mindestens einen Tag eigenen Verlauf.",
        "Non ancora controllata. A Millibar serve almeno un giorno di storico proprio.",
    )
    val d = r.days; val n = r.neighbours
    val days = tr("$d ${plural(d, "day", "days")}", "$d ${plural(d, "Tag", "Tage")}", "$d ${plural(d, "giorno", "giorni")}")
    val near = tr(
        "$n ${plural(n, "comparable station", "comparable stations")}",
        "$n ${plural(n, "vergleichbare Station", "vergleichbare Stationen")}",
        "$n ${plural(n, "stazione confrontabile", "stazioni confrontabili")}",
    )
    return when (r.level) {
        TrustLevel.GOOD -> tr("No fault found ($days of history, $near).", "Kein Fehler gefunden ($days Verlauf, $near).", "Nessun difetto trovato ($days di storico, $near).")
        TrustLevel.NOT_VERIFIABLE -> when {
            n < Trust.NEIGHBOURS -> tr(
                "Cannot be verified: too few comparable stations ($near, five are needed).",
                "Nicht überprüfbar: zu wenige vergleichbare Stationen ($near, fünf sind nötig).",
                "Non verificabile: troppo poche stazioni confrontabili ($near, ne servono cinque).",
            )
            d < 31 -> tr(
                "Cannot be verified yet: $days of history, about a month is needed.",
                "Noch nicht überprüfbar: $days Verlauf, etwa ein Monat ist nötig.",
                "Non ancora verificabile: $days di storico, serve circa un mese.",
            )
            else -> tr(
                "Cannot be verified now: gaps in its recent reports ($days of history, $near).",
                "Derzeit nicht überprüfbar: Lücken in den letzten Meldungen ($days Verlauf, $near).",
                "Al momento non verificabile: vuoti nei dati recenti ($days di storico, $near).",
            )
        }
        TrustLevel.SUSPECT -> (listOf(tr("Under suspicion.", "Unter Verdacht.", "Sospetta.")) +
            r.evidence.filter { it.outcome == Outcome.FAILED }.map(::trustFailure)).joinToString(" ")
    }
}

private fun trustFailure(e: Evidence): String {
    val x = e.amount ?: 0.0
    val size = "%.1f".format(abs(x))
    return when (e.check) {
        TrustCheck.STUCK -> tr("The value has not moved for at least twelve hours.", "Der Wert hat sich mindestens zwölf Stunden lang nicht bewegt.", "Il valore è fermo da almeno dodici ore.")
        TrustCheck.NEIGHBOURS -> if (x > 0) {
            tr("Over the last day it was $size° warmer than it usually is compared with its neighbours.", "Im letzten Tag war sie $size° wärmer, als sie es im Vergleich zu den Nachbarn sonst ist.", "Nell'ultimo giorno era $size° più calda di quanto sia di solito rispetto alle vicine.")
        } else {
            tr("Over the last day it was $size° colder than it usually is compared with its neighbours.", "Im letzten Tag war sie $size° kälter, als sie es im Vergleich zu den Nachbarn sonst ist.", "Nell'ultimo giorno era $size° più fredda di quanto sia di solito rispetto alle vicine.")
        }
        TrustCheck.STEP -> tr("Its level changed by $size° within the last weeks.", "Ihr Niveau hat sich in den letzten Wochen um $size° geändert.", "Il suo livello è cambiato di $size° nelle ultime settimane.")
        TrustCheck.OVERHEATING -> if (x > 0) {
            tr("It runs $size° too warm on clear days.", "An klaren Tagen misst sie $size° zu warm.", "Nei giorni sereni misura $size° in più.")
        } else {
            tr("It runs $size° too cold on clear days.", "An klaren Tagen misst sie $size° zu kalt.", "Nei giorni sereni misura $size° in meno.")
        }
        TrustCheck.CLOCK -> {
            val h = abs(x).roundToInt()
            if (x > 0) {
                tr("Its clock seems $h ${plural(h, "hour", "hours")} late.", "Ihre Uhr scheint $h ${plural(h, "Stunde", "Stunden")} nachzugehen.", "Il suo orologio sembra indietro di $h ${plural(h, "ora", "ore")}.")
            } else {
                tr("Its clock seems $h ${plural(h, "hour", "hours")} early.", "Ihre Uhr scheint $h ${plural(h, "Stunde", "Stunden")} vorzugehen.", "Il suo orologio sembra avanti di $h ${plural(h, "ora", "ore")}.")
            }
        }
        TrustCheck.RAIN_TOTAL -> "%.0f".format(x * 100).let { p ->
            tr("It reported $p % of the rain of its neighbours in 30 days.", "Sie meldete in 30 Tagen $p % des Regens ihrer Nachbarn.", "In 30 giorni ha registrato il $p % della pioggia delle vicine.")
        }
        TrustCheck.SHIFT -> {
            val h = abs(x).roundToInt()
            if (x > 0) {
                tr("Its readings run about $h ${plural(h, "hour", "hours")} behind its neighbours'.", "Ihre Werte laufen etwa $h ${plural(h, "Stunde", "Stunden")} hinter denen der Nachbarn her.", "I suoi valori sono in ritardo di circa $h ${plural(h, "ora", "ore")} rispetto alle vicine.")
            } else {
                tr("Its readings run about $h ${plural(h, "hour", "hours")} ahead of its neighbours'.", "Ihre Werte laufen etwa $h ${plural(h, "Stunde", "Stunden")} denen der Nachbarn voraus.", "I suoi valori sono in anticipo di circa $h ${plural(h, "ora", "ore")} rispetto alle vicine.")
            }
        }
        TrustCheck.NOW -> if (x > 0) {
            tr("Its current reading is $size° warmer than its neighbours'.", "Ihr aktueller Wert ist $size° wärmer als der ihrer Nachbarn.", "Il valore attuale è $size° più caldo di quello delle vicine.")
        } else {
            tr("Its current reading is $size° colder than its neighbours'.", "Ihr aktueller Wert ist $size° kälter als der ihrer Nachbarn.", "Il valore attuale è $size° più freddo di quello delle vicine.")
        }
    }
}

/** Today at a glance for the Now tab: Millibar's temperature for this hour, the sky, feels-like and today's high and low. */
@Composable
private fun NowTodayLine(bundle: FusedForecastBundle, nowPoint: HourlyConsensusPoint) {
    val today = remember(bundle.daily, bundle.fetchedAtEpochSec, bundle.timezoneId) {
        val zone = runCatching { java.time.ZoneId.of(bundle.timezoneId) }.getOrDefault(java.time.ZoneId.systemDefault())
        val iso = java.time.Instant.ofEpochSecond(bundle.fetchedAtEpochSec).atZone(zone).toLocalDate().toString()
        bundle.daily.firstOrNull { it.dateIso == iso }
    }
    Row(
        modifier = Modifier.fillMaxWidth().padding(horizontal = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        ConditionIcon(condition = nowPoint.condition, size = 28.dp)
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = "${nowPoint.tempC.roundToInt()}° · ${nowPoint.condition.label}",
                style = MaterialTheme.typography.titleMedium,
                color = MaterialTheme.colorScheme.onSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                text = buildString {
                    append(tr("Feels ${nowPoint.apparentTempC.roundToInt()}°", "Gefühlt ${nowPoint.apparentTempC.roundToInt()}°", "Percepita ${nowPoint.apparentTempC.roundToInt()}°"))
                    today?.let { d ->
                        append(
                            tr(
                                "  ·  H ${d.tempMaxC.roundToInt()}°  L ${d.tempMinC.roundToInt()}°",
                                "  ·  H ${d.tempMaxC.roundToInt()}°  T ${d.tempMinC.roundToInt()}°",
                                "  ·  Max ${d.tempMaxC.roundToInt()}°  Min ${d.tempMinC.roundToInt()}°",
                            ),
                        )
                    }
                },
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}
