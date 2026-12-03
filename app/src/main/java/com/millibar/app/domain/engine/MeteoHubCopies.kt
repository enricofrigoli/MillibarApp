package com.millibar.app.domain.engine

import com.millibar.app.domain.CalibrationEngine
import com.millibar.app.domain.model.LiveStationKind
import com.millibar.app.domain.model.LiveStationReading

/**
 * MeteoHub's copies of the regional Italian stations (the civil-protection feed of the same stations), which arrive sooner
 * than some regions' own open data: ARPA Lombardia was 4 to 5 hours late on the evening of 3 Dec 2026, MeteoHub under an
 * hour. Used for display only (the Now tab's station list and the valley inversion estimate); the station correction keeps
 * its own inputs.
 */
object MeteoHubCopies {
    /** A copy sits within 0.3 km and 50 m of height (Bergamo, Torino, 2 Dec 2026: within 0.2 km, heights up to 28 m apart). */
    const val MATCH_KM = 0.3
    const val MATCH_HEIGHT_M = 50.0

    /** Only copies at least this much newer replace a regional reading. */
    const val NEWER_BY_SEC = 10 * 60L

    /** The extra stations for the inversion estimate: near the place and not far above or below it. */
    const val LAPSE_MAX_KM = 25.0
    const val LAPSE_MAX_HEIGHT_DIFF_M = 1000.0

    fun copyOf(st: LiveStationReading, copies: List<LiveStationReading>): LiveStationReading? =
        copies.filter { c ->
            CalibrationEngine.haversineKm(st.lat, st.lon, c.lat, c.lon) <= MATCH_KM &&
                (st.elevationM == null || c.elevationM == null || kotlin.math.abs(st.elevationM - c.elevationM) <= MATCH_HEIGHT_M)
        }.minByOrNull { CalibrationEngine.haversineKm(st.lat, st.lon, it.lat, it.lon) }

    /**
     * A regional Italian reading with the temperature of its MeteoHub copy when that is newer. Humidity, dew point and wind,
     * which the copy does not carry, are dropped rather than shown beside a newer time.
     */
    fun freshen(st: LiveStationReading, copies: List<LiveStationReading>): LiveStationReading {
        if (st.kind != LiveStationKind.ITALIAN_ARPA || st.id.startsWith("mh_")) return st
        val c = copyOf(st, copies) ?: return st
        val t = c.temperatureC ?: return st
        if (c.observedAtEpochSec < st.observedAtEpochSec + NEWER_BY_SEC) return st
        return st.copy(
            temperatureC = t,
            observedAtEpochSec = c.observedAtEpochSec,
            dewPointC = null,
            relativeHumidityPct = null,
            windSpeedKmh = null,
            windDirectionDeg = null,
            windGustKmh = null,
        )
    }

    /** MeteoHub stations that may pair for the inversion estimate at a place [placeElevationM] high. */
    fun lapseCandidates(copies: List<LiveStationReading>, placeElevationM: Double, excluded: (LiveStationReading) -> Boolean): List<LiveStationReading> =
        copies.filter { c ->
            c.temperatureC != null && c.elevationM != null && c.distanceKm <= LAPSE_MAX_KM &&
                kotlin.math.abs(c.elevationM - placeElevationM) <= LAPSE_MAX_HEIGHT_DIFF_M && !excluded(c)
        }
}
