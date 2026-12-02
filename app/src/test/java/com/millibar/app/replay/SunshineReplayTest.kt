package com.millibar.app.replay

import com.millibar.app.domain.engine.ModelKnowledge
import com.millibar.app.domain.engine.SpreadModel
import com.millibar.app.domain.engine.Statistics
import com.millibar.app.domain.engine.Sunshine
import com.millibar.app.domain.model.ModelId
import com.millibar.app.domain.model.WeatherVariable
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File
import java.time.LocalDate

/**
 * Daily sunshine hours (domain/engine/Sunshine) against what was measured, at the 31 archive stations with a sunshine
 * recorder: 15 German (the dev app fitted the factor on 13 of them), 8 Austrian and 8 Swiss (never seen by the fit).
 * A = the models' median as it is, B = Millibar (median times the shipped factor). Run with -Preplay=<archive folder>.
 */
class SunshineReplayTest {
    private object AsModelled : ModelKnowledge {
        override fun weights(v: WeatherVariable, available: List<String>, leadDays: Double): Map<String, Double>? = null
        override fun spread(v: WeatherVariable, lat: Double, lon: Double, leadDays: Double): SpreadModel? = null
        override fun measured(v: WeatherVariable, leadDays: Double) = false
    }

    /** Millibar's members: one per model, its names in order (twins fill gaps), ICON-CH1 then CH2 as one, as in the engine. */
    private val members: List<List<String>> = ModelId.entries
        .filter { it.openMeteoNames.isNotEmpty() && !it.isBenchmarkOnly && it != ModelId.ICON_CH2 }
        .map { id -> (if (id == ModelId.ICON_CH1) id.openMeteoNames + ModelId.ICON_CH2.openMeteoNames else id.openMeteoNames).map(::archiveModelName) }

    @Test
    fun sunshine() {
        val path = System.getProperty("replay").orEmpty()
        assumeTrue("set -Preplay=<archive folder> to run the replay", path.isNotBlank())
        val dir = File(path)
        val stations = loadStations(dir).filter { s -> (s.obs["ss"]?.count { it.isFinite() } ?: 0) >= 24 * 60 }
        val b = Board()
        stations.parallelStream().forEach { station(it, dir, b) }
        val text = report(b, stations)
        File(File("build/reports/replay").apply { mkdirs() }, "sunshine.txt").writeText(text)
        println(text)
    }

    private fun station(s: Stn, dir: File, b: Board) {
        val fc = loadForecasts(dir, s.id)
        val zone = zoneOf(s)
        val leads = fc.values.flatMap { it["sunshine_duration"]?.keys.orEmpty() }.toSortedSet()
        for (lead in leads) {
            var date = LocalDate.of(2025, 11, 10).plusDays(lead + 1L)
            val last = LocalDate.of(2025, 11, 10).plusDays(ND - 2L)
            while (date <= last) {
                val start = date.atStartOfDay(zone).toEpochSecond()
                val n = ((date.plusDays(1).atStartOfDay(zone).toEpochSecond() - start) / 3600).toInt()
                val hStart = ((start - T0.epochSecond) / 3600).toInt()
                if (hStart >= 0 && hStart + n < NT) {
                    val c = Call(s, fc, lead, date, zone, hStart, n)
                    // The engine's day: the hours labelled from local midnight to 23:00, each the sum of the hour before.
                    val totals = members.mapNotNull { names ->
                        val have = names.filter { it in fc }
                        if (have.isEmpty()) return@mapNotNull null
                        val v = (hStart until hStart + n).map { h -> have.firstNotNullOfOrNull { c.v(it, "sunshine_duration", h).takeIf(Double::isFinite) } }
                        if (v.all { it != null }) v.sumOf { it!!.coerceIn(0.0, 3600.0) } else null
                    }
                    val measured = (hStart + 1..hStart + n).map { s.o("ss", it) }
                    if (totals.size >= 2 && measured.all { it.isFinite() }) {
                        val y = measured.sum() / 60.0
                        val mid = ((epochOf(hStart) - c.now) + (epochOf(hStart + n - 1) - c.now)) / 2.0 / 86_400.0
                        val a = Sunshine.dailyHours(totals, mid, AsModelled)!!
                        val z = Sunshine.dailyHours(totals, mid, Statistics.shipped)!!
                        for (key in listOf(s.grp, "@${s.id}")) {
                            b.add("sun|A|$key|$lead", Math.abs(a - y)); b.add("sun|B|$key|$lead", Math.abs(z - y))
                            b.add("bias|A|$key|$lead", a - y); b.add("bias|B|$key|$lead", z - y)
                            b.add("obs|k|$key|$lead", y)
                        }
                    }
                }
                date = date.plusDays(1)
            }
        }
    }

    private fun report(b: Board, stations: List<Stn>): String = buildString {
        appendLine("Daily sunshine hours. A = models' median as it is, B = Millibar (times the shipped factor). MAE in hours (bias), days.")
        appendLine("The factor was fitted by the dev app on 13 of the German stations; AT and CH were never seen.")
        val groups = stations.map { it.grp }.distinct().sorted()
        for (g in groups) {
            val cells = (1..7).mapNotNull { lead ->
                val x = b.mean("sun|A|$g|$lead") ?: return@mapNotNull null
                val z = b.mean("sun|B|$g|$lead")!!
                "L$lead %.2f->%.2f (%+.0f%%; bias %+.2f->%+.2f; %d)".format(x, z, (z / x - 1) * 100, b.mean("bias|A|$g|$lead"), b.mean("bias|B|$g|$lead"), b.n("sun|A|$g|$lead"))
            }
            if (cells.isNotEmpty()) appendLine("${g.padEnd(5)} " + cells.joinToString("   "))
        }
        appendLine("\nStations where B beats A")
        for (g in groups) {
            val cells = (1..7).mapNotNull { lead ->
                val pr = stations.filter { it.grp == g }.mapNotNull { s -> b.mean("sun|A|@${s.id}|$lead")?.let { it to b.mean("sun|B|@${s.id}|$lead")!! } }
                val worse = stations.filter { it.grp == g }.filter { s -> b.mean("sun|A|@${s.id}|$lead")?.let { it < b.mean("sun|B|@${s.id}|$lead")!! } == true }.map { it.name }
                if (pr.isEmpty()) null else "L$lead ${pr.count { it.second < it.first }}/${pr.size}" + if (worse.isEmpty()) "" else " (not: ${worse.joinToString()})"
            }
            if (cells.isNotEmpty()) appendLine("${g.padEnd(5)} " + cells.joinToString("   "))
        }
    }
}
