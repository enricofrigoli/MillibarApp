package com.millibar.app.domain.trust

import com.millibar.app.domain.AstronomyEngine
import com.millibar.app.domain.CalibrationEngine
import kotlinx.serialization.Serializable
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneOffset
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.sin

/*
 * Ported from the dev weather app (weatherapp/app-src/core: Trust.kt, TrustService.kt, Archive.kt, Checks.kt).
 * Not ported: the models as witnesses for stations without five neighbours (dev app TrustCheck.MODELS). It needs an
 * archive of the models' forecasts at every station, which Millibar does not keep; such stations stay "not verifiable".
 */

enum class TrustLevel { GOOD, SUSPECT, NOT_VERIFIABLE }

/**
 * [CLOCK]: radiation against the sun's height, which only a wrong clock can shift. [SHIFT]: the whole daily temperature
 * curve shifted against the neighbours (likely a wrong clock; Millibar names what it measured). [NOW]: the current reading
 * alone is a gross error against the neighbours (StationErrors.grossErrors); needs no history.
 */
enum class TrustCheck { STUCK, NEIGHBOURS, STEP, OVERHEATING, CLOCK, RAIN_TOTAL, NOW, SHIFT }

enum class Outcome { PASSED, FAILED, NOT_POSSIBLE }

/** What the archive keeps per station: hourly values on the full UTC hour. */
enum class TrustVariable { TEMPERATURE, RAIN, RADIATION }

/** [amount]: degrees for temperature checks (positive = station too warm), hours for the clock (positive = labels too late), ratio for rain. */
@Serializable
data class Evidence(val check: TrustCheck, val outcome: Outcome, val amount: Double? = null)

/** [neighbours]: comparable stations. [days]: days of the station's own history. */
@Serializable
data class Rating(val level: TrustLevel, val evidence: List<Evidence>, val neighbours: Int, val days: Int)

/** A station for the checks. [key] is stable across refreshes (network and id), see StationArchive. */
@Serializable
data class TrustStation(val key: String, val lat: Double, val lon: Double, val elevationM: Double?, val name: String? = null) {
    fun metresTo(o: TrustStation) = CalibrationEngine.haversineKm(lat, lon, o.lat, o.lon) * 1000.0
}

/** Ratings per station and variable. A station without a rating is not verifiable, never good. */
class TrustBook(private val ratings: Map<String, Map<TrustVariable, Rating>> = emptyMap()) {
    operator fun get(key: String, v: TrustVariable): Rating? = ratings[key]?.get(v)
    fun level(key: String, v: TrustVariable): TrustLevel = get(key, v)?.level ?: TrustLevel.NOT_VERIFIABLE
    fun suspect(key: String, v: TrustVariable) = level(key, v) == TrustLevel.SUSPECT
    val size: Int get() = ratings.size
    /** Keys of the stations held under suspicion for [v]. */
    fun suspects(v: TrustVariable = TrustVariable.TEMPERATURE): Set<String> = ratings.filterValues { it[v]?.level == TrustLevel.SUSPECT }.keys

    /** Adds a failure seen in the current readings (a gross error against the neighbours). It does not need a history. */
    fun with(failures: Map<String, Evidence>): TrustBook = if (failures.isEmpty()) this else TrustBook(ratings + failures.map { (key, e) ->
        val old = ratings[key].orEmpty(); val t = old[TrustVariable.TEMPERATURE]
        key to old + (TrustVariable.TEMPERATURE to Rating(TrustLevel.SUSPECT, t?.evidence.orEmpty().filter { it.check != e.check } + e, t?.neighbours ?: 0, t?.days ?: 0))
    })

    companion object { val EMPTY = TrustBook() }
}

/** [overheating]: how much warmer the station runs on clear middays than on dull ones, against its neighbours. */
data class TrustResult(val level: TrustLevel, val overheating: Double?, val reason: String)

/**
 * Looks for a sensor that overheats in the sun. Tested by the dev app in Phase 0 on 47 stations: a limit of 1.0° found all
 * added errors of 2° in two held-out regions with 0–7% false alarms, but only about half of the errors of 1°.
 * It cannot prove that a station is right.
 */
object Trust {
    const val LIMIT = 1.0
    const val NEIGHBOURS = 5
    private const val CLEAR_DAYS = 10

    /** Hourly temperatures in UTC. The neighbours alone decide which days were clear, so the station cannot influence it. */
    fun overheating(station: Map<Instant, Double>, neighbours: List<Map<Instant, Double>>, typical: Double = 0.0): TrustResult {
        if (neighbours.size < NEIGHBOURS) return TrustResult(TrustLevel.NOT_VERIFIABLE, null, "only ${neighbours.size} comparable neighbours")
        val times = neighbours.flatMap { it.keys }.toSet()
        val range = HashMap<LocalDate, Double>()
        for ((d, hours) in times.groupBy { it.atZone(ZoneOffset.UTC).toLocalDate() }) {
            val r = neighbours.mapNotNull { n -> hours.mapNotNull { n[it] }.takeIf { it.size >= 20 }?.let { it.max() - it.min() } }
            if (r.size >= 3) range[d] = median(r)
        }
        // Compare within 30-day blocks so that seasons are not mistaken for weather.
        val clear = HashSet<LocalDate>(); val dull = HashSet<LocalDate>()
        for ((_, days) in range.keys.groupBy { it.toEpochDay() / 30 }) {
            val s = days.map { range.getValue(it) }.sorted()
            val low = s[(s.size - 1) / 3]; val high = s[2 * (s.size - 1) / 3]
            if (high <= low) continue
            days.forEach { d -> val x = range.getValue(d); if (x >= high) clear += d else if (x <= low) dull += d }
        }
        fun difference(days: Set<LocalDate>): Double? = times.mapNotNull { t ->
            val z = t.atZone(ZoneOffset.UTC)
            if (z.hour !in 10..14 || z.toLocalDate() !in days) return@mapNotNull null
            val n = neighbours.mapNotNull { it[t] }
            station[t]?.takeIf { n.size >= 3 }?.let { it - median(n) }
        }.takeIf { it.size >= CLEAR_DAYS * 3 }?.let(::median)

        val c = difference(clear); val d = difference(dull)
        if (c == null || d == null) return TrustResult(TrustLevel.NOT_VERIFIABLE, null, "too few clear and dull days")
        val x = c - d - typical
        return if (abs(x) > LIMIT) TrustResult(TrustLevel.SUSPECT, x, "runs %.1f° %s on clear days than its neighbours".format(abs(x), if (x > 0) "warmer" else "cooler"))
        else TrustResult(TrustLevel.GOOD, x, "agrees with ${neighbours.size} neighbours on clear and dull days")
    }

    /** Sine of the sun's height, 0 at night. Without clouds the radiation on flat ground follows it. */
    fun sunHeight(lat: Double, lon: Double, t: Instant): Double =
        max(0.0, sin(Math.toRadians(AstronomyEngine.solarPositionAt(lat, lon, t.epochSecond).first)))

    internal fun median(v: List<Double>): Double = v.sorted().let { if (it.size % 2 == 1) it[it.size / 2] else (it[it.size / 2 - 1] + it[it.size / 2]) / 2 }
}
