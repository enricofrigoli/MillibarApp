package com.millibar.app.ui.screens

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
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.KeyboardArrowDown
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.millibar.app.domain.i18n.LocalLangCode
import com.millibar.app.domain.i18n.tr
import com.millibar.app.ui.components.FullScreenRadarMapDialog
import com.millibar.app.ui.components.setActiveAppLocale
import com.millibar.app.ui.components.setActiveForecastZone
import com.millibar.app.ui.theme.EmeraldOk
import com.millibar.app.ui.theme.SkyAccent
import com.millibar.app.ui.viewmodel.MillibarTab
import com.millibar.app.ui.viewmodel.MillibarViewModel

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun MillibarRootScreen(
    viewModel: MillibarViewModel,
) {
    val state by viewModel.uiState.collectAsState()
    // Set by the Now tab's station link: the Models tab scrolls to its station overview once.
    var focusStations by remember { androidx.compose.runtime.mutableStateOf(false) }
    val uriHandler = LocalUriHandler.current
    val currentCity = state.locations.firstOrNull { it.id == state.selectedLocationId }
    // Strictly bind displayed forecast to selectedLocationId so stale city data can never appear
    val activeForecast = state.forecast?.takeIf { it.location.id == state.selectedLocationId }
    val hasActiveByok = state.apiKeysConfig.isGoogleActive || state.apiKeysConfig.isRainbowActive || state.apiKeysConfig.isForecaActive
    val hasUpdateDot = state.availableUpdate != null

    remember(state.activeLangCode) {
        setActiveAppLocale(state.activeLangCode)
        true
    }
    remember(activeForecast?.timezoneId) {
        setActiveForecastZone(activeForecast?.timezoneId)
        true
    }

    CompositionLocalProvider(LocalLangCode provides state.activeLangCode) {
        Scaffold(
            containerColor = MaterialTheme.colorScheme.background,
            topBar = {
                Column {
                    TopAppBar(
                        colors = TopAppBarDefaults.topAppBarColors(
                            containerColor = MaterialTheme.colorScheme.background,
                        ),
                        title = {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                modifier = Modifier.clickable { viewModel.setCitySheetVisible(true) },
                            ) {
                                Column {
                                    Row(verticalAlignment = Alignment.CenterVertically) {
                                        Text(
                                            text = currentCity?.name ?: "Millibar",
                                            style = MaterialTheme.typography.headlineMedium,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                        )
                                        Icon(
                                            imageVector = Icons.Rounded.KeyboardArrowDown,
                                            contentDescription = tr("Switch city", "Ort wechseln", "Cambia località"),
                                            modifier = Modifier.size(22.dp),
                                        )
                                    }
                                    if (currentCity != null) {
                                        Text(
                                            text = "Millibar · ${currentCity.regionTag.label} · ${currentCity.elevationM.toInt()} m",
                                            style = MaterialTheme.typography.labelSmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        )
                                    }
                                }
                            }
                        },
                        actions = {
                            IconButton(onClick = { viewModel.setApiKeysSheetVisible(true) }) {
                                Box {
                                    Icon(
                                        Icons.Rounded.Settings,
                                        contentDescription = tr("Settings, language & backup", "Einstellungen, Sprache & Backup", "Impostazioni, lingua e backup"),
                                    )
                                    if (hasUpdateDot || hasActiveByok) {
                                        Box(
                                            modifier = Modifier
                                                .size(8.dp)
                                                .clip(CircleShape)
                                                .background(if (hasUpdateDot) SkyAccent else EmeraldOk)
                                                .align(Alignment.TopEnd),
                                        )
                                    }
                                }
                            }
                            IconButton(onClick = { viewModel.refresh() }, enabled = !state.isRefreshing) {
                                if (state.isRefreshing) {
                                    CircularProgressIndicator(modifier = Modifier.size(20.dp), strokeWidth = 2.dp)
                                } else {
                                    Icon(
                                        Icons.Rounded.Refresh,
                                        contentDescription = tr("Refresh", "Aktualisieren", "Aggiorna"),
                                    )
                                }
                            }
                        },
                    )

                    SingleChoiceSegmentedButtonRow(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 16.dp, vertical = 4.dp),
                    ) {
                        MillibarTab.entries.forEachIndexed { idx, tab ->
                            SegmentedButton(
                                shape = SegmentedButtonDefaults.itemShape(idx, MillibarTab.entries.size),
                                onClick = { viewModel.selectTab(tab) },
                                selected = state.activeTab == tab,
                                label = {
                                    Text(
                                        text = tab.title,
                                        fontWeight = if (state.activeTab == tab) FontWeight.SemiBold else FontWeight.Normal,
                                    )
                                },
                            )
                        }
                    }

                    // Dismissible GitHub Release update notification banner
                    val updateInfo = state.availableUpdate
                    if (state.showUpdateBanner && updateInfo != null) {
                        Surface(
                            shape = RoundedCornerShape(14.dp),
                            color = SkyAccent.copy(alpha = 0.16f),
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 16.dp, vertical = 4.dp),
                        ) {
                            Row(
                                modifier = Modifier.padding(start = 12.dp, end = 6.dp, top = 8.dp, bottom = 8.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        text = tr(
                                            "Update ${updateInfo.tagName} available on GitHub",
                                            "Update ${updateInfo.tagName} auf GitHub verfügbar",
                                            "Aggiornamento ${updateInfo.tagName} disponibile su GitHub",
                                        ),
                                        style = MaterialTheme.typography.labelMedium,
                                        color = SkyAccent,
                                        fontWeight = FontWeight.Bold,
                                    )
                                    Text(
                                        text = if (updateInfo.hasDirectApkAsset) {
                                            tr("Tap to download the latest APK", "Tippen zum Herunterladen der APK", "Tocca per scaricare il nuovo APK")
                                        } else {
                                            tr("Tap to open GitHub Release page", "Tippen zum Öffnen der GitHub-Seite", "Tocca per aprire la pagina GitHub Release")
                                        },
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                }
                                Button(
                                    onClick = { runCatching { uriHandler.openUri(updateInfo.downloadUrl) } },
                                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                                    colors = ButtonDefaults.buttonColors(containerColor = SkyAccent),
                                ) {
                                    Icon(Icons.Rounded.Download, contentDescription = null, modifier = Modifier.size(15.dp))
                                    Spacer(Modifier.width(4.dp))
                                    Text(
                                        text = if (updateInfo.hasDirectApkAsset) "APK" else tr("Open", "Öffnen", "Apri"),
                                        style = MaterialTheme.typography.labelSmall,
                                        fontWeight = FontWeight.Bold,
                                    )
                                }
                                IconButton(
                                    onClick = { viewModel.dismissUpdateBanner() },
                                    modifier = Modifier.size(30.dp),
                                ) {
                                    Icon(
                                        Icons.Rounded.Close,
                                        contentDescription = tr("Dismiss", "Ausblenden", "Ignora"),
                                        modifier = Modifier.size(16.dp),
                                    )
                                }
                            }
                        }
                    }
                }
            },
        ) { innerPadding ->
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(innerPadding),
            ) {
                when {
                    state.isLoading && activeForecast == null -> {
                        Column(
                            modifier = Modifier.align(Alignment.Center),
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(12.dp),
                        ) {
                            CircularProgressIndicator()
                            Text(
                                text = tr(
                                    "Fusing independent European models...",
                                    "Europäische Wettermodelle werden fusioniert...",
                                    "Fusione dei modelli meteorologici europei...",
                                ),
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }

                    activeForecast == null -> {
                        Column(
                            modifier = Modifier.align(Alignment.Center).padding(24.dp),
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            Text(
                                text = state.errorMessage ?: tr(
                                    "No weather data available",
                                    "Keine Wetterdaten verfügbar",
                                    "Nessun dato meteo disponibile",
                                ),
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.error,
                            )
                            Button(onClick = { viewModel.refresh() }) {
                                Text(tr("Retry", "Erneut versuchen", "Riprova"))
                            }
                        }
                    }

                    else -> {
                        // Key by location.id and activeLangCode so city/language switches cleanly reset all tab state
                        key(activeForecast.location.id, state.activeLangCode) {
                            when (state.activeTab) {
                                MillibarTab.GLANCE -> EverydayGlanceScreen(
                                    bundle = activeForecast,
                                    onOpenNow = { viewModel.selectTab(MillibarTab.NOW) },
                                    onInspectModels = { viewModel.selectTab(MillibarTab.MODELS) },
                                )
                                MillibarTab.NOW -> NowScreen(
                                    bundle = activeForecast,
                                    radarMetadata = state.radarMapMetadata,
                                    radarMapClient = viewModel.radarMapClient,
                                    onExpandRadar = { viewModel.setFullScreenRadarVisible(true) },
                                    stationHistoryDownloading = state.stationHistoryDownloading,
                                    onDownloadStationHistory = viewModel::downloadStationHistory,
                                    onOpenStationOverview = {
                                        focusStations = true
                                        viewModel.selectTab(MillibarTab.MODELS)
                                    },
                                )
                                MillibarTab.MODELS -> PowerUserScreen(
                                    bundle = activeForecast,
                                    radarMapClient = viewModel.radarMapClient,
                                    focusStations = focusStations,
                                    onStationsFocused = { focusStations = false },
                                    selectedVariable = state.selectedVariable,
                                    hiddenModels = state.hiddenModels,
                                    showGoogleBenchmark = state.showGoogleBenchmarkOnChart,
                                    applyCalibration = state.applyCalibration,
                                    pendingSnapshotsCount = state.pendingSnapshotsCount,
                                    isVerifying = state.isVerifying,
                                    verificationBanner = state.verificationBanner,
                                    onSelectVariable = viewModel::selectVariable,
                                    onToggleModel = viewModel::toggleModelVisibility,
                                    onToggleGoogleBenchmark = viewModel::toggleGoogleBenchmarkOnChart,
                                    onToggleCalibration = viewModel::toggleApplyCalibration,
                                    onVerifyNow = viewModel::runVerificationNow,
                                    onResetCalibration = viewModel::resetCalibrationForCurrentCity,
                                    onOpenGroundTruthPicker = viewModel::openGroundTruthSheet,
                                    onOpenApiKeysSettings = { viewModel.setApiKeysSheetVisible(true) },
                                )
                            }
                        }
                    }
                }
            }
        }

        if (state.showFullScreenRadar && activeForecast != null) {
            FullScreenRadarMapDialog(
                location = activeForecast.location,
                nearbyStations = activeForecast.nowSummary?.nearbyStations.orEmpty(),
                radarMetadata = state.radarMapMetadata,
                radarMapClient = viewModel.radarMapClient,
                onDismiss = { viewModel.setFullScreenRadarVisible(false) },
            )
        }

        if (state.showCitySheet) {
            CityManagerDialog(
                savedLocations = state.locations,
                selectedLocationId = state.selectedLocationId,
                searchQuery = state.searchQuery,
                searchResults = state.searchResults,
                isSearching = state.isSearchingCities,
                onQueryChange = viewModel::updateCitySearchQuery,
                onSelectLocation = viewModel::selectLocation,
                onAddLocation = viewModel::addAndSelectLocation,
                onDeleteLocation = viewModel::deleteLocation,
                onDismiss = { viewModel.setCitySheetVisible(false) },
            )
        }

        if (state.showGroundTruthSheet && currentCity != null) {
            GroundTruthPickerDialog(
                location = currentCity,
                nearbyArpaStations = state.nearbyArpaStations,
                isLoadingArpa = state.isLoadingArpaStations,
                arpaFilter = state.arpaSearchFilter,
                onFilterChange = viewModel::updateArpaFilter,
                onSelect = viewModel::selectGroundTruth,
                onDismiss = viewModel::closeGroundTruthSheet,
            )
        }

        if (state.showApiKeysSheet) {
            ApiKeysSettingsDialog(
                config = state.apiKeysConfig,
                activeCityName = currentCity?.name ?: tr("Location", "Ort", "Località"),
                availableUpdate = state.availableUpdate,
                isCheckingUpdates = state.isCheckingUpdates,
                updateCheckStatusMessage = state.updateCheckStatusMessage,
                updateCheckIsError = state.updateCheckIsError,
                keySaveError = state.keySaveError,
                isTestingGoogle = state.isTestingGoogleKey,
                googleTestResult = state.googleKeyTestResult,
                isTestingRainbow = state.isTestingRainbowKey,
                rainbowTestResult = state.rainbowKeyTestResult,
                isTestingForeca = state.isTestingForecaKey,
                forecaTestResult = state.forecaKeyTestResult,
                isProcessingBackup = state.isProcessingBackup,
                backupStatusMessage = state.backupStatusMessage,
                backupStatusIsError = state.backupStatusIsError,
                onSetAppLanguage = viewModel::setAppLanguage,
                onSetAutoCheckUpdates = viewModel::setAutoCheckUpdates,
                onCheckForUpdatesNow = viewModel::checkForUpdatesNow,
                onSaveGoogleKey = viewModel::saveGoogleWeatherKey,
                onToggleGoogleEnabled = viewModel::toggleGoogleWeatherEnabled,
                onSetGoogleMonthlyCap = viewModel::setGoogleMonthlyCap,
                onClearGoogleKey = viewModel::clearGoogleWeatherKey,
                onTestGoogleKey = viewModel::testGoogleWeatherKey,
                onSaveRainbowKey = viewModel::saveRainbowAiKey,
                onToggleRainbowEnabled = viewModel::toggleRainbowAiEnabled,
                onToggleRainbowMapTiles = viewModel::setRainbowMapTilesEnabled,
                onSetRainbowMonthlyCap = viewModel::setRainbowMonthlyCap,
                onClearRainbowKey = viewModel::clearRainbowAiKey,
                onTestRainbowKey = viewModel::testRainbowAiKey,
                onSaveForecaKey = viewModel::saveForecaKey,
                onToggleForecaEnabled = viewModel::toggleForecaEnabled,
                onSetForecaDailyCap = viewModel::setForecaDailyCap,
                onClearForecaKey = viewModel::clearForecaKey,
                onTestForecaKey = viewModel::testForecaKey,
                onToggleBackgroundSync = viewModel::setBackgroundSyncEnabled,
                onExportEncryptedBackup = viewModel::exportEncryptedBackup,
                onNotifyBackupFileSaved = viewModel::notifyBackupFileSaved,
                onImportEncryptedBackup = viewModel::importEncryptedBackup,
                onResetCounters = viewModel::resetApiQuotaCounters,
                onDismiss = { viewModel.setApiKeysSheetVisible(false) },
            )
        }
    }
}
