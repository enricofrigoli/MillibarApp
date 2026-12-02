package com.millibar.app.domain.engine

// Test-only since Dec 2026: the replay found no net gain from pooled 60-day learning (ReplayTest -PreplayLearn), so the app
// does not ship it. Kept for the replay experiment and for a later, denser test.

import com.millibar.app.domain.model.WeatherVariable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.add
import kotlinx.serialization.json.addJsonArray
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.double
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject
import kotlin.math.abs

/*
 * Ported from the dev weather app (weatherapp/app-src/core: Learner.kt, without its archive and network code).
 * Compares what the models said 1, 3, 5 and 7 days ahead with what stations around a place measured in the last 60 days.
 * Temperature only, as in the dev app.
 */

/** [mae] and [bias] over [hours] hours at all sites together. */
data class Score(val mae: Double, val bias: Double, val hours: Int)

/**
 * Figures for one lead time. [covariance]: mean over the sites of each site's error covariance divided by its difficulty.
 * [sites]: how many sites stand behind each entry. [bias]: pooled correction per model and UTC hour for the place.
 */
class LearnedLead(
    val covariance: Array<DoubleArray>,
    val sites: Array<IntArray>,
    val spread: SpreadModel?,
    val bias: Map<String, DoubleArray>?,
    val scores: Map<String, Score>,
    val blend: Score?,
    val equal: Score?,
    /** Share of hours inside the 8-of-10 range. */
    val coverage: Double?,
)

/** What the phone found out about one place. */
class Learned(val madeEpochSec: Long, val fromEpochSec: Long, val stations: List<String>, val models: List<String>, val leads: Map<Int, LearnedLead>) {
    fun toJson(): String = buildJsonObject {
        put("version", 1); put("made", madeEpochSec); put("from", fromEpochSec)
        putJsonArray("stations") { stations.forEach { add(it) } }
        putJsonArray("models") { models.forEach { add(it) } }
        putJsonObject("leads") {
            for ((l, x) in leads) putJsonObject("$l") {
                putJsonArray("covariance") { x.covariance.forEach { r -> addJsonArray { r.forEach { add(if (it.isFinite()) JsonPrimitive(it) else JsonNull) } } } }
                putJsonArray("sites") { x.sites.forEach { r -> addJsonArray { r.forEach { add(it) } } } }
                x.spread?.let { s -> putJsonArray("spread") { add(s.a); add(s.b); add(s.low); add(s.high) } }
                x.bias?.let { b -> putJsonObject("bias") { b.forEach { (m, a) -> putJsonArray(m) { a.forEach { add(it) } } } } }
                putJsonObject("scores") { x.scores.forEach { (m, s) -> put(m, score(s)) } }
                x.blend?.let { put("blend", score(it)) }
                x.equal?.let { put("equal", score(it)) }
                x.coverage?.let { put("coverage", it) }
            }
        }
    }.toString()

    companion object {
        private fun score(s: Score) = buildJsonArray { add(s.mae); add(s.bias); add(s.hours) }
        private fun score(e: JsonElement?) = (e as? JsonArray)?.let { Score(it[0].jsonPrimitive.double, it[1].jsonPrimitive.double, it[2].jsonPrimitive.int) }

        /** Null for an unknown version or a damaged text: the phone then simply learns again. */
        fun parse(json: String): Learned? = try {
            val o = Json.parseToJsonElement(json).jsonObject
            if (o.getValue("version").jsonPrimitive.int != 1) null else Learned(
                o.getValue("made").jsonPrimitive.long, o.getValue("from").jsonPrimitive.long,
                o.getValue("stations").jsonArray.map { it.jsonPrimitive.content }, o.getValue("models").jsonArray.map { it.jsonPrimitive.content },
                o.getValue("leads").jsonObject.entries.associate { (l, e) ->
                    val x = e.jsonObject
                    l.toInt() to LearnedLead(
                        x.getValue("covariance").jsonArray.map { r -> r.jsonArray.map { it.jsonPrimitive.doubleOrNull ?: Double.NaN }.toDoubleArray() }.toTypedArray(),
                        x.getValue("sites").jsonArray.map { r -> r.jsonArray.map { it.jsonPrimitive.int }.toIntArray() }.toTypedArray(),
                        (x["spread"] as? JsonArray)?.map { it.jsonPrimitive.double }?.let { SpreadModel(it[0], it[1], it[2], it[3]) },
                        (x["bias"] as? JsonObject)?.mapValues { (_, a) -> a.jsonArray.map { it.jsonPrimitive.double }.toDoubleArray() },
                        x.getValue("scores").jsonObject.mapValues { score(it.value)!! }, score(x["blend"]), score(x["equal"]), x["coverage"]?.jsonPrimitive?.doubleOrNull,
                    )
                },
            )
        } catch (e: Exception) {
            null
        }
    }
}

/** Shipped figures and the phone's own, every station counting the same (dev app Phase 0, 6d). */
class LocalKnowledge(private val shipped: Statistics, private val learned: Learned?) : ModelKnowledge {
    override fun rainChance(share: Double, meanMm: Double, leadDays: Double) = shipped.rainChance(share, meanMm, leadDays)
    override fun sunshineFactor(leadDays: Double) = shipped.sunshineFactor(leadDays)

    override fun weights(v: WeatherVariable, available: List<String>, leadDays: Double): Map<String, Double>? {
        if (learned == null || v != WeatherVariable.TEMPERATURE) return shipped.weights(v, available, leadDays)
        return shipped.weights(v, available, leadDays) { a, b, lead ->
            learned.leads[lead]?.let { l ->
                val i = learned.models.indexOf(a)
                val j = learned.models.indexOf(b)
                if (i < 0 || j < 0 || l.sites[i][j] == 0) null else l.covariance[i][j] to l.sites[i][j]
            }
        }
    }

    override fun spread(v: WeatherVariable, lat: Double, lon: Double, leadDays: Double): SpreadModel? {
        val s = shipped.spread(v, lat, lon, leadDays) ?: return null
        if (learned == null || v != WeatherVariable.TEMPERATURE) return s
        val own = learned.leads.filterValues { it.spread != null }.toSortedMap()
        if (own.size < PooledLearner.LEADS.size) return s
        val lo = own.keys.lastOrNull { it <= leadDays } ?: own.firstKey()
        val hi = own.keys.firstOrNull { it >= leadDays } ?: own.lastKey()
        val a = own.getValue(lo).spread!!
        val b = own.getValue(hi).spread!!
        val f = if (lo == hi) 0.0 else (leadDays - lo) / (hi - lo)
        fun mix(x: Double, y: Double) = x + (y - x) * f
        return SpreadModel(mix(a.a, b.a), mix(a.b, b.b), mix(a.low, b.low), mix(a.high, b.high))
    }

    override fun measured(v: WeatherVariable, leadDays: Double) = shipped.measured(v, leadDays)

    override fun correction(v: WeatherVariable, model: String, leadDays: Double, epochHour: Long): Double {
        if (learned == null || v != WeatherVariable.TEMPERATURE) return 0.0
        val x = leadDays.coerceIn(1.0, 7.0)
        val h = Math.floorMod(epochHour / 3600, 24L).toInt()
        fun at(l: Int): Double = learned.leads[l]?.bias?.get(model)?.get(h) ?: 0.0
        val leads = PooledLearner.LEADS
        val lo = leads.last { it <= x }
        val hi = leads.first { it >= x }
        // A short-range model has figures for one day only. They serve as long as it reaches.
        val a = at(lo).let { if (it == 0.0 && lo > 1) at(1).takeIf { learned.leads[lo]?.bias?.containsKey(model) != true } ?: it else it }
        val b = if (learned.leads[hi]?.bias?.containsKey(model) == true) at(hi) else a
        return if (lo == hi) a else a + (b - a) * (x - lo) / (hi - lo)
    }

    override val anchorStations: Int get() = if (learned?.leads?.values?.any { it.bias != null } == true) learned.stations.size else 0
}

/**
 * The learning itself, from station observations and the models' archived forecasts at those stations. Inputs are hourly
 * arrays on a common axis that starts at [startHour] (epoch seconds of a full UTC hour).
 */
object PooledLearner {
    val LEADS = listOf(1, 3, 5, 7)
    const val DAYS = 60L
    const val LEAST_HOURS = 30 * 20
    private const val LEAST_PAIRS = 400
    const val MOST_SITES = 10
    private const val ALPHA = 0.05
    val ANCHOR = AnchorSettings()

    /** One site: observed temperature and, per lead day, each model's forecast (rows follow [models]). NaN where missing. */
    class SiteData(val site: Site, val observed: DoubleArray, val forecast: Map<Int, Array<DoubleArray>>)

    /** Null with too little to learn from. */
    fun learn(place: Site, data: List<SiteData>, models: List<String>, startHour: Long, shipped: Statistics, madeEpochSec: Long): Learned? {
        val n = data.firstOrNull()?.observed?.size ?: return null
        val leads = LEADS.mapNotNull { l -> lead(place, data, models, l, n, startHour / 3600, shipped)?.let { l to it } }.toMap()
        return if (leads.isEmpty()) null else Learned(madeEpochSec, startHour, data.map { it.site.key }, models, leads)
    }

    private fun lead(place: Site, data: List<SiteData>, models: List<String>, lead: Int, n: Int, start: Long, shipped: Statistics): LearnedLead? {
        val m = models.size
        val errors = data.map { s -> Array(m) { k -> DoubleArray(n) { i -> (s.forecast[lead]?.get(k)?.get(i) ?: Double.NaN) - s.observed[i] } } }
        val used = errors.indices.filter { s -> (0 until m).count { k -> errors[s][k].count(Double::isFinite) >= LEAST_PAIRS } >= 3 }
        if (used.isEmpty()) return null
        val sum = Array(m) { DoubleArray(m) }
        val count = Array(m) { IntArray(m) }
        for (s in used) {
            val c = Array(m) { DoubleArray(m) { Double.NaN } }
            for (a in 0 until m) for (b in a until m) {
                var q = 0.0
                var k = 0
                for (i in 0 until n) {
                    val x = errors[s][a][i] * errors[s][b][i]
                    if (x.isFinite()) { q += x; k++ }
                }
                if (k >= LEAST_PAIRS) { c[a][b] = q / k; c[b][a] = q / k }
            }
            val difficulty = shipped.reference.mapNotNull { r -> models.indexOf(r).takeIf { it >= 0 }?.let { c[it][it] } }.filter(Double::isFinite).takeIf { it.isNotEmpty() }?.average() ?: continue
            for (a in 0 until m) for (b in 0 until m) if (c[a][b].isFinite()) { sum[a][b] += c[a][b] / difficulty; count[a][b]++ }
        }
        val covariance = Array(m) { a -> DoubleArray(m) { b -> if (count[a][b] == 0) Double.NaN else sum[a][b] / count[a][b] } }
        val knowledge = LocalKnowledge(shipped, Learned(0, 0, emptyList(), models, mapOf(lead to LearnedLead(covariance, count, null, null, emptyMap(), null, null, null))))

        val have = (0 until m).filter { k -> used.any { s -> errors[s][k].count(Double::isFinite) >= LEAST_PAIRS } }
        val w = knowledge.weights(WeatherVariable.TEMPERATURE, have.map { models[it] }, lead.toDouble())
        val blend = used.map { s -> DoubleArray(n) { i -> mean(have.map { errors[s][it][i] }, have.map { w?.get(models[it]) ?: if (w == null) 1.0 else 0.0 }) } }
        val equal = used.map { s -> DoubleArray(n) { i -> mean(have.map { errors[s][it][i] }, have.map { 1.0 }) } }
        val spread = used.map { s -> DoubleArray(n) { i -> SpreadModel.spread(DoubleArray(have.size) { data[s].forecast[lead]?.get(have[it])?.get(i) ?: Double.NaN }) ?: Double.NaN } }
        fun flat(x: List<DoubleArray>) = DoubleArray(x.size * n) { x[it / n][it % n] }
        val fit = if (used.size >= Anchoring.MINIMUM_STATIONS) SpreadModel.fit(flat(blend), flat(spread)) else null
        val bias = anchor(place, data, used, errors, blend, models, n, start, lead)
        return LearnedLead(
            covariance, count, fit, bias,
            have.associate { k -> models[k] to score(used.map { errors[it][k] }) }.filterValues { it.hours > 0 },
            score(blend).takeIf { it.hours > 0 }, score(equal).takeIf { it.hours > 0 },
            (fit ?: shipped.spread(WeatherVariable.TEMPERATURE, place.lat, place.lon, lead.toDouble()))?.let { SpreadModel.coverage(it, flat(blend), flat(spread)) },
        )
    }

    /** Pooled correction for the place, or null when fewer than five sites stand within 60 km or when pooling did not help the sites themselves. */
    private fun anchor(place: Site, data: List<SiteData>, used: List<Int>, errors: List<Array<DoubleArray>>, blend: List<DoubleArray>, models: List<String>, n: Int, start: Long, lead: Int): Map<String, DoubleArray>? {
        val sites = used.map { data[it].site }
        val a = Anchoring.anchor(place, sites, ANCHOR)
        if (a.sites.isEmpty()) return null
        val running = used.indices.associate { j -> sites[j] to causal(blend[j], start, lead + 1) }
        // Only the second half counts, so that the bias had time to settle.
        fun late(x: DoubleArray) = x.copyOfRange(n / 2, n)
        if (!Anchoring.poolingHelps(sites, used.indices.associate { sites[it] to late(blend[it]) }, running.mapValues { late(it.value) }, ANCHOR)) return null
        return models.indices.mapNotNull { k ->
            val b = used.indices.map { j -> last(errors[used[j]][k], start) }
            if (used.indices.any { j -> errors[used[j]][k].count(Double::isFinite) < LEAST_PAIRS }) null
            else models[k] to DoubleArray(24) { h -> a.sites.indices.sumOf { i -> a.weights[i] * b[sites.indexOf(a.sites[i])][h] } }
        }.toMap().ifEmpty { null }
    }

    private fun score(x: List<DoubleArray>): Score {
        val v = x.flatMap { a -> a.filter(Double::isFinite) }
        return if (v.isEmpty()) Score(Double.NaN, Double.NaN, 0) else Score(v.sumOf { abs(it) } / v.size, v.average(), v.size)
    }

    internal fun mean(x: List<Double>, w: List<Double>): Double {
        var s = 0.0
        var q = 0.0
        for (i in x.indices) if (x[i].isFinite()) { s += w[i] * x[i]; q += w[i] }
        return if (q > 0.5 * w.sum() && q > 0) s / q else Double.NaN
    }

    /** Running mean error per UTC hour, as known [lag] days later. The same recipe as in Phase 0. */
    internal fun causal(e: DoubleArray, start: Long, lag: Int): DoubleArray {
        val cur = DoubleArray(24)
        val seen = IntArray(24)
        val out = DoubleArray(e.size)
        for (i in e.indices) {
            val h = Math.floorMod(start + i, 24L).toInt()
            val j = i - lag * 24
            if (j >= 0 && e[j].isFinite()) { cur[h] += maxOf(ALPHA, 1.0 / (seen[h] + 1)) * (e[j] - cur[h]); seen[h]++ }
            out[i] = if (seen[h] > 5) cur[h] else 0.0
        }
        return out
    }

    /** The running mean after everything seen so far, per UTC hour. */
    internal fun last(e: DoubleArray, start: Long): DoubleArray {
        val cur = DoubleArray(24)
        val seen = IntArray(24)
        for (i in e.indices) if (e[i].isFinite()) {
            val h = Math.floorMod(start + i, 24L).toInt()
            cur[h] += maxOf(ALPHA, 1.0 / (seen[h] + 1)) * (e[i] - cur[h]); seen[h]++
        }
        return cur
    }
}
