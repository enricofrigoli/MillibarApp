package com.millibar.app.ui.viewmodel

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.millibar.app.BuildConfig
import com.millibar.app.data.local.ApiKeysConfigSnapshot
import com.millibar.app.data.remote.RadarMapClient
import com.millibar.app.data.repository.WeatherRepository
import com.millibar.app.domain.i18n.AppLanguagePref
import com.millibar.app.domain.i18n.I18n
import com.millibar.app.domain.i18n.LangCode
import com.millibar.app.domain.i18n.plural
import com.millibar.app.domain.i18n.tr
import com.millibar.app.domain.model.ApiKeyTestResult
import com.millibar.app.domain.model.AppUpdateInfo
import com.millibar.app.domain.model.ArpaStationInfo
import com.millibar.app.domain.model.FusedForecastBundle
import com.millibar.app.domain.model.GroundTruthSourceType
import com.millibar.app.domain.model.ModelId
import com.millibar.app.domain.model.RadarMapMetadata
import com.millibar.app.domain.model.SavedLocation
import com.millibar.app.domain.model.UpdateCheckOutcome
import com.millibar.app.domain.model.WeatherVariable
import com.millibar.app.ui.components.setActiveAppLocale
import com.millibar.app.ui.components.setActiveForecastZone
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

enum class MillibarTab {
    GLANCE,
    NOW,
    MODELS;

    val title: String
        get() = when (this) {
            GLANCE -> tr("Forecast", "Prognose", "Previsioni")
            NOW -> tr("Now", "Jetzt", "Ora")
            MODELS -> tr("Models", "Modelle", "Modelli")
        }
}

data class MillibarUiState(
    val locations: List<SavedLocation> = emptyList(),
    val selectedLocationId: Long? = null,
    val forecast: FusedForecastBundle? = null,
    val radarMapMetadata: RadarMapMetadata? = null,
    val showFullScreenRadar: Boolean = false,
    val isLoading: Boolean = true,
    val isRefreshing: Boolean = false,
    val errorMessage: String? = null,
    val activeTab: MillibarTab = MillibarTab.GLANCE,
    val selectedVariable: WeatherVariable = WeatherVariable.TEMPERATURE,
    val hiddenModels: Set<ModelId> = emptySet(),
    val showGoogleBenchmarkOnChart: Boolean = true,
    val applyCalibration: Boolean = true,
    val pendingSnapshotsCount: Int = 0,
    val isVerifying: Boolean = false,
    /** The stations' first history download, started from the Now tab, is running. */
    val stationHistoryDownloading: Boolean = false,
    val verificationBanner: String? = null,
    val activeLangCode: LangCode = I18n.activeLang,
    // GitHub App Update Checker
    val availableUpdate: AppUpdateInfo? = null,
    val showUpdateBanner: Boolean = false,
    val isCheckingUpdates: Boolean = false,
    val updateCheckStatusMessage: String? = null,
    val updateCheckIsError: Boolean = false,
    // City search sheet
    val showCitySheet: Boolean = false,
    val searchQuery: String = "",
    val searchResults: List<SavedLocation> = emptyList(),
    val isSearchingCities: Boolean = false,
    // Ground-truth / Italian ARPA station picker sheet
    val showGroundTruthSheet: Boolean = false,
    val nearbyArpaStations: List<ArpaStationInfo> = emptyList(),
    val isLoadingArpaStations: Boolean = false,
    val arpaSearchFilter: String = "",
    // Settings, Encrypted Backup & Optional BYOK API Keys sheet
    val showApiKeysSheet: Boolean = false,
    val apiKeysConfig: ApiKeysConfigSnapshot = ApiKeysConfigSnapshot(),
    val keySaveError: String? = null,
    val isTestingGoogleKey: Boolean = false,
    val googleKeyTestResult: ApiKeyTestResult? = null,
    val isTestingRainbowKey: Boolean = false,
    val rainbowKeyTestResult: ApiKeyTestResult? = null,
    val isTestingForecaKey: Boolean = false,
    val forecaKeyTestResult: ApiKeyTestResult? = null,
    val isProcessingBackup: Boolean = false,
    val backupStatusMessage: String? = null,
    val backupStatusIsError: Boolean = false,
)

class MillibarViewModel(
    private val repository: WeatherRepository,
) : ViewModel() {

    val radarMapClient: RadarMapClient = repository.radarMapClient

    private val _uiState = MutableStateFlow(
        MillibarUiState(
            apiKeysConfig = repository.apiKeysConfig.value,
            activeLangCode = I18n.applyPreference(repository.apiKeysConfig.value.languagePref),
        ),
    )
    val uiState: StateFlow<MillibarUiState> = _uiState.asStateFlow()

    @Volatile
    private var pendingSelectedId: Long? = null

    private var searchJob: Job? = null
    private var forecastJob: Job? = null
    private var opportunisticVerifyJob: Job? = null

    init {
        viewModelScope.launch {
            val seeded = repository.ensureDefaultLocations()
            val firstId = seeded.firstOrNull()?.id
            pendingSelectedId = firstId
            _uiState.update { it.copy(locations = seeded, selectedLocationId = firstId) }
            if (firstId != null) {
                loadForecast(firstId, forceRefresh = false)
            }
        }
        viewModelScope.launch {
            repository.observeLocations().collect { locs ->
                if (pendingSelectedId != null && locs.any { it.id == pendingSelectedId }) {
                    pendingSelectedId = null
                }
                var fallbackToLoad: Long? = null
                _uiState.update { state ->
                    val currentId = state.selectedLocationId
                    val validId = when {
                        currentId != null && (currentId == pendingSelectedId || locs.any { it.id == currentId }) -> currentId
                        else -> locs.firstOrNull()?.id
                    }
                    if (validId != currentId) {
                        fallbackToLoad = validId
                        state.copy(
                            locations = locs,
                            selectedLocationId = validId,
                            forecast = if (state.forecast?.location?.id == validId) state.forecast else null,
                            isLoading = validId != null && state.forecast?.location?.id != validId,
                            errorMessage = null,
                        )
                    } else {
                        state.copy(locations = locs)
                    }
                }
                fallbackToLoad?.let { loadForecast(it, forceRefresh = false) }
            }
        }
        viewModelScope.launch {
            repository.apiKeysConfig.collect { cfg ->
                val resolved = I18n.applyPreference(cfg.languagePref)
                setActiveAppLocale(resolved)
                _uiState.update { it.copy(apiKeysConfig = cfg, activeLangCode = resolved) }
            }
        }
        // Non-blocking foreground GitHub release check (at most once per 24h when enabled)
        val initialCfg = repository.apiKeysConfig.value
        val nowSec = System.currentTimeMillis() / 1000L
        if (initialCfg.autoCheckUpdates && (nowSec - initialCfg.lastUpdateCheckEpochSec) >= 24 * 3600L) {
            performUpdateCheck(manual = false)
        }
    }

    fun selectTab(tab: MillibarTab) {
        _uiState.update { it.copy(activeTab = tab) }
    }

    fun setFullScreenRadarVisible(visible: Boolean) {
        _uiState.update { it.copy(showFullScreenRadar = visible) }
    }

    fun selectLocation(locationId: Long) {
        val currentState = _uiState.value
        val alreadyShowingThisCity = currentState.selectedLocationId == locationId &&
            currentState.forecast?.location?.id == locationId &&
            currentState.errorMessage == null
        if (alreadyShowingThisCity) {
            _uiState.update { it.copy(showCitySheet = false) }
            return
        }
        pendingSelectedId = locationId
        _uiState.update {
            it.copy(
                selectedLocationId = locationId,
                forecast = null,
                isLoading = true,
                isRefreshing = false,
                errorMessage = null,
                showCitySheet = false,
                hiddenModels = emptySet(),
                verificationBanner = null,
            )
        }
        loadForecast(locationId, forceRefresh = false)
    }

    fun refresh() {
        val id = _uiState.value.selectedLocationId ?: return
        loadForecast(id, forceRefresh = true)
    }

    fun selectVariable(variable: WeatherVariable) {
        _uiState.update { it.copy(selectedVariable = variable) }
    }

    fun toggleModelVisibility(modelId: ModelId) {
        _uiState.update { state ->
            val next = if (modelId in state.hiddenModels) {
                state.hiddenModels - modelId
            } else {
                state.hiddenModels + modelId
            }
            state.copy(hiddenModels = next)
        }
    }

    fun toggleGoogleBenchmarkOnChart() {
        _uiState.update { it.copy(showGoogleBenchmarkOnChart = !it.showGoogleBenchmarkOnChart) }
    }

    // --- Language & GitHub App Updates ---

    fun setAppLanguage(pref: AppLanguagePref) {
        repository.apiKeysStore.setLanguagePref(pref)
        val resolved = I18n.applyPreference(pref)
        setActiveAppLocale(resolved)
        _uiState.update {
            it.copy(
                activeLangCode = resolved,
                verificationBanner = null,
                updateCheckStatusMessage = null,
            )
        }
        _uiState.value.selectedLocationId?.let { id ->
            loadForecast(id, forceRefresh = false)
        }
    }

    fun setAutoCheckUpdates(enabled: Boolean) {
        repository.apiKeysStore.setAutoCheckUpdates(enabled)
    }

    fun checkForUpdatesNow() {
        performUpdateCheck(manual = true)
    }

    fun dismissUpdateBanner() {
        val tag = _uiState.value.availableUpdate?.tagName
        if (!tag.isNullOrBlank()) {
            repository.apiKeysStore.setDismissedUpdateTag(tag)
        }
        _uiState.update { it.copy(showUpdateBanner = false) }
    }

    private fun performUpdateCheck(manual: Boolean) {
        viewModelScope.launch {
            if (manual) {
                _uiState.update {
                    it.copy(isCheckingUpdates = true, updateCheckStatusMessage = null, updateCheckIsError = false)
                }
            }
            val currentVer = BuildConfig.VERSION_NAME
            val outcome = repository.checkForAppUpdates(currentVer) ?: run {
                _uiState.update { it.copy(isCheckingUpdates = false) }
                return@launch
            }
            when (outcome) {
                is UpdateCheckOutcome.UpdateAvailable -> {
                    val dismissed = repository.apiKeysConfig.value.dismissedUpdateTag
                    val showBanner = manual || outcome.info.tagName != dismissed
                    _uiState.update {
                        it.copy(
                            availableUpdate = outcome.info,
                            showUpdateBanner = showBanner,
                            isCheckingUpdates = false,
                            updateCheckStatusMessage = if (manual) {
                                tr(
                                    "New release ${outcome.info.tagName} is available on GitHub!",
                                    "Neue Version ${outcome.info.tagName} auf GitHub verfügbar!",
                                    "Nuova versione ${outcome.info.tagName} disponibile su GitHub!",
                                )
                            } else {
                                it.updateCheckStatusMessage
                            },
                            updateCheckIsError = false,
                        )
                    }
                }
                is UpdateCheckOutcome.UpToDate -> {
                    _uiState.update {
                        it.copy(
                            availableUpdate = null,
                            showUpdateBanner = false,
                            isCheckingUpdates = false,
                            updateCheckStatusMessage = if (manual) {
                                tr(
                                    "You're up to date (v$currentVer).",
                                    "Millibar ist aktuell (v$currentVer).",
                                    "Millibar è aggiornato (v$currentVer).",
                                )
                            } else {
                                it.updateCheckStatusMessage
                            },
                            updateCheckIsError = false,
                        )
                    }
                }
                is UpdateCheckOutcome.NoReleasesYet -> {
                    _uiState.update {
                        it.copy(
                            availableUpdate = null,
                            showUpdateBanner = false,
                            isCheckingUpdates = false,
                            updateCheckStatusMessage = if (manual) {
                                tr(
                                    "No published releases found on GitHub yet (running v$currentVer).",
                                    "Noch keine veröffentlichten Releases auf GitHub gefunden (aktiv: v$currentVer).",
                                    "Nessuna release pubblicata su GitHub al momento (in uso: v$currentVer).",
                                )
                            } else {
                                it.updateCheckStatusMessage
                            },
                            updateCheckIsError = false,
                        )
                    }
                }
                is UpdateCheckOutcome.Error -> {
                    _uiState.update {
                        it.copy(
                            isCheckingUpdates = false,
                            updateCheckStatusMessage = if (manual) outcome.message else it.updateCheckStatusMessage,
                            updateCheckIsError = if (manual) true else it.updateCheckIsError,
                        )
                    }
                }
            }
        }
    }

    // --- Settings, Encrypted Backup & Optional BYOK API Keys ---

    fun setApiKeysSheetVisible(visible: Boolean) {
        _uiState.update {
            it.copy(
                showApiKeysSheet = visible,
                keySaveError = if (!visible) null else it.keySaveError,
                backupStatusMessage = if (!visible) null else it.backupStatusMessage,
                updateCheckStatusMessage = if (!visible) null else it.updateCheckStatusMessage,
                googleKeyTestResult = if (!visible) null else it.googleKeyTestResult,
                rainbowKeyTestResult = if (!visible) null else it.rainbowKeyTestResult,
                forecaKeyTestResult = if (!visible) null else it.forecaKeyTestResult,
            )
        }
    }

    fun saveGoogleWeatherKey(rawKey: String) {
        val ok = repository.apiKeysStore.saveGoogleWeatherKey(rawKey)
        if (!ok) {
            _uiState.update { it.copy(keySaveError = "Android Keystore failed to encrypt Google key on this device.") }
            return
        }
        _uiState.update { it.copy(googleKeyTestResult = null, keySaveError = null) }
        _uiState.value.selectedLocationId?.let { loadForecast(it, forceRefresh = true) }
    }

    fun toggleGoogleWeatherEnabled(enabled: Boolean) {
        repository.apiKeysStore.setGoogleWeatherEnabled(enabled)
        _uiState.value.selectedLocationId?.let { loadForecast(it, forceRefresh = enabled) }
    }

    fun clearGoogleWeatherKey() {
        repository.apiKeysStore.clearGoogleWeatherKey()
        _uiState.update { it.copy(googleKeyTestResult = null, keySaveError = null) }
        _uiState.value.selectedLocationId?.let { loadForecast(it, forceRefresh = false) }
    }

    fun testGoogleWeatherKey(inputKey: String) {
        val loc = currentLocation() ?: return
        val keyToTest = inputKey.trim().ifEmpty { repository.apiKeysStore.getGoogleWeatherKey().orEmpty() }
        viewModelScope.launch {
            _uiState.update { it.copy(isTestingGoogleKey = true, googleKeyTestResult = null) }
            val res = repository.testGoogleWeatherKey(keyToTest, loc)
            _uiState.update { it.copy(isTestingGoogleKey = false, googleKeyTestResult = res) }
        }
    }

    fun saveRainbowAiKey(rawKey: String) {
        val ok = repository.apiKeysStore.saveRainbowAiKey(rawKey)
        if (!ok) {
            _uiState.update { it.copy(keySaveError = "Android Keystore failed to encrypt Rainbow.ai key on this device.") }
            return
        }
        _uiState.update { it.copy(rainbowKeyTestResult = null, keySaveError = null) }
        _uiState.value.selectedLocationId?.let { loadForecast(it, forceRefresh = true) }
        refreshRadarMetadataOnly()
    }

    fun toggleRainbowAiEnabled(enabled: Boolean) {
        repository.apiKeysStore.setRainbowAiEnabled(enabled)
        _uiState.value.selectedLocationId?.let { loadForecast(it, forceRefresh = enabled) }
        refreshRadarMetadataOnly()
    }

    fun setRainbowMapTilesEnabled(enabled: Boolean) {
        repository.apiKeysStore.setRainbowMapTilesEnabled(enabled)
        refreshRadarMetadataOnly()
    }

    fun clearRainbowAiKey() {
        repository.apiKeysStore.clearRainbowAiKey()
        _uiState.update { it.copy(rainbowKeyTestResult = null, keySaveError = null) }
        _uiState.value.selectedLocationId?.let { loadForecast(it, forceRefresh = false) }
        refreshRadarMetadataOnly()
    }

    fun testRainbowAiKey(inputKey: String) {
        val loc = currentLocation() ?: return
        val keyToTest = inputKey.trim().ifEmpty { repository.apiKeysStore.getRainbowAiKey().orEmpty() }
        viewModelScope.launch {
            _uiState.update { it.copy(isTestingRainbowKey = true, rainbowKeyTestResult = null) }
            val res = repository.testRainbowAiKey(keyToTest, loc)
            _uiState.update { it.copy(isTestingRainbowKey = false, rainbowKeyTestResult = res) }
        }
    }

    fun saveForecaKey(rawKey: String) {
        val ok = repository.apiKeysStore.saveForecaKey(rawKey)
        if (!ok) {
            _uiState.update { it.copy(keySaveError = "Android Keystore failed to encrypt Foreca key on this device.") }
            return
        }
        _uiState.update { it.copy(forecaKeyTestResult = null, keySaveError = null) }
        _uiState.value.selectedLocationId?.let { loadForecast(it, forceRefresh = true) }
    }

    fun toggleForecaEnabled(enabled: Boolean) {
        repository.apiKeysStore.setForecaEnabled(enabled)
        _uiState.value.selectedLocationId?.let { loadForecast(it, forceRefresh = enabled) }
    }

    fun clearForecaKey() {
        repository.apiKeysStore.clearForecaKey()
        _uiState.update { it.copy(forecaKeyTestResult = null, keySaveError = null) }
        _uiState.value.selectedLocationId?.let { loadForecast(it, forceRefresh = false) }
    }

    fun testForecaKey(inputKey: String) {
        val loc = currentLocation() ?: return
        val keyToTest = inputKey.trim().ifEmpty { repository.apiKeysStore.getForecaKey().orEmpty() }
        viewModelScope.launch {
            _uiState.update { it.copy(isTestingForecaKey = true, forecaKeyTestResult = null) }
            val res = repository.testForecaKey(keyToTest, loc)
            _uiState.update { it.copy(isTestingForecaKey = false, forecaKeyTestResult = res) }
        }
    }

    fun setForecaDailyCap(cap: Int) {
        repository.apiKeysStore.setForecaDailyCap(cap)
    }

    fun setGoogleMonthlyCap(cap: Int) {
        repository.apiKeysStore.setGoogleMonthlyCap(cap)
    }

    fun setRainbowMonthlyCap(cap: Int) {
        repository.apiKeysStore.setRainbowMonthlyCap(cap)
        refreshRadarMetadataOnly()
    }

    fun setBackgroundSyncEnabled(enabled: Boolean) {
        repository.setBackgroundSyncEnabled(enabled)
    }

    fun resetApiQuotaCounters() {
        repository.apiKeysStore.resetMonthlyCounters()
    }

    fun exportEncryptedBackup(
        passphrase: String,
        includeApiKeys: Boolean,
        onBytesReady: (ByteArray) -> Unit,
    ) {
        viewModelScope.launch {
            _uiState.update {
                it.copy(isProcessingBackup = true, backupStatusMessage = null, backupStatusIsError = false)
            }
            val result = repository.exportEncryptedBackup(passphrase, includeApiKeys)
            result.onSuccess { bytes ->
                _uiState.update {
                    it.copy(
                        isProcessingBackup = false,
                        backupStatusMessage = tr(
                            "Encrypted backup ready (${bytes.size / 1024} KB). Choose where to save it.",
                            "Verschlüsseltes Backup bereit (${bytes.size / 1024} KB). Speicherort wählen.",
                            "Backup cifrato pronto (${bytes.size / 1024} KB). Scegli dove salvarlo.",
                        ),
                        backupStatusIsError = false,
                    )
                }
                onBytesReady(bytes)
            }.onFailure { err ->
                _uiState.update {
                    it.copy(
                        isProcessingBackup = false,
                        backupStatusMessage = err.message ?: tr(
                            "Failed to encrypt backup.",
                            "Verschlüsselung des Backups fehlgeschlagen.",
                            "Impossibile cifrare il backup.",
                        ),
                        backupStatusIsError = true,
                    )
                }
            }
        }
    }

    fun notifyBackupFileSaved(success: Boolean, detail: String? = null) {
        _uiState.update {
            it.copy(
                backupStatusMessage = detail ?: if (success) {
                    tr(
                        "Encrypted .mbar backup saved successfully.",
                        "Verschlüsseltes .mbar-Backup erfolgreich gespeichert.",
                        "Backup cifrato .mbar salvato correttamente.",
                    )
                } else {
                    tr(
                        "Failed to write backup file to selected destination.",
                        "Backup-Datei konnte nicht gespeichert werden.",
                        "Impossibile salvare il file di backup nella destinazione scelta.",
                    )
                },
                backupStatusIsError = !success,
            )
        }
    }

    fun importEncryptedBackup(encryptedBytes: ByteArray, passphrase: String) {
        viewModelScope.launch {
            _uiState.update {
                it.copy(isProcessingBackup = true, backupStatusMessage = null, backupStatusIsError = false)
            }
            val result = repository.importEncryptedBackup(encryptedBytes, passphrase)
            result.onSuccess { summary ->
                val restored = repository.ensureDefaultLocations()
                val firstId = restored.firstOrNull()?.id
                pendingSelectedId = firstId
                val resolvedLang = I18n.applyPreference(repository.apiKeysConfig.value.languagePref)
                setActiveAppLocale(resolvedLang)
                _uiState.update {
                    it.copy(
                        locations = restored,
                        selectedLocationId = firstId,
                        forecast = null,
                        isLoading = firstId != null,
                        activeLangCode = resolvedLang,
                        isProcessingBackup = false,
                        backupStatusMessage = summary,
                        backupStatusIsError = false,
                    )
                }
                if (firstId != null) {
                    loadForecast(firstId, forceRefresh = true)
                }
            }.onFailure { err ->
                _uiState.update {
                    it.copy(
                        isProcessingBackup = false,
                        backupStatusMessage = err.message ?: tr(
                            "Failed to decrypt or restore backup.",
                            "Entschlüsselung oder Wiederherstellung fehlgeschlagen.",
                            "Impossibile decifrare o ripristinare il backup.",
                        ),
                        backupStatusIsError = true,
                    )
                }
            }
        }
    }

    private fun refreshRadarMetadataOnly() {
        viewModelScope.launch {
            val meta = runCatching { repository.fetchRadarMapMetadata(forceRefresh = true) }.getOrNull()
            if (meta != null) {
                _uiState.update { it.copy(radarMapMetadata = meta) }
            }
        }
    }

    fun toggleApplyCalibration(enabled: Boolean) {
        val id = _uiState.value.selectedLocationId ?: return
        _uiState.update { it.copy(applyCalibration = enabled) }
        loadForecast(id, forceRefresh = false)
    }

    /** The stations' first history download now, on mobile data too (the Now tab's button), then a fresh station refresh. */
    fun downloadStationHistory() {
        val id = _uiState.value.selectedLocationId ?: return
        val loc = currentLocation() ?: return
        if (_uiState.value.stationHistoryDownloading) return
        viewModelScope.launch {
            _uiState.update { it.copy(stationHistoryDownloading = true) }
            runCatching { repository.fillStationHistoryNow(loc) }
            _uiState.update { it.copy(stationHistoryDownloading = false) }
            loadForecast(id, forceRefresh = true)
        }
    }

    fun runVerificationNow() {
        val id = _uiState.value.selectedLocationId ?: return
        viewModelScope.launch {
            _uiState.update { it.copy(isVerifying = true, verificationBanner = null) }
            val report = runCatching { repository.runVerificationCycle(id) }.getOrNull()
            val msg = if (report != null) {
                tr(
                    "Verified ${report.newlyVerifiedSnapshots} ${plural(report.newlyVerifiedSnapshots, "snapshot", "snapshots")} against ${report.groundTruthLabel} (${report.observationsStored}h obs saved, ${report.pendingSnapshots} pending).",
                    "${report.newlyVerifiedSnapshots} ${plural(report.newlyVerifiedSnapshots, "Snapshot", "Snapshots")} gegen ${report.groundTruthLabel} geprüft (${report.observationsStored}h Messwerte gespeichert, ${report.pendingSnapshots} ausstehend).",
                    "${plural(report.newlyVerifiedSnapshots, "Verificato", "Verificati")} ${report.newlyVerifiedSnapshots} snapshot con ${report.groundTruthLabel} (${report.observationsStored}h osservazioni salvate, ${report.pendingSnapshots} in attesa).",
                )
            } else {
                tr(
                    "Verification failed — check network connection.",
                    "Überprüfung fehlgeschlagen — Netzwerkverbindung prüfen.",
                    "Verifica non riuscita — controlla la connessione di rete.",
                )
            }
            _uiState.update {
                it.copy(
                    isVerifying = false,
                    pendingSnapshotsCount = report?.pendingSnapshots ?: it.pendingSnapshotsCount,
                    verificationBanner = msg,
                )
            }
            loadForecast(id, forceRefresh = false)
        }
    }

    fun resetCalibrationForCurrentCity() {
        val id = _uiState.value.selectedLocationId ?: return
        viewModelScope.launch {
            repository.resetCalibration(id)
            _uiState.update {
                it.copy(
                    pendingSnapshotsCount = 0,
                    verificationBanner = tr(
                        "Calibration history reset for this location.",
                        "Kalibrierungsverlauf für diesen Ort zurückgesetzt.",
                        "Cronologia di calibrazione azzerata per questa località.",
                    ),
                )
            }
            loadForecast(id, forceRefresh = false)
        }
    }

    // --- City Sheet ---

    fun setCitySheetVisible(visible: Boolean) {
        _uiState.update {
            it.copy(
                showCitySheet = visible,
                searchQuery = if (!visible) "" else it.searchQuery,
                searchResults = if (!visible) emptyList() else it.searchResults,
            )
        }
    }

    fun updateCitySearchQuery(query: String) {
        _uiState.update { it.copy(searchQuery = query) }
        searchJob?.cancel()
        if (query.trim().length < 2) {
            _uiState.update { it.copy(searchResults = emptyList(), isSearchingCities = false) }
            return
        }
        searchJob = viewModelScope.launch {
            delay(320)
            _uiState.update { it.copy(isSearchingCities = true) }
            val results = runCatching { repository.searchCities(query) }.getOrDefault(emptyList())
            _uiState.update { it.copy(searchResults = results, isSearchingCities = false) }
        }
    }

    fun addAndSelectLocation(location: SavedLocation) {
        viewModelScope.launch {
            val newId = repository.addLocation(location)
            pendingSelectedId = newId
            _uiState.update {
                it.copy(
                    selectedLocationId = newId,
                    forecast = null,
                    isLoading = true,
                    isRefreshing = false,
                    errorMessage = null,
                    showCitySheet = false,
                    hiddenModels = emptySet(),
                    verificationBanner = null,
                    searchQuery = "",
                    searchResults = emptyList(),
                )
            }
            loadForecast(newId, forceRefresh = true)
        }
    }

    fun deleteLocation(locationId: Long) {
        viewModelScope.launch {
            if (pendingSelectedId == locationId) pendingSelectedId = null
            repository.deleteLocation(locationId)
            val remaining = _uiState.value.locations.filter { it.id != locationId }
            if (_uiState.value.selectedLocationId == locationId) {
                remaining.firstOrNull()?.let { selectLocation(it.id) }
            }
        }
    }

    // --- Ground Truth & Italian Regional ARPA Station Picker (<= 40 km) ---

    fun openGroundTruthSheet() {
        val loc = currentLocation() ?: return
        _uiState.update {
            it.copy(
                showGroundTruthSheet = true,
                arpaSearchFilter = "",
                isLoadingArpaStations = loc.countryCode.equals("IT", ignoreCase = true),
            )
        }
        if (loc.countryCode.equals("IT", ignoreCase = true)) {
            viewModelScope.launch {
                val stations = runCatching { repository.discoverNearbyArpaStations(loc) }
                    .getOrDefault(emptyList())
                _uiState.update {
                    it.copy(
                        nearbyArpaStations = stations,
                        isLoadingArpaStations = false,
                    )
                }
            }
        }
    }

    fun closeGroundTruthSheet() {
        _uiState.update { it.copy(showGroundTruthSheet = false) }
    }

    fun updateArpaFilter(filter: String) {
        _uiState.update { it.copy(arpaSearchFilter = filter) }
    }

    fun selectGroundTruth(type: GroundTruthSourceType, arpaStation: ArpaStationInfo? = null) {
        val id = _uiState.value.selectedLocationId ?: return
        viewModelScope.launch {
            repository.updateGroundTruthSource(id, type, arpaStation)
            val targetName = arpaStation?.name ?: type.label
            _uiState.update {
                it.copy(
                    showGroundTruthSheet = false,
                    verificationBanner = tr(
                        "Ground truth updated to $targetName.",
                        "Referenzquelle geändert auf $targetName.",
                        "Fonte di riferimento aggiornata a $targetName.",
                    ),
                )
            }
            loadForecast(id, forceRefresh = false)
        }
    }

    private fun currentLocation(): SavedLocation? {
        val id = _uiState.value.selectedLocationId ?: return null
        return _uiState.value.locations.firstOrNull { it.id == id }
    }

    private fun loadForecast(locationId: Long, forceRefresh: Boolean) {
        forecastJob?.cancel()
        opportunisticVerifyJob?.cancel()
        forecastJob = viewModelScope.launch {
            _uiState.update {
                it.copy(
                    forecast = if (it.forecast?.location?.id == locationId) it.forecast else null,
                    isLoading = it.forecast == null || it.forecast.location.id != locationId,
                    isRefreshing = forceRefresh && it.forecast?.location?.id == locationId,
                    errorMessage = null,
                )
            }
            val forecastDef = async {
                repository.getFusedForecast(
                    locationId = locationId,
                    applyCalibration = _uiState.value.applyCalibration,
                    forceRefresh = forceRefresh,
                )
            }
            val radarMetaDef = async {
                runCatching { repository.fetchRadarMapMetadata(forceRefresh) }.getOrNull()
            }
            val res = forecastDef.await()
            val radarMeta = radarMetaDef.await() ?: _uiState.value.radarMapMetadata
            val pending = runCatching { repository.countPendingSnapshots(locationId) }.getOrDefault(0)

            // Guard against stale completion if selectedLocationId changed
            if (_uiState.value.selectedLocationId != locationId) return@launch

            res.onSuccess { bundle ->
                setActiveForecastZone(bundle.timezoneId)
                _uiState.update {
                    it.copy(
                        forecast = bundle,
                        radarMapMetadata = radarMeta,
                        isLoading = false,
                        isRefreshing = false,
                        errorMessage = null,
                        pendingSnapshotsCount = pending,
                    )
                }
                // Non-blocking foreground opportunistic snapshot verification (0% background battery)
                opportunisticVerifyJob = viewModelScope.launch {
                    val report = runCatching {
                        repository.maybeRunOpportunisticVerification(locationId)
                    }.getOrNull()
                    if (report != null && report.newlyVerifiedSnapshots > 0 &&
                        _uiState.value.selectedLocationId == locationId
                    ) {
                        val refreshed = repository.getFusedForecast(
                            locationId = locationId,
                            applyCalibration = _uiState.value.applyCalibration,
                            forceRefresh = false,
                        ).getOrNull()
                        _uiState.update { state ->
                            if (state.selectedLocationId != locationId) state
                            else state.copy(
                                forecast = refreshed ?: state.forecast,
                                pendingSnapshotsCount = report.pendingSnapshots,
                            )
                        }
                    }
                }
            }.onFailure { err ->
                _uiState.update {
                    it.copy(
                        forecast = if (it.forecast?.location?.id == locationId) it.forecast else null,
                        radarMapMetadata = radarMeta,
                        isLoading = false,
                        isRefreshing = false,
                        errorMessage = err.message ?: tr(
                            "Failed to load weather data",
                            "Wetterdaten konnten nicht geladen werden",
                            "Impossibile caricare i dati meteo",
                        ),
                    )
                }
            }
        }
    }

    companion object {
        fun factory(repository: WeatherRepository): ViewModelProvider.Factory =
            object : ViewModelProvider.Factory {
                @Suppress("UNCHECKED_CAST")
                override fun <T : ViewModel> create(modelClass: Class<T>): T =
                    MillibarViewModel(repository) as T
            }
    }
}
