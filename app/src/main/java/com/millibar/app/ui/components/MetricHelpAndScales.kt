package com.millibar.app.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.HelpOutline
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.millibar.app.domain.i18n.tr
import com.millibar.app.ui.theme.AmberWarm
import com.millibar.app.ui.theme.CoralWarn
import com.millibar.app.ui.theme.EmeraldOk
import com.millibar.app.ui.theme.SkyAccent

private val ModerateYellow = Color(0xFFFACC15)

private val BandColors = listOf(
    EmeraldOk,      // 0: Good
    SkyAccent,      // 1: Fair
    ModerateYellow, // 2: Moderate
    AmberWarm,      // 3: Poor
    CoralWarn,      // 4: Very Poor / Bad
)

private val BandLabels: List<String>
    get() = listOf(
        tr("Good", "Gut", "Buona"),
        tr("Fair", "Ordentlich", "Discreta"),
        tr("Moderate", "Mäßig", "Moderata"),
        tr("Poor", "Schlecht", "Scarsa"),
        tr("Very Poor", "Sehr schlecht", "Molto scarsa"),
    )

@Immutable
data class MetricHelpTopic(
    val title: String,
    val summary: String,
    val scaleGuide: List<String>,
)

/**
 * Compact (?) button that opens a brief, plain-language explanation dialog with zero scroll jank.
 */
@Composable
fun MetricHelpButton(
    topic: MetricHelpTopic,
    modifier: Modifier = Modifier,
) {
    var open by remember { mutableStateOf(false) }

    Box(
        modifier = modifier
            .clip(CircleShape)
            .clickable { open = true }
            .padding(3.dp),
        contentAlignment = Alignment.Center,
    ) {
        Icon(
            imageVector = Icons.AutoMirrored.Rounded.HelpOutline,
            contentDescription = tr("Explain ${topic.title}", "Erklärung: ${topic.title}", "Spiega ${topic.title}"),
            tint = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.size(17.dp),
        )
    }

    if (open) {
        AlertDialog(
            onDismissRequest = { open = false },
            title = {
                Text(
                    text = topic.title,
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold,
                )
            },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text(
                        text = topic.summary,
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurface,
                    )
                    if (topic.scaleGuide.isNotEmpty()) {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(12.dp))
                                .background(MaterialTheme.colorScheme.surface)
                                .padding(12.dp),
                            verticalArrangement = Arrangement.spacedBy(5.dp),
                        ) {
                            Text(
                                text = tr("How to read it", "So liest man die Werte", "Come leggere i valori"),
                                style = MaterialTheme.typography.labelSmall,
                                color = SkyAccent,
                                fontWeight = FontWeight.SemiBold,
                            )
                            topic.scaleGuide.forEach { bullet ->
                                Text(
                                    text = "• $bullet",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = { open = false }) {
                    Text(tr("Got it", "Verstanden", "Ho capito"))
                }
            },
        )
    }
}

/**
 * Catalog of plain-language explanations for technical / uncommon meteorological metrics (EN / DE / IT).
 */
object MetricHelpCatalog {

    val DEW_SPREAD_FOG: MetricHelpTopic
        get() = MetricHelpTopic(
            title = tr("Dewpoint Spread (ΔTd) & Fog Risk", "Taupunktdifferenz (ΔTd) & Nebelrisiko", "Scarto di rugiada (ΔTd) e rischio nebbia"),
            summary = tr(
                "ΔTd = Air Temperature (T) − Dew Point (Td). Dew point is the exact temperature where air reaches 100% saturation and invisible water vapor condenses into fog droplets. A tiny spread means the air is nearly saturated.",
                "ΔTd = Lufttemperatur (T) − Taupunkt (Td). Am Taupunkt erreicht die Luft 100 % Sättigung und Wasserdampf kondensiert zu Nebeltröpfchen. Eine kleine Differenz bedeutet fast gesättigte Luft.",
                "ΔTd = Temperatura dell'aria (T) − Punto di rugiada (Td). Al punto di rugiada l'aria raggiunge il 100% di saturazione e il vapore condensa in goccioline di nebbia. Uno scarto minimo indica aria quasi satura.",
            ),
            scaleGuide = listOf(
                tr(
                    "ΔTd < 1.5°C (with light wind): High mist or radiation fog risk — very common in the Po Valley and river basins.",
                    "ΔTd < 1.5°C (bei schwachem Wind): Hohes Dunst- oder Strahlungsnebelrisiko — typisch in Flusstälern und Becken.",
                    "ΔTd < 1.5°C (con vento debole): Alto rischio di foschia o nebbia da irraggiamento — tipico in Pianura Padana e fondovalle.",
                ),
                tr(
                    "ΔTd 1.5°C – 4.0°C: Humid air; damp surfaces or light valley haze possible.",
                    "ΔTd 1.5°C – 4.0°C: Feuchte Luft; Beschlag oder leichter Taldunst möglich.",
                    "ΔTd 1.5°C – 4.0°C: Aria umida; possibili superfici bagnate o leggera foschia.",
                ),
                tr(
                    "ΔTd > 4.0°C: Clear dew margin — air is too dry for fog to form.",
                    "ΔTd > 4.0°C: Deutlicher Abstand — die Luft ist zu trocken für Nebelbildung.",
                    "ΔTd > 4.0°C: Ampio margine — aria troppo secca per formare nebbia.",
                ),
            ),
        )

    val PHASE_MARGIN_WET_BULB: MetricHelpTopic
        get() = MetricHelpTopic(
            title = tr("Phase Margin & Wet-Bulb Temp (Tw)", "Schneefallgrenze & Feuchtkugeltemperatur (Tw)", "Fase precipitazioni e bulbo umido (Tw)"),
            summary = tr(
                "Wet-bulb temperature (Tw) is the lowest temperature a falling snowflake or raindrop reaches via evaporative cooling. Because snowflakes cool the air around them in dry weather, rain vs. snow depends on Wet-Bulb (Tw), not thermometer air temp (T).",
                "Die Feuchtkugeltemperatur (Tw) berücksichtigt die Verdunstungskälte fallender Niederschläge. Ob Schnee oder Regen fällt, hängt physikalisch von Tw ab — nicht allein von der Lufttemperatur (T).",
                "La temperatura di bulbo umido (Tw) è la temperatura minima raggiunta da un fiocco o una goccia per raffreddamento evaporativo. Neve contro pioggia dipende da Tw, non dalla sola temperatura dell'aria (T).",
            ),
            scaleGuide = listOf(
                tr(
                    "Tw ≤ +0.5°C: Solid snow margin (snowflakes survive even if air temp T is +2°C to +4°C in dry air).",
                    "Tw ≤ +0.5°C: Sichere Schneephase (Schneeflocken überleben in trockener Luft oft bis +3°C Lufttemperatur).",
                    "Tw ≤ +0.5°C: Neve solida (i fiocchi resistono anche con aria tra +2°C e +4°C se l'aria è secca).",
                ),
                tr(
                    "Tw +0.5°C to +1.5°C: Narrow phase margin — wet snow, sleet, or slushy mix.",
                    "Tw +0.5°C bis +1.5°C: Grenzbereich — Nassschnee oder Schneeregen.",
                    "Tw da +0.5°C a +1.5°C: Margine ristretto — neve bagnata o pioggia mista a neve.",
                ),
                tr(
                    "Tw > +1.5°C: Rain phase — falling snow melts completely before reaching ground.",
                    "Tw > +1.5°C: Regenphase — Schnee schmilzt vor dem Boden vollständig.",
                    "Tw > +1.5°C: Pioggia — i fiocchi fondono completamente prima del suolo.",
                ),
            ),
        )

    val CAPE_CONVECTIVE: MetricHelpTopic
        get() = MetricHelpTopic(
            title = tr("Convective Energy (CAPE)", "Konvektionsenergie (CAPE)", "Energia convettiva (CAPE)"),
            summary = tr(
                "CAPE (Convective Available Potential Energy, in Joules per kg) measures buoyant upward energy available to fuel rising storm updrafts over the next 6 hours.",
                "CAPE (in Joule pro kg) misst die verfügbare Auftriebsenergie für aufsteigende Schauer- und Gewitterwolken in den nächsten 6 Stunden.",
                "La CAPE (in Joule per kg) misura l'energia di galleggiamento disponibile per alimentare le correnti ascensionali temporalesche nelle prossime 6 ore.",
            ),
            scaleGuide = listOf(
                tr("0 – 100 J/kg: Stable atmosphere — stratiform clouds or clear skies, no thunder.", "0 – 100 J/kg: Stabile Schichtung — keine Gewitterenergie.", "0 – 100 J/kg: Atmosfera stabile — nessun temporale."),
                tr("100 – 500 J/kg: Weak instability — brief heavy showers or isolated rumbles.", "100 – 500 J/kg: Schwache Labilität — kräftige Schauer oder einzelne Blitze möglich.", "100 – 500 J/kg: Debole instabilità — rovesci o isolati tuoni."),
                tr("500 – 1,500 J/kg: Moderate instability — thunderstorms & gusty downpours likely.", "500 – 1.500 J/kg: Mäßige Labilität — Gewitter und Starkregenschauer wahrscheinlich.", "500 – 1.500 J/kg: Instabilità moderata — temporali e rovesci intensi probabili."),
                tr("> 1,500 J/kg: Strong instability — severe thunderstorms, hail, or squalls possible.", "> 1.500 J/kg: Starke Labilität — Unwetter-, Hagel- und Sturmböenpotenzial.", "> 1.500 J/kg: Forte instabilità — possibili temporali violenti, grandine o nubifragi."),
            ),
        )

    val RADAR_MAP_OBSERVED: MetricHelpTopic
        get() = MetricHelpTopic(
            title = tr("Live & Future Radar Map", "Live- & Prognose-Radarkarte", "Mappa radar live e previsionale"),
            summary = tr(
                "Displays real precipitation reflectivity measured over the past 2 hours up to LIVE by European national Doppler radars (DWD Germany, DPC Italy, MeteoSwiss, Météo-France), plus optional +4h 1 km AI radar frames when Rainbow.ai map tiles are enabled in Settings.",
                "Zeigt reale Niederschlags-Radarechos der letzten 2 Stunden bis LIVE (DWD, DPC Italien, MeteoSchweiz, Météo-France) sowie optionale +4h-1-km-KI-Radarbilder über Rainbow.ai.",
                "Mostra la riflettività radar reale delle ultime 2 ore fino a LIVE (DPC Italia, DWD, MeteoSvizzera, Météo-France), più eventuali frame radar IA +4h a 1 km attivando Rainbow.ai nelle Impostazioni.",
            ),
            scaleGuide = listOf(
                tr("Default mode (−2h → LIVE): Keyless pan-European radar tiles show observed scans up to LIVE with zero API key required.", "Standardmodus (−2h → LIVE): Kostenlose europäische Radarkacheln ohne API-Schlüssel bis LIVE.", "Modalità predefinita (−2h → LIVE): radar europeo osservato fino a LIVE senza alcuna chiave API."),
                tr("Optional +4h Future Frames: Enable 'Future Radar Map Frames' under Settings → Rainbow.ai to scrub or play +10m → +4h at up to Zoom 12 (1 km resolution).", "Optionale +4h-Zukunftsbilder: Unter Einstellungen → Rainbow.ai aktivieren (+10m → +4h bis Zoom 12).", "Frame futuri +4h opzionali: attiva 'Frame futuri mappa radar' in Impostazioni → Rainbow.ai (+10m → +4h fino a Zoom 12)."),
                tr("Colors: Light blue (< 1 mm/h drizzle) → Green (1–4 mm/h rain) → Yellow/Red (> 10 mm/h heavy rain/hail).", "Farben: Hellblau (< 1 mm/h) → Grün (1–4 mm/h) → Gelb/Rot (> 10 mm/h Starkregen/Hagel).", "Colori: Azzurro (< 1 mm/h) → Verde (1–4 mm/h) → Giallo/Rosso (> 10 mm/h nubifragio/grandine)."),
            ),
        )

    val PAST_24H_HISTORY: MetricHelpTopic
        get() = MetricHelpTopic(
            title = tr("Past 24 Hours History", "Rückblick letzte 24 Stunden", "Storico ultime 24 ore"),
            summary = tr(
                "Shows what actually occurred over the past 24 hours across Temperature, Rain, Humidity, Solar Radiation, and Wind + Gusts. Drag or tap across the chart to inspect any hour.",
                "Zeigt den tatsächlichen Verlauf der letzten 24 Stunden für Temperatur, Regen, Luftfeuchte, Strahlung sowie Wind & Böen. Zum Ablesen über das Diagramm ziehen.",
                "Mostra l'andamento reale delle ultime 24 ore per Temperatura, Pioggia, Umidità, Radiazione solare e Vento + Raffiche. Trascina o tocca il grafico per esplorare ogni ora.",
            ),
            scaleGuide = listOf(
                tr("Germany, Northern Italy, Switzerland & Austria: Real hourly ground-station observations (DWD SYNOP, Italian ARPA, MeteoSwiss, GeoSphere AT) from a station within 20 km and 250 m of height, elevation-adjusted when altitude differs by > 20 m. Without one, the model analysis is shown and labelled as such.", "Echte stündliche Stationsmesswerte (DWD SYNOP, ARPA Italien, MeteoSchweiz, GeoSphere AT) einer Station im Umkreis von 20 km und höchstens 250 m Höhenunterschied, höhenkorrigiert ab > 20 m Differenz. Ohne eine solche Station wird die Modellanalyse gezeigt und so benannt.", "Osservazioni orarie reali (ARPA regionali, DWD SYNOP, MeteoSvizzera, GeoSphere AT) da una stazione entro 20 km e 250 m di dislivello, corrette per quota oltre 20 m. Senza una tale stazione si mostra l'analisi del modello, indicata come tale."),
                tr("Solar Radiation & gap-fill: Uses real station sensors when equipped, seamlessly filled by EUMETSAT Meteosat satellite radiation (W/m²) and Open-Meteo analysis.", "Strahlung & Lückenfüllung: Echte Stationssensoren ergänzt durch EUMETSAT-Meteosat-Satellitenstrahlung (W/m²).", "Radiazione solare: sensori al suolo integrati con radiazione satellitare EUMETSAT Meteosat (W/m²)."),
                tr("Wind & Gusts: Solid line shows 10-minute sustained wind speed; dashed amber line shows peak hourly gusts.", "Wind & Böen: Durchgezogen = Mittelwind; gestrichelt = Spitzenböen.", "Vento e raffiche: linea continua = vento medio; tratteggiata ambra = raffica massima."),
                tr(
                    "Where the line ends: some networks publish late (ARPA Lombardia up to about three hours), so the station's line stops at its last report, which can be before \"Now\". It is then not real-time, and it can differ from the current temperature on the Forecast tab, which is Millibar's forecast for this hour.",
                    "Wo die Linie endet: Manche Messnetze veröffentlichen verspätet (ARPA Lombardia bis zu etwa drei Stunden). Die Linie der Station endet dann bei ihrer letzten Meldung, die vor \"Jetzt\" liegen kann. Sie ist dann nicht aktuell und kann von der aktuellen Temperatur im Prognose-Tab abweichen, die Millibars Prognose für diese Stunde ist.",
                    "Dove finisce la linea: alcune reti pubblicano in ritardo (ARPA Lombardia fino a circa tre ore), quindi la linea della stazione si ferma all'ultimo dato, che può essere prima di \"Ora\". Non è quindi in tempo reale e può differire dalla temperatura attuale della scheda Previsione, che è la previsione di Millibar per quest'ora.",
                ),
                tr(
                    "A station is not your city: it can be up to 20 km away and up to 250 m higher or lower (farther or higher stations were less accurate than the model in testing). Millibar moves its temperature to your city's height (with the change with height measured right now, or 0.65°C per 100 m), but a slope, a valley floor or a town can still make it warmer or colder than where you are. The station's name and distance are shown under the chart.",
                    "Eine Station ist nicht dein Ort: Sie kann bis zu 20 km entfernt und bis zu 250 m höher oder tiefer liegen (weiter entfernte oder höhere Stationen waren im Test ungenauer als das Modell). Millibar rechnet ihre Temperatur auf die Höhe deines Ortes um (mit der gerade gemessenen Änderung mit der Höhe, sonst 0,65°C pro 100 m), aber Hang, Talboden oder Stadt können sie trotzdem wärmer oder kälter machen als bei dir. Name und Entfernung der Station stehen unter dem Diagramm.",
                    "Una stazione non è la tua località: può trovarsi fino a 20 km di distanza e fino a 250 m più in alto o più in basso (stazioni più lontane o con più dislivello erano meno precise del modello nei test). Millibar riporta la sua temperatura alla quota della tua località (con la variazione con la quota misurata ora, altrimenti 0,65°C ogni 100 m), ma un pendio, un fondovalle o un centro abitato possono renderla comunque più calda o più fredda. Nome e distanza della stazione sono indicati sotto il grafico.",
                ),
            ),
        )

    val VALLEY_INVERSION_LAPSE: MetricHelpTopic
        get() = MetricHelpTopic(
            title = tr("Vertical Lapse Rate (dT/dz) & Valley Inversions", "Vertikaler Temperaturgradient (dT/dz) & Talinversion", "Gradiente termico verticale (dT/dz) e inversioni"),
            summary = tr(
                "Measured live from official weather stations within 40 km that sit ≤ 25 km apart horizontally and span ≥ 250 m of altitude difference. Shows how fast air cools (or warms) per 100 m of elevation gain on the same valley slope.",
                "Live berechnet aus offiziellen Stationen (≤ 40 km, max. 25 km Horizontalabstand, ≥ 250 m Höhenunterschied). Zeigt die Temperaturänderung pro 100 m Höhengewinn.",
                "Calcolato dal vivo tra stazioni ufficiali entro 40 km (distanti ≤ 25 km in orizzontale e con ≥ 250 m di dislivello). Indica di quanto varia la temperatura ogni 100 m di quota.",
            ),
            scaleGuide = listOf(
                tr("Normal lapse (−0.5 to −0.9°C / 100 m): Air cools steadily with height; good valley mixing.", "Normaler Gradient (−0.5 bis −0.9°C / 100 m): Luft kühlt mit der Höhe ab; gute Durchmischung.", "Gradiente normale (−0.5 a −0.9°C / 100 m): l'aria si raffredda salendo di quota; buon rimescolamento."),
                tr("Weak / Isothermal (−0.15 to 0.0°C / 100 m): Stagnant vertical air column; haze and mist linger.", "Schwach / Isotherm (−0.15 bis 0.0°C / 100 m): Stagnierende Luftsäule; Dunst hält sich.", "Debole / Isotermo (−0.15 a 0.0°C / 100 m): colonna d'aria stagnante; ristagno di foschia."),
                tr("Valley Inversion (> 0.0°C / 100 m): Cold dense air is trapped on the valley floor under warmer mountain air — drives stubborn fog, frost, and trapped PM2.5.", "Talinversion (> 0.0°C / 100 m): Kaltluftsee im Tal unter wärmerer Höhenluft — begünstigt zähen Nebel, Frost und Feinstaub.", "Inversione termica (> 0.0°C / 100 m): cuscinetto freddo intrappolato a fondovalle sotto aria più mite in quota — favorisce nebbia, gelate e accumulo di PM2.5."),
            ),
        )

    val TERRAIN_HORIZON_SUN: MetricHelpTopic
        get() = MetricHelpTopic(
            title = tr("Mountain Horizon Direct Sun", "Bergschatten & Direkte Sonne", "Sole diretto sull'orizzonte montano"),
            summary = tr(
                "Computed from a 30 m Copernicus 3D elevation ring (24 compass rays around your city) intersected with the exact NOAA sun path. Shows when direct sunlight actually clears the surrounding mountain ridges and drops behind them.",
                "Berechnet aus einem 30-m-Copernicus-3D-Höhenprofil (24 Richtungsstrahlen) und der exakten Sonnenbahn. Zeigt, wann die Sonne tatsächlich über die umliegenden Berggipfel steigt und dahinter verschwindet.",
                "Calcolato incrociando il profilo altimetrico 3D Copernicus a 30 m (24 raggi azimutali) con la traiettoria solare NOAA. Indica quando il sole supera effettivamente le creste montuose circostanti.",
            ),
            scaleGuide = listOf(
                tr("Astronomical Sunrise/Sunset: When the sun crosses a flat 0° horizon (civil dawn/dusk still brighten the sky).", "Astronomischer Auf-/Untergang: Überquerung des flachen 0°-Horizonts.", "Alba/Tramonto astronomici: passaggio sull'orizzonte piatto a 0°."),
                tr("Mountain Horizon Sun: Direct valley-floor sunshine — crucial for solar warmth, frost melt, and winter shadow timing in Alpine valleys.", "Berghorizont-Sonne: Direkte Besonnung im Tal — entscheidend für Erwärmung und Winterschatten in Alpentälern.", "Sole orografico reale: insolazione diretta a fondovalle — fondamentale per riscaldamento diurno e ombre invernali nelle valli alpine."),
            ),
        )

    val DWD_POINT_RADAR: MetricHelpTopic
        get() = MetricHelpTopic(
            title = tr("DWD 1 km Point Radar (5-Min Nowcast)", "DWD 1-km-Punktradar (5-Min-Nowcast)", "Radar puntuale DWD 1 km (Nowcast 5 min)"),
            summary = tr(
                "Deutscher Wetterdienst's RADARCOMP RV optical-flow radar extrapolation tracks live rain cells at 1×1 km resolution in 5-minute steps for the next 2 hours across Germany and the northern Alps.",
                "Die DWD-RADARCOMP-RV-Extrapolation verfolgt Regenzellen mit 1×1 km Auflösung im 5-Minuten-Takt für die nächsten 2 Stunden über Deutschland und dem nördlichen Alpenraum.",
                "L'estrapolazione radar DWD RADARCOMP RV traccia le celle di pioggia a risoluzione 1×1 km a passi di 5 minuti per le prossime 2 ore su Germania e arco alpino settentrionale.",
            ),
            scaleGuide = listOf(
                tr("0.0 mm/h (Dry skies): Radar sees zero precipitation echoes moving toward your 3×3 km cell over the next 2 hours.", "0.0 mm/h (Trocken): Keine Niederschlagsechos in den nächsten 2 Stunden.", "0.0 mm/h (Asciutto): nessun eco radar diretto verso la località nelle prossime 2 ore."),
                tr("0.2 – 1.0 mm/h (Blue): Light drizzle or light rain.", "0.2 – 1.0 mm/h (Blau): Nieselregen oder leichter Regen.", "0.2 – 1.0 mm/h (Blu): pioviggine o pioggia debole."),
                tr("1.0 – 4.0 mm/h (Green): Steady moderate rain.", "1.0 – 4.0 mm/h (Grün): Mäßiger Regen.", "1.0 – 4.0 mm/h (Verde): pioggia moderata."),
                tr("> 4.0 mm/h (Amber): Heavy downpour.", "> 4.0 mm/h (Gelb/Orange): Kräftiger Schauer oder Starkregen.", "> 4.0 mm/h (Ambra): rovescio intenso."),
            ),
        )

    val HYPER_SHORT_NOWCAST: MetricHelpTopic
        get() = MetricHelpTopic(
            title = tr("Hyper-Short 6h Nowcast (15-Min Curve)", "6h-Kurzfrist-Nowcast (15-Min-Kurve)", "Nowcast 6h ad altissima risoluzione (15 min)"),
            summary = tr(
                "Blends 15-minute high-resolution weather models (ICON-D2, ICON-2I, AROME, ICON-CH1) with live 5-minute radar observations for minute-by-minute rain timing, temperature, and wind gusts.",
                "Kombiniert hochauflösende 15-Minuten-Modelle (ICON-D2, ICON-2I, AROME, ICON-CH1) mit Live-Radardaten für präzises Niederschlags-Timing, Temperatur und Windböen.",
                "Fonde i modelli ad alta risoluzione a 15 minuti (ICON-2I, ICON-D2, AROME, ICON-CH1) con le osservazioni radar in tempo reale per tempistica pioggia, temperatura e raffiche.",
            ),
            scaleGuide = listOf(
                tr("Solid curve: Consensus precipitation intensity in mm/h.", "Durchgezogene Kurve: Konsens-Niederschlagsintensität in mm/h.", "Curva piena: intensità di precipitazione di consenso in mm/h."),
                tr("Faint upper band: Worst-case model peak intensity when models disagree on exact shower tracks.", "Helles oberes Band: Maximale Modellspitze bei unsicherer Schauerzugbahn.", "Banda superiore tenue: picco massimo tra i modelli in caso di incertezza sui rovesci."),
            ),
        )

    val MODEL_VS_REALITY: MetricHelpTopic
        get() = MetricHelpTopic(
            title = tr("Modelled vs. Nearby Station Reality", "Modellvergleich mit realer Wetterstation", "Modelli vs. stazione meteo reale"),
            summary = tr(
                "Audits every weather model's prediction for the current hour against the best elevation-matched official station within 20 km and 250 m of height (DWD, Italian ARPA, MeteoSwiss, GeoSphere AT); farther or higher stations were less accurate than the models in testing, so none is used then. Adjusts altitude differences using the live measured vertical lapse rate when available.",
                "Vergleicht die aktuelle Stundenprognose jedes Modells mit der höhenpassendsten offiziellen Messstation im Umkreis von 20 km und 250 m Höhenunterschied (DWD, ARPA, MeteoSchweiz, GeoSphere AT); weiter entfernte oder höhere Stationen waren im Test ungenauer als die Modelle.",
                "Confronta la previsione per l'ora attuale di ciascun modello con la stazione ufficiale più vicina e affine per quota entro 20 km e 250 m di dislivello (ARPA, DWD, MeteoSvizzera, GeoSphere AT); stazioni più lontane o con più dislivello erano meno precise dei modelli nei test.",
            ),
            scaleGuide = listOf(
                tr("|Δ| ≤ 0.8°C (Green): Model is closely tracking real local conditions right now.", "|Δ| ≤ 0.8°C (Grün): Modell trifft die reale Lage vor Ort sehr genau.", "|Δ| ≤ 0.8°C (Verde): il modello sta inseguendo fedelmente le condizioni reali."),
                tr("|Δ| 0.8°C – 2.0°C (Amber): Moderate bias (e.g. cloud cover or valley inversion timing).", "|Δ| 0.8°C – 2.0°C (Gelb): Mäßige Abweichung (z. B. Bewölkung oder Inversion).", "|Δ| 0.8°C – 2.0°C (Ambra): scarto moderato (es. copertura nuvolosa o inversione)."),
                tr("|Δ| > 2.0°C (Coral): Model is currently missing a local microclimate feature.", "|Δ| > 2.0°C (Rot): Modell verfehlt aktuell einen lokalen Mikroklima-Effekt.", "|Δ| > 2.0°C (Corallo): il modello non coglie un effetto microclimatico locale."),
            ),
        )

    val AIR_QUALITY_TIERS: MetricHelpTopic
        get() = MetricHelpTopic(
            title = tr("3-Tier Air Quality & Pollutant Scales", "3-Stufen-Luftqualität & Schadstoffskalen", "Qualità dell'aria a 3 livelli e scale inquinanti"),
            summary = tr(
                "Combines 3 complementary layers: Copernicus CAMS (11 km regional forecast), Official Regulatory Stations ≤ 40 km (UBA Germany / ARPA Italy reference monitors), and hyper-local Street Laser Sensors (Sensor.Community).",
                "Vereint 3 Ebenen: Copernicus CAMS (11-km-Hintergrundmodell), offizielle Messstationen ≤ 40 km (UBA / ARPA) und lokale Straßen-Lasersensoren (Sensor.Community).",
                "Combina 3 livelli complementari: Copernicus CAMS (modello regionale a 11 km), stazioni ufficiali ≤ 40 km (ARPA / UBA) e sensori civici stradali (Sensor.Community).",
            ),
            scaleGuide = listOf(
                tr("Colored bars follow European Environment Agency (EEA) Good-to-Very-Poor health bands for each gas & particulate.", "Farbskalen folgen den offiziellen europäischen EEA-Gesundheitsstufen (Gut bis Sehr schlecht).", "Le barre colorate seguono le fasce ufficiali dell'Agenzia Europea dell'Ambiente (EEA)."),
                tr("EAQI 0–20 Good · 20–40 Fair · 40–60 Moderate · 60–80 Poor · 80–100+ Very Poor.", "EAQI 0–20 Gut · 20–40 Ordentlich · 40–60 Mäßig · 60–80 Schlecht · 80–100+ Sehr schlecht.", "EAQI 0–20 Buona · 20–40 Discreta · 40–60 Moderata · 60–80 Scarsa · 80–100+ Molto scarsa."),
                tr("Haze (AOD): Vertical sun-blocking aerosol column (< 0.15 crystal clear, > 0.40 milky haze or Saharan dust).", "Trübung (AOD): Optische Aerosoldicke (< 0.15 glasklar, > 0.40 diesig oder Saharastaub).", "Foschia (AOD): spessore ottico degli aerosol (< 0.15 limpido, > 0.40 foschia o polvere sahariana)."),
            ),
        )

    val SNOW_LINE_AND_FOEHN: MetricHelpTopic
        get() = MetricHelpTopic(
            title = tr("Snow Line, 0°C Level & Foehn / Bora (ΔP)", "Schneefallgrenze, Nullgradgrenze & Föhn / Bora (ΔP)", "Quota neve, zero termico e Föhn / Bora (ΔP)"),
            summary = tr(
                "Tracks mountain freezing altitudes and pressure-driven Alpine wind regimes computed from sea-level pressure differences (ΔP) across barrier ridges.",
                "Überwacht Nullgrad- und Schneefallgrenze sowie druckgetriebene Alpenwinde anhand der Luftdruckdifferenz (ΔP) über Gebirgsbarrieren.",
                "Monitora zero termico, quota neve reale e regimi di vento alpini/adriatici calcolati dalla differenza di pressione al livello del mare (ΔP).",
            ),
            scaleGuide = listOf(
                tr("0°C Level vs. Snow Line: 0°C level (Zero Termico) is where free air hits 0°C; actual Snow Line typically sits 200–400 m lower where Wet-Bulb ≤ 0.5°C.", "Nullgradgrenze vs. Schneefallgrenze: Die Schneefallgrenze liegt meist 200–400 m unter der 0°C-Isotherme (dort wo Tw ≤ 0.5°C).", "Zero termico vs. Quota neve: la quota neve reale si colloca tipicamente 200–400 m sotto lo zero termico (dove Tw ≤ 0.5°C)."),
                tr("Foehn / Favonio (Lugano − Munich ΔP): |ΔP| ≥ 4 hPa drives warm, turbulent downslope winds on the leeward side of the Alps (≥ 8 hPa = strong/severe).", "Föhn (ΔP Lugano − München): |ΔP| ≥ 4 hPa erzeugt warmen, böigen Fallwind auf der Alpenleeseite (≥ 8 hPa = starker Föhnsturm).", "Föhn / Favonio (ΔP Lugano − Monaco): |ΔP| ≥ 4 hPa innesca venti caldi e rafficati di caduta sottovento alle Alpi (≥ 8 hPa = forte)."),
                tr("Adriatic Bora (Ljubljana − Venice ΔP): ≥ +4 hPa drives cold katabatic NE gusts across Trieste & the northern Adriatic.", "Adriatische Bora (ΔP Ljubljana − Venedig): ≥ +4 hPa treibt kalte ONO-Böen über Nordostitalien und die obere Adria.", "Bora adriatica (ΔP Lubiana − Venezia): ≥ +4 hPa spinge raffiche fredde da ENE su Trieste, Veneto e alto Adriatico."),
            ),
        )

    val AVALANCHE_EAWS: MetricHelpTopic
        get() = MetricHelpTopic(
            title = tr("EAWS Avalanche Danger Scale (1–5)", "EAWS-Lawinengefahrenskala (1–5)", "Scala pericolo valanghe EAWS (1–5)"),
            summary = tr(
                "Official European Avalanche Warning Services danger rating from Euregio (Tirol / Südtirol / Trentino), ARPAV Dolomiti, and Lawinenwarndienst Bayern.",
                "Offizielle europäische Lawinenwarnstufe von Euregio (Tirol / Südtirol / Trentino), Lawinenwarndienst Bayern und ARPAV Dolomiten.",
                "Grado ufficiale di pericolo valanghe EAWS da Euregio (Alto Adige / Trentino / Tirolo), ARPAV Dolomiti e LWD Baviera.",
            ),
            scaleGuide = listOf(
                tr(
                    "1 Low · 2 Moderate · 3 Considerable (most human-triggered avalanches occur here) · 4 High · 5 Very High.",
                    "1 Gering · 2 Mäßig · 3 Erheblich (häufigste Unfallstufe für Wintersportler) · 4 Groß · 5 Sehr groß.",
                    "1 Debole · 2 Moderato · 3 Marcato (fascia con il maggior numero di incidenti da distacco provocato) · 4 Forte · 5 Molto forte.",
                ),
            ),
        )

    val DPROG_DT_TREND: MetricHelpTopic
        get() = MetricHelpTopic(
            title = tr("Run-to-Run Forecast Evolution (dProg/dt)", "Lauf-zu-Lauf-Prognoseentwicklung (dProg/dt)", "Evoluzione tra i run modellistici (dProg/dt)"),
            summary = tr(
                "Meteorologists call comparing successive model runs valid for the same future hour 'dProg/dt'. Comparing today's run against yesterday's (−24h) and −48h runs reveals whether a cold front or rainstorm is trending stronger, weaker, or locking in.",
                "Der Vergleich aufeinanderfolgender Modellläufe für denselben Zielzeitpunkt ('dProg/dt') zeigt, ob eine Front gegenüber gestern (−24h) und vorgestern (−48h) wärmer, kälter oder nasser gerechnet wird.",
                "Il confronto tra run successivi validi per la stessa ora futura ('dProg/dt') mostra se rispetto a ieri (−24h) e −48h una perturbazione sta diventando più calda, più fredda, più umida o stabile.",
            ),
            scaleGuide = listOf(
                tr("Run-to-Run Stable: Consecutive runs agree within ~1°C — high forecast stability.", "Laufstabil: Aufeinanderfolgende Läufe weichen kaum ab (~1°C) — hohe Prognosesicherheit.", "Stabile tra i run: i run consecutivi concordano entro ~1°C — elevata affidabilità."),
                tr("Consistent Warmer / Cooler / Wetter shift: Atmosphere is systematically trending in one direction; watch for further adjustments.", "Deutlicher Trend (wärmer / kühler / nasser): Systematische Modellkorrektur — weitere Anpassungen möglich.", "Tendenza marcata (più caldo / fresco / umido): i modelli stanno correggendo sistematicamente la traiettoria."),
            ),
        )

    val CONFIDENCE_AND_SPREAD: MetricHelpTopic
        get() = MetricHelpTopic(
            title = tr("Confidence Band (P10–P90) & Valley Fog Splits", "Konfidenzband (P10–P90) & Nebel-Splits", "Fascia di confidenza (P10–P90) e divergenze"),
            summary = tr(
                "The shaded band is the range the temperature should stay inside 8 times out of 10 (10th to 90th percentile). Its width follows how far the independent models disagree, calibrated against one year of measurements at 60 European stations.",
                "Das schattierte Band ist der Bereich, in dem die Temperatur in 8 von 10 Fällen bleiben sollte (10.- bis 90. Perzentil). Seine Breite folgt der Uneinigkeit der unabhängigen Modelle, kalibriert an einem Jahr Messungen von 60 europäischen Stationen.",
                "La fascia ombreggiata è l'intervallo in cui la temperatura dovrebbe restare 8 volte su 10 (dal 10° al 90° percentile). La sua ampiezza segue il disaccordo tra i modelli indipendenti, calibrata su un anno di misure in 60 stazioni europee.",
            ),
            scaleGuide = listOf(
                tr("Narrow ribbon: High physical predictability — all models agree.", "Schmales Band: Hohe Vorhersagbarkeit — alle Modelle stimmen überein.", "Fascia stretta: alta prevedibilità fisica — tutti i modelli concordano."),
                tr("Wide ribbon or 'Fog/stratus uncertain': Some models trap cold fog in the valley while others mix out into sunshine.", "Breites Band oder 'Nebel/Hochnebel unsicher': Einige Modelle behalten Kaltluftnebel im Tal, andere rechnen Auflösung zu Sonne.", "Fascia ampia o 'Nebbia/strati incerti': alcuni modelli mantengono nebbia fredda in valle mentre altri vedono schiarite soleggiate."),
            ),
        )

    val DPC_RADAR: MetricHelpTopic
        get() = MetricHelpTopic(
            title = tr("Rain Radar (Italy)", "Regenradar (Italien)", "Radar pioggia (Italia)"),
            summary = tr(
                "Rain measured by the national radar network of the Italian Civil Protection Department, one bar for every ten minutes of the last hour. It contains no forecast and does not change Millibar's forecast: it only shows where it is raining now, and the newest picture is usually 10 to 15 minutes old.",
                "Regen, gemessen vom nationalen Radarnetz des italienischen Zivilschutzes, ein Balken für je zehn Minuten der letzten Stunde. Es enthält keine Vorhersage und ändert Millibars Prognose nicht: Es zeigt nur, wo es gerade regnet, und das neueste Bild ist meist 10 bis 15 Minuten alt.",
                "Pioggia misurata dalla rete radar nazionale del Dipartimento della Protezione Civile, una barra ogni dieci minuti dell'ultima ora. Non contiene previsioni e non modifica la previsione di Millibar: mostra solo dove piove ora, e l'immagine più recente ha di solito 10–15 minuti.",
            ),
            scaleGuide = listOf(
                tr("Radars measure some way above the ground. Behind mountains and far from a radar, rain can be missed or look weaker, and snow is shown as if it were rain.", "Radare messen ein Stück über dem Boden. Hinter Bergen und weit weg von einem Radar kann Regen fehlen oder schwächer erscheinen, und Schnee wird wie Regen gezeigt.", "I radar misurano a una certa quota dal suolo. Dietro le montagne e lontano da un radar la pioggia può mancare o sembrare più debole, e la neve appare come pioggia."),
                tr("Bars: mean rain rate of the 3 x 3 km around you, in mm/h (blue < 1, green 1–4, amber > 4).", "Balken: mittlere Regenrate der 3 x 3 km um dich, in mm/h (blau < 1, grün 1–4, gelb > 4).", "Barre: intensità media dei 3 x 3 km intorno a te, in mm/h (blu < 1, verde 1–4, ambra > 4)."),
                tr("Source: Radar-DPC (SRI), Dipartimento della Protezione Civile, CC BY-SA 4.0.", "Quelle: Radar-DPC (SRI), Dipartimento della Protezione Civile, CC BY-SA 4.0.", "Fonte: Radar-DPC (SRI), Dipartimento della Protezione Civile, CC BY-SA 4.0."),
            ),
        )

    val STATION_TRUST: MetricHelpTopic
        get() = MetricHelpTopic(
            title = tr("Trust in a Station", "Vertrauen in eine Station", "Affidabilità di una stazione"),
            summary = tr(
                "Millibar compares each station with its neighbours and with the sun, using the history it keeps on this phone. It looks for a sensor that overheats in sunshine, a sudden change, a stuck value and a wrong clock. Only stations within 60 km and 150 m of height are compared, and in mountains the limits widen, because real weather differs there. Healthy stations are still flagged now and then, and small errors stay unseen. No check can prove that a station is right.",
                "Millibar vergleicht jede Station mit ihren Nachbarn und mit der Sonne, anhand des Verlaufs auf diesem Telefon. Gesucht wird nach einem Sensor, der in der Sonne überhitzt, einem plötzlichen Sprung, einem festsitzenden Wert und einer falschen Uhr. Verglichen werden nur Stationen innerhalb von 60 km und 150 m Höhe, und im Gebirge weiten sich die Grenzen, weil das Wetter dort wirklich verschieden ist. Gesunde Stationen werden trotzdem ab und zu verdächtigt, und kleine Fehler bleiben unentdeckt. Keine Prüfung kann beweisen, dass eine Station richtig misst.",
                "Millibar confronta ogni stazione con le vicine e con il sole, usando lo storico tenuto su questo telefono. Cerca un sensore che si scalda al sole, un salto improvviso, un valore bloccato e un orologio sbagliato. Si confrontano solo stazioni entro 60 km e 150 m di quota, e in montagna i limiti si allargano, perché lì il tempo è davvero diverso. Anche stazioni sane vengono segnalate ogni tanto, e i piccoli errori non si vedono. Nessun controllo può dimostrare che una stazione sia giusta.",
            ),
            scaleGuide = listOf(
                tr("Under suspicion: the station does not correct the forecast and is never the main figure. It stays in this list.", "Unter Verdacht: Die Station korrigiert die Prognose nicht und steht nie vorn. In dieser Liste bleibt sie sichtbar.", "Sospetta: la stazione non corregge la previsione e non è mai in primo piano. Resta visibile in questo elenco."),
                tr("Cannot be verified: fewer than five comparable stations, or less than about a month of history on this phone.", "Nicht überprüfbar: weniger als fünf vergleichbare Stationen oder weniger als etwa einen Monat Verlauf auf diesem Telefon.", "Non verificabile: meno di cinque stazioni confrontabili, o meno di circa un mese di storico su questo telefono."),
            ),
        )

    val STATION_OVERVIEW: MetricHelpTopic
        get() = MetricHelpTopic(
            title = tr("Stations and What They Do", "Stationen und ihre Aufgabe", "Stazioni e il loro ruolo"),
            summary = tr(
                "Stations play three different parts in Millibar. Correction: the current errors of at least five official stations within 60 km, each compared with the models at its own spot and height, shift now and the next 12 hours, fading hour by hour. Nearer stations at a similar height weigh more, and a single station is never used on its own. Your place's station: only a station within 20 km and 250 m of height stands for your place, in the Now tab's comparison with the models, the past-24-hours chart and the Forecast tab's station line. Checks: every official station is compared with its neighbours and the sun, and a station under suspicion is left out of all of this.",
                "Stationen haben in Millibar drei verschiedene Aufgaben. Korrektur: Die aktuellen Fehler von mindestens fünf amtlichen Stationen im Umkreis von 60 km, jede an ihrem eigenen Ort und in ihrer Höhe mit den Modellen verglichen, verschieben jetzt und die nächsten 12 Stunden, Stunde für Stunde schwächer. Nähere Stationen in ähnlicher Höhe zählen mehr, und eine einzelne Station allein wird nie verwendet. Station für deinen Ort: Nur eine Station innerhalb von 20 km und 250 m Höhe steht für deinen Ort, im Vergleich mit den Modellen im Tab Jetzt, im Diagramm der letzten 24 Stunden und in der Stationszeile im Tab Prognose. Prüfung: Jede amtliche Station wird mit ihren Nachbarn und der Sonne verglichen, und eine verdächtige Station bleibt bei alldem außen vor.",
                "In Millibar le stazioni hanno tre ruoli diversi. Correzione: gli errori attuali di almeno cinque stazioni ufficiali entro 60 km, ognuna confrontata con i modelli nel suo punto e alla sua quota, spostano ora e le prossime 12 ore, in misura decrescente ora dopo ora. Le stazioni più vicine e a quota simile pesano di più, e una singola stazione non viene mai usata da sola. Stazione del tuo luogo: solo una stazione entro 20 km e 250 m di quota rappresenta il tuo luogo, nel confronto con i modelli della scheda Ora, nel grafico delle ultime 24 ore e nella riga della stazione nella scheda Previsione. Controlli: ogni stazione ufficiale viene confrontata con le vicine e con il sole, e una stazione sospetta resta esclusa da tutto questo.",
            ),
            scaleGuide = listOf(
                tr("The Now tab lists only stations within 40 km. The correction can use more of them, farther away, from other networks such as MeteoHub in Italy.", "Der Tab Jetzt listet nur Stationen innerhalb von 40 km. Die Korrektur kann mehr und weiter entfernte nutzen, auch aus anderen Netzen wie MeteoHub in Italien.", "La scheda Ora elenca solo stazioni entro 40 km. La correzione può usarne di più e più lontane, anche da altre reti come MeteoHub in Italia."),
                tr("Grey dots are stations Millibar knows but does not use now: street sensors, stale reports, duplicates, or stations only kept as neighbours for the checks.", "Graue Punkte sind Stationen, die Millibar kennt, aber derzeit nicht nutzt: Straßensensoren, veraltete Meldungen, Doppelte oder Stationen, die nur als Nachbarn für die Prüfung dienen.", "I punti grigi sono stazioni che Millibar conosce ma ora non usa: sensori stradali, dati vecchi, doppioni o stazioni tenute solo come vicine per i controlli."),
                tr("Volunteer stations (MeteoNetwork, ringed) are shown for information only. Millibar does not use them.", "Stationen von Freiwilligen (MeteoNetwork, als Ring) werden nur zur Information gezeigt. Millibar verwendet sie nicht.", "Le stazioni di volontari (MeteoNetwork, ad anello) sono mostrate solo a titolo informativo. Millibar non le usa."),
            ),
        )

    val SELF_CALIBRATION: MetricHelpTopic
        get() = MetricHelpTopic(
            title = tr("On-Device Verification & Station Correction", "Lokale Verifikation & Stationskorrektur", "Verifica locale e correzione dalle stazioni"),
            summary = tr(
                "Millibar saves +24h and +48h model predictions locally in SQLite and scores them once actual station observations arrive, tracking Daytime and Nighttime temperature errors separately. These scores are for reference: they do not change the forecast.",
                "Millibar speichert +24h- und +48h-Modellprognosen lokal in SQLite und bewertet sie anhand echter Stationsmessungen — getrennt nach Tag- und Nacht-Temperaturfehler. Diese Werte dienen dem Vergleich und ändern die Prognose nicht.",
                "Millibar salva localmente in SQLite le previsioni a +24h e +48h e le verifica quando arrivano le osservazioni reali, separando l'errore diurno da quello notturno. Questi punteggi servono al confronto e non modificano la previsione.",
            ),
            scaleGuide = listOf(
                tr("Model weights: measured against one year of station data across Europe and shipped with the app, so they are the same on every device.", "Modellgewichte: an einem Jahr Stationsdaten aus ganz Europa gemessen und mit der App ausgeliefert — auf jedem Gerät gleich.", "Pesi dei modelli: misurati su un anno di dati di stazioni in tutta Europa e inclusi nell'app, uguali su ogni dispositivo."),
                tr("Station correction (switch): now and the next 12 hours are shifted by the current errors of at least 5 nearby stations, fading hour by hour. A single station is never used on its own.", "Stationskorrektur (Schalter): Jetzt und die nächsten 12 Stunden werden um die aktuellen Fehler von mindestens 5 Stationen in der Nähe verschoben, Stunde für Stunde schwächer. Eine einzelne Station allein wird nie verwendet.", "Correzione dalle stazioni (interruttore): ora e le prossime 12 ore vengono corrette con gli errori attuali di almeno 5 stazioni vicine, in misura decrescente ora dopo ora. Una singola stazione non viene mai usata da sola."),
            ),
        )

    val GOOGLE_BENCHMARK: MetricHelpTopic
        get() = MetricHelpTopic(
            title = tr("Google Weather Independent Benchmark", "Google Weather (Unabhängiger Benchmark)", "Google Weather (Benchmark indipendente)"),
            summary = tr(
                "Because Google Weather (WeatherNext / MetNet-3) is already a proprietary blended ensemble, Millibar keeps it completely separate from its weighted European consensus so it is never double-counted.",
                "Da Google Weather (WeatherNext / MetNet-3) bereits ein proprietäres Misch-Ensemble ist, hält Millibar es strikt vom gewichteten europäischen Konsens getrennt (keine Doppelzählung).",
                "Poiché Google Weather (WeatherNext / MetNet-3) è già un ensemble proprietario ibrido, Millibar lo mantiene separato dal consenso europeo pesato evitando doppi conteggi.",
            ),
            scaleGuide = listOf(
                tr("Shown as a separate dashed emerald overlay in the 72h comparison chart and scored side-by-side against your real ground stations in SQLite.", "Wird als grüne gestrichelte Linie im 72h-Diagramm angezeigt und parallel gegen deine lokalen Wetterstationen bewertet.", "Mostrato come linea smeraldo tratteggiata nel grafico 72h e valutato fianco a fianco contro le stazioni locali in SQLite."),
                tr("Free tier: 10,000 API calls/month. Millibar caches responses and enforces an on-device monthly cap (default 8,000 calls).", "Gratis-Kontingent: 10.000 Abrufe/Monat mit lokalem Schutzlimit (Standard: 8.000).", "Piano gratuito: 10.000 chiamate/mese con tetto mensile locale configurabile (predefinito: 8.000)."),
            ),
        )

    val FORECA_BENCHMARK: MetricHelpTopic
        get() = MetricHelpTopic(
            title = tr("Millibar vs. Foreca: Chance of Rain", "Millibar vs. Foreca: Regenwahrscheinlichkeit", "Millibar vs. Foreca: probabilità di pioggia"),
            summary = tr(
                "With your own free Foreca key, Millibar shows Foreca's chance of rain next to its own: every 15 minutes for the next 3 hours and for each of the next 12 hours. Foreca blends forecast models with radar and satellite data in its own way. Millibar keeps it separate and never adds it to its own forecast, because Foreca starts from many of the same models and would count them twice.",
                "Mit deinem eigenen kostenlosen Foreca-Schlüssel zeigt Millibar Forecas Regenwahrscheinlichkeit neben der eigenen: alle 15 Minuten für die nächsten 3 Stunden und für jede der nächsten 12 Stunden. Foreca mischt Prognosemodelle mit Radar- und Satellitendaten auf eigene Weise. Millibar hält es getrennt und rechnet es nie in die eigene Prognose ein, weil Foreca von vielen derselben Modelle ausgeht und sie doppelt zählen würde.",
                "Con la tua chiave Foreca gratuita, Millibar mostra la probabilità di pioggia di Foreca accanto alla propria: ogni 15 minuti per le prossime 3 ore e per ciascuna delle prossime 12 ore. Foreca combina a modo suo modelli previsionali, radar e satellite. Millibar la tiene separata e non la aggiunge mai alla propria previsione, perché Foreca parte in gran parte dagli stessi modelli e li conterebbe due volte.",
            ),
            scaleGuide = listOf(
                tr("Millibar's hourly chance is the share of models that show at least a little rain in that hour (in Germany the DWD radar adjusts the first two hours). Its daily chance in the 10-day outlook is calibrated; the hourly one is not yet.", "Millibars stündliche Wahrscheinlichkeit ist der Anteil der Modelle, die in dieser Stunde zumindest etwas Regen zeigen (in Deutschland passt das DWD-Radar die ersten zwei Stunden an). Die Tageswahrscheinlichkeit im 10-Tage-Ausblick ist kalibriert, die stündliche noch nicht.", "La probabilità oraria di Millibar è la quota di modelli che mostrano almeno un po' di pioggia in quell'ora (in Germania il radar DWD corregge le prime due ore). Quella giornaliera nella tendenza a 10 giorni è calibrata, quella oraria non ancora."),
                tr("Which of the two is closer has not been measured yet. Large differences in the next hours are worth a look at the radar.", "Welche der beiden näher liegt, ist noch nicht gemessen. Große Unterschiede in den nächsten Stunden sind einen Blick aufs Radar wert.", "Quale delle due sia più vicina al vero non è ancora stato misurato. Grandi differenze nelle prossime ore meritano un'occhiata al radar."),
                tr("Free plan: 2,000 calls a day for non-commercial use. Millibar uses 2 per refresh, at most every 15 minutes, with a daily cap you can set (default 1,500). The place's coordinates are sent to Foreca. Weather data: Foreca.", "Gratis-Tarif: 2.000 Abrufe pro Tag für nicht kommerzielle Nutzung. Millibar braucht 2 pro Aktualisierung, höchstens alle 15 Minuten, mit einstellbarem Tageslimit (Standard 1.500). Die Koordinaten des Orts werden an Foreca gesendet. Wetterdaten: Foreca.", "Piano gratuito: 2.000 chiamate al giorno per uso non commerciale. Millibar ne usa 2 per aggiornamento, al massimo ogni 15 minuti, con un limite giornaliero impostabile (predefinito 1.500). Le coordinate della località vengono inviate a Foreca. Dati meteo: Foreca."),
            ),
        )

    val RAINBOW_NOWCAST: MetricHelpTopic
        get() = MetricHelpTopic(
            title = tr("Rainbow.ai 1 km AI Radar Nowcast (0–4h)", "Rainbow.ai 1-km-KI-Radar-Nowcast (0–4h)", "Rainbow.ai Radar IA 1 km Nowcast (0–4h)"),
            summary = tr(
                "Fuses European radar composites, satellite imagery, and deep learning to deliver minute-by-minute precipitation intensity (mm/h) and rain/snow phase for the next 4 hours — including Italy & Europe outside DWD's radar footprint.",
                "Kombiniert europäische Radardaten, Satellitenbilder und KI für minutengenaue Niederschlagsintensität (mm/h) über die nächsten 4 Stunden — auch in Italien und ganz Europa.",
                "Unisce radar europei, immagini satellitari e deep learning per fornire intensità di pioggia/neve minuto per minuto nelle prossime 4 ore su tutta Italia ed Europa.",
            ),
            scaleGuide = listOf(
                tr("Bars show 1-minute rain (blue/green/amber) or snow (cyan) intensity in mm/h.", "Balken zeigen Regen- (blau/grün/gelb) bzw. Schneeintensität (cyan) in mm/h.", "Le barre mostrano l'intensità di pioggia (blu/verde/ambra) o neve (ciano) in mm/h."),
                tr("Free tier: 10,000 API calls/month with an on-device monthly quota guard.", "Gratis-Kontingent: 10.000 Abrufe/Monat mit lokalem Kontingentschutz.", "Piano gratuito: 10.000 chiamate/mese con limite mensile locale."),
            ),
        )
}

/**
 * Pollutant Good-to-Bad threshold specification (5 bands, 6 boundary ticks: b0..b5).
 */
@Immutable
data class PollutantScaleSpec(
    val name: String,
    val roleLabel: String,
    val unit: String,
    val bounds: DoubleArray, // length 6: [min, goodMax, fairMax, modMax, poorMax, maxCap]
    val decimals: Int = 0,
) {
    fun bandIndex(value: Double): Int = when {
        value <= bounds[1] -> 0
        value <= bounds[2] -> 1
        value <= bounds[3] -> 2
        value <= bounds[4] -> 3
        else -> 4
    }

    /** Piecewise-linear fraction in [0f, 1f] so every band occupies 20% of the visual bar. */
    fun normalizedMarkerPosition(value: Double): Float {
        val v = value.coerceAtLeast(bounds[0])
        for (seg in 0 until 5) {
            val lo = bounds[seg]
            val hi = bounds[seg + 1]
            if (v <= hi || seg == 4) {
                val local = ((v - lo) / (hi - lo).coerceAtLeast(1e-6)).toFloat().coerceIn(0f, 1f)
                return (seg * 0.20f + local * 0.20f).coerceIn(0.02f, 0.98f)
            }
        }
        return 0.98f
    }

    fun formatTick(v: Double): String = when {
        v >= 1000.0 && v % 1000.0 == 0.0 -> "${(v / 1000.0).toInt()}k"
        decimals >= 2 -> "%.2f".format(v)
        decimals == 1 -> "%.1f".format(v)
        else -> "${v.toInt()}"
    }

    fun formatValue(v: Double): String = when (decimals) {
        2 -> "%.2f".format(v)
        1 -> "%.1f".format(v)
        else -> "%.0f".format(v)
    }
}

object PollutantScales {
    // Official European Environment Agency (EEA) EAQI concentration bands (µg/m³)
    val PM25: PollutantScaleSpec
        get() = PollutantScaleSpec("PM2.5", tr("Fine particles", "Feinstaub", "Particolato fine"), "µg/m³", doubleArrayOf(0.0, 10.0, 20.0, 25.0, 50.0, 75.0), decimals = 1)
    val PM10: PollutantScaleSpec
        get() = PollutantScaleSpec("PM10", tr("Coarse dust", "Grobstaub", "Polveri inalabili"), "µg/m³", doubleArrayOf(0.0, 20.0, 40.0, 50.0, 100.0, 150.0), decimals = 1)
    val NO2: PollutantScaleSpec
        get() = PollutantScaleSpec("NO₂", tr("Traffic gas", "Stickstoffdioxid", "Biossido di azoto"), "µg/m³", doubleArrayOf(0.0, 40.0, 90.0, 120.0, 230.0, 340.0), decimals = 1)
    val OZONE: PollutantScaleSpec
        get() = PollutantScaleSpec("O₃", tr("Ground ozone", "Bodennahes Ozon", "Ozono troposferico"), "µg/m³", doubleArrayOf(0.0, 50.0, 100.0, 130.0, 240.0, 380.0), decimals = 0)
    val SO2: PollutantScaleSpec
        get() = PollutantScaleSpec("SO₂", tr("Sulfur dioxide", "Schwefeldioxid", "Biossido di zolfo"), "µg/m³", doubleArrayOf(0.0, 100.0, 200.0, 350.0, 500.0, 750.0), decimals = 1)
    val CO: PollutantScaleSpec
        get() = PollutantScaleSpec("CO", tr("Carbon monoxide", "Kohlenmonoxid", "Monossido di carbonio"), "µg/m³", doubleArrayOf(0.0, 2000.0, 4000.0, 7000.0, 10000.0, 15000.0), decimals = 0)
    val DUST: PollutantScaleSpec
        get() = PollutantScaleSpec(tr("Saharan Dust", "Saharastaub", "Polvere sahariana"), tr("Mineral dust", "Mineralstaub", "Polvere minerale"), "µg/m³", doubleArrayOf(0.0, 15.0, 35.0, 65.0, 100.0, 160.0), decimals = 0)
    val AOD: PollutantScaleSpec
        get() = PollutantScaleSpec(tr("Haze (AOD)", "Trübung (AOD)", "Foschia (AOD)"), tr("Column haze", "Aerosolsäule", "Torbidità colonna"), "", doubleArrayOf(0.0, 0.12, 0.25, 0.40, 0.65, 1.00), decimals = 2)
    val UV: PollutantScaleSpec
        get() = PollutantScaleSpec(tr("UV Index", "UV-Index", "Indice UV"), tr("Erythemal UV", "Sonnenbrand-UV", "UV eritemigeno"), "", doubleArrayOf(0.0, 2.0, 5.0, 7.0, 10.0, 12.0), decimals = 1)
}

/**
 * Compact legend header explaining the 5-band Good-to-Bad color scale.
 */
@Composable
fun GoodToBadLegendStrip(modifier: Modifier = Modifier) {
    Row(
        modifier = modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        BandLabels.forEachIndexed { idx, label ->
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                Box(
                    modifier = Modifier
                        .size(7.dp)
                        .clip(CircleShape)
                        .background(BandColors[idx]),
                )
                Text(
                    text = label,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

/**
 * Visual Good-to-Bad spectrum row for a single pollutant (zero-allocation drawWithCache bar + pin + threshold ticks).
 */
@Composable
fun PollutantRangeRow(
    spec: PollutantScaleSpec,
    value: Double,
    sourceBadge: String? = null,
    overrideBandLabels: List<String>? = null,
    modifier: Modifier = Modifier,
) {
    val bandIdx = spec.bandIndex(value)
    val bandColor = BandColors[bandIdx]
    val bandName = (overrideBandLabels ?: BandLabels)[bandIdx]
    val markerFrac = spec.normalizedMarkerPosition(value)
    val markerRingColor = MaterialTheme.colorScheme.surface
    val markerOuterColor = MaterialTheme.colorScheme.onSurface

    Column(
        modifier = modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .background(MaterialTheme.colorScheme.surface)
            .padding(horizontal = 12.dp, vertical = 9.dp),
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
            ) {
                Text(
                    text = spec.name,
                    style = MaterialTheme.typography.bodyMedium,
                    fontWeight = FontWeight.SemiBold,
                )
                Text(
                    text = buildString {
                        append(spec.roleLabel)
                        if (!sourceBadge.isNullOrBlank()) append(" · $sourceBadge")
                    },
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }

            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Text(
                    text = spec.formatValue(value) + if (spec.unit.isNotEmpty()) " ${spec.unit}" else "",
                    style = MaterialTheme.typography.bodyMedium,
                    fontWeight = FontWeight.SemiBold,
                )
                Box(
                    modifier = Modifier
                        .clip(RoundedCornerShape(50))
                        .background(bandColor.copy(alpha = 0.18f))
                        .padding(horizontal = 8.dp, vertical = 2.dp),
                ) {
                    Text(
                        text = bandName,
                        style = MaterialTheme.typography.labelSmall,
                        color = bandColor,
                        fontWeight = FontWeight.SemiBold,
                    )
                }
            }
        }

        // 5-band color spectrum bar + marker pin (cached off-frame)
        Spacer(
            modifier = Modifier
                .fillMaxWidth()
                .height(14.dp)
                .drawWithCache {
                    val gap = 3f
                    val segW = (size.width - gap * 4f) / 5f
                    val barH = 6.dp.toPx()
                    val barTop = (size.height - barH) / 2f
                    val cr = CornerRadius(barH / 2f, barH / 2f)
                    val pinX = (markerFrac * size.width).coerceIn(barH, size.width - barH)
                    val pinY = size.height / 2f

                    onDrawBehind {
                        for (i in 0 until 5) {
                            val x = i * (segW + gap)
                            val alpha = if (i == bandIdx) 0.95f else 0.38f
                            drawRoundRect(
                                color = BandColors[i].copy(alpha = alpha),
                                topLeft = Offset(x, barTop),
                                size = Size(segW, barH),
                                cornerRadius = cr,
                            )
                        }
                        drawCircle(color = markerOuterColor, radius = 6.5.dp.toPx(), center = Offset(pinX, pinY))
                        drawCircle(color = markerRingColor, radius = 5.0.dp.toPx(), center = Offset(pinX, pinY))
                        drawCircle(color = bandColor, radius = 3.5.dp.toPx(), center = Offset(pinX, pinY))
                    }
                },
        )

        // Exact numeric threshold ticks aligned across the 5 bands
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            for (i in 0..5) {
                val suffix = if (i == 5) "+" else ""
                Text(
                    text = "${spec.formatTick(spec.bounds[i])}$suffix",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.80f),
                )
            }
        }
    }
}
