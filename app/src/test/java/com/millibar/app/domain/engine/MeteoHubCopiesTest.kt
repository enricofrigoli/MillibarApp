package com.millibar.app.domain.engine

import com.millibar.app.domain.CalibrationEngine
import com.millibar.app.domain.model.LiveStationKind
import com.millibar.app.domain.model.LiveStationReading
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class MeteoHubCopiesTest {
    private val now = 1_796_335_200L // 3 Dec 2026 22:00 UTC

    private fun reading(id: String, lat: Double, lon: Double, h: Double, t: Double, ageMin: Long, km: Double, rh: Double? = null) = LiveStationReading(
        id = id, name = id, kind = LiveStationKind.ITALIAN_ARPA, lat = lat, lon = lon, elevationM = h, distanceKm = km,
        observedAtEpochSec = now - ageMin * 60, temperatureC = t, relativeHumidityPct = rh,
    )

    // Val Camonica, 3 Dec 2026 evening: ARPA Lombardia's open data 4 to 5 hours late, the MeteoHub copies under an hour.
    private val arpaBienno = reading("arpa_lom_1", 45.9353, 10.2967, 472.0, 5.1, 270, 5.2, rh = 80.0)
    private val mhBienno = reading("mh_dpcn-lombardia_45.9361_10.2961", 45.9361, 10.2961, 471.0, 3.7, 25, 5.2)
    private val mhCapo = reading("mh_dpcn-lombardia_46.03_10.34", 46.03, 10.34, 367.0, -2.3, 35, 14.9)
    private val mhLozio = reading("mh_dpcn-lombardia_45.98_10.26", 45.98, 10.26, 981.0, 6.5, 35, 7.8)
    private val mhLagoVacca = reading("mh_dpcn-lombardia_45.86_10.42", 45.86, 10.42, 2413.0, 0.1, 55, 17.3)

    @Test
    fun takesTheNewerTemperatureOfTheCopyAndDropsOlderHumidity() {
        val f = MeteoHubCopies.freshen(arpaBienno, listOf(mhBienno, mhLozio))
        assertEquals(3.7, f.temperatureC!!, 1e-9)
        assertEquals(mhBienno.observedAtEpochSec, f.observedAtEpochSec)
        assertNull(f.relativeHumidityPct)
        assertEquals(arpaBienno.id, f.id)
        // No copy, or an older copy: unchanged.
        assertEquals(arpaBienno, MeteoHubCopies.freshen(arpaBienno, listOf(mhLozio)))
        assertEquals(arpaBienno, MeteoHubCopies.freshen(arpaBienno, listOf(mhBienno.copy(observedAtEpochSec = now - 280 * 60))))
    }

    @Test
    fun findsTheInversionFromMeteoHubStationsNearThePlaceHeight() {
        val stale = listOf(arpaBienno) // the regional readings alone are too old for the estimate
        assertNull(CalibrationEngine.estimateLiveLapseRate(stale, now))
        val extra = MeteoHubCopies.lapseCandidates(listOf(mhBienno, mhCapo, mhLozio, mhLagoVacca), placeElevationM = 240.0) { false }
        assertTrue(mhLagoVacca !in extra) // 2,173 m above the place: another layer
        val est = CalibrationEngine.estimateLiveLapseRate(stale + extra, now)
        assertNotNull(est)
        assertTrue(est!!.isInversion)
        assertTrue(est.rateCPer100m > 0.0)
    }
}
