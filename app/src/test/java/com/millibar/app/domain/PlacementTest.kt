package com.millibar.app.domain

import com.millibar.app.data.remote.MeteoAlarmClient
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Phase 6: warnings placed by the area outline when the feed gives one; station choice weighted by height and age. */
class PlacementTest {
    private val json = Json { ignoreUnknownKeys = true }
    private fun feed(areaDesc: String, polygon: String?) = """
        {"warnings":[{"alert":{"identifier":"x1","info":[{"language":"en","event":"Orange wind warning","severity":"Severe",
          "headline":"Gusts","description":"d","expires":"2099-01-01T00:00:00+00:00",
          "area":[{"areaDesc":"$areaDesc"${if (polygon != null) ""","polygon":["$polygon"]""" else ""}}]}]}}]}
    """.trimIndent()
    // A box around Zurich: 47.30-47.45 N, 8.45-8.65 E.
    private val box = "47.30,8.45 47.30,8.65 47.45,8.65 47.45,8.45 47.30,8.45"

    @Test
    fun theOutlineDecidesWhereTheFeedGivesOne() {
        val now = 1_780_000_000L
        val inside = MeteoAlarmClient.parseWarningsJson(json, feed("Somewhere else", box), "Zurich", "Zurich", 400.0, now, 47.37, 8.54)
        val outside = MeteoAlarmClient.parseWarningsJson(json, feed("Zurich", box), "Zurich", "Zurich", 400.0, now, 46.20, 6.14)
        assertEquals(1, inside.size)
        assertEquals(0, outside.size)
        // Without an outline the name still decides, as before.
        assertEquals(1, MeteoAlarmClient.parseWarningsJson(json, feed("Zurich", null), "Zurich", "Zurich", 400.0, now, 46.20, 6.14).size)
    }

    @Test
    fun heightCountsLikeDistanceAndStaleReadingsLose() {
        // 100 m of height difference counts like 5 km.
        assertTrue(CalibrationEngine.stationSelectionScore(1.0, 400.0, 300.0) > CalibrationEngine.stationSelectionScore(4.0, 300.0, 300.0))
        // An hour-old reading nearby still beats a fresh one 12 km away in another valley 300 m lower.
        assertTrue(CalibrationEngine.stationSelectionScore(2.0, 300.0, 300.0, 60.0) < CalibrationEngine.stationSelectionScore(12.0, 0.0, 300.0, 5.0))
        // Unknown height comes last.
        assertTrue(CalibrationEngine.stationSelectionScore(1.0, null, 300.0) > CalibrationEngine.stationSelectionScore(30.0, 450.0, 300.0))
    }

    @Test fun aStationStandsForThePlaceOnlyWithin20KmAnd250m() {
        val c = com.millibar.app.domain.model.StationConstants
        org.junit.Assert.assertTrue(c.standsForPlace(0.7, 1869.0, 1816.0))   // Livigno Mottolino for Livigno
        org.junit.Assert.assertTrue(c.standsForPlace(19.9, 314.0, 114.0))
        org.junit.Assert.assertTrue(c.standsForPlace(5.2, 472.0, 240.0))     // Bienno for Piancogno, 232 m
        org.junit.Assert.assertFalse(c.standsForPlace(5.0, 400.0, 114.0))    // 286 m
        org.junit.Assert.assertFalse(c.standsForPlace(25.0, 114.0, 114.0))   // too far
        org.junit.Assert.assertFalse(c.standsForPlace(17.0, 846.0, 1478.0))  // Feldberg's nearest, 632 m lower
        org.junit.Assert.assertFalse(c.standsForPlace(5.0, null, 114.0))     // height unknown
    }
}
