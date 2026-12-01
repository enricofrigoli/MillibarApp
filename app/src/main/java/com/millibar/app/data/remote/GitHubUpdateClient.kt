package com.millibar.app.data.remote

import com.millibar.app.domain.i18n.tr
import com.millibar.app.domain.model.AppUpdateInfo
import com.millibar.app.domain.model.UpdateCheckOutcome
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.CacheControl
import okhttp3.OkHttpClient
import okhttp3.Request

/**
 * Checks GitHub Releases on `enricofrigoli/MillibarApp` for newer APK versions.
 * Uses `/releases?per_page=10` (instead of `/releases/latest`) so 0.x pre-releases (v0.1, v0.2, ...)
 * are discovered automatically while skipping draft releases.
 */
class GitHubUpdateClient(
    private val httpClient: OkHttpClient,
    private val json: Json,
) {
    suspend fun checkForUpdates(
        currentVersionName: String,
        repoSlug: String = DEFAULT_GITHUB_REPO,
    ): UpdateCheckOutcome = withContext(Dispatchers.IO) {
        val cleanSlug = repoSlug.trim().removePrefix("/").removeSuffix("/")
        val url = "https://api.github.com/repos/$cleanSlug/releases?per_page=10"
        val req = Request.Builder()
            .url(url)
            .cacheControl(CacheControl.Builder().noStore().build())
            .header("Accept", "application/vnd.github+json")
            .header("User-Agent", "MillibarAndroid/$currentVersionName")
            .build()

        runCatching {
            httpClient.newCall(req).execute().use { resp ->
                if (resp.code == 404) {
                    return@withContext UpdateCheckOutcome.NoReleasesYet(currentVersionName)
                }
                if (!resp.isSuccessful) {
                    return@withContext UpdateCheckOutcome.Error(
                        tr(
                            en = "GitHub returned HTTP ${resp.code}",
                            de = "GitHub meldete HTTP ${resp.code}",
                            it = "GitHub ha risposto con HTTP ${resp.code}",
                        ),
                    )
                }
                val body = resp.body?.string().orEmpty()
                parseReleasesResponse(json, body, currentVersionName)
            }
        }.getOrElse { err ->
            UpdateCheckOutcome.Error(
                err.message ?: tr(
                    en = "Unable to reach GitHub Releases.",
                    de = "GitHub Releases nicht erreichbar.",
                    it = "Impossibile contattare GitHub Releases.",
                ),
            )
        }
    }

    companion object {
        const val DEFAULT_GITHUB_REPO = "enricofrigoli/MillibarApp"

        fun parseReleasesResponse(
            json: Json,
            body: String,
            currentVersionName: String,
        ): UpdateCheckOutcome {
            val arr = runCatching { json.parseToJsonElement(body) as? JsonArray }.getOrNull()
                ?: return UpdateCheckOutcome.NoReleasesYet(currentVersionName)

            val candidates = arr.mapNotNull { el ->
                val obj = el.jsonObject
                if (obj["draft"]?.jsonPrimitive?.booleanOrNull == true) return@mapNotNull null
                val tag = obj["tag_name"]?.jsonPrimitive?.contentOrNull?.trim()
                    ?.takeIf { it.isNotEmpty() } ?: return@mapNotNull null
                val htmlUrl = obj["html_url"]?.jsonPrimitive?.contentOrNull?.trim()
                    ?.takeIf { it.isNotEmpty() } ?: return@mapNotNull null
                val title = obj["name"]?.jsonPrimitive?.contentOrNull?.trim()
                    ?.takeIf { it.isNotEmpty() } ?: tag
                val notes = obj["body"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
                    .take(600)
                val prerelease = obj["prerelease"]?.jsonPrimitive?.booleanOrNull ?: false
                val publishedAt = obj["published_at"]?.jsonPrimitive?.contentOrNull

                val assets = (obj["assets"] as? JsonArray ?: obj["assets"]?.jsonArray).orEmpty()
                val apkUrls = assets.mapNotNull { a ->
                    val ao = a.jsonObject
                    val name = ao["name"]?.jsonPrimitive?.contentOrNull.orEmpty()
                    val dl = ao["browser_download_url"]?.jsonPrimitive?.contentOrNull
                    if (dl != null && name.endsWith(".apk", ignoreCase = true)) name to dl else null
                }
                val preferredApkUrl = apkUrls.firstOrNull {
                    it.first.contains("release", ignoreCase = true)
                }?.second ?: apkUrls.firstOrNull()?.second

                AppUpdateInfo(
                    tagName = tag,
                    title = title,
                    releaseNotes = notes,
                    downloadUrl = preferredApkUrl ?: htmlUrl,
                    releasePageUrl = htmlUrl,
                    hasDirectApkAsset = preferredApkUrl != null,
                    isPrerelease = prerelease,
                    publishedAtIso = publishedAt,
                )
            }

            if (candidates.isEmpty()) {
                return UpdateCheckOutcome.NoReleasesYet(currentVersionName)
            }

            // Pick highest semantic version among published releases
            val newest = candidates.maxWithOrNull { a, b ->
                compareVersions(a.tagName, b.tagName)
            } ?: candidates.first()

            return if (isNewerVersion(currentVersion = currentVersionName, candidateTag = newest.tagName)) {
                UpdateCheckOutcome.UpdateAvailable(info = newest, currentVersion = currentVersionName)
            } else {
                UpdateCheckOutcome.UpToDate(currentVersion = currentVersionName)
            }
        }

        /**
         * Compares `candidateTag` (e.g. `"v0.2"`, `"v0.1.1"`, `"v1.0"`) against `currentVersion`
         * (e.g. `"0.1"`, `"0.1.0"`, `"0.1-r4-a1b2c3d"`).
         * Returns true strictly when `candidateTag` represents a newer release than `currentVersion`.
         */
        fun isNewerVersion(currentVersion: String, candidateTag: String): Boolean =
            compareVersions(candidateTag, currentVersion) > 0

        fun compareVersions(vA: String, vB: String): Int {
            val (numsA, preA) = parseVersionParts(vA)
            val (numsB, preB) = parseVersionParts(vB)
            val maxLen = maxOf(numsA.size, numsB.size, 3)
            for (i in 0 until maxLen) {
                val a = numsA.getOrElse(i) { 0 }
                val b = numsB.getOrElse(i) { 0 }
                if (a != b) return a.compareTo(b)
            }
            // CI run suffixes like "-r12-abc1234" are post-tag builds of the same version, NOT pre-releases
            val aIsPre = preA != null && !preA.matches(CI_BUILD_SUFFIX_RE)
            val bIsPre = preB != null && !preB.matches(CI_BUILD_SUFFIX_RE)
            return when {
                !aIsPre && bIsPre -> 1
                aIsPre && !bIsPre -> -1
                aIsPre && bIsPre -> preA!!.compareTo(preB!!)
                else -> 0
            }
        }

        private val CI_BUILD_SUFFIX_RE = Regex("^r\\d+(-[0-9a-fA-F]+)?$")

        private fun parseVersionParts(raw: String): Pair<List<Int>, String?> {
            val cleaned = raw.trim().removePrefix("v").removePrefix("V")
                .substringBefore('+')
            val core = cleaned.substringBefore('-')
            val suffix = if ('-' in cleaned) cleaned.substringAfter('-').takeIf { it.isNotBlank() } else null
            val nums = core.split('.')
                .map { seg -> seg.takeWhile(Char::isDigit).toIntOrNull() ?: 0 }
            return nums to suffix
        }
    }
}
