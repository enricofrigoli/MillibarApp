package com.millibar.app.replay.legacy

import com.millibar.app.domain.model.ModelId
import com.millibar.app.domain.model.RegionTag
import com.millibar.app.domain.model.WeatherVariable

/**
 * Resolves European sub-regions and assigns independent model rosters +
 * meteorological prior weights tailored to Germany, Italy, and the rest of Europe.
 */
object LegacyRegionResolver {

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
     * Returns genuinely distinct models covering the requested sub-region
     * so we avoid hidden double-counting of ECMWF or ICON.
     */
    fun openMeteoModelsFor(region: RegionTag, lat: Double, lon: Double): List<ModelId> {
        val models = mutableListOf<ModelId>()
        when (region) {
            RegionTag.DE_NORTH -> {
                models += listOf(
                    ModelId.ICON_D2,
                    ModelId.AROME,
                    ModelId.HARMONIE_KNMI,
                    ModelId.ECMWF_IFS,
                    ModelId.ECMWF_AIFS,
                    ModelId.ICON_EU,
                )
            }
            RegionTag.DE_SOUTH -> {
                models += listOf(
                    ModelId.ICON_D2,
                    ModelId.AROME,
                    ModelId.C_LAEF,
                    ModelId.ICON_CH1,
                    ModelId.ICON_CH2,
                    ModelId.ECMWF_IFS,
                    ModelId.ECMWF_AIFS,
                    ModelId.ICON_EU,
                )
            }
            RegionTag.IT_NORTH -> {
                models += listOf(
                    ModelId.ICON_2I,
                    ModelId.AROME,
                    ModelId.ICON_CH1,
                    ModelId.ICON_CH2,
                    ModelId.C_LAEF,
                    ModelId.ICON_D2,
                    ModelId.ECMWF_IFS,
                    ModelId.ECMWF_AIFS,
                    ModelId.ICON_EU,
                )
            }
            RegionTag.IT_CENTRAL -> {
                models += ModelId.ICON_2I
                // Météo-France AROME HD domain ends near ~12.6°E & ~39.5°N (covers Tyrrhenian/Rome, excludes Adriatic)
                if (lon <= 12.6 && lat >= 39.5) {
                    models += ModelId.AROME
                }
                models += listOf(
                    ModelId.ECMWF_IFS,
                    ModelId.ECMWF_AIFS,
                    ModelId.ICON_EU,
                    ModelId.GFS,
                )
            }
            RegionTag.IT_SOUTH -> {
                models += ModelId.ICON_2I
                if (lon <= 12.6 && lat >= 39.5) {
                    models += ModelId.AROME
                }
                models += listOf(
                    ModelId.ECMWF_IFS,
                    ModelId.ECMWF_AIFS,
                    ModelId.ICON_EU,
                    ModelId.GFS,
                )
            }
            RegionTag.EU_OTHER -> {
                if (lat in 43.0..53.5 && lon in -5.0..12.6) {
                    models += ModelId.AROME
                }
                if (lat in 45.0..54.5 && lon in 4.0..16.5) {
                    models += ModelId.ICON_D2
                }
                if (lat in 45.2..48.5 && lon in 5.5..11.5) {
                    models += listOf(ModelId.ICON_CH1, ModelId.ICON_CH2)
                }
                if (lat in 45.8..49.2 && lon in 9.0..17.5) {
                    models += ModelId.C_LAEF
                }
                models += listOf(
                    ModelId.ECMWF_IFS,
                    ModelId.ECMWF_AIFS,
                    ModelId.ICON_EU,
                    ModelId.GFS,
                )
            }
        }
        return models.distinct()
    }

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

    /**
     * Meteorological prior weights by region, variable, and forecast horizon (hours ahead).
     * Weights are automatically normalized across whichever models actually return valid data.
     */
    fun priorWeight(
        region: RegionTag,
        modelId: ModelId,
        variable: WeatherVariable,
        leadHours: Int,
        isExtremeTempOrGale: Boolean = false,
    ): Double {
        if (modelId.isBenchmarkOnly) return 0.0
        if (variable == WeatherVariable.WIND_GUSTS && !modelId.supportsNativeGusts) {
            return 0.0
        }

        // Short-range (0..48h) vs Medium-range (48..168h) vs Extended (>168h)
        val base = when {
            leadHours <= 48 -> shortRangePrior(region, modelId, variable)
            leadHours <= 168 -> mediumRangePrior(region, modelId, variable)
            else -> extendedRangePrior(modelId, variable)
        }

        // Down-weight AI / GFS during extreme temperature or gale-force events (2026 verification)
        if (isExtremeTempOrGale && (modelId == ModelId.ECMWF_AIFS || modelId == ModelId.GFS)) {
            return base * 0.25
        }
        return base
    }

    private fun shortRangePrior(
        region: RegionTag,
        modelId: ModelId,
        variable: WeatherVariable,
    ): Double {
        // Variable-specific boosts from 2025-2026 European verification studies
        return when (variable) {
            WeatherVariable.DEW_POINT, WeatherVariable.SOLAR_RADIATION -> when (modelId) {
                ModelId.ECMWF_AIFS -> 0.30
                ModelId.ICON_D2, ModelId.ICON_2I -> 0.28
                ModelId.DWD_MOSMIX -> if (region == RegionTag.DE_NORTH || region == RegionTag.DE_SOUTH) 0.25 else 0.0
                ModelId.AROME -> 0.20
                ModelId.ICON_CH1, ModelId.ICON_CH2, ModelId.C_LAEF, ModelId.HARMONIE_KNMI -> 0.16
                ModelId.ECMWF_IFS -> 0.18
                ModelId.ICON_EU -> 0.10
                ModelId.GFS -> 0.05
                ModelId.GOOGLE_WEATHER -> 0.0
                else -> 0.05
            }

            WeatherVariable.FREEZING_LEVEL -> when (modelId) {
                // Only models publishing native freezing_level_height on Open-Meteo receive priors
                ModelId.ICON_CH1 -> 0.36
                ModelId.ICON_CH2 -> 0.34
                ModelId.ICON_D2, ModelId.ICON_2I -> 0.32
                ModelId.HARMONIE_KNMI -> 0.22
                ModelId.ICON_EU -> 0.14
                ModelId.GFS -> 0.10
                else -> 0.0
            }

            WeatherVariable.WIND_SPEED, WeatherVariable.WIND_GUSTS -> when (region) {
                RegionTag.DE_NORTH, RegionTag.DE_SOUTH -> when (modelId) {
                    ModelId.ICON_D2 -> 0.38
                    ModelId.DWD_MOSMIX -> 0.34
                    ModelId.AROME -> 0.22
                    ModelId.HARMONIE_KNMI, ModelId.C_LAEF, ModelId.ICON_CH1 -> 0.22
                    ModelId.ICON_CH2 -> 0.20
                    ModelId.ECMWF_IFS -> 0.12
                    ModelId.ICON_EU -> 0.08
                    ModelId.ECMWF_AIFS -> if (variable == WeatherVariable.WIND_GUSTS) 0.0 else 0.06
                    else -> 0.04
                }
                RegionTag.IT_NORTH -> when (modelId) {
                    ModelId.ICON_2I -> 0.30
                    ModelId.AROME -> 0.28
                    ModelId.C_LAEF -> 0.26
                    ModelId.ICON_CH1 -> 0.24
                    ModelId.ICON_CH2 -> 0.22
                    ModelId.ICON_D2 -> 0.16
                    ModelId.ECMWF_IFS -> 0.12
                    else -> 0.05
                }
                RegionTag.IT_CENTRAL, RegionTag.IT_SOUTH -> when (modelId) {
                    ModelId.ICON_2I -> 0.48
                    ModelId.AROME -> 0.32
                    ModelId.ECMWF_IFS -> 0.20
                    ModelId.ICON_EU -> 0.12
                    else -> 0.05
                }
                RegionTag.EU_OTHER -> when (modelId) {
                    ModelId.AROME, ModelId.ICON_D2, ModelId.C_LAEF -> 0.35
                    ModelId.ICON_CH1, ModelId.ICON_CH2 -> 0.32
                    ModelId.ECMWF_IFS -> 0.30
                    ModelId.ICON_EU -> 0.20
                    else -> 0.10
                }
            }

            WeatherVariable.PRECIPITATION -> when (region) {
                RegionTag.DE_NORTH, RegionTag.DE_SOUTH -> when (modelId) {
                    ModelId.ICON_D2 -> 0.36
                    ModelId.AROME -> 0.28
                    ModelId.C_LAEF, ModelId.ICON_CH1, ModelId.HARMONIE_KNMI -> 0.24
                    ModelId.ICON_CH2 -> 0.22
                    ModelId.DWD_MOSMIX -> 0.18
                    ModelId.ECMWF_IFS -> 0.14
                    ModelId.ICON_EU -> 0.10
                    ModelId.ECMWF_AIFS -> 0.04 // 6h coarse steps unsuitable for hourly rain timing
                    else -> 0.04
                }
                RegionTag.IT_NORTH -> when (modelId) {
                    // Balanced across independent cores to counter ICON-2I SW-flow overestimation in NW Italy
                    ModelId.ICON_2I -> 0.28
                    ModelId.AROME -> 0.28
                    ModelId.ICON_CH1 -> 0.24
                    ModelId.C_LAEF -> 0.24
                    ModelId.ICON_CH2 -> 0.22
                    ModelId.ICON_D2 -> 0.16
                    ModelId.ECMWF_IFS -> 0.12
                    ModelId.ECMWF_AIFS -> 0.04
                    else -> 0.06
                }
                RegionTag.IT_CENTRAL, RegionTag.IT_SOUTH -> when (modelId) {
                    ModelId.ICON_2I -> 0.45
                    ModelId.AROME -> 0.35
                    ModelId.ECMWF_IFS -> 0.22
                    ModelId.ICON_EU -> 0.14
                    ModelId.ECMWF_AIFS -> 0.05
                    else -> 0.05
                }
                RegionTag.EU_OTHER -> when (modelId) {
                    ModelId.AROME, ModelId.ICON_D2, ModelId.C_LAEF -> 0.35
                    ModelId.ICON_CH1, ModelId.ICON_CH2 -> 0.32
                    ModelId.ECMWF_IFS -> 0.28
                    ModelId.ICON_EU -> 0.20
                    else -> 0.08
                }
            }

            // Temperature & Cloud Cover (0..48h)
            else -> when (region) {
                RegionTag.DE_NORTH -> when (modelId) {
                    ModelId.DWD_MOSMIX -> 0.34
                    ModelId.ICON_D2 -> 0.30
                    ModelId.AROME -> 0.18
                    ModelId.HARMONIE_KNMI -> 0.16
                    ModelId.ECMWF_AIFS -> 0.14
                    ModelId.ECMWF_IFS -> 0.14
                    ModelId.ICON_EU -> 0.08
                    else -> 0.04
                }
                RegionTag.DE_SOUTH -> when (modelId) {
                    ModelId.DWD_MOSMIX -> 0.30
                    ModelId.ICON_D2 -> 0.26
                    ModelId.C_LAEF -> 0.20
                    ModelId.ICON_CH1 -> 0.20
                    ModelId.ICON_CH2 -> 0.18
                    ModelId.AROME -> 0.16
                    ModelId.ECMWF_AIFS -> 0.12
                    ModelId.ECMWF_IFS -> 0.12
                    else -> 0.06
                }
                RegionTag.IT_NORTH -> when (modelId) {
                    ModelId.ICON_2I -> 0.28
                    ModelId.ICON_CH1 -> 0.22
                    ModelId.C_LAEF -> 0.22
                    ModelId.AROME -> 0.22
                    ModelId.ICON_CH2 -> 0.20
                    ModelId.ICON_D2 -> 0.14
                    ModelId.ECMWF_AIFS -> 0.12
                    ModelId.ECMWF_IFS -> 0.14
                    else -> 0.06
                }
                RegionTag.IT_CENTRAL, RegionTag.IT_SOUTH -> when (modelId) {
                    ModelId.ICON_2I -> 0.44
                    ModelId.AROME -> 0.30
                    ModelId.ECMWF_IFS -> 0.20
                    ModelId.ECMWF_AIFS -> 0.18
                    ModelId.ICON_EU -> 0.12
                    ModelId.GFS -> 0.05
                    else -> 0.05
                }
                RegionTag.EU_OTHER -> when (modelId) {
                    ModelId.AROME, ModelId.ICON_D2, ModelId.C_LAEF -> 0.30
                    ModelId.ICON_CH1, ModelId.ICON_CH2 -> 0.28
                    ModelId.ECMWF_IFS -> 0.28
                    ModelId.ECMWF_AIFS -> 0.24
                    ModelId.ICON_EU -> 0.18
                    else -> 0.08
                }
            }
        }
    }

    private fun mediumRangePrior(
        region: RegionTag,
        modelId: ModelId,
        variable: WeatherVariable,
    ): Double {
        if (variable == WeatherVariable.FREEZING_LEVEL) {
            return when (modelId) {
                ModelId.ICON_CH2 -> 0.42
                ModelId.ICON_2I, ModelId.ICON_D2 -> 0.32
                ModelId.ICON_EU -> 0.26
                ModelId.HARMONIE_KNMI -> 0.20
                ModelId.GFS -> 0.16
                else -> 0.0
            }
        }
        return when (modelId) {
            ModelId.ECMWF_AIFS -> when (variable) {
                WeatherVariable.TEMPERATURE, WeatherVariable.DEW_POINT, WeatherVariable.SOLAR_RADIATION -> 0.38
                WeatherVariable.WIND_GUSTS -> 0.0
                else -> 0.22
            }
            ModelId.ECMWF_IFS -> 0.34
            ModelId.DWD_MOSMIX -> if (region == RegionTag.DE_NORTH || region == RegionTag.DE_SOUTH) 0.28 else 0.0
            ModelId.ICON_CH2 -> 0.26 // 2.1 km Alpine physics up to 120h
            ModelId.ICON_2I -> 0.24 // Covers up to 72h in Italy
            ModelId.ICON_EU -> 0.20
            ModelId.C_LAEF, ModelId.HARMONIE_KNMI -> 0.18 // Up to 60h
            ModelId.GFS -> 0.09
            else -> 0.05
        }
    }

    private fun extendedRangePrior(modelId: ModelId, variable: WeatherVariable): Double {
        if (variable == WeatherVariable.FREEZING_LEVEL) {
            return when (modelId) {
                ModelId.ICON_EU -> 0.55
                ModelId.GFS -> 0.45
                else -> 0.0
            }
        }
        return when (modelId) {
            ModelId.ECMWF_IFS -> 0.45
            ModelId.ECMWF_AIFS -> if (variable == WeatherVariable.WIND_GUSTS) 0.0 else 0.35
            ModelId.DWD_MOSMIX -> 0.22
            ModelId.GFS -> 0.12
            else -> 0.05
        }
    }
}
