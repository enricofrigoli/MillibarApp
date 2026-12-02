package com.millibar.app.domain

import com.millibar.app.data.remote.DpcRadarClient
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import okhttp3.OkHttpClient
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.util.concurrent.TimeUnit

class DpcRadarTest {
    @Test fun gridPutsTheOriginAtItsCellAndLeavesFarPlacesOut() {
        // The grid's origin (42° N, 12.5° E) is 600 km from its west edge and 650 km from its north edge.
        assertEquals(600 to 650, DpcRadarClient.Grid.cell(42.0, 12.5))
        // About 111 km north is about 111 cells up.
        val (c, r) = DpcRadarClient.Grid.cell(43.0, 12.5)!!
        assertEquals(600, c); assertTrue("$r", r in 538..540)
        assertNull(DpcRadarClient.Grid.cell(52.5, 13.4)) // Berlin
    }

    @Test fun lzwDecodesLiteralCodes() {
        // Clear (256), the bytes 'A' 'B' 'A' as 9-bit codes, then end (257).
        val codes = listOf(256, 65, 66, 65, 257)
        val bits = codes.joinToString("") { it.toString(2).padStart(9, '0') }.padEnd(48, '0')
        val bytes = ByteArray(bits.length / 8) { i -> bits.substring(i * 8, i * 8 + 8).toInt(2).toByte() }
        assertEquals("ABA", String(DpcRadarClient.Tiff.lzw(bytes, 0, bytes.size, 3)))
    }

    /** Real service, only with -Plive. */
    @Test fun liveLastHourAroundBologna() = runBlocking {
        assumeTrue(System.getProperty("live") == "true")
        val c = DpcRadarClient(OkHttpClient.Builder().readTimeout(60, TimeUnit.SECONDS).build(), Json { ignoreUnknownKeys = true })
        val now = System.currentTimeMillis() / 1000
        val r = c.fetchLastHour(44.49, 11.34, now)!!
        println("DPC Bologna: picture ${(now - r.pictureEpochSec) / 60} min old, steps ${r.steps.map { "%.2f".format(it.rateMmH) }}, nearest ${r.nearestKm} km ${r.nearestBearingDeg}")
        assertTrue(r.steps.size >= 4 && now - r.pictureEpochSec < 3600)
    }
}
