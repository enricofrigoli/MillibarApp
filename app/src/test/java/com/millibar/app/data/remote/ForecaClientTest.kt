package com.millibar.app.data.remote

import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ForecaClientTest {
    private val json = Json { ignoreUnknownKeys = true }

    @Test
    fun readsQuarterHourAndHourlySteps() {
        // Shapes as returned by weatherapi.foreca.net on 3 Dec 2026 (Munich).
        val quarter = """{"forecast":[{"time":"2026-12-03T00:45+01:00","symbol":"n600","temperature":-1,"precipProb":2,"precipRate":0},
            {"time":"2026-12-03T01:00+01:00","symbol":"n600","temperature":-1,"precipProb":35,"precipRate":0.4}]}"""
        val hourly = """{"forecast":[{"time":"2026-12-03T01:00+01:00","precipProb":12,"precipAccum":0.1}]}"""
        val q = ForecaClient.parseSteps(json, quarter)
        assertEquals(2, q.size)
        assertEquals(1_796_255_100L, q[0].epochSec) // 2026-12-02T23:45Z
        assertEquals(2, q[0].precipProbPct)
        assertEquals(0.4, q[1].precipRateMmH!!, 1e-9)
        assertNull(q[1].precipMm)
        val h = ForecaClient.parseSteps(json, hourly).single()
        assertEquals(1_796_256_000L, h.epochSec)
        assertEquals(12, h.precipProbPct)
        assertEquals(0.1, h.precipMm!!, 1e-9)
    }

    @Test
    fun errorsAndOddValuesGiveNothingOrAreClamped() {
        assertTrue(ForecaClient.parseSteps(json, """{"error":"wrong_endpoint"}""").isEmpty())
        assertTrue(ForecaClient.parseSteps(json, "not json").isEmpty())
        val odd = ForecaClient.parseSteps(json, """{"forecast":[{"time":"bad"},{"time":"2026-12-03T02:00+01:00","precipProb":104.6}]}""")
        assertEquals(100, odd.single().precipProbPct)
    }
}
