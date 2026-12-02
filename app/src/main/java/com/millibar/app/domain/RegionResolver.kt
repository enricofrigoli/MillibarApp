package com.millibar.app.domain

import com.millibar.app.domain.model.ModelId
import com.millibar.app.domain.model.RegionTag

/**
 * Resolves European sub-regions and assigns independent model rosters +
 * meteorological prior weights tailored to Germany, Italy, and the rest of Europe.
 */
object RegionResolver {

    fun resolveRegion(lat: Double, lon: Double, countryCode: String): RegionTag {
        val cc = countryCode.uppercase()
        return when {
            cc == "DE" || (cc.isBlank() && lat in 47.2..55.1 && lon in 5.8..15.1) -> {
                if (lat < 49.6) RegionTag.DE_SOUTH else RegionTag.DE_NORTH
            }
            cc == "IT" || (cc.isBlank() && lat in 36.5..47.1 && lon in 6.6..18.6) -> {
                when {
                    lat >= 43.8 -> RegionTag.IT_NORTH
                    lat >= 40.8 && lon < 16.0 -> RegionTag.IT_CENTRAL
                    else -> RegionTag.IT_SOUTH
                }
            }
            else -> RegionTag.EU_OTHER
        }
    }

    /**
     * Every distinct Open-Meteo forecast, everywhere: the service answers with empty series outside a model's domain and
     * those models are dropped, so coverage needs no hand-drawn map (dev app spec 5.1). Twins on other grids are names of
     * the same [ModelId], never separate entries, so no forecast counts twice.
     */
    @Suppress("UNUSED_PARAMETER")
    fun openMeteoModelsFor(region: RegionTag, lat: Double, lon: Double): List<ModelId> =
        ModelId.entries.filter { it.openMeteoNames.isNotEmpty() && !it.isBenchmarkOnly }

    fun supportsBrightSky(region: RegionTag): Boolean =
        region == RegionTag.DE_NORTH || region == RegionTag.DE_SOUTH

    fun isItaly(region: RegionTag): Boolean =
        region == RegionTag.IT_NORTH || region == RegionTag.IT_CENTRAL || region == RegionTag.IT_SOUTH

    fun defaultTimezoneForCountry(countryCode: String): String = when (countryCode.uppercase()) {
        "IT", "SM", "VA" -> "Europe/Rome"
        "DE" -> "Europe/Berlin"
        "AT" -> "Europe/Vienna"
        "CH", "LI" -> "Europe/Zurich"
        "FR", "MC" -> "Europe/Paris"
        "ES", "AD" -> "Europe/Madrid"
        "PT" -> "Europe/Lisbon"
        "GB", "IE" -> "Europe/London"
        "NL" -> "Europe/Amsterdam"
        "BE", "LU" -> "Europe/Brussels"
        "DK" -> "Europe/Copenhagen"
        "NO" -> "Europe/Oslo"
        "SE" -> "Europe/Stockholm"
        "PL" -> "Europe/Warsaw"
        "CZ" -> "Europe/Prague"
        "SK" -> "Europe/Bratislava"
        "HU" -> "Europe/Budapest"
        "SI" -> "Europe/Ljubljana"
        "HR" -> "Europe/Zagreb"
        "GR", "CY" -> "Europe/Athens"
        "FI" -> "Europe/Helsinki"
        "RO" -> "Europe/Bucharest"
        "BG" -> "Europe/Sofia"
        else -> "Europe/Berlin"
    }

    // Hand-written prior weights were removed in the accuracy port (Dec 2026): weights now come from the shipped error
    // statistics of 60 stations (domain/engine/Statistics), which beat them on held-out stations (ReplayTest).
}
