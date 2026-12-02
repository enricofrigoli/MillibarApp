package com.millibar.app.domain.trust

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Duration
import java.time.Instant
import kotlin.math.abs
import kotlin.math.sin

/** Ported from the dev app (core/src/test: ArchiveTest.kt, TrustServiceTest), without the models-as-witness cases. */
class TrustServiceTest {
    private val now = Instant.parse("2026-07-01T00:00:00Z")
    private fun st(i: Int, h: Double = 100.0 + i) = TrustStation("t:s$i", 49.0 + i * 0.03, 8.0, h)
    private val stations = (0..8).map { st(it) }
    private val hours = (0L until 60 * 24).map { now - Duration.ofHours(60 * 24 - it) }

    /** Weather shared by all, with clear and dull days, plus a small own pattern per station. */
    private fun weather(t: Instant, i: Int): Double {
        val d = t.epochSecond / 86400; val swing = if (d % 3 == 0L) 8.0 else if (d % 3 == 1L) 4.0 else 1.0
        return 15 + 5 * sin(d / 5.0) + swing * sin((t.epochSecond / 3600 % 24 - 9) * Math.PI / 12) + 0.3 * sin(t.epochSecond / 3600.0 * (i + 1)) + i * 0.1
    }

    private fun StationArchive.add(key: String, v: TrustVariable, values: Map<Instant, Double>) = put(mapOf(key to mapOf(v to values.mapKeys { it.key.epochSecond })))

    private fun archive(change: (Int, Instant, Double) -> Double? = { _, _, x -> x }): StationArchive = StationArchive(MemoryStore()).also { a ->
        stations.forEachIndexed { i, s -> a.add(s.key, TrustVariable.TEMPERATURE, hours.mapNotNull { t -> change(i, t, weather(t, i))?.let { t to it } }.toMap()) }
    }

    private fun failed(a: StationArchive, i: Int = 0) = TrustService.rate(stations, a, now)[stations[i].key, TrustVariable.TEMPERATURE]!!
        .let { r -> r.level to r.evidence.filter { it.outcome == Outcome.FAILED }.map { it.check } }

    @Test fun archiveKeepsWhatIsKnownAcrossMidnight() {
        val t0 = Instant.parse("2026-10-24T22:00:00Z"); fun h(n: Long) = t0 + Duration.ofHours(n)
        val a = StationArchive(MemoryStore())
        a.add("k", TrustVariable.TEMPERATURE, (0L..5).associate { h(it) to it.toDouble() })
        a.add("k", TrustVariable.TEMPERATURE, mapOf(h(3) to 30.0))
        val x = a.hours("k", TrustVariable.TEMPERATURE, h(0), h(5))
        assertEquals(listOf(0.0, 1.0, 2.0, 30.0, 4.0, 5.0), x.values.toList()); assertEquals((0L..5).map(::h), x.keys.toList())
        a.prune(h(2)); assertEquals(listOf(2.0, 30.0, 4.0, 5.0), a.hours("k", TrustVariable.TEMPERATURE, h(0), h(5)).values.toList())
        // A point reading stands for the full hour only within ten minutes of it.
        assertEquals(h(1).epochSecond, StationArchive.hourOf(h(1).epochSecond - 540)); assertEquals(null, StationArchive.hourOf(h(1).epochSecond - 1200))
    }

    @Test fun healthyStationsAreGood() {
        val b = TrustService.rate(stations, archive(), now)
        stations.forEach { assertEquals("${it.key} ${b[it.key, TrustVariable.TEMPERATURE]}", TrustLevel.GOOD, b.level(it.key, TrustVariable.TEMPERATURE)) }
        assertEquals(TrustLevel.NOT_VERIFIABLE, b.level(stations[0].key, TrustVariable.RAIN))
    }

    @Test fun aStuckSensorIsFound() = assertTrue(TrustCheck.STUCK in failed(archive { i, t, x -> if (i == 0 && t > now - Duration.ofHours(14)) 12.3 else x }).second)
    @Test fun aSuddenErrorOfFiveDegreesIsFoundTheSameDay() = assertTrue(TrustCheck.NEIGHBOURS in failed(archive { i, t, x -> if (i == 0 && t > now - Duration.ofHours(25)) x + 5 else x }).second)
    @Test fun aNewConstantOffsetOfTwoDegreesIsFoundAsAStep() = assertTrue(TrustCheck.STEP in failed(archive { i, t, x -> if (i == 0 && t > now - Duration.ofDays(14)) x + 2 else x }).second)
    @Test fun aConstantOwnDifferenceIsNoFault() = assertEquals(TrustLevel.GOOD, failed(archive { i, _, x -> if (i == 0) x - 1.5 else x }).first)
    @Test fun aClockTwoHoursLateIsFoundByTheNeighbours() = assertTrue(TrustCheck.SHIFT in failed(archive { i, t, _ -> if (i == 0) weather(t - Duration.ofHours(2), 0) else weather(t, i) }).second)
    @Test fun fourNeighboursAreNotEnough() = assertEquals(TrustLevel.NOT_VERIFIABLE, TrustService.rate(stations.take(5), archive(), now).level(stations[0].key, TrustVariable.TEMPERATURE))

    @Test fun neighboursAtAnotherHeightDoNotCount() {
        val s = stations.mapIndexed { i, x -> if (i == 0) x.copy(elevationM = 900.0) else x }
        assertEquals(TrustLevel.NOT_VERIFIABLE, TrustService.rate(s, archive(), now).level(s[0].key, TrustVariable.TEMPERATURE))
    }

    @Test fun whereEveryStationScattersAnOrdinaryDifferenceIsNoFault() {
        // Each station follows its own weather by a degree or two, as in mountains. One runs a little warm on clear middays.
        fun own(i: Int, t: Instant): Double { val clear = t.epochSecond / 86400 % 3 == 0L && t.epochSecond / 3600 % 24 in 10..14; return if (clear) (i - 4) * 0.6 else 0.0 }
        assertEquals(TrustLevel.GOOD, failed(archive { i, t, x -> x + own(i, t) }, 6).first)
        // The same amount is a fault where the others agree.
        assertEquals(listOf(TrustCheck.OVERHEATING), failed(archive { i, t, x -> if (i == 6) x + own(6, t) else x }, 6).second)
    }

    @Test fun oneNeighbourWithAFaultDoesNotCondemnTheOthers() = assertEquals(TrustLevel.GOOD, failed(archive { i, t, x -> if (i == 0 && t > now - Duration.ofDays(14)) x + 4 else x }, 1).first)

    private fun sun(shift: Long, cloud: Boolean = true) = hours.filter { it > now - Duration.ofDays(12) }.associateWith { t ->
        val q = t - Duration.ofHours(shift)
        (0..5).sumOf { Trust.sunHeight(stations[0].lat, stations[0].lon, q.minusSeconds(300L + 600 * it)) } / 6 * 1000 * (if (cloud) 0.5 + 0.5 * abs(sin(t.epochSecond / 7000.0)) else 1.0)
    }

    @Test fun theSunRevealsAWrongClockWithoutAnyNeighbour() {
        for (k in -2L..2) assertEquals(if (k == 0L) Evidence(TrustCheck.CLOCK, Outcome.PASSED, 0.0) else Evidence(TrustCheck.CLOCK, Outcome.FAILED, k.toDouble()), TrustService.clock(stations[0], sun(k)))
        assertEquals(Outcome.NOT_POSSIBLE, TrustService.clock(stations[0], sun(1).entries.take(100).associate { it.key to it.value }).outcome)
    }

    @Test fun aWrongClockMakesEveryVariableSuspect() {
        val a = archive(); a.add(stations[0].key, TrustVariable.RADIATION, sun(1))
        val b = TrustService.rate(stations, a, now)
        for (v in TrustVariable.entries) assertTrue("$v", b.suspect(stations[0].key, v))
        assertFalse(b.suspect(stations[1].key, TrustVariable.TEMPERATURE))
    }

    @Test fun aBlockedRainGaugeIsFoundADryMonthProvesNothing() {
        fun rate(factor: Double, amount: Double): TrustLevel {
            val a = StationArchive(MemoryStore())
            stations.forEachIndexed { i, s -> a.add(s.key, TrustVariable.RAIN, hours.filter { it > now - Duration.ofDays(30) }.associateWith { t -> if (t.epochSecond / 3600 % 40 == 0L) amount * (if (i == 0) factor else 1.0) else 0.0 }) }
            return TrustService.rate(stations, a, now).level(stations[0].key, TrustVariable.RAIN)
        }
        assertEquals(TrustLevel.SUSPECT, rate(0.0, 3.0)); assertEquals(TrustLevel.SUSPECT, rate(8.0, 3.0)); assertEquals(TrustLevel.GOOD, rate(0.6, 3.0)); assertEquals(TrustLevel.NOT_VERIFIABLE, rate(0.0, 0.1))
    }

    @Test fun suspectStationsLeaveThePool() {
        val now = 1_800_000_000L
        val st = (0..6).map { i ->
            com.millibar.app.domain.model.LiveStationReading("dwd_$i", "s$i", com.millibar.app.domain.model.LiveStationKind.DWD_SYNOP, 49.0 + i * 0.05, 8.0, 100.0, 5.0 + i, now, temperatureC = 10.0)
        }
        val book = TrustBook.EMPTY.with(mapOf("dwd_2" to Evidence(TrustCheck.NOW, Outcome.FAILED, 12.0)))
        assertEquals(st.map { it.id }, com.millibar.app.domain.engine.StationErrors.candidates(st, now).map { it.id })
        assertEquals(st.map { it.id } - "dwd_2", com.millibar.app.domain.engine.StationErrors.candidates(st, now, book).map { it.id })
    }

    @Test fun aGrossErrorNowMakesASuspectWithoutHistory() {
        val b = TrustBook.EMPTY.with(mapOf(stations[0].key to Evidence(TrustCheck.NEIGHBOURS, Outcome.FAILED, 20.0)))
        assertTrue(b.suspect(stations[0].key, TrustVariable.TEMPERATURE)); assertFalse(b.suspect(stations[1].key, TrustVariable.TEMPERATURE))
    }
}
