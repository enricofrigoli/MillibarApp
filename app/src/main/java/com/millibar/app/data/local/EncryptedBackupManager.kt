package com.millibar.app.data.local

import com.millibar.app.domain.model.SavedLocation
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.security.SecureRandom
import java.util.zip.GZIPInputStream
import java.util.zip.GZIPOutputStream
import javax.crypto.Cipher
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.PBEKeySpec
import javax.crypto.spec.SecretKeySpec

@Serializable
data class BackupCalibrationRow(
    val locationIndex: Int,
    val modelId: String,
    val variable: String,
    val sampleCount: Int,
    val ewmaBias: Double,
    val ewmaMae: Double,
    val ewmaRmseSq: Double,
    val lastVerifiedEpochSec: Long,
)

@Serializable
data class BackupSnapshotRow(
    val locationIndex: Int,
    val modelId: String,
    val issuedAtEpochSec: Long,
    val targetEpochHour: Long,
    val leadBucketHours: Int,
    val temp2m: Double? = null,
    val dewPoint2m: Double? = null,
    val windSpeed10m: Double? = null,
    val windGust10m: Double? = null,
    val precipMm: Double? = null,
    val solarRadWm2: Double? = null,
    val verified: Boolean = false,
)

@Serializable
data class BackupGroundTruthRow(
    val locationIndex: Int,
    val epochHour: Long,
    val sourceType: String,
    val stationElevationM: Double? = null,
    val temp2m: Double? = null,
    val dewPoint2m: Double? = null,
    val windSpeed10m: Double? = null,
    val windGust10m: Double? = null,
    val precipMm: Double? = null,
    val solarRadWm2: Double? = null,
    val recordedAtEpochSec: Long,
)

@Serializable
data class MillibarBackupPayload(
    val formatVersion: Int = 1,
    val exportedAtEpochSec: Long,
    val locations: List<SavedLocation>,
    val calibrationRows: List<BackupCalibrationRow> = emptyList(),
    val snapshotRows: List<BackupSnapshotRow> = emptyList(),
    val groundTruthRows: List<BackupGroundTruthRow> = emptyList(),
    val includedApiKeys: Boolean = false,
    val googleWeatherKey: String? = null,
    val googleWeatherEnabled: Boolean = true,
    val googleMonthlyCap: Int = ApiKeysConfigSnapshot.DEFAULT_MONTHLY_CAP,
    val rainbowAiKey: String? = null,
    val rainbowAiEnabled: Boolean = true,
    val rainbowMapTilesEnabled: Boolean = false,
    val rainbowMonthlyCap: Int = ApiKeysConfigSnapshot.DEFAULT_MONTHLY_CAP,
    val forecaKey: String? = null,
    val forecaEnabled: Boolean = true,
    val forecaDailyCap: Int = ApiKeysConfigSnapshot.DEFAULT_FORECA_DAILY_CAP,
    val backgroundSyncEnabled: Boolean = false,
    val languagePrefCode: String = "system",
    val autoCheckUpdates: Boolean = true,
)

/**
 * Portable passphrase-encrypted backup encoder/decoder (.mbar binary envelope):
 * - Magic header: 5 ASCII bytes "MBAR1"
 * - Salt: 16 random bytes (CSPRNG)
 * - IV: 12 random bytes (CSPRNG)
 * - Key derivation: PBKDF2-HMAC-SHA256 (210,000 iterations -> 256-bit key)
 * - Cipher: AES-256-GCM (128-bit authentication tag) over GZIP-compressed JSON payload
 *
 * Works identically across any Android device without cloud backup or hardware-bound Keystore lock-in.
 */
object EncryptedBackupManager {

    private val MAGIC = "MBAR1".toByteArray(Charsets.US_ASCII)
    private const val SALT_BYTES = 16
    private const val IV_BYTES = 12
    private const val PBKDF2_ITERATIONS = 210_000
    private const val KEY_BITS = 256
    private const val GCM_TAG_BITS = 128
    const val MIN_PASSPHRASE_LENGTH = 6

    fun encryptPayload(
        payload: MillibarBackupPayload,
        passphrase: String,
        json: Json,
    ): ByteArray {
        require(passphrase.length >= MIN_PASSPHRASE_LENGTH) {
            "Passphrase must be at least $MIN_PASSPHRASE_LENGTH characters."
        }
        val rng = SecureRandom()
        val salt = ByteArray(SALT_BYTES).also(rng::nextBytes)
        val iv = ByteArray(IV_BYTES).also(rng::nextBytes)
        val secretKey = deriveKey(passphrase, salt)

        val compressedPlaintext = gzipCompress(json.encodeToString(payload).toByteArray(Charsets.UTF_8))

        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, secretKey, GCMParameterSpec(GCM_TAG_BITS, iv))
        cipher.updateAAD(MAGIC)
        val ciphertext = cipher.doFinal(compressedPlaintext)

        val out = ByteArray(MAGIC.size + SALT_BYTES + IV_BYTES + ciphertext.size)
        System.arraycopy(MAGIC, 0, out, 0, MAGIC.size)
        System.arraycopy(salt, 0, out, MAGIC.size, SALT_BYTES)
        System.arraycopy(iv, 0, out, MAGIC.size + SALT_BYTES, IV_BYTES)
        System.arraycopy(ciphertext, 0, out, MAGIC.size + SALT_BYTES + IV_BYTES, ciphertext.size)
        return out
    }

    fun decryptPayload(
        encryptedBytes: ByteArray,
        passphrase: String,
        json: Json,
    ): MillibarBackupPayload {
        require(passphrase.isNotEmpty()) { "Enter your backup passphrase." }
        val headerOverhead = MAGIC.size + SALT_BYTES + IV_BYTES + 16
        require(encryptedBytes.size > headerOverhead) { "Invalid or truncated Millibar backup file." }

        for (i in MAGIC.indices) {
            if (encryptedBytes[i] != MAGIC[i]) {
                throw IllegalArgumentException("Not a valid Millibar encrypted backup (.mbar) file.")
            }
        }

        val salt = encryptedBytes.copyOfRange(MAGIC.size, MAGIC.size + SALT_BYTES)
        val iv = encryptedBytes.copyOfRange(MAGIC.size + SALT_BYTES, MAGIC.size + SALT_BYTES + IV_BYTES)
        val ciphertext = encryptedBytes.copyOfRange(MAGIC.size + SALT_BYTES + IV_BYTES, encryptedBytes.size)

        val secretKey = deriveKey(passphrase, salt)
        val compressedPlaintext = try {
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.DECRYPT_MODE, secretKey, GCMParameterSpec(GCM_TAG_BITS, iv))
            cipher.updateAAD(MAGIC)
            cipher.doFinal(ciphertext)
        } catch (_: Exception) {
            throw IllegalArgumentException("Wrong passphrase or corrupted backup file.")
        }

        val jsonStr = gzipDecompress(compressedPlaintext).toString(Charsets.UTF_8)
        return json.decodeFromString<MillibarBackupPayload>(jsonStr)
    }

    private fun deriveKey(passphrase: String, salt: ByteArray): SecretKeySpec {
        val spec = PBEKeySpec(passphrase.toCharArray(), salt, PBKDF2_ITERATIONS, KEY_BITS)
        return try {
            val factory = SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256")
            val raw = factory.generateSecret(spec).encoded
            SecretKeySpec(raw, "AES")
        } finally {
            spec.clearPassword()
        }
    }

    private fun gzipCompress(input: ByteArray): ByteArray {
        val bos = ByteArrayOutputStream()
        GZIPOutputStream(bos).use { it.write(input) }
        return bos.toByteArray()
    }

    private fun gzipDecompress(compressed: ByteArray): ByteArray {
        GZIPInputStream(ByteArrayInputStream(compressed)).use { gis ->
            val bos = ByteArrayOutputStream()
            val buf = ByteArray(4096)
            var read: Int
            while (gis.read(buf).also { read = it } != -1) {
                bos.write(buf, 0, read)
                if (bos.size() > 16 * 1024 * 1024) {
                    throw IllegalArgumentException("Backup payload exceeds 16 MB safety limit.")
                }
            }
            return bos.toByteArray()
        }
    }
}
