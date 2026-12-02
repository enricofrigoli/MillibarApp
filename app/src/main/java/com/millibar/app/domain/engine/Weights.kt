package com.millibar.app.domain.engine

import kotlin.math.abs

/*
 * Ported from the dev weather app (weatherapp/app-src/core: Linear.kt, Anchoring.kt › ModelWeights).
 * Kept numerically identical: StatisticsTest checks the weights against the Phase 0 Python analysis.
 */

internal object Linear {
    /** Solves a·x = b by Gaussian elimination with partial pivoting. Null when the system is singular. */
    fun solve(a: Array<DoubleArray>, b: DoubleArray): DoubleArray? {
        val n = b.size
        val m = Array(n) { a[it].copyOf(n + 1).also { r -> r[n] = b[it] } }
        for (c in 0 until n) {
            val p = (c until n).maxBy { abs(m[it][c]) }
            if (abs(m[p][c]) < 1e-12) return null
            val t = m[c]; m[c] = m[p]; m[p] = t
            for (r in c + 1 until n) {
                val f = m[r][c] / m[c][c]
                if (f != 0.0) for (k in c..n) m[r][k] -= f * m[c][k]
            }
        }
        val x = DoubleArray(n)
        for (r in n - 1 downTo 0) x[r] = (m[r][n] - (r + 1 until n).sumOf { m[r][it] * x[it] }) / m[r][r]
        return x
    }
}

object ModelWeights {
    /**
     * Minimum-variance weights, covariance shrunk towards its diagonal, never negative, sum 1.
     * This handles dependent models by itself. Rows with a missing model are skipped.
     */
    fun minimumVariance(errors: List<DoubleArray>, shrink: Double = 0.3): DoubleArray? {
        val x = errors.filter { r -> r.all(Double::isFinite) }
        val m = x.firstOrNull()?.size ?: return null
        if (x.size < 20 * m) return null
        val mean = DoubleArray(m) { j -> x.sumOf { it[j] } / x.size }
        val v = Array(m) { i ->
            DoubleArray(m) { j ->
                val c = x.sumOf { (it[i] - mean[i]) * (it[j] - mean[j]) } / (x.size - 1) + mean[i] * mean[j]
                if (i == j) c else (1 - shrink) * c
            }
        }
        return solve(v)
    }

    /** The same from a covariance (second moments about zero) that is already known. */
    fun fromCovariance(c: Array<DoubleArray>, shrink: Double = 0.3): DoubleArray? =
        solve(Array(c.size) { i -> DoubleArray(c.size) { j -> if (i == j) c[i][j] else (1 - shrink) * c[i][j] } })

    private fun solve(v: Array<DoubleArray>): DoubleArray? {
        val m = v.size
        var keep = (0 until m).toList()
        while (keep.isNotEmpty()) {
            val w = Linear.solve(Array(keep.size) { i -> DoubleArray(keep.size) { j -> v[keep[i]][keep[j]] } }, DoubleArray(keep.size) { 1.0 }) ?: return null
            val positive = keep.indices.filter { w[it] > 0 }
            if (positive.size == keep.size) {
                val sum = w.sum()
                return DoubleArray(m).also { out -> keep.forEachIndexed { i, j -> out[j] = w[i] / sum } }
            }
            keep = positive.map { keep[it] }
        }
        return null
    }
}
