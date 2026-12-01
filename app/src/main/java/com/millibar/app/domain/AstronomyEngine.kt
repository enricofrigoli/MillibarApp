package com.millibar.app.domain

import com.millibar.app.domain.model.AstronomySummary
import com.millibar.app.domain.model.MoonPhaseInfo
import com.millibar.app.domain.model.TerrainHorizonProfile
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZoneOffset
import kotlin.math.acos
import kotlin.math.asin
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.PI
import kotlin.math.roundToInt
import kotlin.math.roundToLong
import kotlin.math.sin
import kotlin.math.tan

/**
 * 100% offline NOAA / Jean Meeus solar & lunar orbital calculator.
 * Computes exact sunrise, sunset, civil twilight, solar noon, live sun elevation/azimuth,
 * daylight length, daily daylight delta vs. yesterday, lunar illumination, and optional
 * 3D mountain-horizon sunrise/sunset shading when a cached DEM horizon profile is provided.
 */
object AstronomyEngine {

    private const val SYNODIC_MONTH_DAYS = 29.530588853
    // Known reference New Moon: 2000-01-06 18:14 UTC (Epoch 947182440)
    private const val REF_NEW_MOON_EPOCH_SEC = 947_182_440L

    fun compute(
        lat: Double,
        lon: Double,
        nowEpochSec: Long,
        timeZone: ZoneId = ZoneId.systemDefault(),
        horizon: TerrainHorizonProfile? = null,
    ): AstronomySummary {
        val localDate = Instant.ofEpochSecond(nowEpochSec).atZone(timeZone).toLocalDate()
        val todayEvents = computeDaySolarEvents(lat, lon, localDate)
        val yesterdayEvents = computeDaySolarEvents(lat, lon, localDate.minusDays(1))

        val deltaSec = (todayEvents.daylightExactSec - yesterdayEvents.daylightExactSec).roundToLong()
        val (curElev, curAz) = solarPositionAt(lat, lon, nowEpochSec)

        val isSunUp = if (todayEvents.sunriseEpochSec != null && todayEvents.sunsetEpochSec != null) {
            nowEpochSec in todayEvents.sunriseEpochSec..todayEvents.sunsetEpochSec
        } else {
            curElev > -0.833
        }

        val arcProgress = if (todayEvents.sunriseEpochSec != null &&
            todayEvents.sunsetEpochSec != null &&
            todayEvents.sunsetEpochSec > todayEvents.sunriseEpochSec
        ) {
            ((nowEpochSec - todayEvents.sunriseEpochSec).toDouble() /
                (todayEvents.sunsetEpochSec - todayEvents.sunriseEpochSec).toDouble())
                .toFloat()
                .coerceIn(0f, 1f)
        } else {
            0.5f
        }

        val moon = computeMoonPhase(nowEpochSec)
        val terrainSun = computeTerrainHorizonSun(
            lat = lat,
            lon = lon,
            sunriseEpochSec = todayEvents.sunriseEpochSec,
            sunsetEpochSec = todayEvents.sunsetEpochSec,
            horizon = horizon,
        )

        return AstronomySummary(
            civilDawnEpochSec = todayEvents.civilDawnEpochSec,
            sunriseEpochSec = todayEvents.sunriseEpochSec,
            solarNoonEpochSec = todayEvents.solarNoonEpochSec,
            sunsetEpochSec = todayEvents.sunsetEpochSec,
            civilDuskEpochSec = todayEvents.civilDuskEpochSec,
            goldenHourStartEpochSec = todayEvents.goldenHourStartEpochSec,
            daylightSeconds = todayEvents.daylightExactSec.roundToLong(),
            daylightDeltaVsYesterdaySec = deltaSec,
            currentSunElevationDeg = curElev,
            currentSunAzimuthDeg = curAz,
            maxSunElevationDeg = todayEvents.maxElevationDeg,
            sunArcProgress = arcProgress,
            isSunUp = isSunUp,
            moon = moon,
            terrainSunriseEpochSec = terrainSun?.first,
            terrainSunsetEpochSec = terrainSun?.second,
            terrainDaylightSeconds = terrainSun?.third,
            maxBlockingPeakAngleDeg = horizon?.horizonAnglesDeg?.maxOrNull() ?: 0.0,
        )
    }

    /**
     * Intersects the sun's daily trajectory with the 360° mountain horizon skyline (15° azimuth rays)
     * to compute actual valley-floor first direct sunlight and last direct sunlight.
     */
    private fun computeTerrainHorizonSun(
        lat: Double,
        lon: Double,
        sunriseEpochSec: Long?,
        sunsetEpochSec: Long?,
        horizon: TerrainHorizonProfile?,
    ): Triple<Long?, Long?, Long>? {
        val angles = horizon?.horizonAnglesDeg ?: return null
        if (angles.size < 8 || sunriseEpochSec == null || sunsetEpochSec == null) return null
        if (sunsetEpochSec <= sunriseEpochSec) return null
        // Skip flat terrain (< 2° max ridge angle)
        if ((angles.maxOrNull() ?: 0.0) < 2.0) return null

        fun isSunVisible(epochSec: Long): Boolean {
            val (elev, az) = solarPositionAt(lat, lon, epochSec)
            val blockDeg = interpolateHorizonAngle(angles, az)
            return elev > blockDeg
        }

        var firstLit: Long? = null
        var lastLit: Long? = null
        var t = sunriseEpochSec
        while (t <= sunsetEpochSec) {
            if (isSunVisible(t)) {
                if (firstLit == null) firstLit = t
                lastLit = t
            }
            t += 120L
        }
        if (firstLit == null || lastLit == null) {
            return Triple(null, null, 0L)
        }

        // Refine sunrise & sunset boundaries to 30-second precision
        var refinedStart: Long = firstLit
        var probe = (firstLit - 120L).coerceAtLeast(sunriseEpochSec)
        while (probe <= firstLit) {
            if (isSunVisible(probe)) {
                refinedStart = probe
                break
            }
            probe += 30L
        }

        var refinedEnd: Long = lastLit
        probe = (lastLit + 120L).coerceAtMost(sunsetEpochSec)
        while (probe >= lastLit) {
            if (isSunVisible(probe)) {
                refinedEnd = probe
                break
            }
            probe -= 30L
        }

        val daylight = (refinedEnd - refinedStart).coerceAtLeast(0L)
        return Triple(refinedStart, refinedEnd, daylight)
    }

    /** Linearly interpolates the blocking mountain elevation angle (degrees) for any azimuth in [0, 360). */
    fun interpolateHorizonAngle(horizonAnglesDeg: List<Double>, azimuthDeg: Double): Double {
        val n = horizonAnglesDeg.size
        if (n == 0) return 0.0
        val normAz = ((azimuthDeg % 360.0) + 360.0) % 360.0
        val step = 360.0 / n
        val exactIdx = normAz / step
        val i0 = floor(exactIdx).toInt() % n
        val i1 = (i0 + 1) % n
        val frac = exactIdx - floor(exactIdx)
        return horizonAnglesDeg[i0] * (1.0 - frac) + horizonAnglesDeg[i1] * frac
    }

    private data class DaySolarEvents(
        val civilDawnEpochSec: Long?,
        val sunriseEpochSec: Long?,
        val solarNoonEpochSec: Long,
        val sunsetEpochSec: Long?,
        val civilDuskEpochSec: Long?,
        val goldenHourStartEpochSec: Long?,
        val daylightExactSec: Double,
        val maxElevationDeg: Double,
    )

    private fun computeDaySolarEvents(
        lat: Double,
        lon: Double,
        date: LocalDate,
    ): DaySolarEvents {
        val midnightUtcSec = date.atStartOfDay(ZoneOffset.UTC).toEpochSecond()
        // Evaluate orbital elements near local solar noon (~12:00 UTC - lon/15h)
        val approxNoonSec = midnightUtcSec + ((12.0 - lon / 15.0) * 3600.0).roundToLong()
        val (declRad, eqTimeMin) = solarDeclinationAndEqTime(approxNoonSec)

        val noonUtcMinutes = 720.0 - 4.0 * lon - eqTimeMin
        val solarNoonSec = midnightUtcSec + (noonUtcMinutes * 60.0).roundToLong()

        val latRad = Math.toRadians(lat.coerceIn(-89.8, 89.8))
        val maxElevSin = (sin(latRad) * sin(declRad) + cos(latRad) * cos(declRad)).coerceIn(-1.0, 1.0)
        val maxElevDeg = Math.toDegrees(asin(maxElevSin))

        fun eventPairSeconds(altitudeDeg: Double): Pair<Double, Double>? {
            val h0 = Math.toRadians(altitudeDeg)
            val cosOmega = (sin(h0) - sin(latRad) * sin(declRad)) / (cos(latRad) * cos(declRad))
            if (cosOmega < -1.0 || cosOmega > 1.0) return null
            val omegaDeg = Math.toDegrees(acos(cosOmega))
            val deltaSeconds = omegaDeg * 4.0 * 60.0
            val centerSec = midnightUtcSec + noonUtcMinutes * 60.0
            return (centerSec - deltaSeconds) to (centerSec + deltaSeconds)
        }

        val riseSet = eventPairSeconds(-0.833)
        val civil = eventPairSeconds(-6.0)
        val golden = eventPairSeconds(6.0)

        val daylightExact = when {
            riseSet != null -> (riseSet.second - riseSet.first).coerceAtLeast(0.0)
            maxElevDeg > -0.833 -> 86_400.0 // Polar day
            else -> 0.0 // Polar night
        }

        return DaySolarEvents(
            civilDawnEpochSec = civil?.first?.roundToLong(),
            sunriseEpochSec = riseSet?.first?.roundToLong(),
            solarNoonEpochSec = solarNoonSec,
            sunsetEpochSec = riseSet?.second?.roundToLong(),
            civilDuskEpochSec = civil?.second?.roundToLong(),
            goldenHourStartEpochSec = golden?.second?.roundToLong(),
            daylightExactSec = daylightExact,
            maxElevationDeg = maxElevDeg,
        )
    }

    /** Returns (elevationDeg, azimuthDeg) for an arbitrary UTC epoch second. */
    fun solarPositionAt(lat: Double, lon: Double, epochSec: Long): Pair<Double, Double> {
        val (declRad, eqTimeMin) = solarDeclinationAndEqTime(epochSec)
        val utcSecondsInDay = ((epochSec % 86_400L) + 86_400L) % 86_400L
        val utcMinutes = utcSecondsInDay / 60.0
        var trueSolarTimeMin = (utcMinutes + eqTimeMin + 4.0 * lon) % 1440.0
        if (trueSolarTimeMin < 0) trueSolarTimeMin += 1440.0

        val hourAngleDeg = if (trueSolarTimeMin / 4.0 < 0) {
            trueSolarTimeMin / 4.0 + 180.0
        } else {
            trueSolarTimeMin / 4.0 - 180.0
        }
        val haRad = Math.toRadians(hourAngleDeg)
        val latRad = Math.toRadians(lat.coerceIn(-89.8, 89.8))

        val sinElev = (sin(latRad) * sin(declRad) + cos(latRad) * cos(declRad) * cos(haRad))
            .coerceIn(-1.0, 1.0)
        val elevRad = asin(sinElev)
        val elevDeg = Math.toDegrees(elevRad)

        val cosAz = ((sin(declRad) - sin(latRad) * sinElev) / (cos(latRad) * cos(elevRad).coerceAtLeast(1e-6)))
            .coerceIn(-1.0, 1.0)
        var azDeg = Math.toDegrees(acos(cosAz))
        if (hourAngleDeg > 0.0) {
            azDeg = (360.0 - azDeg) % 360.0
        }
        return elevDeg to azDeg
    }

    /** NOAA Julian-century solar declination (rad) and equation of time (minutes). */
    private fun solarDeclinationAndEqTime(epochSec: Long): Pair<Double, Double> {
        val jd = epochSec / 86_400.0 + 2_440_587.5
        val t = (jd - 2_451_545.0) / 36_525.0

        var l0 = (280.46646 + t * (36_000.76983 + 0.0003032 * t)) % 360.0
        if (l0 < 0) l0 += 360.0
        val mDeg = 357.52911 + t * (35_999.05029 - 0.0001537 * t)
        val mRad = Math.toRadians(mDeg)
        val e = 0.016708634 - t * (0.000042037 + 0.0000001267 * t)

        val center = sin(mRad) * (1.914602 - t * (0.004817 + 0.000014 * t)) +
            sin(2.0 * mRad) * (0.019993 - 0.000101 * t) +
            sin(3.0 * mRad) * 0.000289
        val trueLong = l0 + center
        val omega = 125.04 - 1934.136 * t
        val lambdaRad = Math.toRadians(trueLong - 0.00569 - 0.00478 * sin(Math.toRadians(omega)))

        val meanObliq = 23.0 + (26.0 + (21.448 - t * (46.815 + t * (0.00059 - t * 0.001813))) / 60.0) / 60.0
        val epsRad = Math.toRadians(meanObliq + 0.00256 * cos(Math.toRadians(omega)))

        val declRad = asin((sin(epsRad) * sin(lambdaRad)).coerceIn(-1.0, 1.0))

        val y = tan(epsRad / 2.0).let { it * it }
        val l0Rad = Math.toRadians(l0)
        val eqTimeRad = y * sin(2.0 * l0Rad) -
            2.0 * e * sin(mRad) +
            4.0 * e * y * sin(mRad) * cos(2.0 * l0Rad) -
            0.5 * y * y * sin(4.0 * l0Rad) -
            1.25 * e * e * sin(2.0 * mRad)
        val eqTimeMin = 4.0 * Math.toDegrees(eqTimeRad)

        return declRad to eqTimeMin
    }

    fun computeMoonPhase(epochSec: Long): MoonPhaseInfo {
        val elapsedDays = (epochSec - REF_NEW_MOON_EPOCH_SEC) / 86_400.0
        var cycleFrac = (elapsedDays / SYNODIC_MONTH_DAYS) - floor(elapsedDays / SYNODIC_MONTH_DAYS)
        if (cycleFrac < 0.0) cycleFrac += 1.0
        val ageDays = cycleFrac * SYNODIC_MONTH_DAYS
        val illum = ((1.0 - cos(2.0 * PI * cycleFrac)) / 2.0 * 100.0).roundToInt().coerceIn(0, 100)
        val waxing = cycleFrac < 0.5

        val phaseName = when {
            cycleFrac < 0.03 || cycleFrac >= 0.97 -> com.millibar.app.domain.i18n.tr("New Moon", "Neumond", "Luna nuova")
            cycleFrac < 0.22 -> com.millibar.app.domain.i18n.tr("Waxing Crescent", "Zunehmende Sichel", "Luna crescente")
            cycleFrac < 0.28 -> com.millibar.app.domain.i18n.tr("First Quarter", "Erstes Viertel", "Primo quarto")
            cycleFrac < 0.47 -> com.millibar.app.domain.i18n.tr("Waxing Gibbous", "Zunehmender Mond", "Gibbosa crescente")
            cycleFrac < 0.53 -> com.millibar.app.domain.i18n.tr("Full Moon", "Vollmond", "Luna piena")
            cycleFrac < 0.72 -> com.millibar.app.domain.i18n.tr("Waning Gibbous", "Abnehmender Mond", "Gibbosa calante")
            cycleFrac < 0.78 -> com.millibar.app.domain.i18n.tr("Last Quarter", "Letztes Viertel", "Ultimo quarto")
            else -> com.millibar.app.domain.i18n.tr("Waning Crescent", "Abnehmende Sichel", "Luna calante")
        }

        return MoonPhaseInfo(
            phaseName = phaseName,
            illuminationPct = illum,
            synodicAgeDays = ageDays,
            isWaxing = waxing,
        )
    }
}
