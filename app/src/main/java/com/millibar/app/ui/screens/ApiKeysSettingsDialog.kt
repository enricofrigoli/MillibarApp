package com.millibar.app.ui.screens

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.ErrorOutline
import androidx.compose.material.icons.rounded.Language
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material.icons.rounded.SystemUpdateAlt
import androidx.compose.material.icons.rounded.Visibility
import androidx.compose.material.icons.rounded.VisibilityOff
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.millibar.app.BuildConfig
import com.millibar.app.data.local.ApiKeysConfigSnapshot
import com.millibar.app.data.local.EncryptedBackupManager
import com.millibar.app.data.remote.GitHubUpdateClient
import com.millibar.app.domain.i18n.AppLanguagePref
import com.millibar.app.domain.i18n.tr
import com.millibar.app.domain.model.ApiKeyTestResult
import com.millibar.app.domain.model.AppUpdateInfo
import com.millibar.app.ui.theme.AmberWarm
import com.millibar.app.ui.theme.CoralWarn
import com.millibar.app.ui.theme.EmeraldOk
import com.millibar.app.ui.theme.SkyAccent
import java.time.LocalDate

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun ApiKeysSettingsDialog(
    config: ApiKeysConfigSnapshot,
    activeCityName: String,
    availableUpdate: AppUpdateInfo?,
    isCheckingUpdates: Boolean,
    updateCheckStatusMessage: String?,
    updateCheckIsError: Boolean,
    keySaveError: String?,
    isTestingGoogle: Boolean,
    googleTestResult: ApiKeyTestResult?,
    isTestingRainbow: Boolean,
    rainbowTestResult: ApiKeyTestResult?,
    isTestingForeca: Boolean,
    forecaTestResult: ApiKeyTestResult?,
    isProcessingBackup: Boolean,
    backupStatusMessage: String?,
    backupStatusIsError: Boolean,
    onSetAppLanguage: (AppLanguagePref) -> Unit,
    onSetAutoCheckUpdates: (Boolean) -> Unit,
    onCheckForUpdatesNow: () -> Unit,
    onSaveGoogleKey: (String) -> Unit,
    onToggleGoogleEnabled: (Boolean) -> Unit,
    onSetGoogleMonthlyCap: (Int) -> Unit,
    onClearGoogleKey: () -> Unit,
    onTestGoogleKey: (String) -> Unit,
    onSaveRainbowKey: (String) -> Unit,
    onToggleRainbowEnabled: (Boolean) -> Unit,
    onToggleRainbowMapTiles: (Boolean) -> Unit,
    onSetRainbowMonthlyCap: (Int) -> Unit,
    onClearRainbowKey: () -> Unit,
    onTestRainbowKey: (String) -> Unit,
    onSaveForecaKey: (String) -> Unit,
    onToggleForecaEnabled: (Boolean) -> Unit,
    onSetForecaDailyCap: (Int) -> Unit,
    onClearForecaKey: () -> Unit,
    onTestForecaKey: (String) -> Unit,
    onToggleBackgroundSync: (Boolean) -> Unit,
    onExportEncryptedBackup: (String, Boolean, (ByteArray) -> Unit) -> Unit,
    onNotifyBackupFileSaved: (Boolean, String?) -> Unit,
    onImportEncryptedBackup: (ByteArray, String) -> Unit,
    onResetCounters: () -> Unit,
    onDismiss: () -> Unit,
) {
    val context = LocalContext.current
    val uriHandler = LocalUriHandler.current
    var googleInput by remember { mutableStateOf("") }
    var googleVisible by remember { mutableStateOf(false) }
    var rainbowInput by remember { mutableStateOf("") }
    var rainbowVisible by remember { mutableStateOf(false) }
    var forecaInput by remember { mutableStateOf("") }
    var forecaVisible by remember { mutableStateOf(false) }

    var backupPassphrase by remember { mutableStateOf("") }
    var backupPassphraseVisible by remember { mutableStateOf(false) }
    var includeKeysInBackup by remember(config.hasGoogleWeatherKey, config.hasRainbowAiKey, config.hasForecaKey) {
        mutableStateOf(config.hasGoogleWeatherKey || config.hasRainbowAiKey || config.hasForecaKey)
    }
    var pendingExportBytes by remember { mutableStateOf<ByteArray?>(null) }

    val createBackupDocLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.CreateDocument("application/octet-stream"),
    ) { uri ->
        val bytes = pendingExportBytes
        pendingExportBytes = null
        if (uri == null || bytes == null) {
            onNotifyBackupFileSaved(true, tr("Backup export canceled.", "Backup-Export abgebrochen.", "Esportazione backup annullata."))
            return@rememberLauncherForActivityResult
        }
        val writeRes = runCatching {
            context.contentResolver.openOutputStream(uri)?.use { out ->
                out.write(bytes)
                out.flush()
            } ?: error("Unable to open destination stream.")
        }
        if (writeRes.isSuccess) {
            onNotifyBackupFileSaved(
                true,
                tr(
                    "Encrypted backup (${bytes.size / 1024} KB) saved to your chosen drive.",
                    "Verschlüsseltes Backup (${bytes.size / 1024} KB) erfolgreich gespeichert.",
                    "Backup cifrato (${bytes.size / 1024} KB) salvato nella posizione scelta.",
                ),
            )
        } else {
            onNotifyBackupFileSaved(
                false,
                writeRes.exceptionOrNull()?.message ?: tr("Failed to write backup file.", "Backup konnte nicht geschrieben werden.", "Impossibile scrivere il file di backup."),
            )
        }
    }

    val openBackupDocLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument(),
    ) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        val readRes = runCatching {
            context.contentResolver.openInputStream(uri)?.use { inp ->
                val bytes = inp.readBytes()
                require(bytes.size <= 16 * 1024 * 1024) { "Backup file exceeds 16 MB limit." }
                bytes
            } ?: error("Unable to read selected backup file.")
        }
        readRes.onSuccess { bytes ->
            onImportEncryptedBackup(bytes, backupPassphrase)
        }.onFailure { err ->
            onNotifyBackupFileSaved(
                false,
                err.message ?: tr("Failed to read backup file.", "Backup-Datei konnte nicht gelesen werden.", "Impossibile leggere il file di backup."),
            )
        }
    }

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false),
    ) {
        Surface(
            shape = RoundedCornerShape(24.dp),
            color = MaterialTheme.colorScheme.background,
            modifier = Modifier
                .fillMaxWidth(0.94f)
                .padding(vertical = 20.dp),
        ) {
            Column(modifier = Modifier.fillMaxWidth()) {
                // Pinned header
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(start = 18.dp, end = 10.dp, top = 12.dp, bottom = 8.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Icon(Icons.Rounded.Settings, contentDescription = null, tint = SkyAccent)
                        Text(
                            text = tr("Settings, Backup & APIs", "Einstellungen, Backup & APIs", "Impostazioni, Backup e API"),
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.Bold,
                        )
                    }
                    IconButton(onClick = onDismiss) {
                        Icon(Icons.Rounded.Close, contentDescription = tr("Close", "Schließen", "Chiudi"))
                    }
                }

                HorizontalDivider(color = MaterialTheme.colorScheme.outline.copy(alpha = 0.2f))

                // Scrollable middle content (bounded so footer is never cut off on any screen height)
                Column(
                    modifier = Modifier
                        .weight(1f, fill = false)
                        .verticalScroll(rememberScrollState())
                        .padding(horizontal = 18.dp, vertical = 14.dp),
                    verticalArrangement = Arrangement.spacedBy(14.dp),
                ) {
                    // On-device security & privacy banner
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(12.dp))
                            .background(EmeraldOk.copy(alpha = 0.12f))
                            .padding(12.dp),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Lock,
                            contentDescription = null,
                            tint = EmeraldOk,
                            modifier = Modifier.size(18.dp),
                        )
                        Text(
                            text = tr(
                                "Zero cloud auto-backup · Zero background drain by default · Personal API keys encrypted in Android Keystore (AES-256-GCM) with No-Store disk-cache isolation.",
                                "Kein Cloud-Backup · Kein Hintergrundverbrauch · Eigene API-Schlüssel per Android Keystore (AES-256-GCM) verschlüsselt & vom Cache isoliert.",
                                "Zero backup su cloud · Zero consumo in background predefinito · Chiavi API cifrate in Android Keystore (AES-256-GCM) con isolamento dalla cache.",
                            ),
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurface,
                        )
                    }

                    keySaveError?.let { errMsg ->
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(12.dp))
                                .background(CoralWarn.copy(alpha = 0.14f))
                                .padding(10.dp),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Icon(Icons.Rounded.ErrorOutline, contentDescription = null, tint = CoralWarn, modifier = Modifier.size(16.dp))
                            Text(text = errMsg, style = MaterialTheme.typography.labelSmall, color = CoralWarn)
                        }
                    }

                    // 0a. Language Selector (System / English / Deutsch / Italiano)
                    Surface(
                        shape = RoundedCornerShape(16.dp),
                        color = MaterialTheme.colorScheme.surfaceVariant,
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Column(
                            modifier = Modifier.padding(14.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                Icon(Icons.Rounded.Language, contentDescription = null, tint = SkyAccent, modifier = Modifier.size(18.dp))
                                Text(
                                    text = tr("App Language", "App-Sprache", "Lingua dell'app"),
                                    style = MaterialTheme.typography.titleSmall,
                                    fontWeight = FontWeight.Bold,
                                )
                            }
                            Text(
                                text = tr(
                                    "Follows device language automatically or lock Millibar to English, Deutsch, or Italiano.",
                                    "Folgt automatisch der Gerätesprache oder stellt Millibar fest auf English, Deutsch oder Italiano ein.",
                                    "Segue automaticamente la lingua del dispositivo oppure fissa Millibar in English, Deutsch o Italiano.",
                                ),
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                            FlowRow(
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                verticalArrangement = Arrangement.spacedBy(4.dp),
                            ) {
                                AppLanguagePref.entries.forEach { pref ->
                                    FilterChip(
                                        selected = config.languagePref == pref,
                                        onClick = { onSetAppLanguage(pref) },
                                        label = { Text(pref.displayName) },
                                    )
                                }
                            }
                        }
                    }

                    // 0b. GitHub Release Update Checker (enricofrigoli/MillibarApp)
                    Surface(
                        shape = RoundedCornerShape(16.dp),
                        color = MaterialTheme.colorScheme.surfaceVariant,
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Column(
                            modifier = Modifier.padding(14.dp),
                            verticalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                    modifier = Modifier.weight(1f),
                                ) {
                                    Icon(Icons.Rounded.SystemUpdateAlt, contentDescription = null, tint = SkyAccent, modifier = Modifier.size(18.dp))
                                    Column {
                                        Text(
                                            text = tr("App Updates (GitHub)", "App-Updates (GitHub)", "Aggiornamenti app (GitHub)"),
                                            style = MaterialTheme.typography.titleSmall,
                                            fontWeight = FontWeight.Bold,
                                        )
                                        Text(
                                            text = "v${BuildConfig.VERSION_NAME} · ${GitHubUpdateClient.DEFAULT_GITHUB_REPO}",
                                            style = MaterialTheme.typography.labelSmall,
                                            color = SkyAccent,
                                            fontWeight = FontWeight.SemiBold,
                                        )
                                    }
                                }
                                Switch(
                                    checked = config.autoCheckUpdates,
                                    onCheckedChange = onSetAutoCheckUpdates,
                                )
                            }

                            Text(
                                text = tr(
                                    "Checks GitHub Releases at most once per 24h when opening the app and suggests downloading newer APK builds.",
                                    "Prüft beim App-Start maximal einmal pro 24h auf neue GitHub-Releases und bietet den APK-Download an.",
                                    "Controlla su GitHub Releases al massimo una volta ogni 24h all'apertura dell'app e suggerisce il download del nuovo APK.",
                                ),
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )

                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                OutlinedButton(
                                    onClick = onCheckForUpdatesNow,
                                    enabled = !isCheckingUpdates,
                                    modifier = Modifier.weight(1f),
                                ) {
                                    if (isCheckingUpdates) {
                                        CircularProgressIndicator(modifier = Modifier.size(14.dp), strokeWidth = 2.dp)
                                        Spacer(Modifier.width(6.dp))
                                    } else {
                                        Icon(Icons.Rounded.Refresh, contentDescription = null, modifier = Modifier.size(15.dp))
                                        Spacer(Modifier.width(6.dp))
                                    }
                                    Text(tr("Check for Updates", "Auf Updates prüfen", "Controlla aggiornamenti"), maxLines = 1)
                                }
                                if (availableUpdate != null) {
                                    Button(
                                        onClick = { runCatching { uriHandler.openUri(availableUpdate.downloadUrl) } },
                                        modifier = Modifier.weight(1f),
                                    ) {
                                        Icon(Icons.Rounded.Download, contentDescription = null, modifier = Modifier.size(15.dp))
                                        Spacer(Modifier.width(6.dp))
                                        Text(
                                            text = "${availableUpdate.tagName} APK",
                                            maxLines = 1,
                                        )
                                    }
                                }
                            }

                            updateCheckStatusMessage?.let { msg ->
                                val tint = if (updateCheckIsError) CoralWarn else EmeraldOk
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .clip(RoundedCornerShape(10.dp))
                                        .background(tint.copy(alpha = 0.14f))
                                        .padding(10.dp),
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    Icon(
                                        imageVector = if (updateCheckIsError) Icons.Rounded.ErrorOutline else Icons.Rounded.CheckCircle,
                                        contentDescription = null,
                                        tint = tint,
                                        modifier = Modifier.size(16.dp),
                                    )
                                    Text(text = msg, style = MaterialTheme.typography.labelSmall, color = tint)
                                }
                            }
                        }
                    }

                    // 1. Passphrase-Encrypted Manual Backup (.mbar)
                    Surface(
                        shape = RoundedCornerShape(16.dp),
                        color = MaterialTheme.colorScheme.surfaceVariant,
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Column(
                            modifier = Modifier.padding(14.dp),
                            verticalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            Text(
                                text = tr("Encrypted Local Backup (.mbar)", "Verschlüsseltes lokales Backup (.mbar)", "Backup locale cifrato (.mbar)"),
                                style = MaterialTheme.typography.titleSmall,
                                fontWeight = FontWeight.Bold,
                            )
                            Text(
                                text = tr(
                                    "OS cloud backups are completely disabled. Export or import your saved cities, 21-day EWMA calibration history, and snapshots to any drive of your choice (AES-256-GCM + PBKDF2-SHA256).",
                                    "Cloud-Backups sind deaktiviert. Exportiere oder importiere deine Orte, 21-Tage-EWMA-Kalibrierung und Snapshots verschlüsselt auf einen Speicherort deiner Wahl (AES-256-GCM + PBKDF2-SHA256).",
                                    "I backup cloud di sistema sono disattivati. Esporta o importa località, calibrazioni EWMA a 21 giorni e snapshot su qualsiasi unità a tua scelta (AES-256-GCM + PBKDF2-SHA256).",
                                ),
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )

                            OutlinedTextField(
                                value = backupPassphrase,
                                onValueChange = { backupPassphrase = it },
                                singleLine = true,
                                label = {
                                    Text(
                                        tr(
                                            "Backup passphrase (min ${EncryptedBackupManager.MIN_PASSPHRASE_LENGTH} chars)",
                                            "Backup-Passwort (mind. ${EncryptedBackupManager.MIN_PASSPHRASE_LENGTH} Zeichen)",
                                            "Passphrase di backup (min ${EncryptedBackupManager.MIN_PASSPHRASE_LENGTH} caratteri)",
                                        ),
                                    )
                                },
                                visualTransformation = if (backupPassphraseVisible) VisualTransformation.None else PasswordVisualTransformation(),
                                trailingIcon = {
                                    IconButton(onClick = { backupPassphraseVisible = !backupPassphraseVisible }) {
                                        Icon(
                                            imageVector = if (backupPassphraseVisible) Icons.Rounded.VisibilityOff else Icons.Rounded.Visibility,
                                            contentDescription = tr("Toggle passphrase visibility", "Passwort anzeigen/verbergen", "Mostra/nascondi passphrase"),
                                        )
                                    }
                                },
                                modifier = Modifier.fillMaxWidth(),
                            )

                            if (config.hasGoogleWeatherKey || config.hasRainbowAiKey || config.hasForecaKey) {
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .clip(RoundedCornerShape(10.dp))
                                        .background(MaterialTheme.colorScheme.surface)
                                        .padding(horizontal = 12.dp, vertical = 8.dp),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    Text(
                                        text = tr(
                                            "Include personal API keys in encrypted backup",
                                            "Eigene API-Schlüssel im Backup einschließen",
                                            "Includi chiavi API personali nel backup cifrato",
                                        ),
                                        style = MaterialTheme.typography.labelSmall,
                                        modifier = Modifier.weight(1f),
                                    )
                                    Switch(
                                        checked = includeKeysInBackup,
                                        onCheckedChange = { includeKeysInBackup = it },
                                    )
                                }
                            }

                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                Button(
                                    onClick = {
                                        onExportEncryptedBackup(backupPassphrase, includeKeysInBackup) { bytes ->
                                            pendingExportBytes = bytes
                                            createBackupDocLauncher.launch("millibar_backup_${LocalDate.now()}.mbar")
                                        }
                                    },
                                    enabled = !isProcessingBackup && backupPassphrase.length >= EncryptedBackupManager.MIN_PASSPHRASE_LENGTH,
                                    modifier = Modifier.weight(1f),
                                ) {
                                    if (isProcessingBackup) {
                                        CircularProgressIndicator(modifier = Modifier.size(14.dp), strokeWidth = 2.dp)
                                        Spacer(Modifier.width(6.dp))
                                    }
                                    Text(tr("Export .mbar", "Export .mbar", "Esporta .mbar"), maxLines = 1)
                                }
                                OutlinedButton(
                                    onClick = {
                                        openBackupDocLauncher.launch(arrayOf("*/*"))
                                    },
                                    enabled = !isProcessingBackup && backupPassphrase.isNotEmpty(),
                                    modifier = Modifier.weight(1f),
                                ) {
                                    Text(tr("Import .mbar", "Import .mbar", "Importa .mbar"), maxLines = 1)
                                }
                            }

                            backupStatusMessage?.let { msg ->
                                val tint = if (backupStatusIsError) CoralWarn else EmeraldOk
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .clip(RoundedCornerShape(10.dp))
                                        .background(tint.copy(alpha = 0.14f))
                                        .padding(10.dp),
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    Icon(
                                        imageVector = if (backupStatusIsError) Icons.Rounded.ErrorOutline else Icons.Rounded.CheckCircle,
                                        contentDescription = null,
                                        tint = tint,
                                        modifier = Modifier.size(16.dp),
                                    )
                                    Text(text = msg, style = MaterialTheme.typography.labelSmall, color = tint)
                                }
                            }
                        }
                    }

                    // 2. Calibration Verification Mode (Zero-Background Default)
                    Surface(
                        shape = RoundedCornerShape(16.dp),
                        color = MaterialTheme.colorScheme.surfaceVariant,
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(14.dp),
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Column(
                                modifier = Modifier.weight(1f),
                                verticalArrangement = Arrangement.spacedBy(3.dp),
                            ) {
                                Text(
                                    text = tr(
                                        "24h Wi-Fi Background Sync (Optional)",
                                        "24h-WLAN-Hintergrundabgleich (Optional)",
                                        "Sincronizzazione Wi-Fi 24h in background (Opzionale)",
                                    ),
                                    style = MaterialTheme.typography.titleSmall,
                                    fontWeight = FontWeight.Bold,
                                )
                                Text(
                                    text = if (config.backgroundSyncEnabled) {
                                        tr(
                                            "Enabled: Runs once per 24h on unmetered Wi-Fi only (uses 0 personal API calls).",
                                            "Aktiv: Läuft 1× pro 24h nur im WLAN (verbraucht 0 eigene API-Abrufe).",
                                            "Attiva: eseguita 1 volta ogni 24h solo su Wi-Fi (0 chiamate API personali).",
                                        )
                                    } else {
                                        tr(
                                            "Off by default (0% background battery): Millibar automatically verifies matured +24h/+48h snapshots whenever you open the app.",
                                            "Standardmäßig aus (0 % Hintergrund-Akku): Millibar prüft fällige +24h/+48h-Snapshots automatisch beim Öffnen der App.",
                                            "Disattivata di default (0% batteria in background): Millibar verifica automaticamente gli snapshot +24h/+48h all'apertura dell'app.",
                                        )
                                    },
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                            Switch(
                                checked = config.backgroundSyncEnabled,
                                onCheckedChange = onToggleBackgroundSync,
                            )
                        }
                    }

                    // 3. Google Weather API (Independent Benchmark)
                    ProviderKeyCard(
                        title = "Google Weather API",
                        badge = tr("Independent Benchmark", "Unabhängiger Benchmark", "Benchmark indipendente"),
                        description = tr(
                            "WeatherNext / MetNet-3 hourly forecast sent via X-Goog-Api-Key header and kept separate from Millibar's consensus so you can benchmark it against local stations in SQLite. Free tier: 10,000 calls/mo.",
                            "WeatherNext / MetNet-3 Stundenprognose (per X-Goog-Api-Key) getrennt vom Millibar-Konsens zum lokalen Stationsvergleich in SQLite. Gratis-Tarif: 10.000 Abrufe/Monat.",
                            "Previsione oraria WeatherNext / MetNet-3 (via X-Goog-Api-Key) mantenuta separata dal consenso Millibar per il confronto con le stazioni locali. Piano gratuito: 10.000 chiamate/mese.",
                        ),
                        placeholder = "AIzaSy...",
                        hasSavedKey = config.hasGoogleWeatherKey,
                        maskedSavedKey = config.maskedGoogleKey,
                        enabled = config.googleWeatherEnabled,
                        monthCalls = config.googleMonthCalls,
                        monthlyCap = config.googleMonthlyCap,
                        input = googleInput,
                        onInputChange = { googleInput = it },
                        passwordVisible = googleVisible,
                        onTogglePasswordVisible = { googleVisible = !googleVisible },
                        isTesting = isTestingGoogle,
                        testResult = googleTestResult,
                        activeCityName = activeCityName,
                        onToggleEnabled = onToggleGoogleEnabled,
                        onSetMonthlyCap = onSetGoogleMonthlyCap,
                        onSave = {
                            if (googleInput.isNotBlank()) {
                                onSaveGoogleKey(googleInput)
                                googleInput = ""
                            }
                        },
                        onTest = { onTestGoogleKey(googleInput) },
                        onClear = {
                            googleInput = ""
                            onClearGoogleKey()
                        },
                    )

                    // 4. Rainbow.ai (1 km AI Radar Nowcast 0-4h + Optional Future Radar Map Frames)
                    ProviderKeyCard(
                        title = "Rainbow.ai Nowcast API",
                        badge = tr("1 km AI Radar · 0–4h", "1-km-KI-Radar · 0–4h", "Radar IA 1 km · 0–4h"),
                        description = tr(
                            "Minute-by-minute rain & snow intensity for the next 4 hours across all of Europe & Italy (extends hyper-short radar beyond DWD's footprint). Free tier: 10,000 calls/mo.",
                            "Minutengenaue Regen- & Schneeintensität für die nächsten 4 Stunden in ganz Europa & Italien. Gratis-Tarif: 10.000 Abrufe/Monat.",
                            "Intensità di pioggia e neve minuto per minuto per le prossime 4 ore su tutta Italia ed Europa. Piano gratuito: 10.000 chiamate/mese.",
                        ),
                        placeholder = "Ocp-Apim-Subscription-Key",
                        hasSavedKey = config.hasRainbowAiKey,
                        maskedSavedKey = config.maskedRainbowKey,
                        enabled = config.rainbowAiEnabled,
                        monthCalls = config.rainbowMonthCalls,
                        monthlyCap = config.rainbowMonthlyCap,
                        input = rainbowInput,
                        onInputChange = { rainbowInput = it },
                        passwordVisible = rainbowVisible,
                        onTogglePasswordVisible = { rainbowVisible = !rainbowVisible },
                        isTesting = isTestingRainbow,
                        testResult = rainbowTestResult,
                        activeCityName = activeCityName,
                        onToggleEnabled = onToggleRainbowEnabled,
                        onSetMonthlyCap = onSetRainbowMonthlyCap,
                        onSave = {
                            if (rainbowInput.isNotBlank()) {
                                onSaveRainbowKey(rainbowInput)
                                rainbowInput = ""
                            }
                        },
                        onTest = { onTestRainbowKey(rainbowInput) },
                        onClear = {
                            rainbowInput = ""
                            onClearRainbowKey()
                        },
                        extraContent = if (config.hasRainbowAiKey) {
                            {
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .clip(RoundedCornerShape(12.dp))
                                        .background(MaterialTheme.colorScheme.surface)
                                        .padding(horizontal = 12.dp, vertical = 10.dp),
                                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    Column(
                                        modifier = Modifier.weight(1f),
                                        verticalArrangement = Arrangement.spacedBy(2.dp),
                                    ) {
                                        Text(
                                            text = tr(
                                                "Future Radar Map Frames (LIVE → +4h)",
                                                "Zukunfts-Radarkarte (LIVE → +4h)",
                                                "Frame futuri mappa radar (LIVE → +4h)",
                                            ),
                                            style = MaterialTheme.typography.labelMedium,
                                            fontWeight = FontWeight.SemiBold,
                                        )
                                        Text(
                                            text = tr(
                                                "Overlays Rainbow.ai 1 km forecast tiles onto the Live Radar map (up to Zoom 12). Map opens on LIVE (0 calls); scrubbing or playing uses ~9–12 calls per new frame.",
                                                "Zeigt Rainbow.ai 1-km-Prognosekacheln auf der Radarkarte (bis Zoom 12). Startet auf LIVE (0 Abrufe); Ziehen/Play nutzt ~9–12 Abrufe pro neuem Zeitschritt.",
                                                "Sovrappone le tile previsionali a 1 km di Rainbow.ai sulla mappa radar (fino a Zoom 12). Si apre su LIVE (0 chiamate); lo scorrimento usa ~9–12 chiamate per nuovo frame.",
                                            ),
                                            style = MaterialTheme.typography.labelSmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        )
                                    }
                                    Switch(
                                        checked = config.rainbowMapTilesEnabled,
                                        enabled = config.rainbowAiEnabled,
                                        onCheckedChange = onToggleRainbowMapTiles,
                                    )
                                }
                            }
                        } else {
                            null
                        },
                    )

                    // 5. Foreca (chance of rain, benchmark only)
                    ProviderKeyCard(
                        title = "Foreca Weather API",
                        badge = tr("Chance of Rain · Benchmark", "Regenwahrscheinlichkeit · Benchmark", "Probabilità di pioggia · Benchmark"),
                        description = tr(
                            "Foreca's chance of rain every 15 minutes for the next 3 hours and hourly for 12 hours, shown next to Millibar's in the Models tab. Not blended into Millibar's forecast. Sends the place's coordinates to Foreca; 2 calls per refresh. Free plan: 2,000 calls/day, non-commercial use; Foreca deletes keys left unused for 30 days.",
                            "Forecas Regenwahrscheinlichkeit alle 15 Minuten für 3 Stunden und stündlich für 12 Stunden, im Tab Modelle neben der von Millibar. Nicht in Millibars Prognose eingerechnet. Sendet die Koordinaten des Orts an Foreca; 2 Abrufe pro Aktualisierung. Gratis-Tarif: 2.000 Abrufe/Tag, nicht kommerziell; Foreca löscht Schlüssel, die 30 Tage ungenutzt bleiben.",
                            "La probabilità di pioggia di Foreca ogni 15 minuti per 3 ore e ogni ora per 12 ore, accanto a quella di Millibar nella scheda Modelli. Non entra nella previsione di Millibar. Invia a Foreca le coordinate della località; 2 chiamate per aggiornamento. Piano gratuito: 2.000 chiamate/giorno, uso non commerciale; Foreca cancella le chiavi inutilizzate per 30 giorni.",
                        ),
                        placeholder = "eyJ0eXAiOiJKV1Qi...",
                        hasSavedKey = config.hasForecaKey,
                        maskedSavedKey = config.maskedForecaKey,
                        enabled = config.forecaEnabled,
                        monthCalls = config.forecaDayCalls,
                        monthlyCap = config.forecaDailyCap,
                        capIsDaily = true,
                        input = forecaInput,
                        onInputChange = { forecaInput = it },
                        passwordVisible = forecaVisible,
                        onTogglePasswordVisible = { forecaVisible = !forecaVisible },
                        isTesting = isTestingForeca,
                        testResult = forecaTestResult,
                        activeCityName = activeCityName,
                        onToggleEnabled = onToggleForecaEnabled,
                        onSetMonthlyCap = onSetForecaDailyCap,
                        onSave = {
                            if (forecaInput.isNotBlank()) {
                                onSaveForecaKey(forecaInput)
                                forecaInput = ""
                            }
                        },
                        onTest = { onTestForecaKey(forecaInput) },
                        onClear = {
                            forecaInput = ""
                            onClearForecaKey()
                        },
                        extraContent = if (config.forecaKeyRefused) {
                            {
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .clip(RoundedCornerShape(10.dp))
                                        .background(CoralWarn.copy(alpha = 0.14f))
                                        .padding(10.dp),
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    Icon(Icons.Rounded.ErrorOutline, contentDescription = null, tint = CoralWarn, modifier = Modifier.size(16.dp))
                                    Text(
                                        text = tr(
                                            "Foreca refused this key at the last refresh. Free keys are deleted after 30 days unused: get a new one at developer.foreca.com and paste it here.",
                                            "Foreca hat diesen Schlüssel bei der letzten Aktualisierung abgelehnt. Kostenlose Schlüssel werden nach 30 Tagen ohne Nutzung gelöscht: Hol dir einen neuen auf developer.foreca.com und füge ihn hier ein.",
                                            "Foreca ha rifiutato questa chiave all'ultimo aggiornamento. Le chiavi gratuite vengono cancellate dopo 30 giorni senza uso: prendine una nuova su developer.foreca.com e incollala qui.",
                                        ),
                                        style = MaterialTheme.typography.labelSmall,
                                        color = CoralWarn,
                                    )
                                }
                            }
                        } else {
                            null
                        },
                    )
                }

                // Pinned bottom action bar — always fully visible
                HorizontalDivider(color = MaterialTheme.colorScheme.outline.copy(alpha = 0.25f))

                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 10.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    TextButton(onClick = onResetCounters) {
                        Text(tr("Reset Counters", "Zähler zurücksetzen", "Azzera contatori"), maxLines = 1)
                    }
                    Button(onClick = onDismiss) {
                        Text(tr("Done", "Fertig", "Fine"), maxLines = 1)
                    }
                }
            }
        }
    }
}

@Composable
private fun ProviderKeyCard(
    title: String,
    badge: String,
    description: String,
    placeholder: String,
    hasSavedKey: Boolean,
    maskedSavedKey: String,
    enabled: Boolean,
    monthCalls: Int,
    monthlyCap: Int,
    input: String,
    onInputChange: (String) -> Unit,
    passwordVisible: Boolean,
    onTogglePasswordVisible: () -> Unit,
    isTesting: Boolean,
    testResult: ApiKeyTestResult?,
    activeCityName: String,
    onToggleEnabled: (Boolean) -> Unit,
    onSetMonthlyCap: (Int) -> Unit,
    onSave: () -> Unit,
    onTest: () -> Unit,
    onClear: () -> Unit,
    extraContent: (@Composable () -> Unit)? = null,
    /** The provider counts calls per UTC day (Foreca): the cap and the count are daily. */
    capIsDaily: Boolean = false,
) {
    var capInput by remember(monthlyCap) { mutableStateOf(monthlyCap.toString()) }
    val parsedCap = capInput.toIntOrNull()
    val canSaveCap = parsedCap != null && parsedCap != monthlyCap

    Surface(
        shape = RoundedCornerShape(16.dp),
        color = MaterialTheme.colorScheme.surfaceVariant,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(
            modifier = Modifier.padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = title,
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.Bold,
                    )
                    Text(
                        text = badge,
                        style = MaterialTheme.typography.labelSmall,
                        color = SkyAccent,
                        fontWeight = FontWeight.SemiBold,
                    )
                }
                if (hasSavedKey) {
                    Switch(checked = enabled, onCheckedChange = onToggleEnabled)
                }
            }

            Text(
                text = description,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )

            if (hasSavedKey) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(10.dp))
                        .background(MaterialTheme.colorScheme.surface)
                        .padding(horizontal = 10.dp, vertical = 7.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = tr("Saved key: $maskedSavedKey", "Gespeichert: $maskedSavedKey", "Chiave salvata: $maskedSavedKey"),
                        style = MaterialTheme.typography.labelSmall,
                        color = if (enabled) EmeraldOk else MaterialTheme.colorScheme.onSurfaceVariant,
                        fontWeight = FontWeight.SemiBold,
                    )
                    Text(
                        text = if (enabled) tr("Active", "Aktiv", "Attiva") else tr("Paused", "Pausiert", "In pausa"),
                        style = MaterialTheme.typography.labelSmall,
                        color = if (enabled) EmeraldOk else AmberWarm,
                    )
                }
            }

            OutlinedTextField(
                value = input,
                onValueChange = onInputChange,
                singleLine = true,
                label = {
                    Text(
                        if (hasSavedKey) tr("Replace API key", "API-Schlüssel ersetzen", "Sostituisci chiave API")
                        else tr("Paste personal API key", "Eigenen API-Schlüssel einfügen", "Incolla chiave API personale"),
                    )
                },
                placeholder = { Text(placeholder) },
                visualTransformation = if (passwordVisible) VisualTransformation.None else PasswordVisualTransformation(),
                trailingIcon = {
                    IconButton(onClick = onTogglePasswordVisible) {
                        Icon(
                            imageVector = if (passwordVisible) Icons.Rounded.VisibilityOff else Icons.Rounded.Visibility,
                            contentDescription = tr("Toggle key visibility", "Schlüssel anzeigen/verbergen", "Mostra/nascondi chiave"),
                        )
                    }
                },
                modifier = Modifier.fillMaxWidth(),
            )

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Button(
                    onClick = onSave,
                    enabled = input.isNotBlank(),
                    modifier = Modifier.weight(1f),
                ) {
                    Text(tr("Save", "Speichern", "Salva"))
                }
                OutlinedButton(
                    onClick = onTest,
                    enabled = !isTesting && (input.isNotBlank() || hasSavedKey),
                    modifier = Modifier.weight(1f),
                ) {
                    if (isTesting) {
                        CircularProgressIndicator(modifier = Modifier.size(14.dp), strokeWidth = 2.dp)
                        Spacer(Modifier.width(6.dp))
                    }
                    Text("${tr("Test", "Test", "Test")} ($activeCityName)", maxLines = 1)
                }
                if (hasSavedKey) {
                    TextButton(onClick = onClear) {
                        Text(tr("Clear", "Löschen", "Rimuovi"), color = CoralWarn)
                    }
                }
            }

            testResult?.let { res ->
                val tint = if (res.success) EmeraldOk else CoralWarn
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(10.dp))
                        .background(tint.copy(alpha = 0.14f))
                        .padding(10.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Icon(
                        imageVector = if (res.success) Icons.Rounded.CheckCircle else Icons.Rounded.ErrorOutline,
                        contentDescription = null,
                        tint = tint,
                        modifier = Modifier.size(16.dp),
                    )
                    Text(
                        text = res.message,
                        style = MaterialTheme.typography.labelSmall,
                        color = tint,
                    )
                }
            }

            extraContent?.invoke()

            // Per-key configurable monthly call cap
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                OutlinedTextField(
                    value = capInput,
                    onValueChange = { next -> capInput = next.filter(Char::isDigit).take(7) },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                    label = {
                        Text(
                            if (capIsDaily) tr("Daily call cap", "Tageslimit (Abrufe)", "Limite giornaliero chiamate")
                            else tr("Monthly call cap", "Monatslimit (Abrufe)", "Limite mensile chiamate"),
                        )
                    },
                    modifier = Modifier.weight(1f),
                )
                OutlinedButton(
                    onClick = { parsedCap?.let(onSetMonthlyCap) },
                    enabled = canSaveCap,
                ) {
                    Text(tr("Set Cap", "Limit setzen", "Imposta"), maxLines = 1)
                }
            }

            // Monthly free-tier quota guard progress bar
            val frac = if (monthlyCap <= 0) {
                if (monthCalls > 0) 1f else 0f
            } else {
                (monthCalls.toFloat() / monthlyCap.toFloat()).coerceIn(0f, 1f)
            }
            val barColor = when {
                monthlyCap <= 0 || frac >= 0.90f -> CoralWarn
                frac >= 0.70f -> AmberWarm
                else -> SkyAccent
            }
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Text(
                        text = if (capIsDaily && monthlyCap <= 0) {
                            tr(
                                "Today (UTC): $monthCalls · Cap set to 0 (blocked)",
                                "Heute (UTC): $monthCalls · Limit auf 0 (gesperrt)",
                                "Oggi (UTC): $monthCalls · Limite a 0 (bloccato)",
                            )
                        } else if (capIsDaily) {
                            tr(
                                "Today (UTC): $monthCalls / $monthlyCap cap",
                                "Heute (UTC): $monthCalls / $monthlyCap Limit",
                                "Oggi (UTC): $monthCalls / $monthlyCap limite",
                            )
                        } else if (monthlyCap <= 0) {
                            tr(
                                "This month: $monthCalls · Cap set to 0 (blocked)",
                                "Diesen Monat: $monthCalls · Limit auf 0 (gesperrt)",
                                "Questo mese: $monthCalls · Limite a 0 (bloccato)",
                            )
                        } else {
                            tr(
                                "This month: $monthCalls / $monthlyCap cap",
                                "Diesen Monat: $monthCalls / $monthlyCap Limit",
                                "Questo mese: $monthCalls / $monthlyCap limite",
                            )
                        },
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Text(
                        text = "${(frac * 100).toInt()}%",
                        style = MaterialTheme.typography.labelSmall,
                        color = barColor,
                        fontWeight = FontWeight.SemiBold,
                    )
                }
                LinearProgressIndicator(
                    progress = { frac },
                    color = barColor,
                    trackColor = MaterialTheme.colorScheme.surface,
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(5.dp)
                        .clip(RoundedCornerShape(3.dp)),
                )
            }
        }
    }
}
