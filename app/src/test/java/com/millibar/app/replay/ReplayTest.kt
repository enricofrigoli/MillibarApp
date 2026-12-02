package com.millibar.app.replay

import com.millibar.app.domain.AstronomyEngine
import com.millibar.app.domain.RegionResolver
import com.millibar.app.domain.WeatherFusionEngine
import com.millibar.app.domain.engine.Learned
import com.millibar.app.domain.engine.LocalKnowledge
import com.millibar.app.domain.engine.ModelKnowledge
import com.millibar.app.domain.engine.PooledLearner
import com.millibar.app.domain.engine.Site
import com.millibar.app.domain.engine.Statistics
import com.millibar.app.domain.model.FusedForecastBundle
import com.millibar.app.domain.model.ModelId
import com.millibar.app.domain.model.RawHourlyPoint
import com.millibar.app.domain.model.RawModelForecast
import com.millibar.app.domain.model.SavedLocation
import com.millibar.app.replay.legacy.LegacyFusionEngine
import com.millibar.app.replay.legacy.LegacyRegionResolver
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File
import java.time.LocalDate
import java.time.ZoneId
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

/**
 * Replays a year of archived forecasts through Millibar v0.1.1's engine (a frozen copy in `legacy/`) and the current
 * engine, and scores both against station observations on exactly the same cases.
 *
 *     ./gradlew testDebugUnitTest --tests '*ReplayTest*' -Preplay=/home/ubuntu/projects/weatherapp/data/phase0/eu
 *
 * Skipped without -Preplay. The report goes to app/build/reports/replay/. Shipped figures are judged only on groups they
 * were not fitted on (see the plan's Verification section): temperature weights and ranges on IT-ER and IT-LO, dew point
 * weights on Italy and EU, the rain chance on IT-ER and IT-LO.
 */
class ReplayTest {
    @Test
    fun replay() {
        val path = System.getProperty("replay").orEmpty()
        assumeTrue("set -Preplay=<archive folder> to run the replay", path.isNotBlank())
        val dir = File(path)
        System.getProperty("replayWind").orEmpty().takeIf { it.isNotBlank() }?.let { WeatherFusionEngine.windRule = WeatherFusionEngine.WindRule.valueOf(it) }
        val only = System.getProperty("replayGroups").orEmpty().split(",").filter { it.isNotBlank() }.toSet()
        val all = loadStations(dir)
        allStations = all
        learn = System.getProperty("replayLearn") == "true"
        val stations = all.filter { only.isEmpty() || it.grp in only }
        val board = Board()
        val pool = Executors.newFixedThreadPool(Runtime.getRuntime().availableProcessors())
        val done = AtomicInteger()
        for (s in stations) pool.submit {
            try { station(s, dir, board) } catch (e: Throwable) { System.err.println("${s.id} ${s.name}: $e"); e.printStackTrace() }
            if (done.incrementAndGet() % 10 == 0) println("replay ${done.get()}/${stations.size}")
        }
        pool.shutdown()
        pool.awaitTermination(6, TimeUnit.HOURS)
        val out = File("build/reports/replay").apply { mkdirs() }
        File(out, "replay.tsv").writeText(board.g.entries.sortedBy { it.key }.joinToString("\n") { (k, v) -> "$k\t${v.n}\t${v.sum}" })
        val text = report(board, stations)
        File(out, "replay.txt").writeText(text)
        println(text)
    }

    // ---------------------------------------------------------------- engines

    /** Archive files carry the old Open-Meteo names: one run resampled (dev app Phase 0, 3a), so they stand in for the Native ones. */
    private fun archiveName(openMeteoName: String) = when (openMeteoName) {
        "dwd_icon_d2_native", "icon_d2" -> "icon_d2"
        "dwd_icon_eu_native", "icon_eu" -> "icon_eu"
        "dwd_icon_global_native" -> "icon_global"
        "gfs_seamless" -> "gfs_global"
        else -> openMeteoName
    }

    /** The names the current client requests for a model, first used, the rest filling gaps. */
    private fun namesOf(id: ModelId): List<String> = id.openMeteoNames

    /** v0.1.1 requested one name per model. */
    private val legacyNames = mapOf(
        ModelId.ICON_D2 to "icon_d2", ModelId.ICON_2I to "italia_meteo_arpae_icon_2i", ModelId.ICON_CH2 to "meteoswiss_icon_ch2",
        ModelId.AROME to "meteofrance_arome_france_hd", ModelId.HARMONIE_KNMI to "knmi_harmonie_arome_europe", ModelId.ICON_EU to "icon_eu",
        ModelId.ECMWF_IFS to "ecmwf_ifs", ModelId.ECMWF_AIFS to "ecmwf_aifs025_single", ModelId.GFS to "gfs_global",
    )

    private val vars = listOf("temperature_2m", "dew_point_2m", "precipitation", "snowfall", "wind_speed_10m", "wind_gusts_10m", "cloud_cover", "shortwave_radiation")

    private fun raw(c: Call, id: ModelId, names: List<String>): RawModelForecast? {
        val have = names.map(::archiveName).filter { it in c.fc }
        if (have.isEmpty()) return null
        fun v(variable: String, h: Int): Double? = have.firstNotNullOfOrNull { c.v(it, variable, h).takeIf(Double::isFinite) }
        return RawModelForecast(id, c.now, timezoneId = c.zone.id, points = (c.hStart..c.hStart + c.n).map { h ->
            val e = epochOf(h)
            RawHourlyPoint(
                e, temperature2m = v("temperature_2m", h), dewPoint2m = v("dew_point_2m", h), precipitationMm = v("precipitation", h),
                snowfallCm = v("snowfall", h), windSpeed10mKmh = v("wind_speed_10m", h), windGusts10mKmh = v("wind_gusts_10m", h),
                cloudCoverPct = v("cloud_cover", h), solarRadiationWm2 = v("shortwave_radiation", h),
                isDay = AstronomyEngine.solarPositionAt(c.s.lat, c.s.lon, e).first > 0,
            )
        }).takeIf { f -> f.points.any { it.temperature2m != null } }
    }

    private fun location(s: Stn): SavedLocation {
        val cc = countryOf(s)
        return SavedLocation(id = 1, name = s.name, countryCode = cc, lat = s.lat, lon = s.lon, elevationM = s.h, regionTag = RegionResolver.resolveRegion(s.lat, s.lon, cc))
    }

    private fun legacy(c: Call, loc: SavedLocation): Pred? {
        val want = LegacyRegionResolver.openMeteoModelsFor(loc.regionTag, loc.lat, loc.lon)
        val models = want.mapNotNull { id -> legacyNames[id]?.let { raw(c, id, listOf(it)) } }
        if (models.isEmpty()) return null
        return pred(c, LegacyFusionEngine.fuse(loc, c.now, models, applyCalibration = false))
    }

    private fun current(c: Call, loc: SavedLocation, knowledge: ModelKnowledge = Statistics.shipped): Pred? {
        val want = RegionResolver.openMeteoModelsFor(loc.regionTag, loc.lat, loc.lon)
        val models = want.mapNotNull { id -> raw(c, id, namesOf(id)) }
        if (models.isEmpty()) return null
        return pred(c, WeatherFusionEngine.fuse(loc, c.now, models, knowledge = knowledge))
    }

    // ---------------------------------------------------------------- pooled station learning (Phase 3 experiment)

    @Volatile private var allStations: List<Stn> = emptyList()
    @Volatile private var learn = false
    private val learnModels = listOf("icon-d2", "icon-2i", "icon-ch2", "arome", "harmonie", "icon", "ifs", "aifs", "arpege", "ukmo", "gfs", "gem")
    private val archiveOf = mapOf("icon-d2" to listOf("icon_d2"), "icon-2i" to listOf("italia_meteo_arpae_icon_2i"), "icon-ch2" to listOf("meteoswiss_icon_ch2"),
        "arome" to listOf("meteofrance_arome_france_hd"), "harmonie" to listOf("knmi_harmonie_arome_europe"), "icon" to listOf("icon_eu", "icon_global"),
        "ifs" to listOf("ecmwf_ifs"), "aifs" to listOf("ecmwf_aifs025_single"), "arpege" to listOf("arpege_europe"), "ukmo" to listOf("ukmo_global_deterministic_10km"),
        "gfs" to listOf("gfs_global"), "gem" to listOf("gem_global"))
    /** Temperature forecasts of every station: lead -> model (learnModels order) -> hourly values on the archive axis. */
    private val tCache = ConcurrentHashMap<String, Map<Int, Array<FloatArray?>>>()

    private fun temps(dir: File, s: Stn): Map<Int, Array<FloatArray?>> = tCache.computeIfAbsent(s.id) {
        val fc = loadForecasts(dir, s.id)
        PooledLearner.LEADS.associateWith { lead ->
            Array(learnModels.size) { k ->
                val parts = archiveOf.getValue(learnModels[k]).mapNotNull { fc[it]?.get("temperature_2m")?.get(lead) }
                if (parts.isEmpty()) null else FloatArray(NT) { i -> parts.firstNotNullOfOrNull { a -> a[i].takeIf { !it.isNaN() } } ?: Float.NaN }
            }
        }
    }

    private fun site(s: Stn) = Site(s.id, s.lat, s.lon, s.h)

    /** Sites the dev app's learner would use: other stations within 60 km with history, nearest and most level first, at most 10. */
    private fun learnSites(t: Stn): List<Stn> = allStations.filter { it.id != t.id && it.obs["t"] != null && com.millibar.app.domain.engine.Anchoring.km(site(t), site(it)) <= 60.0 }
        .sortedBy { com.millibar.app.domain.engine.Anchoring.km(site(t), site(it)) + Math.abs(it.h - t.h) * 0.05 }

    /** What the phone would have learned by hour index [endH] (exclusive): the previous 60 days. */
    private fun learnAt(dir: File, t: Stn, endH: Int): Learned? {
        val n = (PooledLearner.DAYS * 24).toInt()
        val from = endH - n
        if (from < 0) return null
        val data = learnSites(t).mapNotNull { s ->
            val obs = DoubleArray(n) { i -> s.o("t", from + i) }
            if (obs.count { it.isFinite() } < PooledLearner.LEAST_HOURS) return@mapNotNull null
            val f = temps(dir, s)
            PooledLearner.SiteData(site(s), obs, PooledLearner.LEADS.associateWith { lead -> Array(learnModels.size) { k -> f.getValue(lead)[k]?.let { a -> DoubleArray(n) { i -> a[from + i].toDouble() } } ?: DoubleArray(n) { Double.NaN } } })
        }.take(PooledLearner.MOST_SITES)
        if (data.size < 2) return null
        return PooledLearner.learn(site(t), data, learnModels, epochOf(from), Statistics.shipped, epochOf(endH))
    }

    private fun pred(c: Call, b: FusedForecastBundle): Pred {
        val p = Pred(c.n)
        val byHour = b.hourly.associateBy { it.epochHour }
        for (i in 0 until c.n) byHour[epochOf(c.hStart + i)]?.let { x ->
            p.t[i] = x.tempC; p.tLo[i] = x.tempP10C; p.tHi[i] = x.tempP90C; p.td[i] = x.dewPointC
            if (x.perModelWind.isNotEmpty()) p.ws[i] = x.windSpeedKmh
            if (x.perModelClouds.isNotEmpty()) p.cc[i] = x.cloudCoverPct
            if (x.perModelSolar.isNotEmpty()) p.sw[i] = x.solarRadiationWm2
            if (x.perModelGusts.isNotEmpty()) p.gh[i] = x.windGustMedianKmh
            p.pop[i] = x.precipProbPct / 100.0
        }
        b.daily.firstOrNull { it.dateIso == c.date.toString() }?.let { d ->
            p.tmin = d.tempMinC; p.tmax = d.tempMaxC; p.pDay = d.precipProbMaxPct / 100.0; p.rain = d.precipExpectedSumMm
            if (b.hourly.any { it.perModelGusts.isNotEmpty() }) p.gust = d.windGustPeakKmh
        }
        return p
    }

    // ---------------------------------------------------------------- the year, station by station

    private val scoreFrom: LocalDate = LocalDate.of(2026, 1, 10)

    private fun station(s: Stn, dir: File, b: Board) {
        val fc = loadForecasts(dir, s.id)
        if (fc.values.none { "temperature_2m" in it }) return
        val zone = zoneOf(s)
        val loc = location(s)
        val leads = fc.values.flatMap { it["temperature_2m"]?.keys.orEmpty() }.filter { it in listOf(1, 3, 5, 7) }.toSortedSet()
        // Relearned every 7 days, as the app would on Wi-Fi (dev app: at most every 6 days).
        val weekly = HashMap<Int, LocalKnowledge?>()
        fun knowledgeAt(issueH: Int): LocalKnowledge? = weekly.getOrPut(Math.floorDiv(issueH, 168)) {
            learnAt(dir, s, Math.floorDiv(issueH, 168) * 168)?.let { LocalKnowledge(Statistics.shipped, it) }
        }
        for (lead in leads) {
            var date = LocalDate.of(2025, 11, 10).plusDays(lead + 1L)
            val last = LocalDate.of(2025, 11, 10).plusDays(ND - 2L)
            while (date <= last) {
                val start = date.atStartOfDay(zone).toInstant()
                val end = date.plusDays(1).atStartOfDay(zone).toInstant()
                val hStart = ((start.epochSecond - T0.epochSecond) / 3600).toInt()
                val n = ((end.epochSecond - start.epochSecond) / 3600).toInt()
                if (date >= scoreFrom && hStart >= 0 && hStart + n < NT) {
                    val c = Call(s, fc, lead, date, zone, hStart, n)
                    val a = legacy(c, loc)
                    val z = current(c, loc)
                    if (a != null && z != null) score(b, c, a, z)
                    if (learn && z != null) {
                        val k = knowledgeAt(((c.now - T0.epochSecond) / 3600).toInt())
                        if (k != null && k.anchorStations > 0) b.add("pooled|x|${s.grp}|$lead", 1.0)
                        val l = if (k != null) current(c, loc, k) else z
                        if (l != null) score(b, c, z, l, "learn:")
                    }
                }
                date = date.plusDays(1)
            }
        }
    }

    private fun ae(p: Double, y: Double) = Math.abs(p - y)

    private fun plainMean(c: Call, h: Int): Double {
        val v = c.fc.keys.filter { it != "icon_global" }.mapNotNull { m ->
            c.v(m, "temperature_2m", h).takeIf { it.isFinite() } ?: if (m == "icon_eu") c.v("icon_global", "temperature_2m", h).takeIf { it.isFinite() } else null
        } + (if ("icon_eu" !in c.fc) listOfNotNull(c.v("icon_global", "temperature_2m", h).takeIf { it.isFinite() }) else emptyList())
        return if (v.size >= 2) v.average() else Double.NaN
    }

    private fun score(b: Board, c: Call, p: Pred, q: Pred, ns: String = "") {
        val gr = c.s.grp
        val lead = c.lead
        val st = c.s.id
        fun add(k: String, x: Double) { b.add("$ns$k|$gr|$lead", x); b.add("$ns$k|@$st|$lead", x) }
        fun pair(metric: String, x: Double, z: Double, y: Double) {
            if (!x.isFinite() || !z.isFinite() || !y.isFinite()) return
            add("$metric|A", ae(x, y)); add("$metric|B", ae(z, y))
        }
        for (i in 0 until c.n) {
            val h = c.hStart + i
            val y = c.s.o("t", h)
            pair("T_mae", p.t[i], q.t[i], y)
            val pm = plainMean(c, h)
            if (pm.isFinite() && q.t[i].isFinite() && y.isFinite()) { add("Tpm_mae|A", ae(pm, y)); add("Tpm_mae|B", ae(q.t[i], y)) }
            if (p.tLo[i].isFinite() && q.tLo[i].isFinite() && y.isFinite()) {
                add("T_cov|A", if (y in p.tLo[i]..p.tHi[i]) 1.0 else 0.0); add("T_cov|B", if (y in q.tLo[i]..q.tHi[i]) 1.0 else 0.0)
                add("T_width|A", p.tHi[i] - p.tLo[i]); add("T_width|B", q.tHi[i] - q.tLo[i])
                fun isc(lo: Double, hi: Double) = (hi - lo) + 10.0 * (Math.max(0.0, lo - y) + Math.max(0.0, y - hi))
                add("T_is|A", isc(p.tLo[i], p.tHi[i])); add("T_is|B", isc(q.tLo[i], q.tHi[i]))
            }
            pair("Td_mae", p.td[i], q.td[i], c.s.o("td", h))
            pair("ws_mae", p.ws[i], q.ws[i], c.s.o("ws", h))
            pair("gh_mae", p.gh[i], q.gh[i], c.s.o("wg", h).takeIf { it in 0.0..250.0 } ?: Double.NaN)
            pair("cc_mae", p.cc[i], q.cc[i], c.s.o("cc", h))
            val ys = c.s.o("sw", h)
            if (ys.isFinite() && (p.sw[i] > 0 || q.sw[i] > 0 || ys > 0)) pair("sw_mae", p.sw[i], q.sw[i], ys)
            // Hourly chance of rain (>= 0.2 mm in the hour that ends at the label).
            val rh = c.s.o("rr", h).takeIf { it in 0.0..100.0 } ?: Double.NaN
            if (rh.isFinite() && p.pop[i].isFinite() && q.pop[i].isFinite()) {
                val e = if (rh >= 0.2) 1.0 else 0.0
                add("bsh|A", (p.pop[i] - e) * (p.pop[i] - e)); add("bsh|B", (q.pop[i] - e) * (q.pop[i] - e)); add("weth|k", e)
            }
        }
        fun obsDay(k: String, f: (List<Double>) -> Double, need: Int, ok: (Double) -> Boolean = { true }): Double {
            val v = (c.hStart + 1..c.hStart + c.n).map { c.s.o(k, it) }.filter { it.isFinite() && ok(it) }
            return if (v.size >= need) f(v) else Double.NaN
        }
        val tAt = (c.hStart until c.hStart + c.n).map { c.s.o("t", it) }.filter { it.isFinite() }
        val ymax = if (tAt.size >= c.n - 2) tAt.max() else Double.NaN
        val ymin = if (tAt.size >= c.n - 2) tAt.min() else Double.NaN
        // A gauge reporting more than 100 mm in one hour is treated as broken (Collio Memmo reported 376,445 mm).
        val rr = obsDay("rr", { it.sum() }, c.n, { it in 0.0..100.0 })
        val wg = obsDay("wg", { it.max() }, c.n - 2, { it in 0.0..250.0 })
        pair("Tmax_mae", p.tmax, q.tmax, ymax)
        pair("Tmin_mae", p.tmin, q.tmin, ymin)
        pair("rain_mae", p.rain, q.rain, rr)
        pair("gust_mae", p.gust, q.gust, wg)
        if (rr.isFinite() && p.pDay.isFinite() && q.pDay.isFinite()) {
            val e1 = if (rr >= 1.0) 1.0 else 0.0
            add("bs1|A", (p.pDay - e1) * (p.pDay - e1)); add("bs1|B", (q.pDay - e1) * (q.pDay - e1)); add("wet1|k", e1)
            add("rel1_bin${Math.min(4, (p.pDay * 5).toInt())}|A", e1); add("rel1_bin${Math.min(4, (q.pDay * 5).toInt())}|B", e1)
        }
    }

    private fun report(b: Board, stations: List<Stn>): String = report(b, stations, "") +
        if (b.g.keys.any { it.startsWith("learn:") }) "\n\n######## Pooled station learning: A = current engine, B = current engine + learned figures\n" +
            "Days with a pooled correction: " + stations.map { it.grp }.distinct().sorted().joinToString(" ") { g -> "$g " + (1..7).joinToString("/") { b.n("pooled|x|$g|$it").toString() } } + "\n" +
            report(b, stations, "learn:") else ""

    private fun report(b: Board, stations: List<Stn>, ns: String): String = buildString {
        val groups = stations.map { it.grp }.distinct().sorted()
        appendLine("Replay: A = Millibar v0.1.1 (frozen copy), B = current engine. Change of B against A, cases.")
        appendLine("Held out for temperature weights and ranges: IT-ER, IT-LO. For the rain chance: IT-ER, IT-LO.")
        for (metric in listOf("T_mae", "Tpm_mae", "T_cov", "T_width", "T_is", "Tmax_mae", "Tmin_mae", "Td_mae", "ws_mae", "gh_mae", "gust_mae", "cc_mae", "sw_mae", "rain_mae")) {
            appendLine("\n== $metric" + if (metric == "Tpm_mae") "   (A here = plain mean of all archived models)" else "")
            for (g in groups) {
                val cells = (1..7).mapNotNull { lead ->
                    val x = b.mean("$ns$metric|A|$g|$lead") ?: return@mapNotNull null
                    val z = b.mean("$ns$metric|B|$g|$lead")!!
                    "L$lead %.3f->%.3f (%+.1f%%, %d)".format(x, z, (z / x - 1) * 100, b.n("$ns$metric|A|$g|$lead"))
                }
                if (cells.isNotEmpty()) appendLine("${g.padEnd(6)} " + cells.joinToString("   "))
            }
        }
        for ((name, k) in listOf("wet day >= 1 mm" to "1", "wet hour >= 0.2 mm" to "h")) {
            appendLine("\n== Brier skill, $name (climatology of the same cases)")
            for (g in groups) {
                val cells = listOf(1, 3, 5, 7).mapNotNull { lead ->
                    val f = b.mean("${ns}wet$k|k|$g|$lead") ?: return@mapNotNull null
                    val clim = f * (1 - f)
                    val key = if (k == "1") "bs1" else "bsh"
                    "L$lead %.3f->%.3f (n=%d, f=%.2f)".format(1 - b.mean("$ns$key|A|$g|$lead")!! / clim, 1 - b.mean("$ns$key|B|$g|$lead")!! / clim, b.n("${ns}wet$k|k|$g|$lead"), f)
                }
                if (cells.isNotEmpty()) appendLine("${g.padEnd(6)} " + cells.joinToString("   "))
            }
        }
        appendLine("\n== Reliability, wet day >= 1 mm: observed frequency in each 20% bin of the chance shown, L1 (cases)")
        for (g in groups) for (side in listOf("A", "B")) {
            val r = (0..4).map { bin -> b.mean("${ns}rel1_bin$bin|$side|$g|1")?.let { "%.2f(%d)".format(it, b.n("${ns}rel1_bin$bin|$side|$g|1")) } ?: "-" }
            if (r.any { it != "-" }) appendLine("$g $side  " + r.joinToString("  "))
        }
        appendLine("\n== Stations where B beats A on temperature MAE")
        for (g in groups) {
            val cells = (1..7).mapNotNull { lead ->
                val pr = stations.filter { it.grp == g }.mapNotNull { s ->
                    val x = b.mean("${ns}T_mae|A|@${s.id}|$lead"); val z = b.mean("${ns}T_mae|B|@${s.id}|$lead")
                    if (x != null && z != null) x to z else null
                }
                if (pr.isEmpty()) null else "L$lead ${pr.count { it.second < it.first }}/${pr.size} worst %+.1f%%".format(pr.maxOf { (it.second / it.first - 1) * 100 })
            }
            if (cells.isNotEmpty()) appendLine("${g.padEnd(6)} " + cells.joinToString("   "))
        }
    }
}

/** What one engine said about one local day at one lead. Hourly arrays cover the hours labelled [day start, day end). */
class Pred(n: Int) {
    val t = nan(n); val tLo = nan(n); val tHi = nan(n); val td = nan(n)
    val ws = nan(n); val gh = nan(n); val cc = nan(n); val sw = nan(n); val pop = nan(n)
    var tmin = Double.NaN; var tmax = Double.NaN; var pDay = Double.NaN; var rain = Double.NaN; var gust = Double.NaN

    companion object { fun nan(n: Int) = DoubleArray(n) { Double.NaN } }
}

/** One local day [hStart, hStart + n) of one station at one lead. Inputs run one hour past the day for totals that end at midnight. */
class Call(val s: Stn, val fc: Fc, val lead: Int, val date: LocalDate, val zone: ZoneId, val hStart: Int, val n: Int) {
    val now: Long = epochOf(hStart) - lead * 86_400L
    fun v(model: String, variable: String, h: Int): Double = fc[model]?.get(variable)?.get(lead)?.let { if (h in 0 until NT) it[h].toDouble() else Double.NaN } ?: Double.NaN
}

/** Sums keyed by "metric|side|group|lead" and "metric|side|@station|lead". */
class Board {
    class S { var n = 0L; var sum = 0.0 }

    val g = ConcurrentHashMap<String, S>()
    fun add(k: String, x: Double) {
        if (!x.isFinite()) return
        val s = g.computeIfAbsent(k) { S() }
        synchronized(s) { s.n++; s.sum += x }
    }

    fun mean(k: String): Double? = g[k]?.let { if (it.n == 0L) null else it.sum / it.n }
    fun n(k: String): Long = g[k]?.n ?: 0
}
