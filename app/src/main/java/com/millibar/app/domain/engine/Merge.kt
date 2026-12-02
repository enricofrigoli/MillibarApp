package com.millibar.app.domain.engine

import com.millibar.app.domain.model.RawHourlyPoint

object Merge {
    /**
     * One forecast from several series of the same run (twin names, or near twins such as ICON-CH1 then CH2): for each
     * hour and variable the first series that has a value wins.
     */
    fun points(parts: List<List<RawHourlyPoint>>): List<RawHourlyPoint> {
        if (parts.size <= 1) return parts.firstOrNull().orEmpty()
        val indexed = parts.map { p -> p.associateBy { it.epochHour } }
        return indexed.flatMap { it.keys }.toSortedSet().map { h ->
            val pts = indexed.mapNotNull { it[h] }
            fun <T> first(f: (RawHourlyPoint) -> T?): T? = pts.firstNotNullOfOrNull(f)
            RawHourlyPoint(
                epochHour = h,
                temperature2m = first { it.temperature2m },
                dewPoint2m = first { it.dewPoint2m },
                relativeHumidity2m = first { it.relativeHumidity2m },
                precipitationMm = first { it.precipitationMm },
                precipitationProbPct = first { it.precipitationProbPct },
                snowfallCm = first { it.snowfallCm },
                snowDepthCm = first { it.snowDepthCm },
                windSpeed10mKmh = first { it.windSpeed10mKmh },
                windDirection10mDeg = first { it.windDirection10mDeg },
                windGusts10mKmh = first { it.windGusts10mKmh },
                cloudCoverPct = first { it.cloudCoverPct },
                solarRadiationWm2 = first { it.solarRadiationWm2 },
                freezingLevelM = first { it.freezingLevelM },
                pressureMslHpa = first { it.pressureMslHpa },
                capeJKg = first { it.capeJKg },
                sunshineSec = first { it.sunshineSec },
                isDay = pts.first().isDay,
            )
        }
    }
}
