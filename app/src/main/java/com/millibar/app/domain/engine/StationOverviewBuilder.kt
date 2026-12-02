package com.millibar.app.domain.engine

import com.millibar.app.domain.CalibrationEngine
import com.millibar.app.domain.model.LiveStationKind
import com.millibar.app.domain.model.LiveStationReading
import com.millibar.app.domain.model.StationOverview
import com.millibar.app.domain.model.StationOverviewEntry
import com.millibar.app.domain.model.StationUse
import com.millibar.app.domain.trust.TrustBook
import com.millibar.app.domain.trust.TrustStation
import com.millibar.app.domain.trust.TrustVariable

/**
 * Every station around a place and what it does for it, for the Models tab's station overview. Built from what the live
 * refresh already has; it changes nothing in how stations are chosen or used.
 */
object StationOverviewBuilder {
    fun build(
        place: Site,
        fetched: List<LiveStationReading>,
        shownIds: Set<String>,
        poolStatus: Map<String, StationErrors.PoolStatus>,
        samples: List<CurrentAdjustment.Sample>,
        nowEpochSec: Long,
        trust: TrustBook,
        trustChecked: Boolean,
        archived: List<TrustStation> = emptyList(),
        volunteers: List<LiveStationReading> = emptyList(),
    ): StationOverview {
        val bySite = samples.groupBy { it.site }.mapValues { (_, v) -> v.maxBy { it.epochSec } }
        val anchor = Anchoring.anchor(place, bySite.keys.toList(), CurrentAdjustment.settings)
        // Kriging weights can be negative; the overview shows each station's part of the total pull.
        val total = anchor.weights.sumOf { kotlin.math.abs(it) }
        val share = anchor.sites.indices.associate { anchor.sites[it].key to if (total > 1e-9) kotlin.math.abs(anchor.weights[it]) / total else 0.0 }
        val correcting = anchor.sites.isNotEmpty()
        val shift = if (correcting) CurrentAdjustment.shift(place, samples, nowEpochSec).shift else null

        fun rated(id: String, official: Boolean) = if (trustChecked && official) trust[id, TrustVariable.TEMPERATURE] else null
        val entries = LinkedHashMap<String, StationOverviewEntry>()
        for (r in fetched) {
            if (r.id in entries) continue
            val status = poolStatus[r.id]
            val use = when {
                r.id in share -> StationUse.CORRECTING
                status == StationErrors.PoolStatus.PICKED && !correcting -> StationUse.PICKED_NO_CORRECTION
                else -> StationUse.NOT_PICKED
            }
            val reason = when {
                use != StationUse.NOT_PICKED -> null
                status == StationErrors.PoolStatus.PICKED -> "NO_MODEL"
                else -> status?.name
            }
            entries[r.id] = StationOverviewEntry(
                id = r.id, name = r.name, lat = r.lat, lon = r.lon, elevationM = r.elevationM, distanceKm = r.distanceKm, kind = r.kind,
                observedAtEpochSec = r.observedAtEpochSec, temperatureC = r.temperatureC, use = use, reason = reason,
                correctionShare = share[r.id], shown = r.id in shownIds,
                trust = rated(r.id, r.kind.isOfficialReference && r.temperatureC != null),
                trustChecked = trustChecked && r.kind.isOfficialReference && r.temperatureC != null,
            )
        }
        for (s in archived) {
            if (s.key in entries) continue
            val km = CalibrationEngine.haversineKm(place.lat, place.lon, s.lat, s.lon)
            if (km > StationErrors.POOL_KM) continue
            entries[s.key] = StationOverviewEntry(
                id = s.key, name = s.name ?: s.key, lat = s.lat, lon = s.lon, elevationM = s.elevationM, distanceKm = km, kind = kindOf(s.key),
                use = StationUse.CHECKED_ONLY, trust = rated(s.key, true), trustChecked = trustChecked,
            )
        }
        for (v in volunteers) {
            if (v.id in entries) continue
            entries[v.id] = StationOverviewEntry(
                id = v.id, name = v.name, lat = v.lat, lon = v.lon, elevationM = v.elevationM, distanceKm = v.distanceKm, kind = v.kind,
                observedAtEpochSec = v.observedAtEpochSec, temperatureC = v.temperatureC, use = StationUse.VOLUNTEER,
            )
        }
        return StationOverview(entries.values.sortedBy { it.distanceKm }, shift, anchor.sites.size)
    }

    /** The network of an archived station, from its key ("dwd_…", "at_…", "ch_…", "mh_…"); null when unknown. */
    fun kindOf(key: String): LiveStationKind? = when {
        key.startsWith("dwd_") -> LiveStationKind.DWD_SYNOP
        key.startsWith("at_") -> LiveStationKind.GEOSPHERE_AT
        key.startsWith("ch_") -> LiveStationKind.METEOSWISS
        key.startsWith("mh_") -> LiveStationKind.ITALIAN_ARPA
        else -> null
    }
}
