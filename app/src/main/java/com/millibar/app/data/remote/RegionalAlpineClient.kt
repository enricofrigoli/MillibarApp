package com.millibar.app.data.remote

import com.millibar.app.domain.CalibrationEngine
import com.millibar.app.domain.model.AvalancheBulletinSummary
import com.millibar.app.domain.model.RawRegionalContext
import com.millibar.app.domain.model.RegionTag
import com.millibar.app.domain.model.SavedLocation
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request

/**
 * Fetches regional Alpine & Adriatic diagnostics for Germany and Italy:
 * 1. Cross-barrier MSLP pressure differences:
 *    - Lugano vs. Munich (Trans-Alpine South Foehn / North Foehn "Favonio")
 *    - Ljubljana vs. Venice (Adriatic Bora gradient)
 * 2. Official Avalanche Bulletins:
 *    - Euregio CAAMLv6 JSON (Avalanche.report / Valanghe.report: South Tyrol, Trentino, Tyrol)
 *    - ARPAV Dolomiti & Prealpi Venete XML (Belluno / Veneto Alps)
 *    - Lawinenwarndienst Bayern XML (Bavarian Alps when active in winter season)
 */
class RegionalAlpineClient(
    private val httpClient: OkHttpClient,
    private val json: Json,
) {
    @Volatile
    private var cachedEuregioJson: String? = null

    @Volatile
    private var cachedEuregioLang: String = "en"

    @Volatile
    private var cachedEuregioAtSec: Long = 0L

    suspend fun fetchRegionalContext(location: SavedLocation): RawRegionalContext? =
        withContext(Dispatchers.IO) {
            val isRelevantForPressure = location.regionTag == RegionTag.DE_SOUTH ||
                location.regionTag == RegionTag.IT_NORTH ||
                location.elevationM >= 550.0
            val isRelevantForAvalanche = location.elevationM >= 550.0 ||
                (location.lat in 45.6..47.8 && location.lon in 9.8..13.5 && location.elevationM >= 230.0)

            if (!isRelevantForPressure && !isRelevantForAvalanche) return@withContext null
            val nowSec = System.currentTimeMillis() / 1000L

            coroutineScope {
                val pressureDef = async {
                    if (isRelevantForPressure) runCatching { fetchBarrierPressureDeltas() }.getOrNull()
                    else null
                }
                val avalancheDef = async {
                    if (isRelevantForAvalanche) runCatching { fetchAvalancheForLocation(location) }.getOrNull()
                    else null
                }

                val deltas = pressureDef.await()
                val av = avalancheDef.await()
                if (deltas == null && av == null) null
                else RawRegionalContext(
                    fetchedAtEpochSec = nowSec,
                    transAlpineDeltaPHpa = deltas?.first,
                    adriaticBoraDeltaPHpa = deltas?.second,
                    avalancheBulletin = av,
                )
            }
        }

    /**
     * Queries 4 synoptic anchor points (Lugano, Munich, Ljubljana, Venice) in a single
     * lightweight Open-Meteo call to compute live trans-Alpine Foehn and Adriatic Bora ΔP.
     */
    private fun fetchBarrierPressureDeltas(): Pair<Double?, Double?>? {
        // Order: [0]=Lugano (S. Alps), [1]=Munich (N. Alps), [2]=Ljubljana (Karst), [3]=Venice (Adriatic)
        val url = "https://api.open-meteo.com/v1/forecast".toHttpUrl().newBuilder()
            .addQueryParameter("latitude", "46.0037,48.1372,46.0569,45.4408")
            .addQueryParameter("longitude", "8.9511,11.5756,14.5058,12.3155")
            .addQueryParameter("current", "pressure_msl")
            .build()

        val body = executeGet(url.toString()) ?: return null
        val arr = runCatching { json.parseToJsonElement(body).jsonArray }.getOrNull() ?: return null
        if (arr.size < 4) return null

        fun pAt(i: Int): Double? =
            arr.getOrNull(i)?.jsonObject?.get("current")?.jsonObject?.get("pressure_msl")?.jsonPrimitive?.doubleOrNull

        val pLugano = pAt(0)
        val pMunich = pAt(1)
        val pLjubljana = pAt(2)
        val pVenice = pAt(3)

        val dpAlps = if (pLugano != null && pMunich != null) pLugano - pMunich else null
        val dpBora = if (pLjubljana != null && pVenice != null) pLjubljana - pVenice else null
        return if (dpAlps == null && dpBora == null) null else (dpAlps to dpBora)
    }

    private fun fetchAvalancheForLocation(location: SavedLocation): AvalancheBulletinSummary? {
        val lat = location.lat
        val lon = location.lon

        // 1. Veneto Dolomites & Prealps (Belluno / Vicenza / Treviso Alps)
        if (location.countryCode.equals("IT", true) && lat in 45.75..46.70 && lon in 11.65..12.80) {
            fetchVenetoDolomitiAvalanche(lat)?.let { return it }
        }

        // 2. Euregio CAAMLv6 (South Tyrol IT-32-BZ, Trentino IT-32-TN, Tyrol AT-07, plus adjacent Adamello/Bavaria border)
        if (lat in 45.65..47.75 && lon in 9.95..12.95) {
            fetchEuregioAvalanche(lat, lon, location.countryCode)?.let { return it }
        }

        // 3. Lawinenwarndienst Bayern (Bavarian Alps DE-BY when active in snow season)
        if (location.countryCode.equals("DE", true) && lat in 47.25..47.85 && lon in 10.10..13.15) {
            fetchBavariaAvalanche()?.let { return it }
        }

        return null
    }

    private fun fetchEuregioAvalanche(lat: Double, lon: Double, cc: String): AvalancheBulletinSummary? {
        val nowSec = System.currentTimeMillis() / 1000L
        val langIso = com.millibar.app.domain.i18n.I18n.activeLang.isoCode
        val raw = if (cachedEuregioJson != null && cachedEuregioLang == langIso && (nowSec - cachedEuregioAtSec) < 1800L) {
            cachedEuregioJson
        } else {
            (executeGet("https://static.avalanche.report/bulletins/latest/EUREGIO_${langIso}_CAAMLv6.json")
                ?: executeGet("https://static.avalanche.report/bulletins/latest/EUREGIO_en_CAAMLv6.json"))?.also {
                cachedEuregioJson = it
                cachedEuregioLang = langIso
                cachedEuregioAtSec = nowSec
            }
        } ?: return null

        val bulletins = runCatching {
            json.parseToJsonElement(raw).jsonObject["bulletins"]?.jsonArray
        }.getOrNull() ?: return null

        // Target sub-region prefix based on coordinates
        val preferredPrefix = when {
            cc.equals("DE", true) || lat >= 47.05 -> "AT-07"
            lat >= 46.42 -> "IT-32-BZ"
            else -> "IT-32-TN"
        }

        // Representative centroids for Euregio macro-sectors so we pick the closest bulletin
        val matched = bulletins.firstOrNull { el ->
            val regions = el.jsonObject["regions"] as? JsonArray ?: return@firstOrNull false
            regions.any { r ->
                val rid = r.jsonObject["regionID"]?.jsonPrimitive?.contentOrNull ?: ""
                rid.startsWith(preferredPrefix)
            }
        } ?: bulletins.firstOrNull() ?: return null

        val bObj = matched.jsonObject
        val regions = (bObj["regions"] as? JsonArray).orEmpty()
        val regionName = regions.firstOrNull {
            (it.jsonObject["regionID"]?.jsonPrimitive?.contentOrNull ?: "").startsWith(preferredPrefix)
        }?.jsonObject?.get("name")?.jsonPrimitive?.contentOrNull
            ?: regions.firstOrNull()?.jsonObject?.get("name")?.jsonPrimitive?.contentOrNull
            ?: com.millibar.app.domain.i18n.tr("Eastern Alps (Euregio)", "Ostalpen (Euregio)", "Alpi Orientali (Euregio)")

        val ratings = (bObj["dangerRatings"] as? JsonArray).orEmpty()
        var maxLevel = 1
        var elevNote: String? = null
        for (r in ratings) {
            val ro = r.jsonObject
            val lvl = parseEawsLevel(ro["mainValue"]?.jsonPrimitive?.contentOrNull)
            if (lvl >= maxLevel) {
                maxLevel = lvl
                val elevObj = ro["elevation"]?.jsonObject
                val lb = elevObj?.get("lowerBound")?.jsonPrimitive?.contentOrNull
                val ub = elevObj?.get("upperBound")?.jsonPrimitive?.contentOrNull
                elevNote = when {
                    lb != null -> com.millibar.app.domain.i18n.tr("Above ${lb}m", "Oberhalb ${lb}m", "Oltre ${lb}m")
                    ub != null -> com.millibar.app.domain.i18n.tr("Below ${ub}m", "Unterhalb ${ub}m", "Sotto ${ub}m")
                    else -> null
                }
            }
        }

        val firstProb = (bObj["avalancheProblems"] as? JsonArray)?.firstOrNull()?.jsonObject
        val probType = firstProb?.get("problemType")?.jsonPrimitive?.contentOrNull
            ?.replace("_", " ")
            ?.replaceFirstChar { it.uppercase() }
        val aspects = (firstProb?.get("aspects") as? JsonArray).orEmpty()
            .mapNotNull { it.jsonPrimitive.contentOrNull }

        val highlights = bObj["avalancheActivity"]?.jsonObject
            ?.get("highlights")?.jsonPrimitive?.contentOrNull?.trim().orEmpty()

        // Ensure we don't attach a Tyrolean bulletin to a city > 55 km south of Trentino
        if (preferredPrefix == "IT-32-TN" && CalibrationEngine.haversineKm(lat, lon, 46.15, 10.75) > 55.0 &&
            CalibrationEngine.haversineKm(lat, lon, 46.07, 11.12) > 55.0
        ) {
            return null
        }

        return AvalancheBulletinSummary(
            source = "Avalanche.report (Euregio CAAMLv6)",
            regionName = regionName,
            dangerLevel = maxLevel,
            dangerLabel = eawsDangerLabel(maxLevel),
            elevationBand = elevNote,
            primaryProblem = probType,
            aspects = aspects,
            highlights = highlights,
        )
    }

    private fun fetchVenetoDolomitiAvalanche(lat: Double): AvalancheBulletinSummary? {
        val xml = executeGet("https://www.arpa.veneto.it/risorse/data-bollettini/nevevalanghe/bollettini/it/xml/dolomiti_nevevalanghe.xml")
            ?: return null
        return parseVenetoDolomitiXml(xml, lat, System.currentTimeMillis() / 1000L)
    }

    private fun fetchBavariaAvalanche(): AvalancheBulletinSummary? {
        // Try Albina CAAMLv6 JSON first, then legacy CAAML XML when active in snow season
        val langCode = if (com.millibar.app.domain.i18n.I18n.activeLang == com.millibar.app.domain.i18n.LangCode.DE) "de" else "en"
        val caamlJson = executeGet("https://static.lawinen-warnung.eu/bulletins/latest/DE-BY_${langCode}_CAAMLv6.json")
            ?: executeGet("https://static.lawinen-warnung.eu/bulletins/latest/DE-BY_en_CAAMLv6.json")
        if (caamlJson != null) {
            val bulletins = runCatching {
                json.parseToJsonElement(caamlJson).jsonObject["bulletins"]?.jsonArray
            }.getOrNull()
            val first = bulletins?.firstOrNull()?.jsonObject
            if (first != null) {
                val ratings = (first["dangerRatings"] as? JsonArray).orEmpty()
                val maxLevel = ratings.map {
                    parseEawsLevel(it.jsonObject["mainValue"]?.jsonPrimitive?.contentOrNull)
                }.maxOrNull() ?: 1
                val highlights = first["avalancheActivity"]?.jsonObject
                    ?.get("highlights")?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
                return AvalancheBulletinSummary(
                    source = "Lawinenwarndienst Bayern (CAAMLv6)",
                    regionName = com.millibar.app.domain.i18n.tr("Bavarian Alps", "Bayerische Alpen", "Alpi Bavaresi"),
                    dangerLevel = maxLevel,
                    dangerLabel = eawsDangerLabel(maxLevel),
                    highlights = highlights,
                )
            }
        }

        val xml = executeGet("https://static.lawinen-warnung.eu/bulletins/latest/DE-BY_${langCode}.xml")
            ?: executeGet("https://static.lawinen-warnung.eu/bulletins/latest/DE-BY_en.xml")
            ?: return null
        val mainVal = Regex("<mainValue>(.*?)</mainValue>").findAll(xml)
            .map { parseEawsLevel(it.groupValues[1]) }
            .maxOrNull() ?: return null
        val highlight = Regex("<highlights>(.*?)</highlights>", RegexOption.DOT_MATCHES_ALL)
            .find(xml)?.groupValues?.getOrNull(1)?.replace(Regex("\\s+"), " ")?.trim()?.take(220).orEmpty()

        return AvalancheBulletinSummary(
            source = "Lawinenwarndienst Bayern",
            regionName = com.millibar.app.domain.i18n.tr("Bavarian Alps", "Bayerische Alpen", "Alpi Bavaresi"),
            dangerLevel = mainVal,
            dangerLabel = eawsDangerLabel(mainVal),
            highlights = highlight,
        )
    }

    private fun executeGet(url: String): String? {
        val req = Request.Builder()
            .url(url)
            .header("User-Agent", "MillibarAndroid/1.2 (personal-weather-app)")
            .build()
        return runCatching {
            httpClient.newCall(req).execute().use { resp ->
                if (resp.isSuccessful) resp.body?.string() else null
            }
        }.getOrNull()
    }

    companion object {
        private val ROME_ZONE = java.time.ZoneId.of("Europe/Rome")
        private val EMISSIONE_FMT = java.time.format.DateTimeFormatter.ofPattern("dd/MM/yyyy")

        fun parseVenetoDolomitiXml(
            xml: String,
            lat: Double,
            nowEpochSec: Long,
        ): AvalancheBulletinSummary? {
            // 1. Guard against stale end-of-season spring bulletins lingering into summer
            val emissionStr = Regex("""<data_emissione\s+date="(\d{2}/\d{2}/\d{4})""")
                .find(xml)?.groupValues?.getOrNull(1)
            if (emissionStr != null) {
                val issuedEpoch = runCatching {
                    java.time.LocalDate.parse(emissionStr, EMISSIONE_FMT)
                        .atStartOfDay(ROME_ZONE).toEpochSecond()
                }.getOrNull()
                if (issuedEpoch != null && (nowEpochSec - issuedEpoch) > 6 * 86_400L) {
                    return null
                }
            }

            // 2. Match today's <scadenza data="DD month"> block (falling back to the latest <scadenza> block)
            val todayDayNum = java.time.Instant.ofEpochSecond(nowEpochSec).atZone(ROME_ZONE).dayOfMonth
            val scadenzaRe = Regex("""<scadenza\s+data="([^"]*)">(.*?)</scadenza>""", RegexOption.DOT_MATCHES_ALL)
            val scadenze = scadenzaRe.findAll(xml).toList()
            val chosenScadenzaXml = scadenze.firstOrNull { m ->
                Regex("""\b0?$todayDayNum\b""").containsMatchIn(m.groupValues[1])
            }?.groupValues?.getOrNull(2)
                ?: scadenze.lastOrNull()?.groupValues?.getOrNull(2)
                ?: xml

            val targetArea = if (lat >= 46.20) "DOLOMITI" else "PREALPI"
            val areaRe = Regex("""<area nome="$targetArea">(.*?)</area>""", RegexOption.DOT_MATCHES_ALL)
            val block = areaRe.find(chosenScadenzaXml)?.groupValues?.getOrNull(1) ?: return null

            val pericoloTxt = Regex("<pericolo>(.*?)</pericolo>", RegexOption.DOT_MATCHES_ALL)
                .find(block)?.groupValues?.getOrNull(1)?.trim().orEmpty()
            val level = Regex("""grado\s*(\d)""", RegexOption.IGNORE_CASE)
                .find(pericoloTxt)?.groupValues?.getOrNull(1)?.toIntOrNull() ?: 2
            val rawQuote = Regex("<quote>(.*?)</quote>").find(block)?.groupValues?.getOrNull(1)?.trim()
            val abovePrefix = com.millibar.app.domain.i18n.tr("Above ", "Oberhalb ", "Oltre ")
            val belowPrefix = com.millibar.app.domain.i18n.tr("Below ", "Unterhalb ", "Sotto ")
            val cleanQuote = rawQuote
                ?.replace(Regex("""(?i)oltre\s+i\s*>?\s*"""), abovePrefix)
                ?.replace(Regex("""(?i)sotto\s+i\s*<?\s*"""), belowPrefix)
                ?.trim()
            val tipoTxt = Regex("<tipodivalanga>(.*?)</tipodivalanga>").find(block)?.groupValues?.getOrNull(1)
                ?.substringAfter(":")?.trim()
            val situazione = Regex("<situazione>(.*?)</situazione>", RegexOption.DOT_MATCHES_ALL)
                .find(xml)?.groupValues?.getOrNull(1)
                ?.replace(Regex("&#\\d+;"), " ")
                ?.replace(Regex("\\s+"), " ")
                ?.trim()?.take(220).orEmpty()

            return AvalancheBulletinSummary(
                source = "ARPAV Dolomiti Neve e Valanghe",
                regionName = if (targetArea == "DOLOMITI") "Dolomiti Venete" else "Prealpi Venete",
                dangerLevel = level.coerceIn(1, 5),
                dangerLabel = eawsDangerLabel(level.coerceIn(1, 5)),
                elevationBand = cleanQuote,
                primaryProblem = tipoTxt,
                highlights = situazione,
            )
        }

        fun parseEawsLevel(raw: String?): Int = when (raw?.trim()?.lowercase()) {
            "1", "low" -> 1
            "2", "moderate" -> 2
            "3", "considerable" -> 3
            "4", "high" -> 4
            "5", "very_high", "very high" -> 5
            else -> 1
        }

        fun eawsDangerLabel(level: Int): String = when (level) {
            1 -> com.millibar.app.domain.i18n.tr("1 — Low", "1 — Gering", "1 — Debole")
            2 -> com.millibar.app.domain.i18n.tr("2 — Moderate", "2 — Mäßig", "2 — Moderato")
            3 -> com.millibar.app.domain.i18n.tr("3 — Considerable", "3 — Erheblich", "3 — Marcato")
            4 -> com.millibar.app.domain.i18n.tr("4 — High", "4 — Groß", "4 — Forte")
            5 -> com.millibar.app.domain.i18n.tr("5 — Very High", "5 — Sehr groß", "5 — Molto forte")
            else -> com.millibar.app.domain.i18n.tr("1 — Low", "1 — Gering", "1 — Debole")
        }
    }
}
