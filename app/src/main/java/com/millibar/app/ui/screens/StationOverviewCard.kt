package com.millibar.app.ui.screens

import androidx.compose.foundation.Canvas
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
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.millibar.app.data.remote.RadarMapClient
import com.millibar.app.domain.i18n.plural
import com.millibar.app.domain.i18n.tr
import com.millibar.app.domain.model.LiveStationKind
import com.millibar.app.domain.model.NowSituationalSummary
import com.millibar.app.domain.model.SavedLocation
import com.millibar.app.domain.model.StationOverview
import com.millibar.app.domain.model.StationOverviewEntry
import com.millibar.app.domain.model.StationUse
import com.millibar.app.ui.components.MapPin
import com.millibar.app.ui.components.MetricHelpCatalog
import com.millibar.app.ui.components.StationOverviewMap
import com.millibar.app.ui.theme.CoralWarn
import com.millibar.app.ui.theme.EmeraldOk
import com.millibar.app.ui.theme.SkyAccent
import kotlin.math.abs
import kotlin.math.roundToInt

private val Unused = Color(0xFF94A3B8)

/** What a station does for the place, for the overview's map, details and list. */
private enum class Role { PLACE, CORRECTING, SUSPECT, OTHER, VOLUNTEER }

private fun StationOverviewEntry.isPlaceStation(now: NowSituationalSummary): Boolean =
    now.referenceStation?.id == id || past24hFrom(now)

/** The past-24h chart came (in part) from this station: its station list, or the label for MeteoSwiss and GeoSphere ("MeteoSwiss: Name"). */
private fun StationOverviewEntry.past24hFrom(now: NowSituationalSummary): Boolean {
    val h = now.past24hHistory?.takeIf { it.isStationObserved } ?: return false
    val n = name.substringBefore(" (").trim()
    return n.isNotBlank() && (h.stationNames.any { it.equals(n, ignoreCase = true) } || h.sourceLabel.contains(" · $n (") || h.sourceLabel.endsWith(": $n") || h.sourceLabel.endsWith(" · $n"))
}

private fun StationOverviewEntry.role(now: NowSituationalSummary): Role = when {
    suspect -> Role.SUSPECT
    use == StationUse.VOLUNTEER -> Role.VOLUNTEER
    isPlaceStation(now) -> Role.PLACE
    use == StationUse.CORRECTING -> Role.CORRECTING
    else -> Role.OTHER
}

private fun Role.color(): Color = when (this) {
    Role.PLACE -> SkyAccent
    Role.CORRECTING -> EmeraldOk
    Role.SUSPECT -> CoralWarn
    Role.OTHER, Role.VOLUNTEER -> Unused
}

private fun network(e: StationOverviewEntry): String = when {
    e.use == StationUse.VOLUNTEER -> tr("MeteoNetwork volunteer", "MeteoNetwork (Freiwillige)", "MeteoNetwork (volontari)")
    e.id.startsWith("mh_") -> "MeteoHub"
    else -> e.kind?.badge ?: tr("Station", "Station", "Stazione")
}

/** Why a station that is not correcting now is left out, in a sentence. */
private fun reasonText(e: StationOverviewEntry): String = when (e.use) {
    StationUse.CORRECTING -> tr(
        "Corrects now and the next 12 hours (${pct(e.correctionShare)} of the correction).",
        "Korrigiert jetzt und die nächsten 12 Stunden (${pct(e.correctionShare)} der Korrektur).",
        "Corregge ora e le prossime 12 ore (${pct(e.correctionShare)} della correzione).",
    )
    StationUse.PICKED_NO_CORRECTION -> tr(
        "Would correct, but fewer than five stations are usable now.",
        "Würde korrigieren, aber derzeit sind weniger als fünf Stationen nutzbar.",
        "Correggerebbe, ma ora sono utilizzabili meno di cinque stazioni.",
    )
    StationUse.CHECKED_ONLY -> tr(
        "Not fetched live: a neighbour in the station checks, from its history.",
        "Nicht live abgerufen: Nachbar bei den Stationsprüfungen, aus ihrem Verlauf.",
        "Non letta in tempo reale: vicina nei controlli delle stazioni, dal suo storico.",
    )
    StationUse.VOLUNTEER -> tr(
        "Volunteer station: Millibar does not use it.",
        "Station von Freiwilligen: Millibar verwendet sie nicht.",
        "Stazione di volontari: Millibar non la usa.",
    )
    StationUse.NOT_PICKED -> when (e.reason) {
        "NOT_OFFICIAL" -> tr("Street sensor: not used for corrections.", "Straßensensor: nicht für Korrekturen verwendet.", "Sensore stradale: non usato per le correzioni.")
        "NO_TEMPERATURE" -> tr("No temperature reported.", "Keine Temperatur gemeldet.", "Nessuna temperatura trasmessa.")
        "NO_HEIGHT" -> tr("Height unknown.", "Höhe unbekannt.", "Quota sconosciuta.")
        "TOO_FAR" -> tr("More than 60 km away.", "Mehr als 60 km entfernt.", "A più di 60 km.")
        "SUSPECT" -> tr("Under suspicion: not used.", "Unter Verdacht: nicht verwendet.", "Sospetta: non usata.")
        "TOO_OLD" -> tr("Last report more than 3 hours old.", "Letzte Meldung älter als 3 Stunden.", "Ultimo dato più vecchio di 3 ore.")
        "AIRPORT_TWIN" -> tr("Airport next to a national station: counted once.", "Flughafen neben einer staatlichen Station: einmal gezählt.", "Aeroporto accanto a una stazione nazionale: contato una volta.")
        "NETWORK_TWIN" -> tr("The same station from another network: counted once.", "Dieselbe Station aus einem anderen Netz: einmal gezählt.", "La stessa stazione da un'altra rete: contata una volta.")
        "GROSS_ERROR" -> tr("Its reading is far from its neighbours' now: not used.", "Ihr Wert liegt gerade weit von den Nachbarn: nicht verwendet.", "Il suo valore ora è lontano da quello delle vicine: non usata.")
        "BEYOND_NEAREST" -> tr("Not among the 12 nearest usable stations.", "Nicht unter den 12 nächsten nutzbaren Stationen.", "Non tra le 12 stazioni utilizzabili più vicine.")
        "NO_MODEL" -> tr("No model values at its spot this time.", "Diesmal keine Modellwerte an ihrem Ort.", "Questa volta nessun valore dei modelli nel suo punto.")
        else -> tr("Not used now.", "Derzeit nicht verwendet.", "Ora non usata.")
    }
}

private fun pct(x: Double?) = "${((x ?: 0.0) * 100).roundToInt()} %"

private fun signed(x: Double) = (if (x >= 0.05) "+" else if (x <= -0.05) "−" else "") + "%.1f".format(abs(x))

/** Every station around the place and what it does: the summary, a map, a tapped station's details and the list. */
@Composable
internal fun StationOverviewCard(
    location: SavedLocation,
    now: NowSituationalSummary,
    overview: StationOverview,
    radarMapClient: RadarMapClient,
) {
    var selectedId by remember(location.id) { mutableStateOf<String?>(null) }
    var showList by remember(location.id) { mutableStateOf(false) }
    val entries = overview.entries
    val roles = remember(entries, now) { entries.associate { it.id to it.role(now) } }

    SurfaceCard(
        title = tr("Stations and What They Do", "Stationen und ihre Aufgabe", "Stazioni e il loro ruolo"),
        helpTopic = MetricHelpCatalog.STATION_OVERVIEW,
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            // 1. Summary in plain words
            val summary = buildList {
                val shift = overview.correctionShiftC
                if (shift != null && overview.correctionStations > 0) {
                    val n = overview.correctionStations
                    add(tr(
                        "Now corrected by ${signed(shift)}° from $n ${plural(n, "station", "stations")} within 60 km.",
                        "Jetzt um ${signed(shift)}° korrigiert, aus $n ${plural(n, "Station", "Stationen")} im Umkreis von 60 km.",
                        "Ora corretta di ${signed(shift)}° da $n ${plural(n, "stazione", "stazioni")} entro 60 km.",
                    ))
                } else {
                    val usable = entries.count { it.use == StationUse.PICKED_NO_CORRECTION }
                    add(tr(
                        "No correction now: $usable usable ${plural(usable, "station", "stations")} nearby, five are needed.",
                        "Derzeit keine Korrektur: $usable ${plural(usable, "nutzbare Station", "nutzbare Stationen")} in der Nähe, fünf sind nötig.",
                        "Nessuna correzione ora: $usable ${plural(usable, "stazione utilizzabile", "stazioni utilizzabili")} vicino, ne servono cinque.",
                    ))
                }
                val ref = now.referenceStation
                if (ref != null) {
                    val dh = now.referenceStationElevDeltaM?.roundToInt()
                    val height = dh?.let { tr(", ${abs(it)} m ${if (it >= 0) "higher" else "lower"}", ", ${abs(it)} m ${if (it >= 0) "höher" else "tiefer"}", ", ${abs(it)} m più ${if (it >= 0) "in alto" else "in basso"}") }.orEmpty()
                    add(tr(
                        "Station for your place: ${ref.name} (${"%.1f".format(ref.distanceKm)} km$height).",
                        "Station für deinen Ort: ${ref.name} (${"%.1f".format(ref.distanceKm)} km$height).",
                        "Stazione per il tuo luogo: ${ref.name} (${"%.1f".format(ref.distanceKm)} km$height).",
                    ))
                } else {
                    add(tr(
                        "No station stands for your place (none within 20 km and 250 m of height): Millibar shows the models.",
                        "Keine Station steht für deinen Ort (keine innerhalb von 20 km und 250 m Höhe): Millibar zeigt die Modelle.",
                        "Nessuna stazione rappresenta il tuo luogo (nessuna entro 20 km e 250 m di quota): Millibar mostra i modelli.",
                    ))
                }
                now.past24hHistory?.let { h ->
                    add(
                        if (h.isStationObserved) tr("Past 24 hours from ${h.sourceLabel}.", "Letzte 24 Stunden von ${h.sourceLabel}.", "Ultime 24 ore da ${h.sourceLabel}.")
                        else tr("Past 24 hours from the models (no station stands for your place).", "Letzte 24 Stunden aus den Modellen (keine Station steht für deinen Ort).", "Ultime 24 ore dai modelli (nessuna stazione rappresenta il tuo luogo)."),
                    )
                }
                val checked = entries.count { it.trustChecked }
                if (checked > 0) {
                    val sus = entries.count { it.suspect }
                    // A station without a rating yet has too little history on this phone (the first day after adding a place).
                    val rated = entries.count { it.trustChecked && it.trust != null }
                    add(if (rated == 0) {
                        tr(
                            "Checks: none of the $checked stations rated yet. Millibar needs at least a day of its own history.",
                            "Prüfung: noch keine der $checked Stationen bewertet. Millibar braucht mindestens einen Tag eigenen Verlauf.",
                            "Controlli: nessuna delle $checked stazioni ancora valutata. A Millibar serve almeno un giorno di storico proprio.",
                        )
                    } else {
                        tr(
                            "Checks: $rated of $checked stations rated, $sus under suspicion.",
                            "Prüfung: $rated von $checked Stationen bewertet, $sus unter Verdacht.",
                            "Controlli: $rated di $checked stazioni valutate, $sus ${plural(sus, "sospetta", "sospette")}.",
                        )
                    })
                }
            }
            summary.forEach {
                Text(text = it, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurface)
            }

            if (entries.isEmpty()) {
                Text(
                    text = tr("No stations found around this place.", "Keine Stationen rund um diesen Ort gefunden.", "Nessuna stazione trovata intorno a questo luogo."),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                return@Column
            }

            // 2. Map
            val pins = remember(entries, roles) {
                entries.map { e ->
                    val role = roles.getValue(e.id)
                    val r = when (role) {
                        Role.CORRECTING -> 6f + 12f * (e.correctionShare ?: 0.0).coerceIn(0.0, 0.5).toFloat()
                        Role.PLACE -> 10f
                        else -> 6f
                    }
                    MapPin(e.id, e.lat, e.lon, role.color(), r, hollow = role == Role.VOLUNTEER)
                }.sortedBy { if (it.id in roles.filterValues { r -> r == Role.PLACE || r == Role.CORRECTING }) 1 else 0 }
            }
            StationOverviewMap(
                location = location,
                pins = pins,
                radarMapClient = radarMapClient,
                selectedPinId = selectedId,
                onSelect = { selectedId = it },
                modifier = Modifier.fillMaxWidth().height(260.dp),
                contentDescription = tr(
                    "Map of ${entries.size} stations around ${location.name}. The list below gives the same stations as text.",
                    "Karte mit ${entries.size} Stationen um ${location.name}. Die Liste darunter nennt dieselben Stationen als Text.",
                    "Mappa di ${entries.size} stazioni intorno a ${location.name}. L'elenco sotto riporta le stesse stazioni come testo.",
                ),
            )

            // 3. Legend
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Row(horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                    LegendDot(Role.CORRECTING, tr("Correcting", "Korrigiert", "Corregge"))
                    LegendDot(Role.PLACE, tr("Your place's", "Für deinen Ort", "Del tuo luogo"))
                }
                Row(horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                    LegendDot(Role.OTHER, tr("Not used now", "Derzeit nicht genutzt", "Ora non usata"))
                    LegendDot(Role.SUSPECT, tr("Suspect", "Verdächtig", "Sospetta"))
                    LegendDot(Role.VOLUNTEER, tr("Volunteer", "Freiwillige", "Volontari"))
                }
                Text(
                    text = tr("Bigger green dots weigh more. Tap a dot for details.", "Größere grüne Punkte zählen mehr. Tippe auf einen Punkt für Details.", "I punti verdi più grandi pesano di più. Tocca un punto per i dettagli."),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }

            // 4. The tapped station
            entries.firstOrNull { it.id == selectedId }?.let { e ->
                StationDetails(e, roles.getValue(e.id), now)
            }

            // 5. The same stations as a list, grouped by what they do
            Text(
                text = if (showList) {
                    tr("Hide the list ▴", "Liste ausblenden ▴", "Nascondi l'elenco ▴")
                } else {
                    tr("Show all ${entries.size} stations ▾", "Alle ${entries.size} Stationen zeigen ▾", "Mostra tutte le ${entries.size} stazioni ▾")
                },
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.primary,
                modifier = Modifier.clickable { showList = !showList }.padding(vertical = 4.dp),
            )
            if (showList) {
                val groups = listOf(
                    Role.PLACE to tr("For your place", "Für deinen Ort", "Per il tuo luogo"),
                    Role.CORRECTING to tr("Correcting the forecast", "Korrigieren die Prognose", "Correggono la previsione"),
                    Role.SUSPECT to tr("Under suspicion", "Unter Verdacht", "Sospette"),
                    Role.OTHER to tr("Not used now", "Derzeit nicht genutzt", "Ora non usate"),
                    Role.VOLUNTEER to tr("Volunteer stations (not used)", "Stationen von Freiwilligen (nicht genutzt)", "Stazioni di volontari (non usate)"),
                )
                groups.forEach { (role, title) ->
                    val members = entries.filter { roles[it.id] == role }
                    if (members.isEmpty()) return@forEach
                    Text(
                        text = "$title (${members.size})",
                        style = MaterialTheme.typography.labelLarge,
                        fontWeight = FontWeight.SemiBold,
                        color = role.color().takeIf { role != Role.OTHER && role != Role.VOLUNTEER } ?: MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(top = 4.dp),
                    )
                    members.forEach { e ->
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(10.dp))
                                .clickable { selectedId = e.id }
                                .padding(vertical = 4.dp),
                        ) {
                            Text(
                                text = "${e.name} · ${"%.1f".format(e.distanceKm)} km" + (e.elevationM?.let { " · ${it.roundToInt()} m" } ?: ""),
                                style = MaterialTheme.typography.bodySmall,
                                fontWeight = FontWeight.Medium,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            Text(
                                text = when {
                                    role == Role.SUSPECT -> trustText(e.trust, e.trustChecked).orEmpty()
                                    e.use == StationUse.CORRECTING -> tr("${pct(e.correctionShare)} of the correction", "${pct(e.correctionShare)} der Korrektur", "${pct(e.correctionShare)} della correzione")
                                    else -> reasonText(e)
                                },
                                style = MaterialTheme.typography.labelSmall,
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
private fun LegendDot(role: Role, label: String) {
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(5.dp)) {
        Canvas(modifier = Modifier.size(10.dp)) {
            val r = size.minDimension / 2
            if (role == Role.VOLUNTEER) {
                drawCircle(color = role.color(), radius = r - 1f, center = Offset(r, r), style = Stroke(width = 2f))
            } else {
                drawCircle(color = role.color(), radius = r, center = Offset(r, r))
            }
        }
        Text(text = label, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

@Composable
private fun StationDetails(e: StationOverviewEntry, role: Role, now: NowSituationalSummary) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .background(MaterialTheme.colorScheme.surface)
            .padding(12.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(modifier = Modifier.size(10.dp).clip(RoundedCornerShape(5.dp)).background(role.color()))
            Spacer(Modifier.width(8.dp))
            Text(text = e.name, style = MaterialTheme.typography.titleSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        val ageMin = e.observedAtEpochSec?.let { ((System.currentTimeMillis() / 1000L - it) / 60L).coerceAtLeast(0) }
        Text(
            text = buildString {
                append(network(e))
                append(" · ${"%.1f".format(e.distanceKm)} km")
                e.elevationM?.let { append(" · ${it.roundToInt()} m") }
                e.temperatureC?.let { append(" · ${"%.1f".format(it)}°C") }
                ageMin?.let { append(" · ${tr("${it}m ago", "vor ${it}m", "${it}m fa")}") }
            },
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        HorizontalDivider(modifier = Modifier.padding(vertical = 2.dp))
        val uses = buildList {
            if (now.referenceStation?.id == e.id) add(tr(
                "Stands for your place: compared with the models in the Now tab.",
                "Steht für deinen Ort: im Tab Jetzt mit den Modellen verglichen.",
                "Rappresenta il tuo luogo: confrontata con i modelli nella scheda Ora.",
            ))
            if (e.past24hFrom(now)) add(tr("Gives the past-24-hours chart.", "Liefert das Diagramm der letzten 24 Stunden.", "Fornisce il grafico delle ultime 24 ore."))
            add(reasonText(e))
            if (e.shown) add(tr("Listed in the Now tab's station list and radar map.", "In der Stationsliste und Radarkarte im Tab Jetzt.", "Nell'elenco stazioni e nella mappa radar della scheda Ora."))
        }
        uses.forEach { Text(text = "• $it", style = MaterialTheme.typography.bodySmall) }
        trustText(e.trust, e.trustChecked)?.let {
            Text(
                text = tr("Checks: ", "Prüfung: ", "Controlli: ") + it,
                style = MaterialTheme.typography.bodySmall,
                color = if (e.suspect) CoralWarn else MaterialTheme.colorScheme.onSurfaceVariant,
            )
        } ?: if (e.use != StationUse.VOLUNTEER && e.kind?.isOfficialReference == false) {
            Text(
                text = tr("Checks: street sensors are not checked.", "Prüfung: Straßensensoren werden nicht geprüft.", "Controlli: i sensori stradali non vengono controllati."),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        } else Unit
    }
}
