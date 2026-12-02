package com.millibar.app.domain.engine

import kotlin.math.abs
import kotlin.math.max
import kotlin.math.sqrt

/*
 * Ported from the dev weather app (weatherapp/app-src/core: Spread.kt).
 */

enum class SpreadLabel { LOW, MODERATE, HIGH }

/**
 * Turns the models' disagreement into an honest range. The raw spread contains the truth far too rarely: in 55 to 73%
 * of cases instead of 80% (Phase 0, 6d; Millibar v0.1.1's p10–p90 band held it in 19–56%, replay of Dec 2026).
 * [a] is the variance that is there even if all models agree, [b] scales the models' own variance.
 * [low] and [high] split recent spreads into thirds.
 */
data class SpreadModel(val a: Double, val b: Double, val low: Double, val high: Double) {
    fun deviation(spread: Double): Double = sqrt(a + b * spread * spread)

    /** Half-width of the range that should hold in 8 of 10 cases. */
    fun eightOfTen(spread: Double): Double = 1.2816 * deviation(spread)

    fun label(spread: Double): SpreadLabel = if (spread < low) SpreadLabel.LOW else if (spread < high) SpreadLabel.MODERATE else SpreadLabel.HIGH

    companion object {
        const val MINIMUM = 500
        private const val FLOOR = 0.02

        /** [errors] and [spreads] come from comparable stations in recent weeks, never from the place alone. */
        fun fit(errors: DoubleArray, spreads: DoubleArray): SpreadModel? {
            val i = errors.indices.filter { errors[it].isFinite() && spreads[it].isFinite() }
            if (i.size < MINIMUM) return null
            val x = i.map { spreads[it] * spreads[it] }
            val y = i.map { errors[it] * errors[it] }
            val mx = x.average()
            val my = y.average()
            val sxx = x.sumOf { (it - mx) * (it - mx) }
            var b = if (sxx == 0.0) 0.0 else x.indices.sumOf { (x[it] - mx) * (y[it] - my) } / sxx
            var a = my - b * mx
            // Spread that carries no information is ignored, and a range can never shrink to nothing.
            if (b < 0) { b = 0.0; a = my }
            if (a < FLOOR) { a = FLOOR; b = max(0.0, x.indices.sumOf { (y[it] - a) * x[it] } / x.sumOf { it * it }) }
            val s = i.map { spreads[it] }.sorted()
            return SpreadModel(a, b, s[s.size / 3], s[2 * s.size / 3])
        }

        /** Standard deviation of the models that are present. Null with fewer than three. */
        fun spread(values: DoubleArray): Double? {
            val v = values.filter { it.isFinite() }
            if (v.size < 3) return null
            val m = v.average()
            return sqrt(v.sumOf { (it - m) * (it - m) } / v.size)
        }

        /** Share of cases inside the 8-of-10 range. */
        fun coverage(model: SpreadModel, errors: DoubleArray, spreads: DoubleArray): Double? =
            errors.indices.filter { errors[it].isFinite() && spreads[it].isFinite() }.takeIf { it.isNotEmpty() }
                ?.let { i -> i.count { abs(errors[it]) <= model.eightOfTen(spreads[it]) }.toDouble() / i.size }
    }
}
