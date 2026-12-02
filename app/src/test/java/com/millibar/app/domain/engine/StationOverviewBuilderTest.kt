package com.millibar.app.domain.engine

import com.millibar.app.domain.model.LiveStationKind
import com.millibar.app.domain.model.LiveStationReading
import com.millibar.app.domain.model.StationUse
import com.millibar.app.domain.trust.TrustBook
import com.millibar.app.domain.trust.TrustStation
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class StationOverviewBuilderTest {
    private val now = 1_780_002_000L
    private val place = Site("place", 49.4, 8.69, 110.0)
    private fun st(id: String, km: Double, kind: LiveStationKind = LiveStationKind.DWD_SYNOP, age: Long = 1200, elev: Double? = 110.0) =
        LiveStationReading(id, id, kind, 49.4 + km / 111.0, 8.69, elev, km, now - age, temperatureC = 5.0)

    @Test
    fun theReasonsMatchTheSelection() {
        val stations = listOf(st("a", 5.0), st("b", 12.0), st("old", 8.0, age = 4 * 3600), st("far", 70.0), st("street", 3.0, LiveStationKind.CITIZEN_CLUSTER), st("noheight", 9.0, elev = null))
        val (picked, status) = StationErrors.assess(stations, now)
        assertEquals(StationErrors.candidates(stations, now), picked)
        assertEquals(StationErrors.PoolStatus.PICKED, status["a"])
        assertEquals(StationErrors.PoolStatus.TOO_OLD, status["old"])
        assertEquals(StationErrors.PoolStatus.TOO_FAR, status["far"])
        assertEquals(StationErrors.PoolStatus.NOT_OFFICIAL, status["street"])
        assertEquals(StationErrors.PoolStatus.NO_HEIGHT, status["noheight"])
        assertEquals(stations.map { it.id }.toSet(), status.keys)
    }

    @Test
    fun correctingStationsShareTheWholeCorrection() {
        val stations = (1..6).map { st("s$it", it * 6.0) } + st("street", 2.0, LiveStationKind.CITIZEN_CLUSTER)
        val (picked, status) = StationErrors.assess(stations, now)
        val samples = picked.map { CurrentAdjustment.Sample(Site(it.id, it.lat, it.lon, it.elevationM!!), 6.0, 5.0, it.observedAtEpochSec) }
        val archived = listOf(TrustStation("s1", 0.0, 0.0, 0.0, "dup"), TrustStation("dwd_99", 49.6, 8.69, 300.0, "Archived"))
        val volunteers = listOf(st("mnw", 4.0, LiveStationKind.CITIZEN_CLUSTER))
        val o = StationOverviewBuilder.build(place, stations, setOf("s1"), status, samples, now, TrustBook.EMPTY, true, archived, volunteers)

        val correcting = o.entries.filter { it.use == StationUse.CORRECTING }
        assertEquals(6, correcting.size)
        assertEquals(1.0, correcting.sumOf { it.correctionShare!! }, 1e-9)
        assertEquals(6, o.correctionStations)
        assertTrue(o.correctionShiftC!! > 0.5)
        assertEquals("NOT_OFFICIAL", o.entries.single { it.id == "street" }.reason)
        // An archived station already fetched live appears once; an archive-only one is a neighbour in the checks.
        assertEquals(1, o.entries.count { it.id == "s1" })
        assertTrue(o.entries.single { it.id == "s1" }.shown)
        o.entries.single { it.id == "dwd_99" }.let { assertEquals(StationUse.CHECKED_ONLY, it.use); assertEquals(LiveStationKind.DWD_SYNOP, it.kind) }
        assertEquals(StationUse.VOLUNTEER, o.entries.single { it.id == "mnw" }.use)
    }

    @Test
    fun fewerThanFiveStationsCorrectNothing() {
        val stations = (1..3).map { st("s$it", it * 6.0) }
        val (picked, status) = StationErrors.assess(stations, now)
        val samples = picked.map { CurrentAdjustment.Sample(Site(it.id, it.lat, it.lon, it.elevationM!!), 6.0, 5.0, it.observedAtEpochSec) }
        val o = StationOverviewBuilder.build(place, stations, emptySet(), status, samples, now, TrustBook.EMPTY, false)
        assertNull(o.correctionShiftC)
        assertTrue(o.entries.all { it.use == StationUse.PICKED_NO_CORRECTION })
    }
}
