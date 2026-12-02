package com.millibar.app.domain.trust

import java.time.Instant

/** One UTC day of hourly values, index = hour of the label. NaN where nothing is known. */
class DayRow(val station: String, val variable: TrustVariable, val day: Long, val hours: FloatArray)

/** Where the archive keeps its rows. The phone uses Room (data/local), tests use memory. */
interface DayStore {
    fun read(station: String, variable: TrustVariable, days: LongRange): Map<Long, FloatArray>
    fun write(rows: List<DayRow>)
    fun deleteBefore(day: Long)
}

class MemoryStore : DayStore {
    private val rows = HashMap<Triple<String, TrustVariable, Long>, FloatArray>()
    @Synchronized override fun read(station: String, variable: TrustVariable, days: LongRange) =
        days.mapNotNull { d -> rows[Triple(station, variable, d)]?.let { d to it.copyOf() } }.toMap()
    @Synchronized override fun write(rows: List<DayRow>) = rows.forEach { this.rows[Triple(it.station, it.variable, it.day)] = it.hours.copyOf() }
    @Synchronized override fun deleteBefore(day: Long) { rows.keys.removeAll { it.third < day } }
}

/**
 * The phone's own growing record of what stations reported, one value per full hour (UTC). Networks serve their past for
 * about ten days (MeteoHub) to years (DWD), so this is the only lasting history for many stations (dev app Archive.kt).
 */
class StationArchive(private val store: DayStore) {
    /** Hourly values on the full hour: station key -> variable -> epoch second of the hour's end -> value. */
    @Synchronized fun put(values: Map<String, Map<TrustVariable, Map<Long, Double>>>) {
        val rows = HashMap<Triple<String, TrustVariable, Long>, FloatArray>()
        for ((key, byVariable) in values) for ((v, hours) in byVariable) for ((t, x) in hours) {
            if (t % 3600L != 0L || !x.isFinite()) continue
            val h = t / 3600
            rows.getOrPut(Triple(key, v, Math.floorDiv(h, 24L))) { FloatArray(24) { Float.NaN } }[Math.floorMod(h, 24L).toInt()] = x.toFloat()
        }
        merge(rows)
    }

    /** A missing hour in a new reply never erases a known one. */
    private fun merge(rows: Map<Triple<String, TrustVariable, Long>, FloatArray>) {
        val merged = rows.entries.groupBy({ it.key.first to it.key.second }, { it.key.third to it.value }).flatMap { (k, days) ->
            val old = store.read(k.first, k.second, days.minOf { it.first }..days.maxOf { it.first })
            days.map { (d, new) -> old[d]?.let { o -> for (i in 0..23) if (new[i].isNaN()) new[i] = o[i] }; DayRow(k.first, k.second, d, new) }
        }
        if (merged.isNotEmpty()) store.write(merged)
    }

    /** Sorted by time, both ends included. */
    fun hours(station: String, v: TrustVariable, from: Instant, to: Instant): Map<Instant, Double> {
        val a = Math.floorDiv(from.epochSecond, 86_400L); val b = Math.floorDiv(to.epochSecond, 86_400L)
        val out = LinkedHashMap<Instant, Double>()
        for ((d, row) in store.read(station, v, a..b).toSortedMap()) row.forEachIndexed { i, x ->
            val t = Instant.ofEpochSecond(d * 86_400 + i * 3600L)
            if (!x.isNaN() && t in from..to) out[t] = x.toDouble()
        }
        return out
    }

    fun prune(before: Instant) = store.deleteBefore(Math.floorDiv(before.epochSecond, 86_400L))

    companion object {
        /** A reading this close to the full hour stands for it (dev app: 10 minutes). */
        const val NEAR_SEC = 600L

        /** The full hour a point reading stands for, or null when it lies too far from one. */
        fun hourOf(observedAtEpochSec: Long): Long? {
            val h = Math.floorDiv(observedAtEpochSec + 1800L, 3600L) * 3600L
            return if (kotlin.math.abs(observedAtEpochSec - h) <= NEAR_SEC) h else null
        }
    }
}
