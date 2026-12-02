package com.millibar.app.domain.trust

import java.time.Duration
import java.time.Instant
import kotlin.math.abs
import kotlin.math.sqrt

/**
 * Rates stations from the phone's own archive (dev app TrustService.kt). Every limit was chosen by the dev app on four German
 * regions and checked on four others, 15 months, 119 temperature and 331 rain stations, and then checked in the Alps and
 * Lombardy (dev app analysis/phase0/trust_limits.py, trust_adaptive.py, trust_rain.py, trust_sun.py).
 * Neighbours are only comparable within 60 km and 150 m of height: real inversions look like faults otherwise.
 * No check can prove that a station is right.
 */
object TrustService {
    const val NEIGHBOUR_METRES = 60_000.0
    const val NEIGHBOUR_HEIGHT = 150.0
    const val NEIGHBOURS_USED = 8
    /** Days of history the checks look at. */
    const val DAYS = 60L
    private const val LAPSE = 0.0065

    /**
     * In mountains all stations scatter, so every limit of a comparison with neighbours widens to this many robust
     * standard deviations of the same figure over all stations of the area. With a fixed limit of 1° the overheating
     * check flagged 16–18% of healthy station-weeks around Innsbruck and Salzburg, with this one 1–2%. The price: around
     * Innsbruck it finds 55% of 2° faults instead of 88%.
     */
    private const val SCATTER = 4.0
    private const val AREA_STATIONS = 6
    /** A whole day this far from the station's own normal difference: 0.14% of days at healthy stations. Finds 92% of faults of 5°, 25% of 3°. */
    private const val DAY_LIMIT = 3.3
    /** The same before the normal difference is known. */
    private const val DAY_LIMIT_NEW = 5.0
    /** Last 14 days against the 46 before. 0.95 flags 1.4% of healthy weeks, so a wider limit is used. */
    private const val STEP_LIMIT = 1.3
    /** Ratio to the neighbours' 30-day rain. Below 0.25 in at most 0.15% of 30-day windows, apart from gauges that looked broken. */
    private const val RAIN_LOW = 0.2
    private const val RAIN_HIGH = 5.0
    private const val RAIN_LEAST = 20.0
    /** Better correlation needed before a clock is called wrong. In the Alps shadows cost some certainty, hence 0.03 for the sun. */
    private const val SUN_GAIN = 0.03
    /**
     * Millibar deviation from the dev app (0.01, chosen on flat German land): 0.03, as for the sun. In the Lombardy replay
     * (Dec 2026, TrustReplayTest) 0.01 caused 706 of the 779 false ratings at healthy stations, almost all at Sellero
     * (1000 m, Val Camonica), whose daily peak comes three hours before its neighbours' on a sunny slope, not from a wrong
     * clock. A clock two hours off gains about 0.06 and is still found.
     */
    private const val NEIGHBOUR_GAIN = 0.03

    fun neighbours(s: TrustStation, all: List<TrustStation>): List<TrustStation> = if (s.elevationM == null) emptyList() else all
        .filter { it.key != s.key && it.elevationM != null && abs(it.elevationM - s.elevationM) <= NEIGHBOUR_HEIGHT && s.metresTo(it) in 100.0..NEIGHBOUR_METRES }
        .sortedBy { s.metresTo(it) + abs(it.elevationM!! - s.elevationM) * 50 }

    /** [raw] figures of one station, before they are compared with the rest of the area. */
    private class Raw(val near: Int, val days: Int, val stuck: Boolean?, val day: Double?, val dayKnown: Boolean, val step: Double?, val heat: Double?, val clock: Evidence)

    fun rate(stations: List<TrustStation>, archive: StationArchive, now: Instant): TrustBook {
        val from = now - Duration.ofDays(DAYS)
        val temperature = stations.associateWith { archive.hours(it.key, TrustVariable.TEMPERATURE, from, now) }.filterValues { it.size >= 24 }
        val rain = stations.associateWith { archive.hours(it.key, TrustVariable.RAIN, now - Duration.ofDays(30), now) }.filterValues { it.size >= 24 }
        val clocks = stations.associateWith { clock(it, archive.hours(it.key, TrustVariable.RADIATION, now - Duration.ofDays(30), now)) }
        val raw = temperature.mapValues { (s, own) -> raw(s, own, temperature, clocks.getValue(s), now) }
        val day = Limit(raw.values.filter { it.dayKnown }.mapNotNull { it.day }, DAY_LIMIT); val young = Limit(raw.values.filter { !it.dayKnown }.mapNotNull { it.day }, DAY_LIMIT_NEW)
        val step = Limit(raw.values.mapNotNull { it.step }, STEP_LIMIT); val heat = Limit(raw.values.mapNotNull { it.heat }, Trust.LIMIT)
        return TrustBook(stations.associate { s ->
            val ratings = HashMap<TrustVariable, Rating>()
            val clock = clocks.getValue(s)
            raw[s]?.let { r ->
                val e = listOf(
                    Evidence(TrustCheck.STUCK, when (r.stuck) { null -> Outcome.NOT_POSSIBLE; true -> Outcome.FAILED; else -> Outcome.PASSED }),
                    // Without a known normal difference the check can only find gross faults. It cannot vouch for a station.
                    (if (r.dayKnown) day else young).judge(TrustCheck.NEIGHBOURS, r.day).let { if (!r.dayKnown && it.outcome == Outcome.PASSED) it.copy(outcome = Outcome.NOT_POSSIBLE) else it },
                    step.judge(TrustCheck.STEP, r.step), heat.judge(TrustCheck.OVERHEATING, r.heat), r.clock)
                fun passed(c: TrustCheck) = e.first { it.check == c }.outcome == Outcome.PASSED
                ratings[TrustVariable.TEMPERATURE] = Rating(
                    if (e.any { it.outcome == Outcome.FAILED }) TrustLevel.SUSPECT else if (passed(TrustCheck.OVERHEATING) && passed(TrustCheck.NEIGHBOURS)) TrustLevel.GOOD else TrustLevel.NOT_VERIFIABLE,
                    e, r.near, r.days)
            }
            rain[s]?.let { ratings[TrustVariable.RAIN] = rain(s, it, rain, clock) }
            // A wrong clock spoils everything the station reports.
            if (clock.outcome == Outcome.FAILED) TrustVariable.entries.filter { it !in ratings }.forEach { ratings[it] = Rating(TrustLevel.SUSPECT, listOf(clock), 0, 0) }
            s.key to ratings
        })
    }

    /** Where too few stations can be compared, the fixed limit is all there is. */
    private class Limit(values: List<Double>, base: Double) {
        private val centre = if (values.size < AREA_STATIONS) 0.0 else Trust.median(values)
        private val limit = if (values.size < AREA_STATIONS) base else maxOf(base, SCATTER * 1.4826 * Trust.median(values.map { abs(it - centre) }))
        fun judge(c: TrustCheck, x: Double?) = if (x == null) Evidence(c, Outcome.NOT_POSSIBLE) else Evidence(c, if (abs(x - centre) > limit) Outcome.FAILED else Outcome.PASSED, x - centre)
    }

    private fun raw(s: TrustStation, own: Map<Instant, Double>, all: Map<TrustStation, Map<Instant, Double>>, sun: Evidence, now: Instant): Raw {
        val near = neighbours(s, all.keys.toList()).take(NEIGHBOURS_USED)
        // Whole degrees (airport reports) stay the same for hours in fog: three times as long before that counts (dev app Checks.stuck).
        val whole = own.values.toList().takeLast(13).let { v -> v.size == 13 && v.all { it == Math.rint(it) } }
        val span = if (whole) 36L else 12L
        val last = own.entries.toList().takeLast(span.toInt() + 1)
        val stuck = if (last.size < span + 1) null else Duration.between(last.first().key, last.last().key) == Duration.ofHours(span) && last.all { it.value == last[0].value }
        val median = reference(near, own.keys, s, all)
        val d = own.mapNotNull { (t, x) -> median[t]?.let { t to x - it } }.toMap()
        val (day, known) = day(d, now)
        // The sun is the better witness: neighbours of the same network may share a wrong convention.
        return Raw(near.size, own.size / 24, stuck, day, known, step(d, now), Trust.overheating(own, near.map { all.getValue(it) }).overheating,
            if (sun.outcome != Outcome.NOT_POSSIBLE) sun else clockByNeighbours(own, median, now))
    }

    /** Median of the neighbours, moved to the station's height with a standard lapse rate. At least five must report. */
    private fun reference(near: List<TrustStation>, times: Set<Instant>, s: TrustStation, all: Map<TrustStation, Map<Instant, Double>>): Map<Instant, Double> = times.mapNotNull { t ->
        val v = near.mapNotNull { n -> all.getValue(n)[t]?.let { it + LAPSE * (n.elevationM!! - s.elevationM!!) } }
        if (v.size >= Trust.NEIGHBOURS) t to Trust.median(v) else null
    }.toMap()

    /** Three-hour blocks of the UTC day: a station's normal difference changes with the time of day. */
    private fun block(t: Instant) = (Math.floorMod(t.epochSecond / 3600, 24L) / 3).toInt()

    /** The last day against the station's own normal difference, and whether that is known yet. */
    private fun day(d: Map<Instant, Double>, now: Instant): Pair<Double?, Boolean> {
        val since = now - Duration.ofHours(24)
        val recent = d.filterKeys { it > since }
        val before = d.filterKeys { it <= since && it > since - Duration.ofDays(30) }.entries.groupBy({ block(it.key) }, { it.value }).filterValues { it.size >= 45 }
        val known = before.size == 8
        return (if (recent.size < 19) null else Trust.median(recent.map { (t, v) -> if (known) v - Trust.median(before.getValue(block(t))) else v })) to known
    }

    private fun step(d: Map<Instant, Double>, now: Instant): Double? {
        val cut = now - Duration.ofDays(14)
        val a = d.filterKeys { it > cut }.entries.groupBy({ block(it.key) }, { it.value }); val b = d.filterKeys { it <= cut }.entries.groupBy({ block(it.key) }, { it.value })
        if ((0..7).any { (a[it]?.size ?: 0) < 28 || (b[it]?.size ?: 0) < 92 }) return null
        return Trust.median((0..7).map { Trust.median(a.getValue(it)) - Trust.median(b.getValue(it)) })
    }

    /** Compares hourly radiation with the height of the sun. Needs ten days. Found 97% of one-hour faults and raised no false alarm on flat land (1.4% in the Alps). */
    fun clock(s: TrustStation, radiation: Map<Instant, Double>): Evidence {
        if (radiation.size < 200) return Evidence(TrustCheck.CLOCK, Outcome.NOT_POSSIBLE)
        val c = (-2..2).associateWith { shift ->
            correlation(radiation.map { (t, x) -> x to (0..2).sumOf { Trust.sunHeight(s.lat, s.lon, t.minusSeconds(shift * 3600L + 600 + it * 1200L)) } }) ?: return Evidence(TrustCheck.CLOCK, Outcome.NOT_POSSIBLE)
        }
        // A dead sensor reports noise and correlates with nothing.
        if (c.values.max() < 0.5) return Evidence(TrustCheck.CLOCK, Outcome.NOT_POSSIBLE)
        return verdict(c, SUN_GAIN)
    }

    /** Weaker: finds about three quarters of one-hour faults and all of two hours, with up to 0.5% false alarms. */
    private fun clockByNeighbours(own: Map<Instant, Double>, median: Map<Instant, Double>, now: Instant): Evidence {
        val x = own.filterKeys { it > now - Duration.ofDays(30) }
        if (x.size < 480) return Evidence(TrustCheck.SHIFT, Outcome.NOT_POSSIBLE)
        val c = timeShift(x, median, 400) ?: return Evidence(TrustCheck.SHIFT, Outcome.NOT_POSSIBLE)
        val v = verdict(c, NEIGHBOUR_GAIN).copy(check = TrustCheck.SHIFT)
        if (v.outcome != Outcome.FAILED) return v
        // Millibar addition: a wrong clock moves the whole day, so the warmest and the coldest hour of the station's mean day
        // both move with the shift, by about as much. A slope that gets the sun early moves only the peak: Sellero (Val
        // Camonica) peaked 1-3 h before its neighbours while its overnight low stayed within an hour, every month; clocks
        // one or two hours off moved both, every month (Lombardy, Jul-Oct 2026).
        val shift = v.amount!!.toInt()
        val (peak, low) = dayShape(x, median) ?: return v.copy(outcome = Outcome.NOT_POSSIBLE)
        val withShift = peak * shift > 0 && low * shift > 0 && abs(peak - low) <= 1
        return if (withShift) v else Evidence(TrustCheck.SHIFT, Outcome.PASSED, 0.0)
    }

    /** How many hours later the station's mean day peaks and bottoms out than the neighbours' (positive: later). */
    private fun dayShape(own: Map<Instant, Double>, reference: Map<Instant, Double>): Pair<Int, Int>? {
        val times = own.keys.filter { it in reference }
        if (times.size < 480) return null
        fun mean(f: (Instant) -> Double): DoubleArray {
            val sum = DoubleArray(24); val n = IntArray(24)
            for (t in times) { val h = Math.floorMod(t.epochSecond / 3600, 24L).toInt(); sum[h] += f(t); n[h]++ }
            return DoubleArray(24) { if (n[it] == 0) Double.NaN else sum[it] / n[it] }
        }
        val a = mean { own.getValue(it) }; val b = mean { reference.getValue(it) }
        if (a.any { it.isNaN() } || b.any { it.isNaN() }) return null
        fun gap(x: Int, y: Int) = Math.floorMod(x - y + 12, 24) - 12
        fun argMax(d: DoubleArray) = d.indices.maxBy { d[it] }
        fun argMin(d: DoubleArray) = d.indices.minBy { d[it] }
        return gap(argMax(a), argMax(b)) to gap(argMin(a), argMin(b))
    }

    private fun verdict(c: Map<Int, Double>, gain: Double): Evidence {
        val best = c.maxBy { it.value }.key
        val wrong = best != 0 && c.getValue(best) - c.getValue(0) > gain
        return Evidence(TrustCheck.CLOCK, if (wrong) Outcome.FAILED else Outcome.PASSED, if (wrong) best.toDouble() else 0.0)
    }

    /** Blocked, frozen or broken gauge. Rain may differ with height, so height is not limited here. */
    private fun rain(s: TrustStation, own: Map<Instant, Double>, all: Map<TrustStation, Map<Instant, Double>>, clock: Evidence): Rating {
        val near = all.keys.filter { it.key != s.key && s.metresTo(it) in 100.0..NEIGHBOUR_METRES }.sortedBy { s.metresTo(it) }
            .filter { n -> own.keys.count { it in all.getValue(n) } >= own.size * 0.9 }.take(NEIGHBOURS_USED)
        val usual = if (near.size < Trust.NEIGHBOURS) 0.0 else Trust.median(near.map { n -> all.getValue(n).filterKeys { it in own }.values.sum() })
        val total = if (own.size < 24 * 24 || usual < RAIN_LEAST) Evidence(TrustCheck.RAIN_TOTAL, Outcome.NOT_POSSIBLE)
            else (own.values.sum() / usual).let { Evidence(TrustCheck.RAIN_TOTAL, if (it < RAIN_LOW || it > RAIN_HIGH) Outcome.FAILED else Outcome.PASSED, it) }
        val e = listOf(total, clock)
        return Rating(if (e.any { it.outcome == Outcome.FAILED }) TrustLevel.SUSPECT else if (total.outcome == Outcome.PASSED) TrustLevel.GOOD else TrustLevel.NOT_VERIFIABLE, e, near.size, own.size / 24)
    }

    /** Station at time t against the reference at t - shift, for shifts of -2..2 hours. Positive: station labels run late. */
    private fun timeShift(station: Map<Instant, Double>, reference: Map<Instant, Double>, minSamples: Int): Map<Int, Double>? {
        val c = HashMap<Int, Double>()
        for (shift in -2..2) {
            val pairs = station.mapNotNull { (t, v) -> reference[t - Duration.ofHours(shift.toLong())]?.let { v to it } }
            if (pairs.size < minSamples) return null
            c[shift] = correlation(pairs) ?: return null
        }
        return c
    }

    private fun correlation(p: List<Pair<Double, Double>>): Double? {
        val mx = p.sumOf { it.first } / p.size
        val my = p.sumOf { it.second } / p.size
        val sx = p.sumOf { (it.first - mx) * (it.first - mx) }
        val sy = p.sumOf { (it.second - my) * (it.second - my) }
        if (sx == 0.0 || sy == 0.0) return null
        return p.sumOf { (it.first - mx) * (it.second - my) } / sqrt(sx * sy)
    }
}
