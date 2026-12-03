package com.millibar.app.data.local

import android.content.Context
import android.content.SharedPreferences
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import androidx.compose.runtime.Immutable
import com.millibar.app.domain.i18n.AppLanguagePref
import com.millibar.app.domain.i18n.I18n
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.security.KeyStore
import java.time.YearMonth
import java.time.ZoneOffset
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

@Immutable
data class ApiKeysConfigSnapshot(
    val hasGoogleWeatherKey: Boolean = false,
    val maskedGoogleKey: String = "",
    val googleWeatherEnabled: Boolean = true,
    val googleMonthCalls: Int = 0,
    val googleMonthlyCap: Int = DEFAULT_MONTHLY_CAP,
    val hasRainbowAiKey: Boolean = false,
    val maskedRainbowKey: String = "",
    val rainbowAiEnabled: Boolean = true,
    val rainbowMapTilesEnabled: Boolean = false,
    val rainbowMonthCalls: Int = 0,
    val rainbowMonthlyCap: Int = DEFAULT_MONTHLY_CAP,
    val hasForecaKey: Boolean = false,
    val maskedForecaKey: String = "",
    val forecaEnabled: Boolean = true,
    /** Foreca's free plan counts calls per UTC day (2,000), so its cap is daily. */
    val forecaDayCalls: Int = 0,
    val forecaDailyCap: Int = DEFAULT_FORECA_DAILY_CAP,
    /** The last refresh found the key refused (Foreca deletes free keys after 30 days unused). */
    val forecaKeyRefused: Boolean = false,
    val backgroundSyncEnabled: Boolean = false,
    val languagePref: AppLanguagePref = AppLanguagePref.SYSTEM,
    val autoCheckUpdates: Boolean = true,
    val dismissedUpdateTag: String = "",
    val lastUpdateCheckEpochSec: Long = 0L,
) {
    val isGoogleActive: Boolean
        get() = hasGoogleWeatherKey && googleWeatherEnabled && googleMonthCalls < googleMonthlyCap

    val isRainbowActive: Boolean
        get() = hasRainbowAiKey && rainbowAiEnabled && rainbowMonthCalls < rainbowMonthlyCap

    val isRainbowMapTilesActive: Boolean
        get() = isRainbowActive && rainbowMapTilesEnabled

    val isForecaActive: Boolean
        get() = hasForecaKey && forecaEnabled && forecaDayCalls < forecaDailyCap

    companion object {
        const val DEFAULT_MONTHLY_CAP = 8_000
        /** Below the free plan's 2,000 a day, leaving room for the key test and other devices. */
        const val DEFAULT_FORECA_DAILY_CAP = 1_500
    }
}

/**
 * Hardware-backed Android Keystore (AES-256-GCM) encrypted storage for optional personal BYOK API keys
 * (Google Weather API, Rainbow.ai & Foreca).
 * - Synchronized read-modify-write quota tracking so parallel radar tile loads never drop increments.
 * - Stores non-sensitive masked key previews separately so UI snapshots & quota increments run in O(1)
 *   without main-thread Android Keystore Binder IPC calls.
 */
class ApiKeysStore(context: Context) {

    private val lock = Any()
    private val prefs: SharedPreferences =
        context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    @Volatile
    private var cachedGooglePlain: String? = null

    @Volatile
    private var googlePlainLoaded: Boolean = false

    @Volatile
    private var cachedRainbowPlain: String? = null

    @Volatile
    private var rainbowPlainLoaded: Boolean = false

    @Volatile
    private var cachedForecaPlain: String? = null

    @Volatile
    private var forecaPlainLoaded: Boolean = false

    private val _config = MutableStateFlow(readSnapshotLocked())
    val config: StateFlow<ApiKeysConfigSnapshot> = _config.asStateFlow()

    fun getGoogleWeatherKey(): String? = synchronized(lock) {
        if (!prefs.getBoolean(KEY_GOOGLE_ENABLED, true)) return null
        loadRawGoogleKeyLocked()
    }

    fun getRainbowAiKey(): String? = synchronized(lock) {
        if (!prefs.getBoolean(KEY_RAINBOW_ENABLED, true)) return null
        loadRawRainbowKeyLocked()
    }

    fun getForecaKey(): String? = synchronized(lock) {
        if (!prefs.getBoolean(KEY_FORECA_ENABLED, true)) return null
        loadRawForecaKeyLocked()
    }

    /** Used only when user explicitly exports an encrypted .mbar backup with "Include API keys" checked. */
    fun peekRawKeysForBackup(): Pair<String?, String?> = synchronized(lock) {
        loadRawGoogleKeyLocked() to loadRawRainbowKeyLocked()
    }

    /** As [peekRawKeysForBackup], for the Foreca key. */
    fun peekRawForecaKeyForBackup(): String? = synchronized(lock) { loadRawForecaKeyLocked() }

    private fun loadRawForecaKeyLocked(): String? {
        if (!forecaPlainLoaded) {
            cachedForecaPlain = decrypt(prefs.getString(KEY_FORECA_ENC, null))?.takeIf { it.isNotBlank() }
            forecaPlainLoaded = true
        }
        return cachedForecaPlain
    }

    private fun loadRawGoogleKeyLocked(): String? {
        if (!googlePlainLoaded) {
            cachedGooglePlain = decrypt(prefs.getString(KEY_GOOGLE_ENC, null))?.takeIf { it.isNotBlank() }
            googlePlainLoaded = true
        }
        return cachedGooglePlain
    }

    private fun loadRawRainbowKeyLocked(): String? {
        if (!rainbowPlainLoaded) {
            cachedRainbowPlain = decrypt(prefs.getString(KEY_RAINBOW_ENC, null))?.takeIf { it.isNotBlank() }
            rainbowPlainLoaded = true
        }
        return cachedRainbowPlain
    }

    fun hasGoogleQuotaRemaining(callsNeeded: Int = 2): Boolean = synchronized(lock) {
        val snap = readSnapshotLocked()
        snap.hasGoogleWeatherKey &&
            snap.googleWeatherEnabled &&
            (snap.googleMonthCalls + callsNeeded) <= snap.googleMonthlyCap
    }

    fun hasRainbowQuotaRemaining(callsNeeded: Int = 1): Boolean = synchronized(lock) {
        val snap = readSnapshotLocked()
        snap.hasRainbowAiKey &&
            snap.rainbowAiEnabled &&
            (snap.rainbowMonthCalls + callsNeeded) <= snap.rainbowMonthlyCap
    }

    fun hasForecaQuotaRemaining(callsNeeded: Int = 2): Boolean = synchronized(lock) {
        val snap = readSnapshotLocked()
        snap.hasForecaKey && snap.forecaEnabled && (snap.forecaDayCalls + callsNeeded) <= snap.forecaDailyCap
    }

    fun saveForecaKey(rawKey: String): Boolean = synchronized(lock) {
        val trimmed = rawKey.trim()
        val editor = prefs.edit().putBoolean(KEY_FORECA_REFUSED, false)
        if (trimmed.isEmpty()) {
            editor.remove(KEY_FORECA_ENC).remove(KEY_FORECA_MASKED)
            cachedForecaPlain = null
            forecaPlainLoaded = true
        } else {
            val enc = encrypt(trimmed) ?: return false
            editor.putString(KEY_FORECA_ENC, enc)
            editor.putString(KEY_FORECA_MASKED, maskKey(trimmed))
            editor.putBoolean(KEY_FORECA_ENABLED, true)
            cachedForecaPlain = trimmed
            forecaPlainLoaded = true
        }
        editor.apply()
        refreshStateLocked()
        true
    }

    fun setForecaEnabled(enabled: Boolean) = synchronized(lock) {
        prefs.edit().putBoolean(KEY_FORECA_ENABLED, enabled).apply()
        refreshStateLocked()
    }

    fun setForecaDailyCap(cap: Int) = synchronized(lock) {
        prefs.edit().putInt(KEY_FORECA_CAP, cap.coerceIn(0, 1_000_000)).apply()
        refreshStateLocked()
    }

    fun setForecaKeyRefused(refused: Boolean) = synchronized(lock) {
        if (prefs.getBoolean(KEY_FORECA_REFUSED, false) == refused) return
        prefs.edit().putBoolean(KEY_FORECA_REFUSED, refused).apply()
        refreshStateLocked()
    }

    fun clearForecaKey() = synchronized(lock) {
        prefs.edit().remove(KEY_FORECA_ENC).remove(KEY_FORECA_MASKED).putBoolean(KEY_FORECA_REFUSED, false).apply()
        cachedForecaPlain = null
        forecaPlainLoaded = true
        refreshStateLocked()
    }

    fun recordForecaCalls(count: Int) {
        if (count <= 0) return
        synchronized(lock) {
            val day = currentDayKey()
            val prev = if (prefs.getString(KEY_FORECA_DAY, day) == day) prefs.getInt(KEY_FORECA_CALLS, 0) else 0
            prefs.edit().putString(KEY_FORECA_DAY, day).putInt(KEY_FORECA_CALLS, prev + count).apply()
            refreshStateLocked()
        }
    }

    fun saveGoogleWeatherKey(rawKey: String): Boolean = synchronized(lock) {
        val trimmed = rawKey.trim()
        val editor = prefs.edit()
        if (trimmed.isEmpty()) {
            editor.remove(KEY_GOOGLE_ENC).remove(KEY_GOOGLE_MASKED)
            cachedGooglePlain = null
            googlePlainLoaded = true
        } else {
            val enc = encrypt(trimmed) ?: return false
            editor.putString(KEY_GOOGLE_ENC, enc)
            editor.putString(KEY_GOOGLE_MASKED, maskKey(trimmed))
            editor.putBoolean(KEY_GOOGLE_ENABLED, true)
            cachedGooglePlain = trimmed
            googlePlainLoaded = true
        }
        editor.apply()
        refreshStateLocked()
        true
    }

    fun saveRainbowAiKey(rawKey: String): Boolean = synchronized(lock) {
        val trimmed = rawKey.trim()
        val editor = prefs.edit()
        if (trimmed.isEmpty()) {
            editor.remove(KEY_RAINBOW_ENC).remove(KEY_RAINBOW_MASKED)
            cachedRainbowPlain = null
            rainbowPlainLoaded = true
        } else {
            val enc = encrypt(trimmed) ?: return false
            editor.putString(KEY_RAINBOW_ENC, enc)
            editor.putString(KEY_RAINBOW_MASKED, maskKey(trimmed))
            editor.putBoolean(KEY_RAINBOW_ENABLED, true)
            cachedRainbowPlain = trimmed
            rainbowPlainLoaded = true
        }
        editor.apply()
        refreshStateLocked()
        true
    }

    fun setGoogleWeatherEnabled(enabled: Boolean) = synchronized(lock) {
        prefs.edit().putBoolean(KEY_GOOGLE_ENABLED, enabled).apply()
        refreshStateLocked()
    }

    fun setRainbowAiEnabled(enabled: Boolean) = synchronized(lock) {
        prefs.edit().putBoolean(KEY_RAINBOW_ENABLED, enabled).apply()
        refreshStateLocked()
    }

    fun setRainbowMapTilesEnabled(enabled: Boolean) = synchronized(lock) {
        prefs.edit().putBoolean(KEY_RAINBOW_MAP_TILES, enabled).apply()
        refreshStateLocked()
    }

    fun setBackgroundSyncEnabled(enabled: Boolean) = synchronized(lock) {
        prefs.edit().putBoolean(KEY_BG_SYNC_ENABLED, enabled).apply()
        refreshStateLocked()
    }

    fun setLanguagePref(pref: AppLanguagePref) = synchronized(lock) {
        prefs.edit().putString(KEY_LANGUAGE_PREF, pref.code).apply()
        I18n.applyPreference(pref)
        refreshStateLocked()
    }

    fun setAutoCheckUpdates(enabled: Boolean) = synchronized(lock) {
        prefs.edit().putBoolean(KEY_AUTO_CHECK_UPDATES, enabled).apply()
        refreshStateLocked()
    }

    fun setDismissedUpdateTag(tag: String) = synchronized(lock) {
        prefs.edit().putString(KEY_DISMISSED_UPDATE_TAG, tag.trim()).apply()
        refreshStateLocked()
    }

    fun recordUpdateCheckTimestamp(epochSec: Long) = synchronized(lock) {
        prefs.edit().putLong(KEY_LAST_UPDATE_CHECK_SEC, epochSec).apply()
        refreshStateLocked()
    }

    fun setGoogleMonthlyCap(cap: Int) = synchronized(lock) {
        val clamped = cap.coerceIn(0, 1_000_000)
        prefs.edit().putInt(KEY_GOOGLE_CAP, clamped).apply()
        refreshStateLocked()
    }

    fun setRainbowMonthlyCap(cap: Int) = synchronized(lock) {
        val clamped = cap.coerceIn(0, 1_000_000)
        prefs.edit().putInt(KEY_RAINBOW_CAP, clamped).apply()
        refreshStateLocked()
    }

    fun clearGoogleWeatherKey() = synchronized(lock) {
        prefs.edit().remove(KEY_GOOGLE_ENC).remove(KEY_GOOGLE_MASKED).apply()
        cachedGooglePlain = null
        googlePlainLoaded = true
        refreshStateLocked()
    }

    fun clearRainbowAiKey() = synchronized(lock) {
        prefs.edit()
            .remove(KEY_RAINBOW_ENC)
            .remove(KEY_RAINBOW_MASKED)
            .putBoolean(KEY_RAINBOW_MAP_TILES, false)
            .apply()
        cachedRainbowPlain = null
        rainbowPlainLoaded = true
        refreshStateLocked()
    }

    fun recordGoogleWeatherCalls(count: Int) {
        if (count <= 0) return
        synchronized(lock) {
            val ym = currentMonthKey()
            val storedMonth = prefs.getString(KEY_GOOGLE_MONTH, ym)
            val prev = if (storedMonth == ym) prefs.getInt(KEY_GOOGLE_CALLS, 0) else 0
            prefs.edit()
                .putString(KEY_GOOGLE_MONTH, ym)
                .putInt(KEY_GOOGLE_CALLS, prev + count)
                .apply()
            refreshStateLocked()
        }
    }

    fun recordRainbowAiCalls(count: Int) {
        if (count <= 0) return
        synchronized(lock) {
            val ym = currentMonthKey()
            val storedMonth = prefs.getString(KEY_RAINBOW_MONTH, ym)
            val prev = if (storedMonth == ym) prefs.getInt(KEY_RAINBOW_CALLS, 0) else 0
            prefs.edit()
                .putString(KEY_RAINBOW_MONTH, ym)
                .putInt(KEY_RAINBOW_CALLS, prev + count)
                .apply()
            refreshStateLocked()
        }
    }

    fun resetMonthlyCounters() = synchronized(lock) {
        val ym = currentMonthKey()
        prefs.edit()
            .putString(KEY_GOOGLE_MONTH, ym)
            .putInt(KEY_GOOGLE_CALLS, 0)
            .putString(KEY_RAINBOW_MONTH, ym)
            .putInt(KEY_RAINBOW_CALLS, 0)
            .putString(KEY_FORECA_DAY, currentDayKey())
            .putInt(KEY_FORECA_CALLS, 0)
            .apply()
        refreshStateLocked()
    }

    fun currentSnapshot(): ApiKeysConfigSnapshot = synchronized(lock) { readSnapshotLocked() }

    private fun refreshStateLocked() {
        _config.value = readSnapshotLocked()
    }

    private fun readSnapshotLocked(): ApiKeysConfigSnapshot {
        val ym = currentMonthKey()
        val hasG = !prefs.getString(KEY_GOOGLE_ENC, null).isNullOrBlank()
        val hasR = !prefs.getString(KEY_RAINBOW_ENC, null).isNullOrBlank()
        val hasF = !prefs.getString(KEY_FORECA_ENC, null).isNullOrBlank()

        val gMask = if (!hasG) {
            ""
        } else {
            prefs.getString(KEY_GOOGLE_MASKED, null) ?: run {
                val raw = loadRawGoogleKeyLocked()
                val m = raw?.let(::maskKey) ?: "••••••••"
                prefs.edit().putString(KEY_GOOGLE_MASKED, m).apply()
                m
            }
        }

        val rMask = if (!hasR) {
            ""
        } else {
            prefs.getString(KEY_RAINBOW_MASKED, null) ?: run {
                val raw = loadRawRainbowKeyLocked()
                val m = raw?.let(::maskKey) ?: "••••••••"
                prefs.edit().putString(KEY_RAINBOW_MASKED, m).apply()
                m
            }
        }

        val fMask = if (!hasF) "" else prefs.getString(KEY_FORECA_MASKED, null) ?: "••••••••"
        val fCalls = if (prefs.getString(KEY_FORECA_DAY, "") == currentDayKey()) prefs.getInt(KEY_FORECA_CALLS, 0) else 0

        val gCalls = if (prefs.getString(KEY_GOOGLE_MONTH, "") == ym) prefs.getInt(KEY_GOOGLE_CALLS, 0) else 0
        val rCalls = if (prefs.getString(KEY_RAINBOW_MONTH, "") == ym) prefs.getInt(KEY_RAINBOW_CALLS, 0) else 0
        val langPref = AppLanguagePref.fromCode(prefs.getString(KEY_LANGUAGE_PREF, AppLanguagePref.SYSTEM.code))
        I18n.applyPreference(langPref)

        return ApiKeysConfigSnapshot(
            hasGoogleWeatherKey = hasG,
            maskedGoogleKey = gMask,
            googleWeatherEnabled = prefs.getBoolean(KEY_GOOGLE_ENABLED, true),
            googleMonthCalls = gCalls,
            googleMonthlyCap = prefs.getInt(KEY_GOOGLE_CAP, ApiKeysConfigSnapshot.DEFAULT_MONTHLY_CAP),
            hasRainbowAiKey = hasR,
            maskedRainbowKey = rMask,
            rainbowAiEnabled = prefs.getBoolean(KEY_RAINBOW_ENABLED, true),
            rainbowMapTilesEnabled = prefs.getBoolean(KEY_RAINBOW_MAP_TILES, false),
            rainbowMonthCalls = rCalls,
            rainbowMonthlyCap = prefs.getInt(KEY_RAINBOW_CAP, ApiKeysConfigSnapshot.DEFAULT_MONTHLY_CAP),
            hasForecaKey = hasF,
            maskedForecaKey = fMask,
            forecaEnabled = prefs.getBoolean(KEY_FORECA_ENABLED, true),
            forecaDayCalls = fCalls,
            forecaDailyCap = prefs.getInt(KEY_FORECA_CAP, ApiKeysConfigSnapshot.DEFAULT_FORECA_DAILY_CAP),
            forecaKeyRefused = hasF && prefs.getBoolean(KEY_FORECA_REFUSED, false),
            backgroundSyncEnabled = prefs.getBoolean(KEY_BG_SYNC_ENABLED, false),
            languagePref = langPref,
            autoCheckUpdates = prefs.getBoolean(KEY_AUTO_CHECK_UPDATES, true),
            dismissedUpdateTag = prefs.getString(KEY_DISMISSED_UPDATE_TAG, "").orEmpty(),
            lastUpdateCheckEpochSec = prefs.getLong(KEY_LAST_UPDATE_CHECK_SEC, 0L),
        )
    }

    private fun currentMonthKey(): String = YearMonth.now(ZoneOffset.UTC).toString()

    /** Foreca resets its count at 00:00 UTC. */
    private fun currentDayKey(): String = java.time.LocalDate.now(ZoneOffset.UTC).toString()

    private fun maskKey(key: String): String {
        if (key.length <= 8) return "••••••••"
        return "${key.take(4)}••••${key.takeLast(4)}"
    }

    private fun getOrCreateSecretKey(): SecretKey {
        val ks = KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) }
        (ks.getKey(KEYSTORE_ALIAS, null) as? SecretKey)?.let { return it }

        val keyGen = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, ANDROID_KEYSTORE)
        val spec = KeyGenParameterSpec.Builder(
            KEYSTORE_ALIAS,
            KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT,
        )
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
            .setKeySize(256)
            .build()
        keyGen.init(spec)
        return keyGen.generateKey()
    }

    private fun encrypt(plaintext: String): String? = runCatching {
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.ENCRYPT_MODE, getOrCreateSecretKey())
        val iv = cipher.iv
        val ct = cipher.doFinal(plaintext.toByteArray(Charsets.UTF_8))
        val combined = ByteArray(1 + iv.size + ct.size)
        combined[0] = iv.size.toByte()
        System.arraycopy(iv, 0, combined, 1, iv.size)
        System.arraycopy(ct, 0, combined, 1 + iv.size, ct.size)
        Base64.encodeToString(combined, Base64.NO_WRAP)
    }.getOrNull()

    private fun decrypt(encoded: String?): String? {
        if (encoded.isNullOrBlank()) return null
        return runCatching {
            val combined = Base64.decode(encoded, Base64.NO_WRAP)
            if (combined.size < 14) return null
            val ivLen = combined[0].toInt() and 0xFF
            if (ivLen <= 0 || 1 + ivLen >= combined.size) return null
            val iv = combined.copyOfRange(1, 1 + ivLen)
            val ct = combined.copyOfRange(1 + ivLen, combined.size)
            val cipher = Cipher.getInstance(TRANSFORMATION)
            cipher.init(Cipher.DECRYPT_MODE, getOrCreateSecretKey(), GCMParameterSpec(128, iv))
            String(cipher.doFinal(ct), Charsets.UTF_8)
        }.getOrNull()
    }

    companion object {
        private const val PREFS_NAME = "millibar_api_keys_vault"
        private const val ANDROID_KEYSTORE = "AndroidKeyStore"
        private const val KEYSTORE_ALIAS = "millibar_byok_aes_gcm_v1"
        private const val TRANSFORMATION = "AES/GCM/NoPadding"

        private const val KEY_GOOGLE_ENC = "google_weather_key_enc"
        private const val KEY_GOOGLE_MASKED = "google_weather_key_masked"
        private const val KEY_GOOGLE_ENABLED = "google_weather_enabled"
        private const val KEY_GOOGLE_MONTH = "google_weather_month"
        private const val KEY_GOOGLE_CALLS = "google_weather_calls"
        private const val KEY_GOOGLE_CAP = "google_weather_cap"

        private const val KEY_RAINBOW_ENC = "rainbow_ai_key_enc"
        private const val KEY_RAINBOW_MASKED = "rainbow_ai_key_masked"
        private const val KEY_RAINBOW_ENABLED = "rainbow_ai_enabled"
        private const val KEY_RAINBOW_MAP_TILES = "rainbow_map_tiles_enabled"
        private const val KEY_RAINBOW_MONTH = "rainbow_ai_month"
        private const val KEY_RAINBOW_CALLS = "rainbow_ai_calls"
        private const val KEY_RAINBOW_CAP = "rainbow_ai_cap"

        private const val KEY_FORECA_ENC = "foreca_key_enc"
        private const val KEY_FORECA_MASKED = "foreca_key_masked"
        private const val KEY_FORECA_ENABLED = "foreca_enabled"
        private const val KEY_FORECA_DAY = "foreca_day"
        private const val KEY_FORECA_CALLS = "foreca_calls"
        private const val KEY_FORECA_CAP = "foreca_cap"
        private const val KEY_FORECA_REFUSED = "foreca_key_refused"

        private const val KEY_BG_SYNC_ENABLED = "background_sync_enabled"
        private const val KEY_LANGUAGE_PREF = "app_language_pref"
        private const val KEY_AUTO_CHECK_UPDATES = "auto_check_updates"
        private const val KEY_DISMISSED_UPDATE_TAG = "dismissed_update_tag"
        private const val KEY_LAST_UPDATE_CHECK_SEC = "last_update_check_sec"
    }
}
