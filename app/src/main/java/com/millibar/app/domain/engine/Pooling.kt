package com.millibar.app.domain.engine

import com.millibar.app.domain.CalibrationEngine
import kotlin.math.abs
import kotlin.math.exp

/*
 * Ported from the dev weather app (weatherapp/app-src/core: Anchoring.kt and CurrentAdjustment in NowPanel.kt).
 * Never correct a forecast from a single nearby station: the nearest station's correction made temperature worse in every
 * area the dev app tested (+4 to +43%), and Millibar v0.1.1's single-station self-calibration was worse at 17 of 23
 * stations in the Dec 2026 replay. Corrections are pooled over at least five stations, weighted by a covariance model in
 * distance and height with a large "does not transfer" share (nugget).
 */

/** A station (or a place) for pooling: position and height. */
data class Site(val key: String, val lat: Double, val lon: Double, val elevationM: Double)

/**
 * How far a station's error may be carried to a place. [nugget] is the part that belongs to the station alone and never
 * transfers. Defaults: temperature, Lombardy, one day ahead (dev app Phase 0, 5); they lie at the edge of the range searched.
 */
data class AnchorSettings(
    val distanceKm: Double = 250.0,
    val heightMetres: Double = 5000.0,
    val nugget: Double = 0.5,
    /** Pooling was tested mainly with stations up to about this far away. Nothing is assumed beyond it. */
    val reachKm: Double = 60.0,
)

/** [weights] apply to the stations' errors. [strength] is their sum: 0 means un-anchored, 1 fully anchored. */
class Anchor(val sites: List<Site>, val weights: DoubleArray) {
    val strength: Double get() = weights.sum().coerceIn(0.0, 1.0)
    fun correction(error: (Site) -> Double): Double = sites.indices.sumOf { weights[it] * error(sites[it]) }

    companion object { val NONE = Anchor(emptyList(), DoubleArray(0)) }
}

object Anchoring {
    /** One or two stations are never enough. */
    const val MINIMUM_STATIONS = 5

    fun km(a: Site, b: Site) = CalibrationEngine.haversineKm(a.lat, a.lon, b.lat, b.lon)

    fun anchor(place: Site, sites: List<Site>, s: AnchorSettings = AnchorSettings()): Anchor {
        val use = sites.filter { km(place, it) <= s.reachKm }
        if (use.size < MINIMUM_STATIONS) return Anchor.NONE
        val a = Array(use.size) { i -> DoubleArray(use.size) { j -> k(use[i], use[j], s) + if (i == j) s.nugget else 0.0 } }
        val b = DoubleArray(use.size) { k(place, use[it], s) }
        return Linear.solve(a, b)?.let { Anchor(use, it) } ?: Anchor.NONE
    }

    private fun k(p: Site, q: Site, s: AnchorSettings) = exp(-km(p, q) / s.distanceKm - abs(p.elevationM - q.elevationM) / s.heightMetres)

    /**
     * Leaves each station out, corrects it from the others and compares with no correction. [errors] are forecast minus
     * measurement, [bias] the bias learned earlier (same hours). Only a yes/no answer is taken from it: using it to choose
     * between methods did worse (dev app Phase 0, 5).
     */
    fun poolingHelps(sites: List<Site>, errors: Map<Site, DoubleArray>, bias: Map<Site, DoubleArray>, s: AnchorSettings = AnchorSettings()): Boolean {
        var with = 0.0
        var without = 0.0
        var n = 0
        for (t in sites) {
            val e = errors[t] ?: continue
            val others = sites.filter { it != t && bias[it] != null }
            val a = anchor(t, others, s)
            if (a.sites.isEmpty()) continue
            for (i in e.indices) {
                if (!e[i].isFinite()) continue
                val c = a.sites.indices.sumOf { a.weights[it] * bias.getValue(a.sites[it])[i] }
                if (!c.isFinite()) continue
                with += abs(e[i] - c)
                without += abs(e[i])
                n++
            }
        }
        return n > 0 && with < without
    }
}

/**
 * Shifts the modelled temperature by the CURRENT errors of the stations around it (dev app Phase 0, 6c). Settings tuned on
 * Lombardy in July and August 2026; on later data and in the untouched Black Forest the error fell by 26%, 17% and 8%.
 * The effect fades with the age of the errors; the same curve serves the first forecast hours.
 */
object CurrentAdjustment {
    val settings = AnchorSettings(distanceKm = 160.0, heightMetres = 4000.0, nugget = 0.5)

    private val fade = listOf(1.0 to 0.93, 2.0 to 0.79, 3.0 to 0.67, 4.0 to 0.56, 5.0 to 0.46, 6.0 to 0.37, 8.0 to 0.21, 10.0 to 0.10, 12.0 to 0.06)

    /** Share of the adjustment still worth applying after [ageHours]. */
    fun share(ageHours: Double): Double {
        if (ageHours <= fade.first().first) return fade.first().second
        if (ageHours > fade.last().first) return 0.0
        val i = fade.indexOfFirst { it.first >= ageHours }
        val (x0, y0) = fade[i - 1]
        val (x1, y1) = fade[i]
        return y0 + (y1 - y0) * (ageHours - x0) / (x1 - x0)
    }

    /** One station's latest measurement and what the models said for that station at that time (epoch seconds). */
    data class Sample(val site: Site, val measured: Double, val modelled: Double, val epochSec: Long)

    data class Result(val shift: Double, val stations: Int)

    /** The shift to add to the modelled value for [targetEpochSec] (now, or a forecast hour ahead). */
    fun shift(place: Site, samples: List<Sample>, targetEpochSec: Long): Result {
        val bySite = samples.groupBy { it.site }.mapValues { (_, v) -> v.maxBy { it.epochSec } }
        val a = Anchoring.anchor(place, bySite.keys.toList(), settings)
        if (a.sites.isEmpty()) return Result(0.0, 0)
        val error = a.correction { s -> bySite.getValue(s).let { (it.modelled - it.measured) * share((targetEpochSec - it.epochSec) / 3600.0) } }
        return Result(-error, a.sites.size)
    }
}
