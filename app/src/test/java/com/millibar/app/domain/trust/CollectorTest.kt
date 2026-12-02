package com.millibar.app.domain.trust

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Duration
import java.time.Instant

/** Ported from the dev app (ArchiveTest, collector cases). */
class CollectorTest {
    private val t0 = Instant.parse("2026-10-24T22:00:00Z")
    private fun h(n: Long) = t0 + Duration.ofHours(n)

    private class Fake(override val reach: Duration = Duration.ofDays(9), override val slice: Duration = Duration.ofHours(60)) : HistorySource {
        val asked = ArrayList<Pair<Instant, Instant>>(); var failAt = -1
        override val id = "fake"
        override fun covers(lat: Double, lon: Double) = true
        override suspend fun past(lat: Double, lon: Double, from: Instant, to: Instant): Pair<List<TrustStation>, StationHours> {
            if (asked.size == failAt) throw java.io.IOException("down")
            asked += from to to
            return emptyList<TrustStation>() to emptyMap()
        }
    }

    private fun run(f: Fake, at: Instant, marks: Map<String, Collector.Mark>, far: Boolean) = runBlocking {
        Collector(listOf(f), StationArchive(MemoryStore())) { at }.run(45.9, 10.2, marks, far)
    }

    @Test fun firstFillingWithoutWifiTakes30HoursAndRemembersTheRest() {
        val f = Fake()
        val r1 = run(f, h(0), emptyMap(), far = false)
        assertEquals(listOf(h(0) - Duration.ofHours(30) to h(0)), f.asked); assertEquals(Collector.Mark(h(0), Instant.EPOCH), r1.marks["fake"])
        f.asked.clear(); val r2 = run(f, h(6), r1.marks, far = false)
        assertEquals(listOf(h(-2) to h(6)), f.asked); assertEquals(Collector.Mark(h(6), Instant.EPOCH), r2.marks["fake"])
        // Wi-Fi: everything the network still serves, in allowed pieces, without holes.
        f.asked.clear(); val r3 = run(f, h(12), r2.marks, far = true)
        assertEquals(h(12) - Duration.ofDays(9), f.asked.first().first); assertEquals(h(12), f.asked.last().second)
        f.asked.zipWithNext().forEach { (x, y) -> assertEquals(x.second, y.first) }; assertTrue(f.asked.all { Duration.between(it.first, it.second) <= f.slice })
        assertEquals(Collector.Mark(h(12), null), r3.marks["fake"])
        f.asked.clear(); run(f, h(18), r3.marks, far = false)
        assertEquals(listOf(h(10) to h(18)), f.asked)
    }

    @Test fun aLongAbsenceLeavesAGapThatWifiCloses() {
        val f = Fake(); val m = mapOf("fake" to Collector.Mark(h(0), null))
        val r = run(f, h(100), m, far = false)
        assertEquals(listOf(h(70) to h(100)), f.asked); assertEquals(Collector.Mark(h(100), h(0)), r.marks["fake"])
        f.asked.clear(); run(f, h(101), r.marks, far = true)
        assertEquals(h(-2), f.asked.first().first); assertEquals(h(101), f.asked.last().second)
    }

    @Test fun aFailureInTheMiddleContinuesThereNextTime() {
        val f = Fake(); f.failAt = 2
        val r = run(f, h(0), emptyMap(), far = true)
        assertEquals(1, r.problems.size); assertEquals(f.asked.last().second, r.marks.getValue("fake").gapFrom)
        f.failAt = -1; val before = f.asked.last().second; f.asked.clear(); run(f, h(1), r.marks, far = true)
        assertEquals(before - Duration.ofHours(2), f.asked.first().first)
    }
}
