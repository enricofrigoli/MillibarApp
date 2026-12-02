# Security, Privacy & Cryptography Specification

Millibar is engineered around a strict **local-first, zero-telemetry, zero-cloud-backup** posture. This document specifies the security controls, cryptographic primitives, and threat boundaries verified across the codebase.

---

## 1. Android Manifest & Platform Controls

Verified in [`app/src/main/AndroidManifest.xml`](../app/src/main/AndroidManifest.xml):

* **Minimal Permissions:** Only `android.permission.INTERNET` and `android.permission.ACCESS_NETWORK_STATE`. No `ACCESS_FINE_LOCATION`, no `ACCESS_COARSE_LOCATION`, no storage permissions, no notification/foreground-service permissions.
* **HTTPS Only:** `android:usesCleartextTraffic="false"` blocks all plaintext HTTP connections at the OS network-security layer.
* **Zero OS / Cloud Auto-Backup:**
  * `android:allowBackup="false"` disables Google Drive Auto Backup and ADB backup extraction.
  * [`backup_rules.xml`](../app/src/main/res/xml/backup_rules.xml) and [`data_extraction_rules.xml`](../app/src/main/res/xml/data_extraction_rules.xml) explicitly exclude `sharedpref`, `database`, and `file` domains from both `<cloud-backup>` and `<device-transfer>`.

---

## 2. On-Device API Key Encryption (`ApiKeysStore`)

Personal API keys (Google Weather & Rainbow.ai) are optional and stored exclusively on-device in [`ApiKeysStore`](../app/src/main/java/com/millibar/app/data/local/ApiKeysStore.kt):

* **Key Generation:** Hardware-backed (TEE / StrongBox where supported) 256-bit AES key in `AndroidKeyStore` (`alias = "millibar_byok_aes_gcm_key_v1"`), `PURPOSE_ENCRYPT | PURPOSE_DECRYPT`, `BLOCK_MODE_GCM`, `ENCRYPTION_PADDING_NONE`, `setRandomizedEncryptionRequired(true)`.
* **Ciphertext Format:** Each saved key is encrypted with a fresh 12-byte GCM IV and 128-bit authentication tag, stored in private `SharedPreferences` (`MODE_PRIVATE`) as `<base64(iv)>:<base64(ciphertext+tag)>`.
* **No Plaintext Mask Decryption Loops:** Non-sensitive masked previews (e.g., `AIza••••9xYz`) are stored separately so UI updates and quota increments never trigger unnecessary Keystore Binder IPC.
* **Explicit Failure Propagation:** `saveGoogleWeatherKey` and `saveRainbowAiKey` return `Boolean`; if Android Keystore encryption fails on a broken device, the failure is surfaced in the UI (`keySaveError`) rather than silently storing plaintext or dropping the key.

---

## 3. Transport & HTTP Disk-Cache Isolation

* **Header-Only Secret Transport:**
  * [`GoogleWeatherClient.buildHourlyRequest`](../app/src/main/java/com/millibar/app/data/remote/GoogleWeatherClient.kt) sends the key via **`X-Goog-Api-Key`** — **never** as a `?key=` URL query parameter (eliminating leaks in HTTP cache keys, proxy logs, or stack traces).
  * [`RainbowAiClient`](../app/src/main/java/com/millibar/app/data/remote/RainbowAiClient.kt) and [`RadarMapClient`](../app/src/main/java/com/millibar/app/data/remote/RadarMapClient.kt) send the key via **`Ocp-Apim-Subscription-Key`**.
* **Disk-Cache Bypass (`Cache-Control: no-store`):** Every BYOK HTTP request attaches `CacheControl.Builder().noStore().build()` so OkHttp's 28 MB `http_cache` never writes BYOK URLs, headers, or responses to flash storage.
* **Legacy Cache Scrubbing:** On startup, [`MillibarApp.onCreate`](../app/src/main/java/com/millibar/app/MillibarApp.kt) asynchronously iterates `httpDiskCache.urls()` and removes any residual `googleapis.com` or `rainbow.ai` entries from earlier builds.
* **Zero Background BYOK Consumption:** If the user opts in to the 24h Wi-Fi `CalibrationWorker`, its execution path (`runVerificationForAllLocations`) strictly fetches keyless Open-Meteo + MOSMIX feeds and never touches Google Weather or Rainbow.ai keys.

---

## 4. Portable Encrypted Backup Format (`.mbar` / `MBAR1`)

Because OS cloud backups are disabled (`allowBackup="false"`), users can export and restore their Millibar state (everything except caches and the on-device station archive, which refills by itself: saved cities, 21-day EWMA calibration statistics, queued snapshots, ground-truth observations, and optionally personal API keys + quota caps) to any personal drive or USB storage via Android's Storage Access Framework (SAF).

Implemented in [`EncryptedBackupManager`](../app/src/main/java/com/millibar/app/data/local/EncryptedBackupManager.kt):

### Binary Wire Layout

```text
+-------------------+------------------+------------------+----------------------------------------+
| Magic Header (5B) | Salt (16B)       | GCM IV (12B)     | AES-256-GCM Ciphertext + 16B Auth Tag  |
| ASCII "MBAR1"     | CSPRNG           | CSPRNG           | over GZIP(UTF-8 JSON payload)          |
+-------------------+------------------+------------------+----------------------------------------+
```

### Cryptographic Parameters
* **Key Derivation:** `PBKDF2WithHmacSHA256` with **210,000 iterations**, 16-byte `SecureRandom` salt, 256-bit derived AES key; `PBEKeySpec.clearPassword()` executed in `finally`.
* **Authenticated Encryption:** `AES/GCM/NoPadding`, 12-byte `SecureRandom` IV, **128-bit authentication tag**, with `"MBAR1"` bound as **Additional Authenticated Data (AAD)**. Any wrong passphrase or single-bit ciphertext/header tamper immediately throws an authentication failure before decompression or JSON parsing.
* **Decompression Bomb Guard:** GZIP inflation aborts if expanded size exceeds **16 MB**.
* **Atomic Restore:** `WeatherRepository.importEncryptedBackup` executes all table clears and re-indexed inserts inside `db.withTransaction { ... }`, ensuring a malformed backup never leaves SQLite partially overwritten.

---

## 5. XML Parsing Hardening (XXE Defense)

The ARPAV Veneto 48-hour feed (`Ultime48ore.xml`) is parsed via [`ItalianArpaClient.parseVenetoXmlStream`](../app/src/main/java/com/millibar/app/data/remote/ItalianArpaClient.kt) using a streaming `SAXParserFactory` configured with external entity protections:
* `http://xml.org/sax/features/external-general-entities = false`
* `http://xml.org/sax/features/external-parameter-entities = false`
* `http://apache.org/xml/features/nonvalidating/load-external-dtd = false`
* `isXIncludeAware = false`, `isNamespaceAware = false`

---

## 6. Release Build & Signing Security

* **R8 Minification & Resource Shrinking:** Enabled on `release` builds (`isMinifyEnabled = true`, `isShrinkResources = true`) with targeted ProGuard keep rules in [`app/proguard-rules.pro`](../app/proguard-rules.pro) for Kotlinx Serialization domain models and `MillibarBackupPayload` / `Backup*`.
* **Lint Enforcement:** `lint { checkReleaseBuilds = true }` runs full Android Lint verification on release builds.
* **Keystore Separation:** Production signing credentials are read solely from environment variables (`MILLIBAR_KEYSTORE_FILE`, `MILLIBAR_KEYSTORE_PASSWORD`, `MILLIBAR_KEY_ALIAS`, `MILLIBAR_KEY_PASSWORD`) and never hardcoded in Gradle files. `.gitignore` excludes `*.jks`, `*.keystore`, `*.p12`, `*.mbar`, and `local.properties`.
