package com.millibar.app.domain.trust

import java.time.Duration
import java.time.Instant

/** Hourly values of many stations: station key -> variable -> epoch second of the full hour -> value. */
typealias StationHours = Map<String, Map<TrustVariable, Map<Long, Double>>>

/** A network that serves its past without a login (dev app StationSource.past). */
interface HistorySource {
    val id: String
    /** How far back the network reaches, and how much one request may cover. */
    val reach: Duration
    val slice: Duration
    fun covers(lat: Double, lon: Double): Boolean
    /** The stations around the place (position and height, for comparing neighbours) and their hourly values. */
    suspend fun past(lat: Double, lon: Double, from: Instant, to: Instant): Pair<List<TrustStation>, StationHours>
}

/**
 * Fills the archive for one place (dev app Collector.kt). Nothing depends on exact timing: each run asks for what is missing
 * since the last successful one, as far back as the network reaches. Without Wi-Fi only the last 30 hours are asked for; the
 * rest waits, because a first filling can be several megabytes.
 */
class Collector(private val sources: List<HistorySource>, private val archive: StationArchive, private val clock: () -> Instant = Instant::now) {
    /** Per source. [until]: newest time collected. [gapFrom]: everything after it is still to be filled once there is Wi-Fi. */
    data class Mark(val until: Instant, val gapFrom: Instant?)

    /** [problems] name what failed. Those sources are asked again next time. [stations]: every station that answered. */
    data class Result(val marks: Map<String, Mark>, val problems: List<String>, val requests: Int, val stations: List<TrustStation> = emptyList())

    suspend fun run(lat: Double, lon: Double, marks: Map<String, Mark>, far: Boolean): Result {
        val now = clock()
        val done = marks.toMutableMap(); val problems = ArrayList<String>(); var requests = 0
        val stations = LinkedHashMap<String, TrustStation>()
        for (s in sources.filter { it.covers(lat, lon) }) {
            val known = marks[s.id]
            // Two hours of overlap: late reports are common.
            val wanted = maxOf(if (known == null) Instant.MIN else (known.gapFrom ?: known.until) - OVERLAP, now - s.reach)
            val short = maxOf(wanted, now - SHORT, (known?.until ?: Instant.MIN).let { if (it == Instant.MIN) it else it - OVERLAP })
            var from = if (far) wanted else short
            val start = from
            try {
                while (from < now) {
                    val to = minOf(from + s.slice, now)
                    val (st, hours) = s.past(lat, lon, from, to); requests++
                    archive.put(hours); st.forEach { stations[it.key] = it }
                    from = to
                }
                val covered = known != null && start <= known.until
                done[s.id] = Mark(now, if (far || start <= wanted) null else if (covered) known!!.gapFrom else known?.gapFrom ?: known?.until ?: Instant.EPOCH)
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                problems += "${s.id}: ${e.message ?: e.javaClass.simpleName}"
                // What did arrive need not be asked for again.
                if (far && from > start) done[s.id] = Mark(maxOf(known?.until ?: from, from), from)
            }
        }
        return Result(done, problems, requests, stations.values.toList())
    }

    companion object {
        val SHORT: Duration = Duration.ofHours(30)
        private val OVERLAP: Duration = Duration.ofHours(2)
    }
}

/** Turns readings into the archive's hourly values (dev app Archive.hourly). Times are epoch seconds of each value's end. */
object Hourly {
    /** A point value (temperature): the reading nearest to the full hour stands for it, if within ten minutes. */
    fun points(readings: List<Pair<Long, Double>>): Map<Long, Double> = readings.groupBy { Math.floorDiv(it.first + 1800L, 3600L) * 3600L }
        .mapNotNull { (h, g) -> g.minBy { kotlin.math.abs(it.first - h) }.takeIf { kotlin.math.abs(it.first - h) <= StationArchive.NEAR_SEC }?.let { h to it.second } }.toMap()

    /** Ten-minute totals (rain): the hour that ends at the label, only when all six pieces are there. */
    fun sums(tenMinutes: List<Pair<Long, Double>>): Map<Long, Double> = tenMinutes.groupBy { Math.floorDiv(it.first + 3599L, 3600L) * 3600L }
        .filterValues { g -> g.map { it.first }.distinct().size == 6 }.mapValues { (_, g) -> g.distinctBy { it.first }.sumOf { it.second } }

    /** Ten-minute means (radiation): the mean of the hour that ends at the label, from at least five pieces. */
    fun means(tenMinutes: List<Pair<Long, Double>>): Map<Long, Double> = tenMinutes.groupBy { Math.floorDiv(it.first + 3599L, 3600L) * 3600L }
        .filterValues { g -> g.map { it.first }.distinct().size >= 5 }.mapValues { (_, g) -> g.distinctBy { it.first }.map { it.second }.average() }
}
