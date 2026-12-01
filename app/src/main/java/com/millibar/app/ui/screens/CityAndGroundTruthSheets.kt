package com.millibar.app.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.LocationOn
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.Sensors
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.millibar.app.domain.RegionResolver
import com.millibar.app.domain.i18n.tr
import com.millibar.app.domain.model.ArpaStationInfo
import com.millibar.app.domain.model.GroundTruthSourceType
import com.millibar.app.domain.model.SavedLocation

@Composable
fun CityManagerDialog(
    savedLocations: List<SavedLocation>,
    selectedLocationId: Long?,
    searchQuery: String,
    searchResults: List<SavedLocation>,
    isSearching: Boolean,
    onQueryChange: (String) -> Unit,
    onSelectLocation: (Long) -> Unit,
    onAddLocation: (SavedLocation) -> Unit,
    onDeleteLocation: (Long) -> Unit,
    onDismiss: () -> Unit,
) {
    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false),
    ) {
        Surface(
            shape = RoundedCornerShape(24.dp),
            color = MaterialTheme.colorScheme.surface,
            modifier = Modifier
                .fillMaxWidth()
                .padding(16.dp)
                .heightIn(max = 620.dp),
        ) {
            Column(modifier = Modifier.padding(18.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(tr("Locations", "Orte", "Località"), style = MaterialTheme.typography.headlineMedium)
                    IconButton(onClick = onDismiss) {
                        Icon(Icons.Rounded.Close, contentDescription = tr("Close", "Schließen", "Chiudi"))
                    }
                }

                OutlinedTextField(
                    value = searchQuery,
                    onValueChange = onQueryChange,
                    placeholder = {
                        Text(
                            tr(
                                "Search city (Germany, Italy, Europe...)",
                                "Ort suchen (Deutschland, Italien, Europa...)",
                                "Cerca località (Italia, Germania, Europa...)",
                            ),
                        )
                    },
                    leadingIcon = { Icon(Icons.Rounded.Search, contentDescription = null) },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )

                Spacer(Modifier.height(12.dp))

                if (isSearching) {
                    Row(
                        modifier = Modifier.fillMaxWidth().padding(12.dp),
                        horizontalArrangement = Arrangement.Center,
                    ) {
                        CircularProgressIndicator(modifier = Modifier.size(24.dp))
                    }
                } else if (searchQuery.trim().length >= 2) {
                    Text(
                        text = tr("Search Results", "Suchergebnisse", "Risultati della ricerca"),
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Spacer(Modifier.height(6.dp))
                    LazyColumn(
                        modifier = Modifier.weight(1f, fill = false),
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        items(searchResults) { city ->
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(12.dp))
                                    .background(MaterialTheme.colorScheme.surfaceVariant)
                                    .clickable { onAddLocation(city) }
                                    .padding(12.dp),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        text = "${city.name}, ${city.countryCode}",
                                        style = MaterialTheme.typography.bodyMedium,
                                        fontWeight = FontWeight.SemiBold,
                                    )
                                    Text(
                                        text = "${city.adminRegion} · ${city.elevationM.toInt()} m · ${city.regionTag.label}",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                }
                                Icon(Icons.Rounded.Add, contentDescription = tr("Add", "Hinzufügen", "Aggiungi"), tint = MaterialTheme.colorScheme.primary)
                            }
                        }
                    }
                } else {
                    Text(
                        text = tr("Saved Cities", "Gespeicherte Orte", "Località salvate"),
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Spacer(Modifier.height(6.dp))
                    LazyColumn(
                        modifier = Modifier.weight(1f, fill = false),
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        items(savedLocations, key = { it.id }) { loc ->
                            val isSelected = loc.id == selectedLocationId
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(14.dp))
                                    .background(
                                        if (isSelected) MaterialTheme.colorScheme.primaryContainer
                                        else MaterialTheme.colorScheme.surfaceVariant,
                                    )
                                    .clickable { onSelectLocation(loc.id) }
                                    .padding(horizontal = 12.dp, vertical = 10.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Icon(
                                    imageVector = Icons.Rounded.LocationOn,
                                    contentDescription = null,
                                    tint = if (isSelected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier.size(18.dp),
                                )
                                Column(
                                    modifier = Modifier.weight(1f).padding(horizontal = 10.dp),
                                ) {
                                    Text(
                                        text = "${loc.name} (${loc.countryCode})",
                                        style = MaterialTheme.typography.bodyMedium,
                                        fontWeight = FontWeight.SemiBold,
                                    )
                                    Text(
                                        text = "${loc.regionTag.label} · ${loc.elevationM.toInt()} m",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                }
                                if (savedLocations.size > 1) {
                                    IconButton(onClick = { onDeleteLocation(loc.id) }) {
                                        Icon(
                                            Icons.Rounded.DeleteOutline,
                                            contentDescription = tr("Delete", "Löschen", "Elimina"),
                                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                            modifier = Modifier.size(18.dp),
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

/**
 * Ground-Truth Verification Source Picker:
 * - Default in Italy: Open-Meteo High-Res Analysis (or regional ARPA station <= 40 km)
 * - Default in Germany: DWD SYNOP Station (Bright Sky) with option to switch to Open-Meteo
 */
@Composable
fun GroundTruthPickerDialog(
    location: SavedLocation,
    nearbyArpaStations: List<ArpaStationInfo>,
    isLoadingArpa: Boolean,
    arpaFilter: String,
    onFilterChange: (String) -> Unit,
    onSelect: (GroundTruthSourceType, ArpaStationInfo?) -> Unit,
    onDismiss: () -> Unit,
) {
    val isItaly = RegionResolver.isItaly(location.regionTag)
    val isGermany = RegionResolver.supportsBrightSky(location.regionTag)
    val filteredStations = nearbyArpaStations.filter { st ->
        arpaFilter.isBlank() ||
            st.name.contains(arpaFilter, ignoreCase = true) ||
            st.province.contains(arpaFilter, ignoreCase = true) ||
            st.network.label.contains(arpaFilter, ignoreCase = true)
    }

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false),
    ) {
        Surface(
            shape = RoundedCornerShape(24.dp),
            color = MaterialTheme.colorScheme.surface,
            modifier = Modifier
                .fillMaxWidth()
                .padding(16.dp)
                .heightIn(max = 640.dp),
        ) {
            Column(modifier = Modifier.padding(18.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(tr("Ground Truth Source", "Referenzquelle (Ground Truth)", "Fonte di riferimento"), style = MaterialTheme.typography.headlineMedium)
                        Text(
                            text = tr(
                                "Used by Millibar's SQLite verification loop for ${location.name}",
                                "Für die lokale SQLite-Kalibrierung in ${location.name}",
                                "Usata dal ciclo di verifica SQLite per ${location.name}",
                            ),
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    IconButton(onClick = onDismiss) {
                        Icon(Icons.Rounded.Close, contentDescription = tr("Close", "Schließen", "Chiudi"))
                    }
                }

                Spacer(Modifier.height(10.dp))

                // Option 1: Open-Meteo High-Res Analysis (Default for Italy & Europe)
                val isOpenMeteoSelected = location.groundTruthType == GroundTruthSourceType.OPEN_METEO_ANALYSIS ||
                    (location.groundTruthType == GroundTruthSourceType.AUTO_DEFAULT && !isGermany)
                GroundTruthOptionRow(
                    title = tr("Open-Meteo High-Res Analysis", "Open-Meteo Hochauflösende Analyse", "Analisi ad alta risoluzione Open-Meteo") +
                        if (isItaly) tr(" (Default)", " (Standard)", " (Predefinita)") else "",
                    subtitle = tr(
                        "Pan-European stitched initial analysis · zero setup · full variable coverage",
                        "Europaweite Analysefelder · keine Einrichtung · volle Variablenabdeckung",
                        "Analisi europea continua · zero configurazione · copertura completa variabili",
                    ),
                    selected = isOpenMeteoSelected,
                    onClick = { onSelect(GroundTruthSourceType.OPEN_METEO_ANALYSIS, null) },
                )

                // Option 2: DWD SYNOP (Germany)
                if (isGermany) {
                    Spacer(Modifier.height(6.dp))
                    val isDwdSelected = location.groundTruthType == GroundTruthSourceType.DWD_SYNOP ||
                        location.groundTruthType == GroundTruthSourceType.AUTO_DEFAULT
                    GroundTruthOptionRow(
                        title = tr(
                            "DWD SYNOP Station via Bright Sky (Default)",
                            "DWD-SYNOP-Station über Bright Sky (Standard)",
                            "Stazione DWD SYNOP via Bright Sky (Predefinita)",
                        ),
                        subtitle = tr(
                            "Official nearest German weather station observations with elevation correction",
                            "Offizielle nächstgelegene DWD-Messstation mit Höhenkorrektur",
                            "Osservazioni ufficiali della stazione DWD più vicina con correzione altimetrica",
                        ),
                        selected = isDwdSelected,
                        onClick = { onSelect(GroundTruthSourceType.DWD_SYNOP, null) },
                    )
                }

                // Option 3: Italian Regional ARPA Stations
                if (isItaly) {
                    Spacer(Modifier.height(12.dp))
                    HorizontalDivider(color = MaterialTheme.colorScheme.outline.copy(alpha = 0.25f))
                    Spacer(Modifier.height(10.dp))

                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        Icon(Icons.Rounded.Sensors, contentDescription = null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(18.dp))
                        Text(
                            text = tr(
                                "Regional Italian ARPA Stations ≤ 40 km (Optional)",
                                "Regionale italienische ARPA-Stationen ≤ 40 km (Optional)",
                                "Stazioni ARPA regionali ≤ 40 km (Opzionale)",
                            ),
                            style = MaterialTheme.typography.titleMedium,
                        )
                    }
                    Text(
                        text = tr(
                            "Live credential-free stations within 40 km from ARPA Lombardia, Meteo 3R (Piemonte, Liguria, Valle d'Aosta), ARPAV Veneto, Alto Adige, and MeteoTrentino.",
                            "Frei zugängliche Stationen im 40-km-Umkreis von ARPA Lombardia, Meteo 3R, ARPAV Veneto, Südtirol und MeteoTrentino.",
                            "Stazioni libere entro 40 km da ARPA Lombardia, Meteo 3R (Piemonte, Liguria, VdA), ARPAV Veneto, Alto Adige e MeteoTrentino.",
                        ),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )

                    Spacer(Modifier.height(8.dp))
                    OutlinedTextField(
                        value = arpaFilter,
                        onValueChange = onFilterChange,
                        placeholder = {
                            Text(
                                tr(
                                    "Filter station or province (BS, MI, TO, GE, VR, BZ...)",
                                    "Station oder Provinz filtern (BS, MI, TO, GE, VR, BZ...)",
                                    "Filtra stazione o provincia (BS, MI, TO, GE, VR, BZ...)",
                                ),
                            )
                        },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    Spacer(Modifier.height(8.dp))

                    if (isLoadingArpa) {
                        Row(
                            modifier = Modifier.fillMaxWidth().padding(18.dp),
                            horizontalArrangement = Arrangement.Center,
                        ) {
                            CircularProgressIndicator(modifier = Modifier.size(24.dp))
                        }
                    } else if (filteredStations.isEmpty()) {
                        Text(
                            text = tr(
                                "No open regional ARPA stations found within 40 km of ${location.name}. Keeping Open-Meteo Analysis as default.",
                                "Keine offenen ARPA-Stationen im 40-km-Umkreis von ${location.name} gefunden. Open-Meteo-Analyse bleibt aktiv.",
                                "Nessuna stazione ARPA aperta entro 40 km da ${location.name}. Rimane attiva l'analisi Open-Meteo.",
                            ),
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(vertical = 8.dp),
                        )
                    } else {
                        LazyColumn(
                            modifier = Modifier.weight(1f, fill = false),
                            verticalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            items(filteredStations) { st ->
                                val isChosen = location.arpaStation?.stationId == st.stationId &&
                                    location.groundTruthType == st.network
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .clip(RoundedCornerShape(12.dp))
                                        .background(
                                            if (isChosen) MaterialTheme.colorScheme.primaryContainer
                                            else MaterialTheme.colorScheme.surfaceVariant,
                                        )
                                        .clickable { onSelect(st.network, st) }
                                        .padding(10.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    Column(modifier = Modifier.weight(1f)) {
                                        Text(
                                            text = "${st.name} (${st.province})",
                                            style = MaterialTheme.typography.bodyMedium,
                                            fontWeight = FontWeight.SemiBold,
                                        )
                                        Text(
                                            text = "${st.network.label} · ${"%.1f".format(st.distanceKm)} km · ${st.elevationM.toInt()} m",
                                            style = MaterialTheme.typography.labelSmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        )
                                    }
                                    if (isChosen) {
                                        Icon(Icons.Rounded.Check, contentDescription = tr("Selected", "Ausgewählt", "Selezionata"), tint = MaterialTheme.colorScheme.primary)
                                    }
                                }
                            }
                        }
                    }
                }

                Spacer(Modifier.height(8.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.End,
                ) {
                    TextButton(onClick = onDismiss) { Text(tr("Done", "Fertig", "Fine")) }
                }
            }
        }
    }
}

@Composable
private fun GroundTruthOptionRow(
    title: String,
    subtitle: String,
    selected: Boolean,
    onClick: () -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(14.dp))
            .background(
                if (selected) MaterialTheme.colorScheme.primaryContainer
                else MaterialTheme.colorScheme.surfaceVariant,
            )
            .clickable(onClick = onClick)
            .padding(horizontal = 10.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        RadioButton(selected = selected, onClick = onClick)
        Column(modifier = Modifier.weight(1f).padding(start = 6.dp)) {
            Text(text = title, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.SemiBold)
            Text(text = subtitle, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}
