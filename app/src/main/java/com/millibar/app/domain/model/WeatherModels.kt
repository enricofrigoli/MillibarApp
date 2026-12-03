package com.millibar.app.domain.model

import androidx.compose.runtime.Immutable
import com.millibar.app.domain.i18n.tr
import kotlinx.serialization.Serializable

object StationConstants {
    /** Hard maximum radius (km) for displaying or anchoring to any live weather or AQ station. */
    const val MAX_STATION_DISTANCE_KM: Double = 40.0

    /**
     * A station stands for the place's own temperature (the past-24h chart, the Forecast tab's station line) only within
     * these. Replay on the dev app's 47 Lombardy and Black Forest stations (Jul-Nov 2026), each in turn as the place,
     * station height-corrected against the model at the place: hourly error 1.26°C with any station within 40 km, 1.21°C
     * with 20 km and 200 m, 1.20°C with 20 km and 250 m (Black Forest 1.79 -> 1.49, Lombardy plain 0.96 both, Lombardy
     * valleys 1.21 -> 1.24), 1.22°C with 300 m; the dev app's 10 km and 100 m gave 1.33°C. 250 m keeps Bienno (472 m) for
     * the Val Camonica floor: standing for Darfo (215 m, 11 km) it was 0.75°C off against the models' 1.65°C, day and night.
     */
    const val OWN_STATION_MAX_KM: Double = 20.0
    const val OWN_STATION_MAX_HEIGHT_DIFF_M: Double = 250.0

    fun standsForPlace(distanceKm: Double?, stationElevationM: Double?, placeElevationM: Double): Boolean =
        distanceKm != null && distanceKm <= OWN_STATION_MAX_KM &&
            stationElevationM != null && kotlin.math.abs(stationElevationM - placeElevationM) <= OWN_STATION_MAX_HEIGHT_DIFF_M
}

@Serializable
enum class ModelId(
    val displayName: String,
    val shortName: String,
    /**
     * Open-Meteo names of this one forecast, best first: a later name only fills hours or variables the first lacks.
     * Never a mixture (`best_match`, `*_seamless`, the old `icon_d2`, which is D2-RUC for 27 h and then D2).
     * Names that carry the same run on another grid count as ONE forecast (dev app Phase 0, 3a; checked live 2 Dec 2026).
     */
    val openMeteoNames: List<String>,
    val resolutionKm: Double,
    val maxHorizonHours: Int,
    val colorHex: Long,
    val isRegionalHighRes: Boolean = false,
    val isAiModel: Boolean = false,
    val isMosBlend: Boolean = false,
    val isBenchmarkOnly: Boolean = false,
    val supportsNativeGusts: Boolean = true,
    val supportsMinutely15: Boolean = false,
    /** The dev app's forecast id in the shipped statistics (statistics.json). Null: no figures, so no weight until learned on the device. */
    val statsId: String? = null,
    /** Name for Open-Meteo's minutely_15 request, where it differs from the hourly one. */
    val minutely15Name: String? = null,
) {
    ICON_D2(
        displayName = "DWD ICON-D2",
        shortName = "ICON-D2",
        openMeteoNames = listOf("dwd_icon_d2_native"),
        resolutionKm = 2.2,
        maxHorizonHours = 48,
        colorHex = 0xFF38BDF8,
        isRegionalHighRes = true,
        supportsMinutely15 = true,
        statsId = "icon-d2",
        minutely15Name = "icon_d2",
    ),
    ICON_2I(
        displayName = "ItaliaMeteo ICON-2I",
        shortName = "ICON-2I",
        openMeteoNames = listOf("italia_meteo_arpae_icon_2i"),
        resolutionKm = 2.2,
        maxHorizonHours = 72,
        colorHex = 0xFF22C55E,
        isRegionalHighRes = true,
        supportsMinutely15 = true,
        statsId = "icon-2i",
    ),
    AROME(
        displayName = "Météo-France AROME",
        shortName = "AROME",
        openMeteoNames = listOf("meteofrance_arome_france_hd", "meteofrance_arome_france"),
        resolutionKm = 1.5,
        maxHorizonHours = 42,
        colorHex = 0xFFF59E0B,
        isRegionalHighRes = true,
        supportsMinutely15 = true,
        statsId = "arome",
        minutely15Name = "meteofrance_arome_france_hd",
    ),
    ICON_CH1(
        displayName = "MeteoSwiss ICON-CH1",
        shortName = "ICON-CH1",
        openMeteoNames = listOf("meteoswiss_icon_ch1"),
        resolutionKm = 1.0,
        maxHorizonHours = 33,
        colorHex = 0xFFEF4444,
        isRegionalHighRes = true,
        supportsMinutely15 = true,
        statsId = "icon-ch2",
    ),
    ICON_CH2(
        displayName = "MeteoSwiss ICON-CH2",
        shortName = "ICON-CH2",
        openMeteoNames = listOf("meteoswiss_icon_ch2"),
        resolutionKm = 2.1,
        maxHorizonHours = 120,
        colorHex = 0xFFF43F5E,
        isRegionalHighRes = true,
        statsId = "icon-ch2",
    ),
    C_LAEF(
        displayName = "GeoSphere C-LAEF",
        shortName = "C-LAEF",
        openMeteoNames = listOf("geosphere_claef_austria"),
        resolutionKm = 1.0,
        maxHorizonHours = 60,
        colorHex = 0xFFEC4899,
        isRegionalHighRes = true,
    ),
    HARMONIE_KNMI(
        displayName = "KNMI HARMONIE",
        shortName = "HARMONIE",
        openMeteoNames = listOf("knmi_harmonie_arome_europe", "dmi_harmonie_arome_europe"),
        resolutionKm = 2.0,
        maxHorizonHours = 60,
        colorHex = 0xFF14B8A6,
        isRegionalHighRes = true,
        statsId = "harmonie",
    ),
    DWD_MOSMIX(
        displayName = "DWD MOSMIX",
        shortName = "MOSMIX",
        openMeteoNames = emptyList(),
        resolutionKm = 2.0,
        maxHorizonHours = 240,
        colorHex = 0xFFA855F7,
        isRegionalHighRes = true,
        isMosBlend = true,
    ),
    ECMWF_IFS(
        displayName = "ECMWF IFS",
        shortName = "IFS",
        openMeteoNames = listOf("ecmwf_ifs"),
        resolutionKm = 9.0,
        maxHorizonHours = 240,
        colorHex = 0xFF6366F1,
        statsId = "ifs",
    ),
    ECMWF_AIFS(
        displayName = "ECMWF AIFS (AI)",
        shortName = "AIFS",
        openMeteoNames = listOf("ecmwf_aifs025_single"),
        resolutionKm = 28.0,
        maxHorizonHours = 240,
        colorHex = 0xFFF97316,
        isAiModel = true,
        supportsNativeGusts = false,
        statsId = "aifs",
    ),
    ICON_EU(
        displayName = "DWD ICON-EU",
        shortName = "ICON-EU",
        openMeteoNames = listOf("dwd_icon_eu_native", "dwd_icon_global_native"),
        resolutionKm = 7.0,
        maxHorizonHours = 180,
        colorHex = 0xFF0EA5E9,
        statsId = "icon",
    ),
    GFS(
        displayName = "NOAA GFS",
        shortName = "GFS",
        openMeteoNames = listOf("gfs_global"),
        resolutionKm = 13.0,
        maxHorizonHours = 240,
        colorHex = 0xFF94A3B8,
        statsId = "gfs",
    ),
    ARPEGE(
        displayName = "Météo-France ARPEGE",
        shortName = "ARPEGE",
        openMeteoNames = listOf("arpege_europe"),
        resolutionKm = 11.0,
        maxHorizonHours = 102,
        colorHex = 0xFFEAB308,
        statsId = "arpege",
    ),
    UKMO(
        displayName = "UK Met Office Global",
        shortName = "UKMO",
        openMeteoNames = listOf("ukmo_global_deterministic_10km"),
        resolutionKm = 10.0,
        maxHorizonHours = 168,
        colorHex = 0xFF8B5CF6,
        statsId = "ukmo",
    ),
    GEM(
        displayName = "Canada GEM Global",
        shortName = "GEM",
        openMeteoNames = listOf("gem_global"),
        resolutionKm = 15.0,
        maxHorizonHours = 240,
        colorHex = 0xFF84CC16,
        statsId = "gem",
    ),
    GOOGLE_WEATHER(
        displayName = "Google Weather (Benchmark)",
        shortName = "Google",
        openMeteoNames = emptyList(),
        resolutionKm = 2.0,
        maxHorizonHours = 240,
        colorHex = 0xFF10B981,
        isAiModel = true,
        isBenchmarkOnly = true,
    );

    /** First Open-Meteo name, or null for models that do not come from Open-Meteo. */
    val openMeteoParam: String? get() = openMeteoNames.firstOrNull()

    /** Name for the minutely_15 request. */
    val minutely15Param: String? get() = minutely15Name ?: openMeteoParam
}

@Serializable
enum class RegionTag {
    DE_NORTH,
    DE_SOUTH,
    IT_NORTH,
    IT_CENTRAL,
    IT_SOUTH,
    EU_OTHER;

    val label: String
        get() = when (this) {
            DE_NORTH -> tr("Northern / Western Germany", "Nord- / Westdeutschland", "Germania settentrionale / occidentale")
            DE_SOUTH -> tr("Southern Germany / Alps", "Süddeutschland / Alpen", "Germania meridionale / Alpi")
            IT_NORTH -> tr("Northern Italy / Alps & Po Valley", "Norditalien / Alpen & Po-Ebene", "Nord Italia / Alpi e Pianura Padana")
            IT_CENTRAL -> tr("Central & Western Italy", "Mittel- & Westitalien", "Centro e Ovest Italia")
            IT_SOUTH -> tr("Southern & Eastern Italy", "Süd- & Ostitalien", "Sud e Est Italia")
            EU_OTHER -> tr("Europe", "Europa", "Europa")
        }
}

@Serializable
enum class GroundTruthSourceType {
    AUTO_DEFAULT,
    OPEN_METEO_ANALYSIS,
    DWD_SYNOP,
    ARPA_LOMBARDIA,
    ARPA_ALTO_ADIGE,
    ARPA_TRENTINO,
    ARPA_METEO3R,
    ARPA_VENETO;

    val label: String
        get() = when (this) {
            AUTO_DEFAULT -> tr(
                "Automatic (DWD SYNOP in DE, Open-Meteo in IT/EU)",
                "Automatisch (DWD SYNOP in DE, Open-Meteo in IT/EU)",
                "Automatico (DWD SYNOP in DE, Open-Meteo in IT/UE)",
            )
            OPEN_METEO_ANALYSIS -> tr(
                "Open-Meteo High-Res Analysis",
                "Open-Meteo Hochauflösende Analyse",
                "Analisi ad alta risoluzione Open-Meteo",
            )
            DWD_SYNOP -> tr(
                "DWD SYNOP Station (Bright Sky)",
                "DWD-SYNOP-Station (Bright Sky)",
                "Stazione DWD SYNOP (Bright Sky)",
            )
            ARPA_LOMBARDIA -> tr("ARPA Lombardia Station", "Station ARPA Lombardia", "Stazione ARPA Lombardia")
            ARPA_ALTO_ADIGE -> tr("Meteo Alto Adige / Bolzano Station", "Station Südtirol / Bozen", "Stazione Meteo Alto Adige / Bolzano")
            ARPA_TRENTINO -> tr("MeteoTrentino Station", "Station MeteoTrentino", "Stazione MeteoTrentino")
            ARPA_METEO3R -> tr("Meteo 3R (Piemonte / Liguria / VdA)", "Meteo 3R (Piemont / Ligurien / Aosta)", "Meteo 3R (Piemonte / Liguria / VdA)")
            ARPA_VENETO -> tr("ARPAV Veneto Station", "Station ARPAV Venetien", "Stazione ARPAV Veneto")
        }
}

@Serializable
enum class WeatherVariable(val unit: String) {
    TEMPERATURE("°C"),
    PRECIPITATION("mm"),
    WIND_SPEED("km/h"),
    WIND_GUSTS("km/h"),
    DEW_POINT("°C"),
    CLOUD_COVER("%"),
    SOLAR_RADIATION("W/m²"),
    FREEZING_LEVEL("m");

    val label: String
        get() = when (this) {
            TEMPERATURE -> tr("Temp", "Temp.", "Temp.")
            PRECIPITATION -> tr("Precip", "Niederschl.", "Precip.")
            WIND_SPEED -> tr("Wind", "Wind", "Vento")
            WIND_GUSTS -> tr("Gusts", "Böen", "Raffiche")
            DEW_POINT -> tr("Dew Pt", "Taupunkt", "Rugiada")
            CLOUD_COVER -> tr("Clouds", "Wolken", "Nuvole")
            SOLAR_RADIATION -> tr("Solar", "Strahlung", "Solare")
            FREEZING_LEVEL -> tr("0°C Lvl", "0°C-Grenze", "Zero term.")
        }
}

@Serializable
enum class WeatherCondition {
    CLEAR_DAY,
    CLEAR_NIGHT,
    PARTLY_CLOUDY_DAY,
    PARTLY_CLOUDY_NIGHT,
    OVERCAST,
    FOG,
    DRIZZLE,
    RAIN,
    HEAVY_RAIN,
    SLEET,
    SNOW,
    THUNDERSTORM;

    val label: String
        get() = when (this) {
            CLEAR_DAY -> tr("Clear", "Klar", "Sereno")
            CLEAR_NIGHT -> tr("Clear", "Klar", "Sereno")
            PARTLY_CLOUDY_DAY -> tr("Partly Cloudy", "Heiter bis wolkig", "Poco nuvoloso")
            PARTLY_CLOUDY_NIGHT -> tr("Partly Cloudy", "Teils bewölkt", "Poco nuvoloso")
            OVERCAST -> tr("Overcast", "Bedeckt", "Coperto")
            FOG -> tr("Fog / Low Stratus", "Nebel / Hochnebel", "Nebbia / Nubi basse")
            DRIZZLE -> tr("Light Rain", "Nieselregen", "Pioviggine")
            RAIN -> tr("Rain", "Regen", "Pioggia")
            HEAVY_RAIN -> tr("Heavy Rain", "Starkregen", "Pioggia forte")
            SLEET -> tr("Sleet / Mixed", "Schneeregen", "Pioggia mista a neve")
            SNOW -> tr("Snow", "Schnee", "Neve")
            THUNDERSTORM -> tr("Thunderstorm", "Gewitter", "Temporale")
        }
}

@Serializable
enum class LiveStationKind(val isOfficialReference: Boolean) {
    DWD_SYNOP(true),
    ITALIAN_ARPA(true),
    METEOSWISS(true),
    GEOSPHERE_AT(true),
    AIRPORT_METAR(true),
    CITIZEN_CLUSTER(false);

    val badge: String
        get() = when (this) {
            DWD_SYNOP -> "DWD SYNOP"
            ITALIAN_ARPA -> tr("ARPA Station", "ARPA-Station", "Stazione ARPA")
            METEOSWISS -> "MeteoSwiss"
            GEOSPHERE_AT -> "GeoSphere AT"
            AIRPORT_METAR -> tr("Airport METAR", "Flughafen-METAR", "METAR Aeroporto")
            CITIZEN_CLUSTER -> tr("Street Sensors", "Straßensensoren", "Sensori stradali")
        }
}

@Immutable
@Serializable
data class ArpaStationInfo(
    val network: GroundTruthSourceType,
    val stationId: String,
    val name: String,
    val province: String = "",
    val lat: Double,
    val lon: Double,
    val elevationM: Double,
    val distanceKm: Double = 0.0,
    val tempSensorId: String? = null,
    val precipSensorId: String? = null,
    val windSensorId: String? = null,
    val humiditySensorId: String? = null,
    val snowSensorId: String? = null,
)

@Immutable
@Serializable
data class SavedLocation(
    val id: Long = 0,
    val name: String,
    val adminRegion: String = "",
    val countryCode: String,
    val lat: Double,
    val lon: Double,
    val elevationM: Double,
    val regionTag: RegionTag,
    val groundTruthType: GroundTruthSourceType = GroundTruthSourceType.AUTO_DEFAULT,
    val arpaStation: ArpaStationInfo? = null,
    val isPrimary: Boolean = false,
)

@Immutable
@Serializable
data class RawHourlyPoint(
    val epochHour: Long,
    val temperature2m: Double? = null,
    val dewPoint2m: Double? = null,
    val relativeHumidity2m: Double? = null,
    val precipitationMm: Double? = null,
    val precipitationProbPct: Double? = null,
    val snowfallCm: Double? = null,
    val snowDepthCm: Double? = null,
    val windSpeed10mKmh: Double? = null,
    val windDirection10mDeg: Double? = null,
    val windGusts10mKmh: Double? = null,
    val cloudCoverPct: Double? = null,
    val solarRadiationWm2: Double? = null,
    val freezingLevelM: Double? = null,
    val pressureMslHpa: Double? = null,
    val capeJKg: Double? = null,
    /** Seconds of sunshine in the hour that ends at [epochHour]. */
    val sunshineSec: Double? = null,
    val isDay: Boolean = true,
)

@Immutable
@Serializable
data class RawModelForecast(
    val modelId: ModelId,
    val fetchedAtEpochSec: Long,
    val stationElevationM: Double? = null,
    val timezoneId: String? = null,
    val points: List<RawHourlyPoint>,
)

@Immutable
@Serializable
data class EnsembleSpreadPoint(
    val epochHour: Long,
    val tempP10: Double? = null,
    val tempP90: Double? = null,
    val precipProbPct: Double? = null,
    val precipP90Mm: Double? = null,
)

@Immutable
@Serializable
data class CurrentObservation(
    val sourceLabel: String,
    val stationName: String,
    val stationDistanceKm: Double?,
    val stationElevationM: Double?,
    val observedAtEpochSec: Long,
    val temperatureC: Double,
    val dewPointC: Double? = null,
    val relativeHumidityPct: Double? = null,
    val windSpeedKmh: Double? = null,
    val windDirectionDeg: Double? = null,
    val windGustKmh: Double? = null,
    val pressureMslHpa: Double? = null,
    val cloudCoverPct: Double? = null,
    val visibilityM: Double? = null,
)

@Immutable
@Serializable
data class RadarNowcastPoint(
    val epochSec: Long,
    val precipMm5Min: Double,
)

@Immutable
@Serializable
data class RawMinutely15Point(
    val epochSec: Long,
    val tempC: Double? = null,
    val precipMm15m: Double? = null,
    val snowfallCm15m: Double? = null,
    val windSpeedKmh: Double? = null,
    val windGustKmh: Double? = null,
    val solarWm2: Double? = null,
)

@Immutable
@Serializable
data class RawMinutely15ModelSeries(
    val modelId: ModelId,
    val points: List<RawMinutely15Point>,
)

@Immutable
@Serializable
data class HyperShortNowcastPoint(
    val epochSec: Long,
    val precipRateMmH: Double,
    val precipRateMaxMmH: Double,
    val tempC: Double,
    val windGustKmh: Double,
    val isSnow: Boolean,
    val isRadarObserved: Boolean = false,
)

@Immutable
@Serializable
data class HyperShortNowcastSummary(
    val headline: String,
    val sourceLabel: String,
    val hasActivePrecip: Boolean,
    val maxRateMmH: Double,
    val total6hMm: Double,
    val maxGust6hKmh: Double,
    val points: List<HyperShortNowcastPoint>,
)

@Immutable
@Serializable
data class PreviousRunHourlyPoint(
    val epochHour: Long,
    val currentTempC: Double? = null,
    val prev24hTempC: Double? = null,
    val prev48hTempC: Double? = null,
    val currentPrecipMm: Double? = null,
    val prev24hPrecipMm: Double? = null,
    val prev48hPrecipMm: Double? = null,
    val currentWindKmh: Double? = null,
    val prev24hWindKmh: Double? = null,
)

@Immutable
@Serializable
data class RawPreviousRunsSeries(
    val fetchedAtEpochSec: Long,
    val sourceLabel: String,
    val points: List<PreviousRunHourlyPoint>,
)

@Serializable
enum class ForecastTrendDirection {
    WARMER,
    COOLER,
    WETTER,
    DRIER,
    STABLE;

    val label: String
        get() = when (this) {
            WARMER -> tr("Trending Warmer", "Trend wärmer", "Tendenza più calda")
            COOLER -> tr("Trending Cooler", "Trend kühler", "Tendenza più fresca")
            WETTER -> tr("Trending Wetter", "Trend nasser", "Tendenza più umida")
            DRIER -> tr("Trending Drier", "Trend trockener", "Tendenza più asciutta")
            STABLE -> tr("Run-to-Run Stable", "Laufstabil", "Stabile tra i run")
        }
}

@Immutable
@Serializable
data class ForecastTrendSummary(
    val headline: String,
    val detail: String,
    val sourceLabel: String,
    val direction: ForecastTrendDirection,
    val meanTempDelta24hC: Double,
    val maxAbsTempDelta24hC: Double,
    val totalPrecipDelta24hMm: Double,
    val points: List<PreviousRunHourlyPoint>,
)

@Immutable
@Serializable
data class MoonPhaseInfo(
    val phaseName: String,
    val illuminationPct: Int,
    val synodicAgeDays: Double,
    val isWaxing: Boolean,
)

@Immutable
@Serializable
data class AstronomySummary(
    val civilDawnEpochSec: Long?,
    val sunriseEpochSec: Long?,
    val solarNoonEpochSec: Long,
    val sunsetEpochSec: Long?,
    val civilDuskEpochSec: Long?,
    val goldenHourStartEpochSec: Long?,
    val daylightSeconds: Long,
    val daylightDeltaVsYesterdaySec: Long,
    val currentSunElevationDeg: Double,
    val currentSunAzimuthDeg: Double,
    val maxSunElevationDeg: Double,
    val sunArcProgress: Float,
    val isSunUp: Boolean,
    val moon: MoonPhaseInfo,
    val terrainSunriseEpochSec: Long? = null,
    val terrainSunsetEpochSec: Long? = null,
    val terrainDaylightSeconds: Long? = null,
    val maxBlockingPeakAngleDeg: Double = 0.0,
)

@Immutable
@Serializable
data class OfficialAqStationReading(
    val stationId: String,
    val stationName: String,
    val networkLabel: String, // e.g. "UBA Germany" or "ARPA Lombardia Official"
    val settingLabel: String = "", // e.g. "urban background", "traffic"
    val distanceKm: Double,
    val observedAtEpochSec: Long,
    val pm25: Double? = null,
    val pm10: Double? = null,
    val no2: Double? = null,
    val ozone: Double? = null,
    val so2: Double? = null,
    val coUgM3: Double? = null,
)

@Immutable
@Serializable
data class AvalancheBulletinSummary(
    val source: String,
    val regionName: String,
    val dangerLevel: Int, // 1..5 EAWS scale
    val dangerLabel: String,
    val elevationBand: String? = null,
    val primaryProblem: String? = null,
    val aspects: List<String> = emptyList(),
    val highlights: String = "",
)

@Immutable
@Serializable
data class RegionalWindRegime(
    val name: String,
    val deltaPressureHpa: Double,
    val gradientPairLabel: String,
    val active: Boolean,
    val severityLabel: String,
    val description: String,
)

@Immutable
@Serializable
data class TerrainHorizonProfile(
    val fetchedAtEpochSec: Long,
    val centerElevationM: Double,
    val horizonAnglesDeg: List<Double>, // 24 azimuth rays every 15° (0° = N, 90° = E, 180° = S, 270° = W)
)

@Immutable
@Serializable
data class RainbowNowcastPoint(
    val epochSec: Long,
    val precipRateMmH: Double,
    val precipType: String = "rain",
)

/** One step of Foreca's forecast: chance of rain, and the rate (15-minute steps, mm/h) or the hour's amount (mm). */
@Immutable
@Serializable
data class ForecaPoint(
    val epochSec: Long,
    val precipProbPct: Int? = null,
    val precipRateMmH: Double? = null,
    val precipMm: Double? = null,
)

/**
 * Foreca's forecast at the place, with the user's own key: every 15 minutes for 3 hours and hourly for 12 hours. Shown next to
 * Millibar's chance of rain in the Models tab as a benchmark; never blended into Millibar's forecast. Hourly steps are the hour
 * ending at [ForecaPoint.epochSec], as Millibar's own hours.
 */
@Immutable
@Serializable
data class ForecaBenchmark(
    val fetchedAtEpochSec: Long,
    val quarterHours: List<ForecaPoint> = emptyList(),
    val hours: List<ForecaPoint> = emptyList(),
)

@Immutable
@Serializable
data class RainbowNowcastSummary(
    val fetchedAtEpochSec: Long,
    val intensitySummary: String = "none",
    val headline: String,
    val maxRateMmH: Double,
    val total4hMm: Double,
    val firstWetMinutes: Int? = null,
    val points: List<RainbowNowcastPoint>,
)

@Immutable
@Serializable
data class GoogleBenchmarkSummary(
    val fetchedAtEpochSec: Long,
    val currentCondition: String? = null,
    val currentTempC: Double? = null,
    val currentDeltaVsMillibarC: Double? = null,
    val currentPrecipProbPct: Int? = null,
    val currentWindKmh: Double? = null,
    val currentGustKmh: Double? = null,
    val next24hMeanAbsTempDeltaC: Double? = null,
    val next24hPrecipSumMm: Double? = null,
    val millibar24hPrecipSumMm: Double? = null,
    val verifiedSampleCount: Int = 0,
    val verifiedEwmaBias: Double? = null,
    val verifiedEwmaMae: Double? = null,
    val hourlyPoints: List<RawHourlyPoint> = emptyList(),
)

@Immutable
data class ApiKeyTestResult(
    val success: Boolean,
    val statusCode: Int? = null,
    val message: String,
)

@Immutable
@Serializable
data class RawRegionalContext(
    val fetchedAtEpochSec: Long,
    val transAlpineDeltaPHpa: Double? = null, // Lugano - Munich MSLP
    val adriaticBoraDeltaPHpa: Double? = null, // Ljubljana - Venice MSLP
    val avalancheBulletin: AvalancheBulletinSummary? = null,
    val terrainHorizon: TerrainHorizonProfile? = null,
    val googleBenchmark: GoogleBenchmarkSummary? = null,
)

@Immutable
@Serializable
data class AlpineRegionalSummary(
    val showCard: Boolean,
    val elevationM: Double,
    val freshSnow24hCm: Double,
    val modelSnowDepthCm: Double,
    val observedStationSnowDepthCm: Double? = null,
    val observedSnowStationName: String? = null,
    val freezingLevelM: Double? = null,
    val snowLineWetBulbM: Double? = null,
    val ridgeWindPeakKmh: Double = 0.0,
    val regionalWinds: List<RegionalWindRegime> = emptyList(),
    val avalanche: AvalancheBulletinSummary? = null,
)

@Immutable
@Serializable
data class RadarFrame(
    val epochSec: Long,
    val path: String,
    val isNowcast: Boolean = false,
    val isRainbowAi: Boolean = false,
)

@Immutable
@Serializable
data class RadarMapMetadata(
    val host: String,
    val generatedEpochSec: Long,
    val frames: List<RadarFrame>,
)

@Immutable
@Serializable
data class WeatherAlert(
    val id: String,
    val event: String,
    val headline: String,
    val description: String,
    val severity: String,
    val onsetEpochSec: Long?,
    val expiresEpochSec: Long?,
    val source: String,
)

@Immutable
@Serializable
data class AirQualityHourlyPoint(
    val epochHour: Long,
    val europeanAqi: Int? = null,
    val uvIndex: Double? = null,
    val uvClearSky: Double? = null,
    val pm25: Double? = null,
    val pm10: Double? = null,
)

@Immutable
@Serializable
data class AirQualitySnapshot(
    val europeanAqi: Int?,
    val pm25: Double?,
    val pm10: Double?,
    val no2: Double? = null,
    val ozone: Double? = null,
    val so2: Double? = null,
    val co: Double? = null,
    val ammonia: Double? = null,
    val dust: Double? = null,
    val aerosolOpticalDepth: Double? = null,
    val uvIndex: Double?,
    val uvIndexClearSky: Double? = null,
    val birchPollen: Double? = null,
    val grassPollen: Double? = null,
    val olivePollen: Double? = null,
    val alderPollen: Double? = null,
    val mugwortPollen: Double? = null,
    val ragweedPollen: Double? = null,
    val hourlySeries: List<AirQualityHourlyPoint> = emptyList(),
)

@Immutable
@Serializable
data class LiveStationReading(
    val id: String,
    val name: String,
    val kind: LiveStationKind,
    val lat: Double,
    val lon: Double,
    val elevationM: Double?,
    val distanceKm: Double,
    val observedAtEpochSec: Long,
    val temperatureC: Double? = null,
    val dewPointC: Double? = null,
    val relativeHumidityPct: Double? = null,
    val windSpeedKmh: Double? = null,
    val windDirectionDeg: Double? = null,
    val windGustKmh: Double? = null,
    val pressureMslHpa: Double? = null,
    val snowDepthCm: Double? = null,
    val cloudCeilingM: Int? = null,
    val flightCategory: String? = null,
    val wxSummary: String? = null,
    val pm25: Double? = null,
    val pm10: Double? = null,
    val sensorCount: Int = 1,
    val humidityHighForPm: Boolean = false,
    /** The on-device checks' rating of this station's temperature (domain/trust). Null with [trustChecked]: not rated yet. */
    val trust: com.millibar.app.domain.trust.Rating? = null,
    /** Whether the station is one the checks look at (official, with a temperature). */
    val trustChecked: Boolean = false,
) {
    val suspect: Boolean get() = trust?.level == com.millibar.app.domain.trust.TrustLevel.SUSPECT
}

@Immutable
@Serializable
data class SatelliteRadiationPoint(
    val epochHour: Long,
    val shortwaveWm2: Double,
)

/** A station's past hours for the past-24h chart, before they are merged with the models. */
data class StationHistory(
    val label: String?,
    val heightM: Double?,
    val points: List<Past24hHourlyPoint>,
    val sources: Past24hSources? = null,
)

@Immutable
@Serializable
data class Past24hHourlyPoint(
    val epochHour: Long,
    val tempC: Double? = null,
    val precipMm: Double? = null,
    val relativeHumidityPct: Double? = null,
    val solarRadiationWm2: Double? = null,
    val windSpeedKmh: Double? = null,
    val windGustKmh: Double? = null,
)

/** One station's run of hours in the past-24h chart: from [fromEpochHour] until the next run. [via]: the service it came through, when not the usual one. */
@Immutable
@Serializable
data class Past24hSourceRun(
    val station: String,
    val distanceKm: Double,
    val fromEpochHour: Long,
    val heightM: Double? = null,
    val via: String? = null,
)

/**
 * Which stations gave the past-24h chart, named in its source line: [main] for temperature and the other values, [rain] when
 * rain came from other stations (DWD's rain-only stations) or at other hours.
 */
@Immutable
@Serializable
data class Past24hSources(
    val network: String,
    val main: List<Past24hSourceRun>,
    val rain: List<Past24hSourceRun> = emptyList(),
) {
    val stations: Set<String> get() = (main + rain).map { it.station }.toSet()

    /** Height of the station that gave the temperature at [epochHour]. */
    fun heightAt(epochHour: Long): Double? = main.lastOrNull { it.fromEpochHour <= epochHour }?.heightM ?: main.firstOrNull()?.heightM

    /** "DWD SYNOP · Mannheim (14.5 km); rain: Heidelberg-Kurpfalzhof (4.7 km)", "ARPA Lombardia · Darfo (3.1 km), from 09:00 via MeteoHub". */
    fun label(hour: (Long) -> String): String {
        fun runs(rs: List<Past24hSourceRun>) = rs.mapIndexed { i, r ->
            val who = if (i > 0 && rs[i - 1].station == r.station) {
                r.via?.let { tr("via $it", "über $it", "tramite $it") } ?: r.station
            } else {
                "${r.station} (${"%.1f".format(java.util.Locale.US, r.distanceKm)} km)" + (r.via?.let { tr(" via $it", " über $it", " tramite $it") } ?: "")
            }
            if (i == 0) who else tr("from ${hour(r.fromEpochHour)} $who", "ab ${hour(r.fromEpochHour)} $who", "dalle ${hour(r.fromEpochHour)} $who")
        }.joinToString(", ")
        val sameRain = rain.isEmpty() || rain.map { it.station to it.fromEpochHour } == main.map { it.station to it.fromEpochHour }
        return when {
            main.isEmpty() -> "$network · ${runs(rain)}"
            sameRain -> "$network · ${runs(main)}"
            else -> "$network · ${runs(main)}; ${tr("rain", "Regen", "pioggia")}: ${runs(rain)}"
        }
    }

    companion object {
        /** Runs from each hour's station (in hour order), merging neighbours from the same station and service. */
        fun runsOf(byHour: List<Pair<Long, Past24hSourceRun>>): List<Past24hSourceRun> {
            val out = ArrayList<Past24hSourceRun>()
            for ((h, r) in byHour.sortedBy { it.first }) {
                val last = out.lastOrNull()
                if (last != null && last.station == r.station && last.via == r.via) continue
                out += r.copy(fromEpochHour = h)
            }
            return out
        }
    }
}

@Immutable
@Serializable
data class Past24hHistorySummary(
    val sourceLabel: String,
    val isStationObserved: Boolean,
    val points: List<Past24hHourlyPoint>,
    /** The stations the chart came from (when it came from stations). */
    val stationNames: List<String> = emptyList(),
    val tempMinC: Double? = null,
    val tempMaxC: Double? = null,
    val rainTotal24hMm: Double = 0.0,
    val rainPeakMmH: Double = 0.0,
    val rhMinPct: Double? = null,
    val rhMaxPct: Double? = null,
    val solarPeakWm2: Double = 0.0,
    val solarEnergyKwhM2: Double = 0.0,
    val windMaxKmh: Double = 0.0,
    val gustMaxKmh: Double = 0.0,
)

@Immutable
@Serializable
data class RawLiveTelemetry(
    val fetchedAtEpochSec: Long,
    val stations: List<LiveStationReading> = emptyList(),
    val satelliteRadiation: List<SatelliteRadiationPoint> = emptyList(),
    val officialAqStation: OfficialAqStationReading? = null,
    val radarNowcast: List<RadarNowcastPoint> = emptyList(),
    val rainbowNowcast: List<RainbowNowcastPoint> = emptyList(),
    val rainbowIntensity: String? = null,
    val past24hPoints: List<Past24hHourlyPoint> = emptyList(),
    val past24hSourceLabel: String? = null,
    val past24hIsStationObserved: Boolean = false,
    /** Which stations gave which hours of the past-24h chart (its source line is built from it in the place's time zone). */
    val past24hSources: Past24hSources? = null,
    /** Latest temperature error of each trusted station around (measured against the models at its own spot). */
    val currentErrorSamples: List<CurrentErrorSample> = emptyList(),
    /** Italy: the Civil Protection radar's last hour at the place (display only, not used in any forecast). */
    val dpcRadar: DpcRadarSummary? = null,
    /** Megabytes the stations' first history download would take now on mobile data; null when nothing is waiting. */
    val stationHistoryOfferMb: Int? = null,
    /** Every station around and what it is used for (the Models tab's station overview). */
    val stationOverview: StationOverview? = null,
    /** Foreca's chance of rain with the user's own key (benchmark only). */
    val foreca: ForecaBenchmark? = null,
    /** Italy: more official stations (MeteoHub) for the valley inversion estimate, near the place and its height. */
    val lapseStations: List<LiveStationReading> = emptyList(),
)

/** What a station does for the place right now. */
@Serializable
enum class StationUse {
    /** Among the pooled stations whose current errors correct now and the next 12 hours. */
    CORRECTING,
    /** Picked for the pool, but fewer than five usable stations: no correction is made. */
    PICKED_NO_CORRECTION,
    /** Fetched, but not pooled ([StationOverviewEntry.reason] says why). */
    NOT_PICKED,
    /** Only in the on-device archive: a neighbour in the station checks. */
    CHECKED_ONLY,
    /** A volunteer network (MeteoNetwork) that Millibar does not use. */
    VOLUNTEER,
}

@Immutable
@Serializable
data class StationOverviewEntry(
    val id: String,
    val name: String,
    val lat: Double,
    val lon: Double,
    val elevationM: Double?,
    val distanceKm: Double,
    val kind: LiveStationKind? = null,
    val observedAtEpochSec: Long? = null,
    val temperatureC: Double? = null,
    val use: StationUse,
    /** For [StationUse.NOT_PICKED]: a StationErrors.PoolStatus name, or NO_MODEL when the models had no value there. */
    val reason: String? = null,
    /** Share of the correction (0..1) for [StationUse.CORRECTING]. */
    val correctionShare: Double? = null,
    /** In the Now tab's station list and radar map. */
    val shown: Boolean = false,
    val trust: com.millibar.app.domain.trust.Rating? = null,
    val trustChecked: Boolean = false,
) {
    val suspect: Boolean get() = trust?.level == com.millibar.app.domain.trust.TrustLevel.SUSPECT
}

@Immutable
@Serializable
data class StationOverview(
    val entries: List<StationOverviewEntry>,
    /** The shift the pooled stations give the temperature now (°C); null without a correction. */
    val correctionShiftC: Double? = null,
    val correctionStations: Int = 0,
)

/** One picture of the Italian radar at the place: [rateMmH] the mean of the 3 x 3 km around it, [nearMaxMmH] the most within about 3 km. */
@Immutable
@Serializable
data class DpcRadarStep(val epochSec: Long, val rateMmH: Double, val nearMaxMmH: Double)

/** The last hour of the Italian Civil Protection radar (Radar-DPC SRI) at a place, measured only. */
@Immutable
@Serializable
data class DpcRadarSummary(
    val pictureEpochSec: Long,
    val steps: List<DpcRadarStep>,
    /** The closest rain within [reachKm] on the newest picture, and its direction (degrees from north); null when none. */
    val nearestKm: Double?,
    val nearestBearingDeg: Double?,
    val reachKm: Int,
)

/** One station's latest measurement and what the blended models said for that station at that time. */
@Serializable
data class CurrentErrorSample(
    val stationId: String,
    val lat: Double,
    val lon: Double,
    val elevationM: Double,
    val measuredC: Double,
    val modelledC: Double,
    val observedAtEpochSec: Long,
)

@Immutable
@Serializable
data class LiveModelResidual(
    val modelId: ModelId,
    val modelTempC: Double,
    val deltaTempC: Double, // model - elevation-adjusted observed
    val modelWindKmh: Double?,
    val deltaWindKmh: Double?,
    val modelRadiationWm2: Double?,
    val absErrorRank: Int,
)

@Immutable
@Serializable
data class RadiationNowSummary(
    val currentTotalWm2: Double,
    val maxTodayTotalWm2: Double,
    val uvIndex: Double?,
    val uvClearSky: Double?,
    val uvProtectionWindow: String,
    val satelliteObservedWm2: Double?,
    val satelliteEpochHour: Long?,
    val modelledAtSatelliteHourWm2: Double?,
    val perModelCurrentWm2: Map<ModelId, Double> = emptyMap(),
    val hourlyTotalWm2: List<Pair<Long, Double>> = emptyList(),
    val hourlyUv: List<Triple<Long, Double, Double>> = emptyList(),
)

@Immutable
@Serializable
data class AirQualityNowSummary(
    val camsSnapshot: AirQualitySnapshot,
    val dominantPollutant: String,
    val aqiCategory: String,
    val bestVentilationWindow: String,
    val officialStation: OfficialAqStationReading? = null,
    val deltaPm25OfficialVsCams: Double? = null,
    val deltaPm10OfficialVsCams: Double? = null,
    val streetPm25: Double?,
    val streetPm10: Double?,
    val streetSensorCount: Int,
    val streetHumidityWarning: Boolean,
    val deltaPm25StreetVsCams: Double?, // street - CAMS
    val deltaPm10StreetVsCams: Double?,
    val activePollens: List<Pair<String, Double>> = emptyList(),
)

@Immutable
@Serializable
data class NowSituationalSummary(
    val fetchedAtEpochSec: Long,
    val referenceStation: LiveStationReading?,
    val observedTempAdjustedC: Double?,
    val consensusVsObsDeltaC: Double?,
    val closestModelRightNow: ModelId?,
    val modelResiduals: List<LiveModelResidual>,
    val nearbyStations: List<LiveStationReading>,
    val microclimateSpreadC: Double?,
    val airQualityNow: AirQualityNowSummary?,
    val radiationNow: RadiationNowSummary,
    val pressureMslHpa: Double?,
    val pressureDelta3hHpa: Double?,
    val pressureTrendLabel: String,
    val dewPointSpreadC: Double,
    val wetBulbC: Double,
    val maxCapeJKg: Double,
    val past24hHistory: Past24hHistorySummary? = null,
    val measuredLapseRateCPer100m: Double? = null,
    val valleyInversionActive: Boolean = false,
    val lapseRatePairLabel: String? = null,
    val referenceStationElevDeltaM: Double? = null,
    val dpcRadar: DpcRadarSummary? = null,
    val stationHistoryOfferMb: Int? = null,
    val stationOverview: StationOverview? = null,
)

@Immutable
@Serializable
data class HourlyConsensusPoint(
    val epochHour: Long,
    val isDay: Boolean,
    val tempC: Double,
    val tempP10C: Double,
    val tempP90C: Double,
    val apparentTempC: Double,
    val dewPointC: Double,
    val relativeHumidityPct: Double,
    val precipProbPct: Int,
    val precipConditionalMm: Double,
    val precipPeakMm: Double,
    val snowfallCm: Double = 0.0,
    val snowDepthCm: Double = 0.0,
    val windSpeedKmh: Double,
    val windDirectionDeg: Double?,
    val windDirectionVariable: Boolean,
    val windGustMedianKmh: Double,
    val windGustPeakKmh: Double,
    val cloudCoverPct: Double,
    val cloudBimodalFogRisk: Boolean,
    val solarRadiationWm2: Double,
    val freezingLevelM: Double?,
    val pressureMslHpa: Double?,
    val wetBulbTempC: Double,
    val fogRisk: Boolean,
    val snowPhase: Boolean,
    val condition: WeatherCondition,
    val confidenceScore: Int, // 0..100
    val agreeingModels: Int,
    val totalModels: Int,
    val perModelTemp: Map<ModelId, Double> = emptyMap(),
    val perModelPrecip: Map<ModelId, Double> = emptyMap(),
    val perModelWind: Map<ModelId, Double> = emptyMap(),
    val perModelGusts: Map<ModelId, Double> = emptyMap(),
    val perModelDewPoint: Map<ModelId, Double> = emptyMap(),
    val perModelClouds: Map<ModelId, Double> = emptyMap(),
    val perModelSolar: Map<ModelId, Double> = emptyMap(),
    val perModelFreezingLvl: Map<ModelId, Double> = emptyMap(),
)

@Immutable
@Serializable
data class DailyConsensusPoint(
    val dateIso: String,
    val dayEpochSec: Long,
    val tempMinC: Double,
    val tempMaxC: Double,
    val tempSpreadC: Double,
    val precipProbMaxPct: Int,
    val precipExpectedSumMm: Double,
    val precipPeakSumMm: Double,
    val snowfallSumCm: Double = 0.0,
    val windSpeedMaxKmh: Double,
    val windGustPeakKmh: Double,
    val condition: WeatherCondition,
    val highDisagreement: Boolean,
    val disagreementNote: String? = null,
    val tempTrend24hDeltaC: Double? = null,
    val precipTrend24hDeltaMm: Double? = null,
    /** Hours of sunshine in the local day (see domain/engine/Sunshine). Null where fewer than two models cover the whole day. */
    val sunshineHours: Double? = null,
)

@Immutable
@Serializable
data class ModelDisagreementHighlight(
    val epochHour: Long,
    val variable: WeatherVariable,
    val title: String,
    val detail: String,
    val spreadValue: Double,
)

@Immutable
@Serializable
data class ModelCalibrationSummary(
    val modelId: ModelId,
    val variable: WeatherVariable,
    val sampleCount: Int,
    val ewmaBias: Double,
    val ewmaMae: Double,
    val priorWeight: Double,
    val effectiveWeight: Double,
    val weightMultiplier: Double,
)

@Immutable
@Serializable
data class FusedForecastBundle(
    val location: SavedLocation,
    val fetchedAtEpochSec: Long,
    val timezoneId: String = "Europe/Berlin",
    val currentObservation: CurrentObservation?,
    val hourly: List<HourlyConsensusPoint>,
    val daily: List<DailyConsensusPoint>,
    val rawModels: List<RawModelForecast>,
    val disagreements: List<ModelDisagreementHighlight>,
    val alerts: List<WeatherAlert>,
    val radarNowcast: List<RadarNowcastPoint>,
    val airQuality: AirQualitySnapshot?,
    val nowSummary: NowSituationalSummary? = null,
    val astronomy: AstronomySummary? = null,
    val hyperShortNowcast: HyperShortNowcastSummary? = null,
    val forecastTrend: ForecastTrendSummary? = null,
    val alpineSummary: AlpineRegionalSummary? = null,
    val googleBenchmark: GoogleBenchmarkSummary? = null,
    val rainbowNowcast: RainbowNowcastSummary? = null,
    /** Foreca's chance of rain with the user's own key (Models tab benchmark, never blended). */
    val forecaBenchmark: ForecaBenchmark? = null,
    val calibrationSummaries: List<ModelCalibrationSummary>,
    val activeGroundTruthLabel: String,
    val appliedCalibration: Boolean,
)

@Immutable
@Serializable
data class AppUpdateInfo(
    val tagName: String,
    val title: String,
    val releaseNotes: String = "",
    val downloadUrl: String,
    val releasePageUrl: String,
    val hasDirectApkAsset: Boolean = false,
    val isPrerelease: Boolean = false,
    val publishedAtIso: String? = null,
)

sealed class UpdateCheckOutcome {
    data class UpToDate(val currentVersion: String) : UpdateCheckOutcome()
    data class UpdateAvailable(val info: AppUpdateInfo, val currentVersion: String) : UpdateCheckOutcome()
    data class NoReleasesYet(val currentVersion: String) : UpdateCheckOutcome()
    data class Error(val message: String) : UpdateCheckOutcome()
}

