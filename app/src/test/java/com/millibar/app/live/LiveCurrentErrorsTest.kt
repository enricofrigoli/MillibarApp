package com.millibar.app.live

import com.millibar.app.data.remote.BrightSkyClient
import com.millibar.app.data.remote.OpenMeteoClient
import com.millibar.app.domain.engine.CurrentAdjustment
import com.millibar.app.domain.engine.Site
import com.millibar.app.domain.engine.StationErrors
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import okhttp3.OkHttpClient
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.util.concurrent.TimeUnit

/** Real services, only with -Plive: the whole chain from DWD stations to the shift of "now" at Heidelberg (a few requests). */
class LiveCurrentErrorsTest {
    @Test
    fun heidelbergGetsPooledCurrentErrors() = runBlocking {
        assumeTrue(System.getProperty("live") == "true")
        val http = OkHttpClient.Builder().readTimeout(60, TimeUnit.SECONDS).build()
        val json = Json { ignoreUnknownKeys = true }
        val now = System.currentTimeMillis() / 1000
        val stations = BrightSkyClient(http, json).fetchTemperatureStationsNear(49.41, 8.69)
        val c = StationErrors.candidates(stations, now)
        println("candidates: " + c.joinToString { "${it.name} ${"%.0f".format(it.distanceKm)} km ${it.temperatureC}°" })
        val temps = OpenMeteoClient(http, json).fetchTemperatureAtStations(c.map { Triple(it.lat, it.lon, it.elevationM!!) }, StationErrors.models)
        val samples = c.zip(temps).mapNotNull { (st, per) -> StationErrors.sample(st, per) }
        samples.forEach { println("${it.stationId}: measured ${it.measuredC} modelled ${"%.2f".format(it.modelledC)}") }
        val r = CurrentAdjustment.shift(Site("place", 49.41, 8.69, 114.0), StationErrors.toEngine(samples), now)
        println("shift ${"%.2f".format(r.shift)} from ${r.stations} stations")
        assertTrue(samples.size >= 5)
        assertTrue(r.stations >= 5 && kotlin.math.abs(r.shift) < 5.0)
    }
}
