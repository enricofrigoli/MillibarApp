package com.millibar.app.domain.engine

/*
 * Ported from the dev weather app (weatherapp/app-src/core: ForecastEngine.kt, daily sunshine).
 */
object Sunshine {
    /**
     * Hours of sunshine in one local day: the middle (median) of the models' daily totals, each model counted only where it
     * covers every hour of the day, times the measured share ([ModelKnowledge.sunshineFactor]) at the day's middle lead.
     * Null with fewer than two such models.
     */
    fun dailyHours(totalsSec: List<Double>, leadDays: Double, k: ModelKnowledge): Double? {
        if (totalsSec.size < 2) return null
        val s = totalsSec.sorted()
        val median = if (s.size % 2 == 1) s[s.size / 2] else (s[s.size / 2 - 1] + s[s.size / 2]) / 2
        return median / 3600.0 * (k.sunshineFactor(leadDays.coerceAtLeast(0.0)) ?: 1.0)
    }
}
