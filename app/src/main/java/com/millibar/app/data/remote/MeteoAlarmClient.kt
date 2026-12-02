package com.millibar.app.data.remote

import com.millibar.app.domain.model.WeatherAlert
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.OkHttpClient
import okhttp3.Request
import java.text.Normalizer
import java.time.Instant
import java.time.OffsetDateTime

/**
 * Pulls official pan-European severe weather warnings from MeteoAlarm public CAP JSON feeds
 * (covers Italy, Germany, Austria, Switzerland, France, Spain, etc.) with bilingual English ↔ native
 * region/city matching, diacritic/hyphen normalization, and CAP altitude/ceiling filtering.
 */
class MeteoAlarmClient(
    private val httpClient: OkHttpClient,
    private val json: Json,
) {
    private val countrySlugByCode = mapOf(
        "IT" to "italy",
        "DE" to "germany",
        "AT" to "austria",
        "CH" to "switzerland",
        "FR" to "france",
        "ES" to "spain",
        "NL" to "netherlands",
        "BE" to "belgium",
        "PL" to "poland",
        "CZ" to "czechia",
        "SI" to "slovenia",
        "HR" to "croatia",
        "NO" to "norway",
        "SE" to "sweden",
        "DK" to "denmark",
        "GB" to "united-kingdom",
    )

    suspend fun fetchAlerts(
        countryCode: String,
        adminRegion: String,
        cityName: String,
        elevationM: Double = 0.0,
        lat: Double? = null,
        lon: Double? = null,
    ): List<WeatherAlert> = withContext(Dispatchers.IO) {
        val slug = countrySlugByCode[countryCode.uppercase()] ?: return@withContext emptyList()
        val url = "https://feeds.meteoalarm.org/api/v1/warnings/feeds-$slug"
        val req = Request.Builder()
            .url(url)
            .header("User-Agent", "MillibarAndroid/1.2 (personal-weather-app)")
            .build()

        val body = runCatching {
            httpClient.newCall(req).execute().use { resp ->
                if (resp.isSuccessful) resp.body?.string() else null
            }
        }.getOrNull() ?: return@withContext emptyList()

        parseWarningsJson(
            json = json,
            body = body,
            adminRegion = adminRegion,
            cityName = cityName,
            elevationM = elevationM,
            nowSec = System.currentTimeMillis() / 1000L,
            lat = lat,
            lon = lon,
        )
    }

    companion object {
        private val DIACRITICS_RE = Regex("\\p{Mn}+")
        private val NON_ALNUM_RE = Regex("[^a-z0-9]+")

        // Maps normalized English / exonym names (from Open-Meteo Geocoding language=en) to native CAP areaDesc tokens
        private val BILINGUAL_ALIASES: Map<String, List<String>> = mapOf(
            // All 20 Italian regions & major exonym cities
            "lombardy" to listOf("lombardia", "milano"),
            "milan" to listOf("milano", "lombardia"),
            "piedmont" to listOf("piemonte", "torino"),
            "turin" to listOf("torino", "piemonte"),
            "tuscany" to listOf("toscana", "firenze"),
            "florence" to listOf("firenze", "toscana"),
            "emilia romagna" to listOf("emilia e romagna", "emilia romagna"),
            "trentino alto adige" to listOf("trentino alto adige", "bolzano", "sudtirol", "trento"),
            "south tyrol" to listOf("trentino alto adige", "bolzano", "sudtirol"),
            "aosta valley" to listOf("valle d aosta"),
            "apulia" to listOf("puglia"),
            "sicily" to listOf("sicilia"),
            "sardinia" to listOf("sardegna"),
            "rome" to listOf("roma", "lazio"),
            "latium" to listOf("lazio"),
            "naples" to listOf("napoli", "campania"),
            "venice" to listOf("venezia", "veneto"),
            "genoa" to listOf("genova", "liguria"),
            "padua" to listOf("padova", "veneto"),
            "mantua" to listOf("mantova", "lombardia"),
            "syracuse" to listOf("siracusa", "sicilia"),
            // Germany, Austria, Switzerland & neighbours
            "munich" to listOf("munchen", "muenchen", "bayern"),
            "bavaria" to listOf("bayern"),
            "cologne" to listOf("koln", "koeln", "nordrhein westfalen"),
            "north rhine westphalia" to listOf("nordrhein westfalen"),
            "nuremberg" to listOf("nurnberg", "nuernberg"),
            "lower saxony" to listOf("niedersachsen"),
            "saxony" to listOf("sachsen"),
            "hesse" to listOf("hessen"),
            "rhineland palatinate" to listOf("rheinland pfalz"),
            "thuringia" to listOf("thuringen"),
            "vienna" to listOf("wien"),
            "tyrol" to listOf("tirol"),
            "carinthia" to listOf("karnten", "kaernten"),
            "styria" to listOf("steiermark"),
            "upper austria" to listOf("oberosterreich"),
            "lower austria" to listOf("niederosterreich"),
            "zurich" to listOf("zurich", "zuerich"),
            "geneva" to listOf("geneve", "genf"),
            "basel" to listOf("basel"),
            "lucerne" to listOf("luzern"),
            "grisons" to listOf("graubunden"),
            "valais" to listOf("wallis", "valais"),
            "brussels" to listOf("bruxelles", "brussel"),
            "flanders" to listOf("vlaanderen"),
            "wallonia" to listOf("wallonie"),
            "prague" to listOf("praha"),
            "warsaw" to listOf("warszawa"),
            "catalonia" to listOf("cataluna", "catalunya"),
            "andalusia" to listOf("andalucia"),
            // German & Italian exonyms when cities are added under DE/IT app language
            "mailand" to listOf("milano", "lombardia"),
            "lombardei" to listOf("lombardia", "milano"),
            "piemont" to listOf("piemonte", "torino"),
            "toskana" to listOf("toscana", "firenze"),
            "florenz" to listOf("firenze", "toscana"),
            "venedig" to listOf("venezia", "veneto"),
            "venetien" to listOf("veneto", "venezia"),
            "rom" to listOf("roma", "lazio"),
            "neapel" to listOf("napoli", "campania"),
            "kampanien" to listOf("campania", "napoli"),
            "apulien" to listOf("puglia"),
            "sizilien" to listOf("sicilia"),
            "sardinien" to listOf("sardegna"),
            "ligurien" to listOf("liguria", "genova"),
            "genua" to listOf("genova", "liguria"),
            "monaco di baviera" to listOf("munchen", "muenchen", "bayern"),
            "baviera" to listOf("bayern", "munchen"),
            "colonia" to listOf("koln", "koeln", "nordrhein westfalen"),
            "renania settentrionale vestfalia" to listOf("nordrhein westfalen"),
            "sassonia" to listOf("sachsen"),
            "bassa sassonia" to listOf("niedersachsen"),
            "assia" to listOf("hessen"),
            "stoccarda" to listOf("stuttgart", "baden wurttemberg"),
            "francoforte sul meno" to listOf("frankfurt", "hessen"),
            "amburgo" to listOf("hamburg"),
            "berlino" to listOf("berlin"),
            "zurigo" to listOf("zurich", "zuerich"),
            "ginevra" to listOf("geneve", "genf"),
            "basilea" to listOf("basel"),
            "tirolo" to listOf("tirol"),
        )

        fun normalizeAreaToken(raw: String): String {
            val nfd = Normalizer.normalize(raw.lowercase().trim(), Normalizer.Form.NFD)
            val ascii = DIACRITICS_RE.replace(nfd, "")
                .replace("ß", "ss")
            return NON_ALNUM_RE.replace(ascii, " ").trim()
        }

        fun expandSearchTokens(adminRegion: String, cityName: String): Set<String> {
            val out = LinkedHashSet<String>()
            for (raw in listOf(adminRegion, cityName)) {
                val norm = normalizeAreaToken(raw)
                if (norm.length >= 3) {
                    out += norm
                    BILINGUAL_ALIASES[norm]?.forEach { alias -> out += normalizeAreaToken(alias) }
                }
            }
            return out
        }

        /** A CAP polygon: "lat,lon lat,lon ..." (ported from the dev app). */
        fun capRing(text: String): DoubleArray? = text.trim().split(Regex("\\s+")).flatMap { it.split(',') }.mapNotNull { it.toDoubleOrNull() }
            .takeIf { it.size >= 6 && it.size % 2 == 0 }?.toDoubleArray()

        /** Even-odd rule over lat,lon rings: covers islands and holes alike. */
        fun insideRings(rings: List<DoubleArray>, lat: Double, lon: Double): Boolean {
            var odd = false
            for (r in rings) {
                var j = r.size - 2
                for (i in r.indices step 2) {
                    val yi = r[i]; val xi = r[i + 1]; val yj = r[j]; val xj = r[j + 1]
                    if ((yi > lat) != (yj > lat) && lon < (xj - xi) * (lat - yi) / (yj - yi) + xi) odd = !odd
                    j = i
                }
            }
            return odd
        }

        private fun polygonsOf(areaObj: JsonObject): List<DoubleArray> = when (val p = areaObj["polygon"]) {
            is kotlinx.serialization.json.JsonArray -> p.mapNotNull { (it as? kotlinx.serialization.json.JsonPrimitive)?.contentOrNull?.let(::capRing) }
            is kotlinx.serialization.json.JsonPrimitive -> listOfNotNull(p.contentOrNull?.let(::capRing))
            else -> emptyList()
        }

        fun matchesAreaObject(
            areaObj: JsonObject,
            searchTokens: Set<String>,
            elevationM: Double,
            lat: Double? = null,
            lon: Double? = null,
        ): Boolean {
            // CAP 1.2 altitude & ceiling are in feet above MSL
            val minAltFt = areaObj["altitude"]?.jsonPrimitive?.doubleOrNull
            if (minAltFt != null && minAltFt > 0.0) {
                val minAltM = minAltFt * 0.3048
                if (elevationM + 350.0 < minAltM) return false
            }
            val ceilingFt = areaObj["ceiling"]?.jsonPrimitive?.doubleOrNull
            if (ceilingFt != null && ceilingFt > 0.0) {
                val maxAltM = ceilingFt * 0.3048
                if (elevationM - 350.0 > maxAltM) return false
            }

            // Where the feed gives the area's outline (CH, NL, GB, Nordic and other feeds), the place is in it or not:
            // names are only the fallback (dev app: areas placed by outline, NUTS code or region before any name).
            val polygons = polygonsOf(areaObj)
            if (polygons.isNotEmpty() && lat != null && lon != null) return insideRings(polygons, lat, lon)

            if (searchTokens.isEmpty()) return true
            val rawDesc = areaObj["areaDesc"]?.jsonPrimitive?.contentOrNull ?: return false
            val normArea = normalizeAreaToken(rawDesc)
            if (normArea.isEmpty()) return false
            // Collapse Italian conjunction "emilia e romagna" -> "emilia romagna" as additional candidate
            val normAreaNoConj = normArea.replace(" e ", " ")

            return searchTokens.any { tok ->
                normArea.contains(tok) ||
                    tok.contains(normArea) ||
                    normAreaNoConj.contains(tok) ||
                    tok.contains(normAreaNoConj)
            }
        }

        fun parseWarningsJson(
            json: Json,
            body: String,
            adminRegion: String,
            cityName: String,
            elevationM: Double,
            nowSec: Long,
            lat: Double? = null,
            lon: Double? = null,
        ): List<WeatherAlert> {
            val root = runCatching { json.parseToJsonElement(body).jsonObject }.getOrNull()
                ?: return emptyList()
            val warnings = root["warnings"]?.jsonArray ?: return emptyList()
            val searchTokens = expandSearchTokens(adminRegion, cityName)
            val preferredLang = com.millibar.app.domain.i18n.I18n.activeLang.isoCode

            val parsed = mutableListOf<WeatherAlert>()
            for (item in warnings) {
                val alert = item.jsonObject["alert"]?.jsonObject ?: continue
                val infos = alert["info"]?.jsonArray ?: continue
                val isGreenAllClear = infos.any {
                    it.jsonObject["event"]?.jsonPrimitive?.contentOrNull?.contains("green", ignoreCase = true) == true
                }
                if (isGreenAllClear) continue

                val info = infos.firstOrNull {
                    it.jsonObject["language"]?.jsonPrimitive?.contentOrNull?.startsWith(preferredLang, ignoreCase = true) == true
                }?.jsonObject ?: infos.firstOrNull {
                    it.jsonObject["language"]?.jsonPrimitive?.contentOrNull?.startsWith("en", ignoreCase = true) == true
                }?.jsonObject ?: infos.firstOrNull()?.jsonObject ?: continue

                val event = info["event"]?.jsonPrimitive?.contentOrNull ?: continue
                val severity = info["severity"]?.jsonPrimitive?.contentOrNull ?: "Unknown"
                if (event.contains("green", ignoreCase = true) || severity.equals("Minor", ignoreCase = true)) {
                    continue
                }
                val expires = parseEpochSec(info["expires"]?.jsonPrimitive?.contentOrNull)
                if (expires != null && expires < nowSec) continue

                val areas = info["area"]?.jsonArray.orEmpty().mapNotNull { it as? JsonObject }
                val matches = if (areas.isEmpty()) {
                    searchTokens.isEmpty()
                } else {
                    areas.any { matchesAreaObject(it, searchTokens, elevationM, lat, lon) }
                }
                if (!matches) continue

                val id = alert["identifier"]?.jsonPrimitive?.contentOrNull ?: "$event-$expires"
                parsed += WeatherAlert(
                    id = id,
                    event = event,
                    headline = info["headline"]?.jsonPrimitive?.contentOrNull ?: event,
                    description = info["description"]?.jsonPrimitive?.contentOrNull ?: "",
                    severity = severity.lowercase(),
                    onsetEpochSec = parseEpochSec(info["onset"]?.jsonPrimitive?.contentOrNull),
                    expiresEpochSec = expires,
                    source = "MeteoAlarm",
                )
            }
            return parsed.distinctBy { it.event.lowercase() + "|" + it.severity.lowercase() }.take(6)
        }

        private fun parseEpochSec(iso: String?): Long? {
            if (iso.isNullOrBlank()) return null
            return runCatching { OffsetDateTime.parse(iso).toEpochSecond() }
                .recoverCatching { Instant.parse(iso).epochSecond }
                .getOrNull()
        }
    }
}
