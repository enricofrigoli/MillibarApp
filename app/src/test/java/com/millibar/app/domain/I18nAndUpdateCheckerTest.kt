package com.millibar.app.domain

import com.millibar.app.data.remote.GitHubUpdateClient
import com.millibar.app.data.remote.MeteoAlarmClient
import com.millibar.app.domain.i18n.AppLanguagePref
import com.millibar.app.domain.i18n.I18n
import com.millibar.app.domain.i18n.LangCode
import com.millibar.app.domain.model.UpdateCheckOutcome
import com.millibar.app.domain.model.WeatherCondition
import com.millibar.app.ui.components.compassLabel
import kotlinx.serialization.json.Json
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Locale

class I18nAndUpdateCheckerTest {

    private val json = Json {
        ignoreUnknownKeys = true
        isLenient = true
    }

    @After
    fun restoreEnglish() {
        I18n.activeLang = LangCode.EN
    }

    // ---------- GitHub Releases update checker ----------

    private fun release(
        tag: String,
        draft: Boolean = false,
        prerelease: Boolean = false,
        assets: String = "[]",
    ) = """
        {"tag_name":"$tag","name":"Millibar $tag","draft":$draft,"prerelease":$prerelease,
         "html_url":"https://github.com/enricofrigoli/MillibarApp/releases/tag/$tag",
         "body":"notes","published_at":"2026-12-01T10:00:00Z","assets":$assets}
    """.trimIndent()

    @Test
    fun sameVersionIsUpToDate() {
        val body = "[${release("v0.1")}]"
        val out = GitHubUpdateClient.parseReleasesResponse(json, body, "0.1")
        assertTrue(out is UpdateCheckOutcome.UpToDate)
    }

    @Test
    fun ciPostTagBuildSuffixIsNotTreatedAsPrerelease() {
        val body = "[${release("v0.1")}]"
        val out = GitHubUpdateClient.parseReleasesResponse(json, body, "0.1-r4-a1b2c3d")
        assertTrue(out is UpdateCheckOutcome.UpToDate)
        assertFalse(GitHubUpdateClient.isNewerVersion("0.1-r4-a1b2c3d", "v0.1"))
        assertEquals(0, GitHubUpdateClient.compareVersions("0.1", "0.1.0"))
    }

    @Test
    fun newerPrereleaseWithApkIsOffered() {
        val assets = """[
            {"name":"Millibar-0.2-debug.apk","browser_download_url":"https://example.org/debug.apk"},
            {"name":"Millibar-0.2-release.apk","browser_download_url":"https://example.org/release.apk"}
        ]"""
        val body = "[${release("v0.2", prerelease = true, assets = assets)},${release("v0.1")}]"
        val out = GitHubUpdateClient.parseReleasesResponse(json, body, "0.1")
        assertTrue(out is UpdateCheckOutcome.UpdateAvailable)
        val info = (out as UpdateCheckOutcome.UpdateAvailable).info
        assertEquals("v0.2", info.tagName)
        assertTrue(info.hasDirectApkAsset)
        assertTrue(info.isPrerelease)
        assertEquals("https://example.org/release.apk", info.downloadUrl)
    }

    @Test
    fun draftsSkippedAndEmptyListMeansNoReleases() {
        val drafts = "[${release("v9.9", draft = true)}]"
        assertTrue(GitHubUpdateClient.parseReleasesResponse(json, drafts, "0.1") is UpdateCheckOutcome.NoReleasesYet)
        assertTrue(GitHubUpdateClient.parseReleasesResponse(json, "[]", "0.1") is UpdateCheckOutcome.NoReleasesYet)

        val mixed = "[${release("v9.9", draft = true)},${release("v0.1")}]"
        assertTrue(GitHubUpdateClient.parseReleasesResponse(json, mixed, "0.1") is UpdateCheckOutcome.UpToDate)
    }

    @Test
    fun versionOrdering() {
        assertTrue(GitHubUpdateClient.isNewerVersion("0.1", "v0.1.1"))
        assertTrue(GitHubUpdateClient.isNewerVersion("0.9", "v1.0"))
        assertTrue(GitHubUpdateClient.isNewerVersion("0.2-beta", "v0.2"))
        assertFalse(GitHubUpdateClient.isNewerVersion("0.2", "v0.1"))
    }

    // ---------- Trilingual localization ----------

    @Test
    fun languagePreferenceResolution() {
        assertEquals(LangCode.DE, I18n.resolveLangCode(AppLanguagePref.SYSTEM, Locale.GERMANY))
        assertEquals(LangCode.IT, I18n.resolveLangCode(AppLanguagePref.SYSTEM, Locale.ITALY))
        assertEquals(LangCode.EN, I18n.resolveLangCode(AppLanguagePref.SYSTEM, Locale.FRANCE))
        assertEquals(LangCode.IT, I18n.resolveLangCode(AppLanguagePref.IT, Locale.GERMANY))
        assertEquals(AppLanguagePref.SYSTEM, AppLanguagePref.fromCode("garbage"))
        assertEquals(AppLanguagePref.DE, AppLanguagePref.fromCode("DE"))
    }

    @Test
    fun conditionLabelsAndCompassAreLocalized() {
        I18n.activeLang = LangCode.EN
        assertEquals("Thunderstorm", WeatherCondition.THUNDERSTORM.label)
        assertEquals("E", compassLabel(90.0))
        assertEquals("W", compassLabel(270.0))

        I18n.activeLang = LangCode.DE
        assertEquals("Gewitter", WeatherCondition.THUNDERSTORM.label)
        assertEquals("O", compassLabel(90.0))
        assertEquals("W", compassLabel(270.0))

        I18n.activeLang = LangCode.IT
        assertEquals("Temporale", WeatherCondition.THUNDERSTORM.label)
        assertEquals("E", compassLabel(90.0))
        assertEquals("O", compassLabel(270.0))
    }

    @Test
    fun meteoAlarmPrefersNativeCapLanguage() {
        val body = """
            {"warnings":[{"alert":{"identifier":"x1","info":[
              {"language":"en-GB","event":"Yellow Thunderstorm Warning","severity":"Moderate",
               "headline":"EN headline","area":[{"areaDesc":"Lombardia"}]},
              {"language":"de-DE","event":"Gelbe Gewitterwarnung","severity":"Moderate",
               "headline":"DE headline","area":[{"areaDesc":"Lombardia"}]},
              {"language":"it-IT","event":"Allerta gialla temporali","severity":"Moderate",
               "headline":"IT headline","area":[{"areaDesc":"Lombardia"}]}
            ]}}]}
        """.trimIndent()

        fun parse() = MeteoAlarmClient.parseWarningsJson(
            json = json,
            body = body,
            adminRegion = "Lombardy",
            cityName = "Milan",
            elevationM = 120.0,
            nowSec = 0L,
        )

        try {
            I18n.activeLang = LangCode.EN
            assertEquals("EN headline", parse().single().headline)
            I18n.activeLang = LangCode.DE
            assertEquals("DE headline", parse().single().headline)
            I18n.activeLang = LangCode.IT
            assertEquals("IT headline", parse().single().headline)
        } finally {
            I18n.activeLang = LangCode.EN
        }
    }
}
