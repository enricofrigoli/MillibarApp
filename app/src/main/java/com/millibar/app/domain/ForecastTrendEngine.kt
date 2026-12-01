package com.millibar.app.domain

import com.millibar.app.domain.model.DailyConsensusPoint
import com.millibar.app.domain.model.ForecastTrendDirection
import com.millibar.app.domain.model.ForecastTrendSummary
import com.millibar.app.domain.model.HourlyConsensusPoint
import com.millibar.app.domain.model.PreviousRunHourlyPoint
import com.millibar.app.domain.model.RawPreviousRunsSeries
import java.time.Instant
import java.time.ZoneId
import java.time.ZoneOffset
import kotlin.math.abs
import kotlin.math.max

/**
 * Evaluates run-to-run forecast evolution ("dProg/dt"):
 * Compares the current forecast against model runs issued 24h and 48h ago
 * to reveal whether upcoming weather is trending warmer/cooler or wetter/drier.
 */
object ForecastTrendEngine {

    fun buildTrendAndAnnotateDaily(
        nowEpochSec: Long,
        hourlyConsensus: List<HourlyConsensusPoint>,
        dailyConsensus: List<DailyConsensusPoint>,
        previousRuns: RawPreviousRunsSeries?,
        timeZone: ZoneId = ZoneOffset.UTC,
    ): Pair<ForecastTrendSummary?, List<DailyConsensusPoint>> {
        if (previousRuns == null || previousRuns.points.isEmpty() || hourlyConsensus.isEmpty()) {
            return null to dailyConsensus
        }

        val currentHour = (nowEpochSec / 3600L) * 3600L
        val prevByHour = previousRuns.points.associateBy { it.epochHour }

        // Align next 72h points using Previous Runs self-consistent delta anchored to Millibar consensus
        val slice72 = hourlyConsensus
            .filter { it.epochHour in currentHour..(currentHour + 72 * 3600L) }
            .mapNotNull { cons ->
                val p = prevByHour[cons.epochHour] ?: return@mapNotNull null
                val curT = p.currentTempC ?: cons.tempC
                val curWind = p.currentWindKmh ?: cons.windSpeedKmh
                // Anchor previous-run curves relative to current Millibar consensus so the chart
                // displays shifts cleanly without model-grid elevation or single-model rain offsets:
                val d24T = p.prev24hTempC?.let { curT - it }
                val d48T = p.prev48hTempC?.let { curT - it }
                val rawCurRain = p.currentPrecipMm
                val rawPrev24Rain = p.prev24hPrecipMm
                val (anchoredCurRain, anchoredPrev24Rain) = if (rawCurRain != null && rawPrev24Rain != null) {
                    val deltaRain = rawCurRain - rawPrev24Rain
                    // Preserve exact signed rain delta even when consensus is 0.0 mm vs wetter/drier run
                    val baseCur = max(cons.precipConditionalMm, if (deltaRain > 0.0) deltaRain else 0.0)
                    baseCur to max(0.0, baseCur - deltaRain)
                } else {
                    (rawCurRain ?: cons.precipConditionalMm) to rawPrev24Rain
                }

                PreviousRunHourlyPoint(
                    epochHour = cons.epochHour,
                    currentTempC = cons.tempC,
                    prev24hTempC = d24T?.let { cons.tempC - it },
                    prev48hTempC = d48T?.let { cons.tempC - it },
                    currentPrecipMm = anchoredCurRain,
                    prev24hPrecipMm = anchoredPrev24Rain,
                    prev48hPrecipMm = p.prev48hPrecipMm,
                    currentWindKmh = curWind,
                    prev24hWindKmh = p.prev24hWindKmh,
                )
            }

        if (slice72.size < 6) {
            return null to dailyConsensus
        }

        // Compute 6..48h window shifts (avoiding hour-0 diurnal noise, focusing on tomorrow/day-2)
        val focusWindow = slice72.drop(6).take(42).ifEmpty { slice72 }
        val tempDeltas = focusWindow.mapNotNull { pt ->
            val cur = pt.currentTempC
            val prev = pt.prev24hTempC
            if (cur != null && prev != null) cur - prev else null
        }
        val meanTempDelta = if (tempDeltas.isNotEmpty()) tempDeltas.average() else 0.0
        val maxSignedTempPoint = focusWindow.maxByOrNull { pt ->
            val cur = pt.currentTempC
            val prev = pt.prev24hTempC
            if (cur != null && prev != null) abs(cur - prev) else 0.0
        }
        val maxAbsTempDelta = maxSignedTempPoint?.let {
            val c = it.currentTempC ?: 0.0
            val p = it.prev24hTempC ?: c
            abs(c - p)
        } ?: 0.0

        val curPrecipSum = slice72.sumOf { it.currentPrecipMm ?: 0.0 }
        val prevPrecipSum = slice72.sumOf { it.prev24hPrecipMm ?: (it.currentPrecipMm ?: 0.0) }
        val precipDelta = curPrecipSum - prevPrecipSum

        val direction = when {
            precipDelta >= 3.5 -> ForecastTrendDirection.WETTER
            precipDelta <= -3.5 -> ForecastTrendDirection.DRIER
            meanTempDelta >= 1.0 -> ForecastTrendDirection.WARMER
            meanTempDelta <= -1.0 -> ForecastTrendDirection.COOLER
            else -> ForecastTrendDirection.STABLE
        }

        val headline = when (direction) {
            ForecastTrendDirection.WETTER -> com.millibar.app.domain.i18n.tr(
                "Forecast trended wetter (+${"%.1f".format(precipDelta)} mm vs 24h ago)",
                "Prognose nasser geworden (+${"%.1f".format(precipDelta)} mm ggü. vor 24h)",
                "Previsione più umida (+${"%.1f".format(precipDelta)} mm rispetto a 24h fa)",
            )
            ForecastTrendDirection.DRIER -> com.millibar.app.domain.i18n.tr(
                "Forecast trended drier (${"%.1f".format(precipDelta)} mm vs 24h ago)",
                "Prognose trockener geworden (${"%.1f".format(precipDelta)} mm ggü. vor 24h)",
                "Previsione più asciutta (${"%.1f".format(precipDelta)} mm rispetto a 24h fa)",
            )
            ForecastTrendDirection.WARMER -> com.millibar.app.domain.i18n.tr(
                "Forecast trended warmer (+${"%.1f".format(meanTempDelta)}°C vs 24h ago)",
                "Prognose wärmer geworden (+${"%.1f".format(meanTempDelta)}°C ggü. vor 24h)",
                "Previsione più calda (+${"%.1f".format(meanTempDelta)}°C rispetto a 24h fa)",
            )
            ForecastTrendDirection.COOLER -> com.millibar.app.domain.i18n.tr(
                "Forecast trended cooler (${"%.1f".format(meanTempDelta)}°C vs 24h ago)",
                "Prognose kühler geworden (${"%.1f".format(meanTempDelta)}°C ggü. vor 24h)",
                "Previsione più fresca (${"%.1f".format(meanTempDelta)}°C rispetto a 24h fa)",
            )
            ForecastTrendDirection.STABLE -> com.millibar.app.domain.i18n.tr(
                "Locked-in run-to-run consistency (ΔT ${signed(meanTempDelta)}°C vs 24h ago)",
                "Hohe Lauf-zu-Lauf-Konsistenz (ΔT ${signed(meanTempDelta)}°C ggü. vor 24h)",
                "Elevata coerenza tra i run (ΔT ${signed(meanTempDelta)}°C rispetto a 24h fa)",
            )
        }

        val detail = com.millibar.app.domain.i18n.tr(
            buildString {
                append("72h shift vs yesterday's run: mean temp ${signed(meanTempDelta)}°C ")
                append("(peak shift ${"%.1f".format(maxAbsTempDelta)}°C), ")
                append("72h rain ${"%.1f".format(curPrecipSum)} mm vs ${"%.1f".format(prevPrecipSum)} mm previously.")
            },
            buildString {
                append("72h-Änderung zum gestrigen Lauf: mittl. Temp. ${signed(meanTempDelta)}°C ")
                append("(Spitze ${"%.1f".format(maxAbsTempDelta)}°C), ")
                append("72h-Niederschlag ${"%.1f".format(curPrecipSum)} mm statt zuvor ${"%.1f".format(prevPrecipSum)} mm.")
            },
            buildString {
                append("Variazione 72h rispetto al run di ieri: temp. media ${signed(meanTempDelta)}°C ")
                append("(picco ${"%.1f".format(maxAbsTempDelta)}°C), ")
                append("pioggia 72h ${"%.1f".format(curPrecipSum)} mm contro ${"%.1f".format(prevPrecipSum)} mm precedenti.")
            },
        )

        // Annotate each DailyConsensusPoint in the city's local timezone
        val prevGroupedByDate = previousRuns.points.groupBy {
            Instant.ofEpochSecond(it.epochHour).atZone(timeZone).toLocalDate().toString()
        }
        val updatedDaily = dailyConsensus.map { day ->
            val pts = prevGroupedByDate[day.dateIso].orEmpty()
            val curMax = pts.mapNotNull { it.currentTempC }.maxOrNull()
            val prevMax = pts.mapNotNull { it.prev24hTempC }.maxOrNull()
            val tShift = if (curMax != null && prevMax != null && pts.size >= 6) curMax - prevMax else null

            val pCur = pts.mapNotNull { it.currentPrecipMm }
            val pPrev = pts.mapNotNull { it.prev24hPrecipMm }
            val rShift = if (pCur.size >= 6 && pPrev.size >= 6) pCur.sum() - pPrev.sum() else null

            day.copy(
                tempTrend24hDeltaC = tShift,
                precipTrend24hDeltaMm = rShift,
            )
        }

        return ForecastTrendSummary(
            headline = headline,
            detail = detail,
            sourceLabel = previousRuns.sourceLabel,
            direction = direction,
            meanTempDelta24hC = meanTempDelta,
            maxAbsTempDelta24hC = maxAbsTempDelta,
            totalPrecipDelta24hMm = precipDelta,
            points = slice72,
        ) to updatedDaily
    }

    private fun signed(v: Double): String = "${if (v >= 0.0) "+" else ""}${"%.1f".format(v)}"
}
