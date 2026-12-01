package com.millibar.app.domain

import com.millibar.app.domain.i18n.tr
import com.millibar.app.domain.model.AlpineRegionalSummary
import com.millibar.app.domain.model.HourlyConsensusPoint
import com.millibar.app.domain.model.LiveStationReading
import com.millibar.app.domain.model.RawRegionalContext
import com.millibar.app.domain.model.RegionTag
import com.millibar.app.domain.model.RegionalWindRegime
import com.millibar.app.domain.model.SavedLocation
import com.millibar.app.domain.model.StationConstants
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * Synthesizes specialized Alpine, Mountain & DE/IT Regional Wind diagnostics:
 * - Snowpack depth (modelled + live ARPA/Meteo3R snow gauges <= 40 km) & 24h fresh snowfall
 * - Wet-bulb snow line (Tw ~ 0.5°C) vs dry-bulb 0°C freezing level
 * - Trans-Alpine Foehn / Favonio ΔP (Lugano − Munich) & Adriatic Bora ΔP (Ljubljana − Venice)
 * - Official EAWS CAAMLv6 / Dolomiti / Bavarian avalanche danger bulletins
 */
object AlpineAndRegionalWindEngine {

    fun buildSummary(
        location: SavedLocation,
        hourly: List<HourlyConsensusPoint>,
        nearbyStations: List<LiveStationReading>,
        rawContext: RawRegionalContext?,
    ): AlpineRegionalSummary? {
        val nowPt = hourly.firstOrNull() ?: return null
        val next24 = hourly.take(24)

        val freshSnow24hCm = next24.sumOf { it.snowfallCm }
        val maxSnowDepthCm = next24.maxOfOrNull { it.snowDepthCm } ?: nowPt.snowDepthCm
        val maxGust24h = next24.maxOfOrNull { it.windGustPeakKmh } ?: nowPt.windGustPeakKmh

        // Closest official station <= 40 km reporting live snow depth (HS)
        val snowStation = nearbyStations
            .filter {
                it.distanceKm <= StationConstants.MAX_STATION_DISTANCE_KM &&
                    it.snowDepthCm != null &&
                    it.snowDepthCm >= 0.5
            }
            .minByOrNull { it.distanceKm }

        // Estimate wet-bulb snow line (typically 250-350 m below dry-bulb 0°C isotherm in dry air,
        // or ~100 m below in saturated air)
        val snowLineM = nowPt.freezingLevelM?.let { fl ->
            val depressionOffset = (nowPt.tempC - nowPt.wetBulbTempC).coerceIn(0.0, 5.0) * 110.0 + 120.0
            (fl - depressionOffset).coerceAtLeast(0.0)
        }

        val regionalWinds = buildRegionalWindRegimes(location, rawContext)
        val avalanche = rawContext?.avalancheBulletin

        val isMountainElevation = location.elevationM >= 550.0
        val hasSnowSignal = freshSnow24hCm >= 0.5 || maxSnowDepthCm >= 1.0 || snowStation != null
        val hasActiveRegionalWind = regionalWinds.any { it.active }
        val isAlpineSubregion = location.regionTag == RegionTag.DE_SOUTH || location.regionTag == RegionTag.IT_NORTH

        val shouldShow = isMountainElevation ||
            hasSnowSignal ||
            avalanche != null ||
            hasActiveRegionalWind ||
            (isAlpineSubregion && location.elevationM >= 230.0 && rawContext?.transAlpineDeltaPHpa != null)

        if (!shouldShow) return null

        return AlpineRegionalSummary(
            showCard = true,
            elevationM = location.elevationM,
            freshSnow24hCm = freshSnow24hCm,
            modelSnowDepthCm = maxSnowDepthCm,
            observedStationSnowDepthCm = snowStation?.snowDepthCm,
            observedSnowStationName = snowStation?.name,
            freezingLevelM = nowPt.freezingLevelM,
            snowLineWetBulbM = snowLineM,
            ridgeWindPeakKmh = maxGust24h,
            regionalWinds = regionalWinds,
            avalanche = avalanche,
        )
    }

    private fun buildRegionalWindRegimes(
        location: SavedLocation,
        rawContext: RawRegionalContext?,
    ): List<RegionalWindRegime> {
        if (rawContext == null) return emptyList()
        val list = mutableListOf<RegionalWindRegime>()

        // 1. Trans-Alpine Foehn / Favonio (ΔP = MSLP_Lugano - MSLP_Munich)
        val dpAlps = rawContext.transAlpineDeltaPHpa
        val inAlpineBelt = location.lat in 44.4..48.8 && location.lon in 6.6..14.0
        if (dpAlps != null && inAlpineBelt) {
            val absDp = abs(dpAlps)
            val active = absDp >= 4.0
            val southOfCrest = location.countryCode.equals("IT", ignoreCase = true) || location.lat < 46.8
            val trFn = ::tr
            val (name, sev, desc) = when {
                dpAlps >= 8.0 -> Triple(
                    trFn("Strong South Foehn", "Starker Südföhn", "Forte Föhn da Sud"),
                    trFn("Strong (ΔP +${"%.1f".format(dpAlps)} hPa)", "Stark (ΔP +${"%.1f".format(dpAlps)} hPa)", "Forte (ΔP +${"%.1f".format(dpAlps)} hPa)"),
                    if (southOfCrest) trFn(
                        "Upslope Stau damming on Italian Alps (heavy orographic clouds/precip).",
                        "Südstau an den italienischen Alpen (starke Stauniederschläge/Wolken).",
                        "Sbarramento orografico (Stau) sulle Alpi italiane (nubi/precipitazioni intense).",
                    )
                    else trFn(
                        "Warm, turbulent downslope Foehn gusts breaking into Bavarian/Tyrolean valleys.",
                        "Warme, turbulente Südföhnböen bis in bayerische und Tiroler Täler.",
                        "Raffiche calde e turbolente di Föhn nelle valli bavaresi e tirolesi.",
                    ),
                )
                dpAlps >= 4.0 -> Triple(
                    trFn("Moderate South Foehn", "Mäßiger Südföhn", "Föhn da Sud moderato"),
                    trFn("Active (ΔP +${"%.1f".format(dpAlps)} hPa)", "Aktiv (ΔP +${"%.1f".format(dpAlps)} hPa)", "Attivo (ΔP +${"%.1f".format(dpAlps)} hPa)"),
                    if (southOfCrest) trFn(
                        "Moist southerly upslope flow against Southern Alps.",
                        "Feuchte Südströmung mit Stau an der Alpensüdseite.",
                        "Flusso umido meridionale addossato alle Alpi meridionali.",
                    )
                    else trFn(
                        "Warm downslope Foehn tendency north of the Alpine main crest.",
                        "Warme Föhntendenz nördlich des Alpenhauptkamms.",
                        "Tendenza favonica calda a nord della cresta alpina principale.",
                    ),
                )
                dpAlps <= -8.0 -> Triple(
                    trFn("Strong North Foehn (Favonio)", "Starker Nordföhn", "Forte Favonio (Föhn da Nord)"),
                    trFn("Strong (ΔP ${"%.1f".format(dpAlps)} hPa)", "Stark (ΔP ${"%.1f".format(dpAlps)} hPa)", "Forte (ΔP ${"%.1f".format(dpAlps)} hPa)"),
                    if (southOfCrest) trFn(
                        "Dry, gusty adiabatic warming rushing down Alpine valleys (Val Camonica, Como, Piedmont).",
                        "Trockener, böiger Nordföhn mit starker Erwärmung in den Südalpentälern.",
                        "Vento secco e rafficato di caduta con riscaldamento adiabatico nelle valli alpine e prealpine.",
                    )
                    else trFn(
                        "Cold northerly Stau against the Bavarian & Northern Alps.",
                        "Kalter Nordstau am bayerischen Alpenrand und den Nordalpen.",
                        "Sbarramento freddo settentrionale (Stau) sul versante nordalpino.",
                    ),
                )
                dpAlps <= -4.0 -> Triple(
                    trFn("Moderate North Foehn (Favonio)", "Mäßiger Nordföhn", "Favonio moderato (Föhn da Nord)"),
                    trFn("Active (ΔP ${"%.1f".format(dpAlps)} hPa)", "Aktiv (ΔP ${"%.1f".format(dpAlps)} hPa)", "Attivo (ΔP ${"%.1f".format(dpAlps)} hPa)"),
                    if (southOfCrest) trFn(
                        "Clear skies, low humidity & warm downslope breezes into Northern Italy.",
                        "Klarer Himmel, trockene Luft und milder Nordföhn nach Norditalien.",
                        "Cielo limpido, bassa umidità e brezze favoniche miti sul Nord Italia.",
                    )
                    else trFn(
                        "Northerly upslope pressure gradient banking clouds on the Northern Alps.",
                        "Nördlicher Druckgradient mit Wolkenstau an den Nordalpen.",
                        "Gradiente barico settentrionale con addensamenti sulle Alpi settentrionali.",
                    ),
                )
                else -> Triple(
                    trFn("Trans-Alpine Foehn Index", "Transalpiner Föhn-Index", "Indice Föhn / Favonio transalpino"),
                    trFn(
                        "Neutral (ΔP ${if (dpAlps >= 0) "+" else ""}${"%.1f".format(dpAlps)} hPa)",
                        "Neutral (ΔP ${if (dpAlps >= 0) "+" else ""}${"%.1f".format(dpAlps)} hPa)",
                        "Neutro (ΔP ${if (dpAlps >= 0) "+" else ""}${"%.1f".format(dpAlps)} hPa)",
                    ),
                    trFn(
                        "Weak cross-Alpine pressure gradient (< 4 hPa threshold) — local valley/mountain breezes dominate.",
                        "Schwacher Druckgradient über den Alpen (< 4 hPa) — lokale Tal- und Bergwinde dominieren.",
                        "Debole gradiente barico transalpino (< 4 hPa) — prevalgono le brezze locali di valle e monte.",
                    ),
                )
            }
            list += RegionalWindRegime(
                name = name,
                deltaPressureHpa = dpAlps,
                gradientPairLabel = trFn("Lugano − Munich", "Lugano − München", "Lugano − Monaco"),
                active = active,
                severityLabel = sev,
                description = desc,
            )
        }

        // 2. North-Adriatic / NE Italy Bora (ΔP = MSLP_Ljubljana - MSLP_Venice)
        val dpBora = rawContext.adriaticBoraDeltaPHpa
        val inEasternItalyOrAdriatic = location.countryCode.equals("IT", ignoreCase = true) &&
            location.lon >= 10.8 && location.lat in 43.0..46.8
        if (dpBora != null && inEasternItalyOrAdriatic && (dpBora >= 3.5 || location.lon >= 11.8)) {
            val active = dpBora >= 4.0
            val trFn = ::tr
            val (sev, desc) = when {
                dpBora >= 7.5 -> trFn(
                    "Strong Bora (+${"%.1f".format(dpBora)} hPa)",
                    "Starke Bora (+${"%.1f".format(dpBora)} hPa)",
                    "Bora forte (+${"%.1f".format(dpBora)} hPa)",
                ) to trFn(
                    "Steep Karst–Adriatic pressure drop driving strong ENE Bora gusts across NE Italy & upper Adriatic.",
                    "Starker Druckabfall Karst–Adria sorgt für kräftige ONO-Boraböen in Nordostitalien.",
                    "Forte gradiente barico Carso–Adriatico con intense raffiche di Bora da ENE su Nord-Est e alto Adriatico.",
                )
                dpBora >= 4.0 -> trFn(
                    "Moderate Bora (+${"%.1f".format(dpBora)} hPa)",
                    "Mäßige Bora (+${"%.1f".format(dpBora)} hPa)",
                    "Bora moderata (+${"%.1f".format(dpBora)} hPa)",
                ) to trFn(
                    "Brisk ENE Bora inflow cooling the eastern Po Valley and Veneto/Adriatic coast.",
                    "Lebhafter ONO-Bora-Einstrom kühlt die östliche Po-Ebene und Adriaküste.",
                    "Afflusso vivace di Bora da ENE con raffreddamento su Pianura Padana orientale e costa adriatica.",
                )
                else -> trFn(
                    "Inactive (${if (dpBora >= 0) "+" else ""}${"%.1f".format(dpBora)} hPa)",
                    "Inaktiv (${if (dpBora >= 0) "+" else ""}${"%.1f".format(dpBora)} hPa)",
                    "Inattiva (${if (dpBora >= 0) "+" else ""}${"%.1f".format(dpBora)} hPa)",
                ) to trFn(
                    "Karst–Venice pressure difference (${dpBora.roundToInt()} hPa) below Bora threshold (4 hPa).",
                    "Druckdifferenz Karst–Venedig (${dpBora.roundToInt()} hPa) unter der Bora-Schwelle (4 hPa).",
                    "Differenza di pressione Carso–Venezia (${dpBora.roundToInt()} hPa) sotto la soglia di Bora (4 hPa).",
                )
            }
            list += RegionalWindRegime(
                name = trFn("Adriatic Bora Gradient", "Adriatischer Bora-Gradient", "Gradiente di Bora adriatica"),
                deltaPressureHpa = dpBora,
                gradientPairLabel = trFn("Ljubljana − Venice", "Ljubljana − Venedig", "Lubiana − Venezia"),
                active = active,
                severityLabel = sev,
                description = desc,
            )
        }

        return list
    }
}
