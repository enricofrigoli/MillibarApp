package com.millibar.app.domain.engine

import com.millibar.app.domain.CalibrationEngine
import com.millibar.app.domain.model.WeatherVariable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.double
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.sqrt

/*
 * Ported from the dev weather app (weatherapp/app-src/core: Statistics.kt and the ModelKnowledge interface of Learner.kt).
 * Model names are the dev app's forecast ids ("icon-d2", "icon", "ifs", ...); ModelId.statsId maps Millibar's models onto them.
 */

/** What the blend needs to know about the models. */
interface ModelKnowledge {
    /** Sums to 1. Null: use equal weights. */
    fun weights(v: WeatherVariable, available: List<String>, leadDays: Double): Map<String, Double>?
    fun spread(v: WeatherVariable, lat: Double, lon: Double, leadDays: Double): SpreadModel?
    fun measured(v: WeatherVariable, leadDays: Double): Boolean

    /** To be subtracted from a model's value. Zero without pooled station learning. */
    fun correction(v: WeatherVariable, model: String, leadDays: Double, epochHour: Long): Double = 0.0

    /** Stations behind [correction]. */
    val anchorStations: Int get() = 0

    /** Chance of a wet day (see [Statistics.rainChance]). Null without calibration figures. */
    fun rainChance(share: Double, meanMm: Double, leadDays: Double): RainChance? = null

    /** Measured over modelled daily sunshine (see [Statistics.sunshineFactor]). Null: the models' sunshine as it is. */
    fun sunshineFactor(leadDays: Double): Double? = null
}

/** [p]: chance of at least [eventMm] in the local day. [checked]: false beyond the lead times that were measured. */
data class RainChance(val p: Double, val eventMm: Double, val checked: Boolean)

/**
 * What the app knows about the models before it has learned anything at a place: the covariance of their errors at
 * 60 stations over one year (10 Nov 2025 to 23 Nov 2026), per lead time, and how spread relates to error in Germany,
 * Italy and elsewhere. Built by the dev app's analysis/phase0/build_statistics.py. Weights from such fixed figures did as
 * well as weights relearned every week. Every station's errors are divided by its own difficulty first, so that a model
 * that exists only at easy stations does not look better than it is.
 */
class Statistics private constructor(
    private val models: List<String>,
    private val sites: List<Site>,
    private val byVariable: Map<WeatherVariable, PerVariable>,
    private val stations: Int,
    /** Logistic regression of a wet day on [1, share of models with at least [rainEvent] mm, cube root of their mean amount], per lead day. */
    private val rain: Map<Int, DoubleArray> = emptyMap(),
    private val rainEvent: Double = 1.0,
    /** Measured over modelled daily sunshine, per lead day. */
    private val sunshine: Map<Int, Double> = emptyMap(),
    val version: String = "",
) : ModelKnowledge {
    /** Models that exist everywhere. Their mean squared error measures how difficult a station is. */
    val reference = listOf("ifs", "aifs", "gfs", "gem")

    private class Site(val lat: Double, val lon: Double, val area: String)
    private class PerVariable(val leads: List<Int>, val covariance: Map<Int, Array<DoubleArray>>, val spread: Map<String, Map<Int, SpreadModel>>)

    fun covers(v: WeatherVariable) = v in byVariable
    fun knows(model: String) = model in models

    override fun weights(v: WeatherVariable, available: List<String>, leadDays: Double): Map<String, Double>? =
        weights(v, available, leadDays) { _, _, _ -> null }

    /**
     * [local]: a place's own figures for a pair of models and a lead time, divided by the difficulty of the sites, and how
     * many sites they come from. They join the shipped ones as that many more stations.
     */
    fun weights(v: WeatherVariable, available: List<String>, leadDays: Double, local: (String, String, Int) -> Pair<Double, Int>?): Map<String, Double>? {
        val p = byVariable[v] ?: return null
        val own = available.distinct().filter { m -> p.leads.any { l -> (local(m, m, l)?.second ?: 0) >= NEW_MODEL_SITES } }
        val names = available.distinct().filter { it in own || models.indexOf(it).let { i -> i >= 0 && p.leads.any { l -> p.covariance.getValue(l)[i][i].isFinite() } } }
        if (names.size < 2) return null
        val joined = PerVariable(p.leads, p.leads.associateWith { l ->
            val c = p.covariance.getValue(l)
            val difficulty = reference.map { c[models.indexOf(it)][models.indexOf(it)] }.filter(Double::isFinite).average()
            Array(names.size) { i ->
                DoubleArray(names.size) { j ->
                    val a = models.indexOf(names[i]); val b = models.indexOf(names[j])
                    val x = if (a >= 0 && b >= 0) c[a][b] / difficulty else Double.NaN
                    val y = local(names[i], names[j], l)
                    // A model new to the app needs enough own sites. Until then it has no figures.
                    difficulty * (if (y == null || !x.isFinite() && y.second < NEW_MODEL_SITES) x else if (!x.isFinite()) y.first else (x * stations + y.first * y.second) / (stations + y.second))
                }
            }
        }, emptyMap())
        val w = ModelWeights.fromCovariance(Array(names.size) { i -> DoubleArray(names.size) { j -> joined.at(i, j, leadDays) } }) ?: return null
        return names.indices.associate { names[it] to w[it] }
    }

    /** Linear between measured lead times. Where a pair has none on one side, its nearest figure grows like the errors of the models that have all. */
    private fun PerVariable.at(i: Int, j: Int, lead: Double): Double {
        val has = leads.filter { covariance.getValue(it)[i][j].isFinite() }
        // Two models that never met in the data count as half related.
        if (has.isEmpty()) return if (i == j) Double.NaN else 0.5 * sqrt(at(i, i, lead) * at(j, j, lead))
        val x = lead.coerceIn(leads.first().toDouble(), leads.last().toDouble())
        val lo = has.lastOrNull { it <= x }
        val hi = has.firstOrNull { it >= x }
        if (lo != null && hi != null && (lo == hi || leads.indexOf(hi) - leads.indexOf(lo) == 1)) {
            val a = covariance.getValue(lo)[i][j]
            val b = covariance.getValue(hi)[i][j]
            return if (lo == hi) a else a + (b - a) * (x - lo) / (hi - lo)
        }
        val near = has.minBy { abs(it - x) }
        return covariance.getValue(near)[i][j] * growth(x) / growth(near.toDouble())
    }

    private fun PerVariable.growth(lead: Double): Double {
        val full = covariance.getValue(leads.first()).indices.filter { i -> leads.all { covariance.getValue(it)[i][i].isFinite() } }
        val g = leads.map { l -> full.sumOf { covariance.getValue(l)[it][it] } }
        val k = leads.indexOfLast { it <= lead }.coerceAtLeast(0)
        return if (k == leads.size - 1) g[k] else g[k] + (g[k + 1] - g[k]) * (lead - leads[k]) / (leads[k + 1] - leads[k])
    }

    /**
     * Chance of at least [rainEvent] mm in the day, from the share of distinct forecasts that reach it and their mean amount:
     * logistic regression fitted at the Phase 0 stations. Between measured lead days the chances are mixed; beyond the last
     * one its figures are used and the result is marked as not checked. Replay (Dec 2026): Brier skill 0.54–0.69 at 1 day,
     * 0.41–0.55 at 3, 0.28–0.38 at 5, against 0.46–0.55, −0.03–0.33 and −0.24–0.07 for v0.1.1's highest hourly PoP.
     */
    override fun rainChance(share: Double, meanMm: Double, leadDays: Double): RainChance? {
        if (rain.isEmpty()) return null
        val (lo, hi, f) = bracket(rain.keys.sorted(), leadDays)
        fun p(c: DoubleArray) = 1 / (1 + exp(-(c[0] + c[1] * share + (if (c.size > 2) c[2] * Math.cbrt(maxOf(0.0, meanMm)) else 0.0))))
        return RainChance(p(rain.getValue(lo)) * (1 - f) + p(rain.getValue(hi)) * f, rainEvent, leadDays <= rain.keys.max() + 0.5)
    }

    /**
     * The models' daily sunshine times this is what was measured. The dev app found that the median of the models showed
     * about 45% too much sunshine at 13 German stations, in every month and at every station, while their radiation was only
     * 3% too high: most of it comes from how sunshine is derived from radiation, the same for every model and place. Fitted
     * on all 13 with each station scored by the others' figure, the error was 19%, 26% and 29% smaller at 1, 3 and 5 days and
     * smaller at all 13; at 16 Austrian and Swiss stations it never saw, 28%, 32% and 33% smaller and smaller at all 16 (dev app
     * analysis/phase0/eu_w.py). Not checked in Italy. Before the first measured lead its figure is used, and so after the last.
     */
    override fun sunshineFactor(leadDays: Double): Double? {
        if (sunshine.isEmpty()) return null
        val (lo, hi, f) = bracket(sunshine.keys.sorted(), leadDays)
        return sunshine.getValue(lo) * (1 - f) + sunshine.getValue(hi) * f
    }

    /** Beyond seven days the figures of the seventh day are used. They were not measured further out. */
    override fun spread(v: WeatherVariable, lat: Double, lon: Double, leadDays: Double): SpreadModel? {
        val p = byVariable[v] ?: return null
        val s = p.spread[area(lat, lon)] ?: return null
        val (lo, hi, f) = bracket(s.keys.sorted(), leadDays)
        val a = s.getValue(lo)
        val b = s.getValue(hi)
        fun mix(x: Double, y: Double) = x + (y - x) * f
        return SpreadModel(mix(a.a, b.a), mix(a.b, b.b), mix(a.low, b.low), mix(a.high, b.high))
    }

    override fun measured(v: WeatherVariable, leadDays: Double) = byVariable[v]?.let { leadDays <= it.leads.max() + 0.5 } ?: false

    /** The area (DE, IT or EU) of the nearest station that took part. */
    fun area(lat: Double, lon: Double): String = sites.minBy { CalibrationEngine.haversineKm(lat, lon, it.lat, it.lon) }.area

    private fun bracket(leads: List<Int>, x: Double): Triple<Int, Int, Double> {
        val i = leads.indexOfLast { it <= x }
        if (i < 0) return Triple(leads.first(), leads.first(), 0.0)
        if (i == leads.size - 1) return Triple(leads.last(), leads.last(), 0.0)
        return Triple(leads[i], leads[i + 1], (x - leads[i]) / (leads[i + 1] - leads[i]))
    }

    companion object {
        private const val NEW_MODEL_SITES = 5
        private const val RESOURCE = "/com/millibar/app/domain/engine/statistics.json"

        val shipped: Statistics by lazy { parse(Statistics::class.java.getResourceAsStream(RESOURCE)!!.bufferedReader().use { it.readText() }) }

        fun parse(json: String): Statistics {
            val r = Json.parseToJsonElement(json).jsonObject
            val sites = r.getValue("sites").jsonArray.map { it.jsonArray }.map { Site(it[0].jsonPrimitive.double, it[1].jsonPrimitive.double, it[2].jsonPrimitive.content) }
            val variables = r.getValue("variables").jsonObject.entries.mapNotNull { (k, v) ->
                val variable = runCatching { WeatherVariable.valueOf(k) }.getOrNull() ?: return@mapNotNull null
                val leads = v.jsonObject.getValue("leads").jsonObject
                variable to PerVariable(
                    leads.keys.map { it.toInt() }.sorted(),
                    leads.entries.associate { (l, x) ->
                        l.toInt() to x.jsonObject.getValue("covariance").jsonArray.map { row -> row.jsonArray.map { it.jsonPrimitive.doubleOrNull ?: Double.NaN }.toDoubleArray() }.toTypedArray()
                    },
                    // Weights can come without calibrated ranges: then the models' own spread is used.
                    (v.jsonObject["spread"] as? JsonObject).orEmpty().entries.associate { (area, m) ->
                        area to m.jsonObject.entries.associate { (l, x) ->
                            val o = x.jsonObject
                            fun d(n: String) = o.getValue(n).jsonPrimitive.double
                            l.toInt() to SpreadModel(d("a"), d("b"), d("low"), d("high"))
                        }
                    },
                )
            }.toMap()
            val rain = (r["rain"] as? JsonObject)
            return Statistics(
                r.getValue("models").jsonArray.map { it.jsonPrimitive.content }, sites, variables, sites.size,
                (rain?.get("leads") as? JsonObject)?.entries?.associate { (l, c) -> l.toInt() to c.jsonArray.map { it.jsonPrimitive.double }.toDoubleArray() }.orEmpty(),
                rain?.get("event_mm")?.jsonPrimitive?.double ?: 1.0,
                ((r["sunshine"] as? JsonObject)?.get("factor") as? JsonObject)?.entries?.associate { (l, x) -> l.toInt() to x.jsonPrimitive.double }.orEmpty(),
                listOfNotNull(r["version"]?.jsonPrimitive?.content, r["made"]?.jsonPrimitive?.content).joinToString(" · "),
            )
        }
    }
}
