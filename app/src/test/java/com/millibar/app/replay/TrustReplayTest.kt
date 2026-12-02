package com.millibar.app.replay

import com.millibar.app.domain.engine.Anchoring
import com.millibar.app.domain.engine.CurrentAdjustment
import com.millibar.app.domain.engine.Site
import com.millibar.app.domain.engine.StationErrors
import com.millibar.app.domain.model.LiveStationKind
import com.millibar.app.domain.model.LiveStationReading
import com.millibar.app.domain.model.ModelId
import com.millibar.app.domain.trust.MemoryStore
import com.millibar.app.domain.trust.StationArchive
import com.millibar.app.domain.trust.Trust
import com.millibar.app.domain.trust.TrustBook
import com.millibar.app.domain.trust.TrustLevel
import com.millibar.app.domain.trust.TrustService
import com.millibar.app.domain.trust.TrustStation
import com.millibar.app.domain.trust.TrustVariable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File
import java.time.Instant
import java.time.LocalDateTime
import java.time.ZoneOffset
import java.util.zip.GZIPInputStream
import kotlin.math.abs

/**
 * Does leaving out the stations the on-device checks hold under suspicion make Millibar's pooled station correction
 * (StationErrors -> CurrentAdjustment, now and the next 12 hours) better or worse?
 *
 * Data: the dev app's current-error set (data/phase0: lom.json 37 Lombardy stations, bf.json 10 Black Forest stations, hourly
 * measurements from 25 Apr 2026; now/: the models' short-lead temperature at each station, 1 Jul to 20 Nov 2026). The target's
 * forecast is the models' blend at its spot (StationErrors.blendAt), the same blend the samples use.
 *
 * Two worlds: the measurements as they are, and the same with faults added from 20 Aug at four stations per area (a frozen
 * sensor, a calibration step of +2°, a sensor that overheats in the sun by up to 3°, a clock two hours late). Scored at the
 * other stations only, from 20 Aug, every 3 hours. Ratings are made from what the archive held at that moment, every 6 hours.
 * Run with -Preplay=<phase0/eu folder>; the set is read from its parent folder.
 */
class TrustReplayTest {
    private class St(val id: String, val name: String, val lat: Double, val lon: Double, val h: Double, val obs: Map<Long, Double>, val modelled: Map<Long, Double>)

    private enum class Fault { STUCK, STEP, SUN, CLOCK }

    private val faultStart: Long = LocalDateTime.of(2026, 8, 20, 0, 0).toEpochSecond(ZoneOffset.UTC)
    private val end: Long = LocalDateTime.of(2026, 11, 20, 12, 0).toEpochSecond(ZoneOffset.UTC)

    private val columns = mapOf(
        "icon_d2" to ModelId.ICON_D2, "icon_eu" to ModelId.ICON_EU, "ecmwf_ifs" to ModelId.ECMWF_IFS, "meteofrance_arome_france_hd" to ModelId.AROME,
        "italia_meteo_arpae_icon_2i" to ModelId.ICON_2I, "meteoswiss_icon_ch2" to ModelId.ICON_CH2, "gfs_global" to ModelId.GFS, "ukmo_global_deterministic_10km" to ModelId.UKMO,
    )

    private fun hourKey(k: String): Long = LocalDateTime.of(k.substring(0, 4).toInt(), k.substring(5, 7).toInt(), k.substring(8, 10).toInt(), k.substring(11, 13).toInt(), 0).toEpochSecond(ZoneOffset.UTC)

    private fun load(dir: File, set: String): List<St> {
        val root = Json.parseToJsonElement(File(dir, "$set.json").readText()).jsonObject
        return root.entries.mapNotNull { (id, v) ->
            val o = v.jsonObject
            val f = File(dir, "now/${set}_$id.json.gz")
            if (!f.exists()) return@mapNotNull null
            val h = GZIPInputStream(f.inputStream()).bufferedReader().use { Json.parseToJsonElement(it.readText()).jsonObject }
            val times = h.getValue("time").jsonArray.map { hourKey(it.jsonPrimitive.content) }
            val perModel = columns.mapNotNull { (c, id2) ->
                val arr = h["temperature_2m_$c"]?.jsonArray ?: return@mapNotNull null
                id2 to times.indices.mapNotNull { i -> arr[i].jsonPrimitive.doubleOrNull?.let { times[i] to it } }.toMap()
            }.toMap()
            val modelled = times.mapNotNull { t -> StationErrors.blendAt(perModel, t)?.let { t to it } }.toMap()
            val obs = o.getValue("ob").jsonObject.entries.mapNotNull { (k, x) -> x.jsonPrimitive.doubleOrNull?.let { hourKey(k) to it } }.toMap()
            St(id, o.getValue("name").jsonPrimitive.content, o.getValue("lat").jsonPrimitive.content.toDouble(), o.getValue("lon").jsonPrimitive.content.toDouble(),
                o.getValue("h").jsonPrimitive.content.toDouble(), obs, modelled)
        }.sortedBy { it.id }
    }

    /** The measurements with a fault from [faultStart] on. Clear days: the station's own daily range in the top third of its month. */
    private fun faulty(s: St, f: Fault): Map<Long, Double> {
        val ranges = s.obs.entries.groupBy { it.key / 86_400 }.filterValues { it.size >= 20 }.mapValues { (_, v) -> v.maxOf { it.value } - v.minOf { it.value } }
        val clear = ranges.keys.groupBy { it / 30 }.flatMap { (_, days) ->
            val r = days.map { ranges.getValue(it) }.sorted(); val high = r[2 * (r.size - 1) / 3]; days.filter { ranges.getValue(it) >= high }
        }.toSet()
        val frozen = s.obs[faultStart] ?: s.obs.entries.filter { it.key < faultStart }.maxBy { it.key }.value
        return s.obs.mapValues { (t, x) ->
            if (t < faultStart) x else when (f) {
                Fault.STUCK -> frozen
                Fault.STEP -> x + 2.0
                Fault.SUN -> if (t / 86_400 in clear) x + 3.0 * Trust.sunHeight(s.lat, s.lon, Instant.ofEpochSecond(t)) else x
                Fault.CLOCK -> s.obs[t - 7200] ?: Double.NaN
            }
        }.filterValues { it.isFinite() }
    }

    private class Score { var n = 0L; var sum = 0.0; fun add(x: Double) { n++; sum += x }; val mean get() = sum / n }

    @Test
    fun trust() {
        val path = System.getProperty("replay").orEmpty()
        assumeTrue("set -Preplay=<archive folder> to run the replay", path.isNotBlank())
        val dir = File(path).parentFile
        val out = StringBuilder()
        out.appendLine("Pooled station correction (now to +12 h), MAE in °C at healthy stations from 20 Aug to 20 Nov 2026, every 3 h.")
        out.appendLine("none = the models' blend; pool = Millibar's correction; pool+trust = the same without stations rated suspect.")
        for ((set, faulted) in listOf("lom" to listOf(3, 9, 15, 21), "bf" to listOf(1, 4, 6, 8))) {
            val stations = load(dir, set)
            val faultOf = faulted.mapIndexed { k, i -> stations[i].id to Fault.entries[k] }.toMap()
            for (world in listOf("clean", "faults")) {
                val measured: Map<String, Map<Long, Double>> = stations.associate { s ->
                    s.id to (if (world == "faults" && s.id in faultOf) faulty(s, faultOf.getValue(s.id)) else s.obs)
                }
                out.append(run(set, world, stations, measured, if (world == "faults") faultOf else emptyMap()))
            }
        }
        File(File("build/reports/replay").apply { mkdirs() }, "trust.txt").writeText(out.toString())
        println(out)
    }

    private fun run(set: String, world: String, stations: List<St>, measured: Map<String, Map<Long, Double>>, faultOf: Map<String, Fault>): String {
        val archive = StationArchive(MemoryStore())
        val trustStations = stations.map { TrustStation(it.id, it.lat, it.lon, it.h) }
        val kind = if (set == "lom") LiveStationKind.ITALIAN_ARPA else LiveStationKind.DWD_SYNOP
        var filled = Long.MIN_VALUE
        var book = TrustBook.EMPTY
        val buckets = listOf("now" to 0..0, "+1-3h" to 1..3, "+4-6h" to 4..6, "+7-12h" to 7..12)
        val scores = HashMap<String, Score>()
        val suspectShare = HashMap<String, Score>()
        val firstFlag = HashMap<String, Long>()
        val perStation = HashMap<String, Score>()
        val failedChecks = HashMap<String, Int>()
        val targets = stations.filter { it.id !in faultOf }
        var t0 = faultStart
        while (t0 <= end) {
            if (t0 % (6 * 3600) == 0L) {
                // The archive holds what had been reported by then.
                archive.put(measured.mapValues { (_, m) -> mapOf(TrustVariable.TEMPERATURE to m.filterKeys { it in (filled + 1)..t0 }) })
                filled = t0
                book = TrustService.rate(trustStations, archive, Instant.ofEpochSecond(t0))
                for (s in stations) {
                    val sus = book.suspect(s.id, TrustVariable.TEMPERATURE)
                    suspectShare.getOrPut(if (s.id in faultOf) "faulty" else "healthy") { Score() }.add(if (sus) 1.0 else 0.0)
                    if (s.id !in faultOf) {
                        perStation.getOrPut(s.id) { Score() }.add(if (sus) 1.0 else 0.0)
                        if (sus) book[s.id, TrustVariable.TEMPERATURE]!!.evidence.filter { it.outcome == com.millibar.app.domain.trust.Outcome.FAILED }
                            .forEach { failedChecks.merge(it.check.name, 1, Int::plus) }
                    }
                    if (sus && s.id in faultOf && s.id !in firstFlag) firstFlag[s.id] = t0
                }
            }
            for (t in targets) {
                val readings = stations.filter { it.id != t.id }.mapNotNull { s ->
                    val x = measured.getValue(s.id)[t0] ?: return@mapNotNull null
                    LiveStationReading(s.id, s.name, kind, s.lat, s.lon, s.h, Anchoring.km(Site(t.id, t.lat, t.lon, t.h), Site(s.id, s.lat, s.lon, s.h)), t0, temperatureC = x)
                }
                val place = Site(t.id, t.lat, t.lon, t.h)
                fun samples(b: TrustBook) = StationErrors.candidates(readings, t0, b).mapNotNull { r ->
                    val m = stations.first { it.id == r.id }.modelled[t0] ?: return@mapNotNull null
                    CurrentAdjustment.Sample(Site(r.id, r.lat, r.lon, r.elevationM!!), r.temperatureC!!, m, t0)
                }
                val plain = samples(TrustBook.EMPTY); val trusted = samples(book)
                for ((name, range) in buckets) for (k in range) {
                    val at = t0 + k * 3600L
                    val y = t.obs[at] ?: continue
                    val m = t.modelled[at] ?: continue
                    scores.getOrPut("$name|none") { Score() }.add(abs(m - y))
                    scores.getOrPut("$name|pool") { Score() }.add(abs(m + CurrentAdjustment.shift(place, plain, at).shift - y))
                    scores.getOrPut("$name|trust") { Score() }.add(abs(m + CurrentAdjustment.shift(place, trusted, at).shift - y))
                }
            }
            t0 += 3 * 3600L
        }
        return buildString {
            appendLine("\n== $set, $world (${stations.size} stations, ${targets.size} scored)")
            for ((name, _) in buckets) {
                val a = scores.getValue("$name|none").mean; val b = scores.getValue("$name|pool").mean; val c = scores.getValue("$name|trust").mean
                appendLine("  %-7s none %.3f   pool %.3f (%+.1f%%)   pool+trust %.3f (%+.1f%% against pool)   n=%d".format(name, a, b, (b / a - 1) * 100, c, (c / b - 1) * 100, scores.getValue("$name|none").n))
            }
            appendLine("  rated suspect: healthy stations %.2f%% of ratings".format(100 * (suspectShare["healthy"]?.mean ?: 0.0)) +
                (suspectShare["faulty"]?.let { "; faulty stations %.0f%%".format(100 * it.mean) } ?: ""))
            appendLine("  checks failed at healthy stations: " + failedChecks.entries.sortedByDescending { it.value }.joinToString { "${it.key} ${it.value}" })
            perStation.filterValues { it.mean > 0.0 }.entries.sortedByDescending { it.value.mean }.take(8).forEach { (id, sc) ->
                appendLine("    %s (%.0f m): suspect in %.0f%% of ratings".format(stations.first { it.id == id }.name, stations.first { it.id == id }.h, 100 * sc.mean))
            }
            for ((id, f) in faultOf) appendLine("  $f at ${stations.first { it.id == id }.name}: " + (firstFlag[id]?.let { "first held suspect after %.1f days".format((it - faultStart) / 86_400.0) } ?: "never held suspect"))
        }
    }
}
