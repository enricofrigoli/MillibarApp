package com.millibar.app.live

import com.millibar.app.data.remote.AlpineStationsClient
import com.millibar.app.data.remote.BrightSkyClient
import com.millibar.app.data.remote.MeteoHubClient
import com.millibar.app.data.trust.DwdHistory
import com.millibar.app.data.trust.MeteoHubHistory
import com.millibar.app.data.trust.SmnHistory
import com.millibar.app.data.trust.TawesHistory
import com.millibar.app.domain.trust.Collector
import com.millibar.app.domain.trust.MemoryStore
import com.millibar.app.domain.trust.Outcome
import com.millibar.app.domain.trust.StationArchive
import com.millibar.app.domain.trust.TrustLevel
import com.millibar.app.domain.trust.TrustService
import com.millibar.app.domain.trust.TrustVariable
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import okhttp3.OkHttpClient
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.time.Duration
import java.time.Instant
import java.util.concurrent.TimeUnit

/** Real services, only with -Plive: each network's history into a fresh archive (as on Wi-Fi), then the ratings. */
class LiveTrustTest {
    private val http = OkHttpClient.Builder().readTimeout(120, TimeUnit.SECONDS).build()
    private val json = Json { ignoreUnknownKeys = true }

    private fun place(name: String, lat: Double, lon: Double, source: com.millibar.app.domain.trust.HistorySource) = runBlocking {
        assumeTrue(System.getProperty("live") == "true")
        val now = Instant.now()
        val archive = StationArchive(MemoryStore())
        val r = Collector(listOf(source), archive) { now }.run(lat, lon, emptyMap(), far = true)
        val hours = r.stations.associateWith { archive.hours(it.key, TrustVariable.TEMPERATURE, now - Duration.ofDays(70), now).size }
        val rain = r.stations.count { archive.hours(it.key, TrustVariable.RAIN, now - Duration.ofDays(30), now).isNotEmpty() }
        val rad = r.stations.count { archive.hours(it.key, TrustVariable.RADIATION, now - Duration.ofDays(30), now).isNotEmpty() }
        val book = TrustService.rate(r.stations, archive, now)
        val levels = r.stations.groupingBy { book.level(it.key, TrustVariable.TEMPERATURE) }.eachCount()
        println("$name: ${r.requests} requests, problems ${r.problems}, ${r.stations.size} stations, temperature hours per station " +
            "median ${hours.values.sorted().getOrNull(hours.size / 2)} max ${hours.values.maxOrNull()}, with rain $rain, with radiation $rad; ratings $levels")
        r.stations.filter { book.suspect(it.key, TrustVariable.TEMPERATURE) }.forEach { s ->
            println("   suspect ${s.key} (${s.elevationM?.toInt()} m): " + book[s.key, TrustVariable.TEMPERATURE]!!.evidence.filter { it.outcome == Outcome.FAILED })
        }
        assertTrue(r.problems.isEmpty())
        // MeteoSwiss's "now" file holds only today (since 00:00 UTC).
        assertTrue("$name: stations with history", hours.values.count { it >= if (name == "Zürich") 6 else 24 } >= 5)
        // MeteoHub serves about nine days and MeteoSwiss a day and a half: a verdict needs about a month of the app's own collecting.
        if (name == "Heidelberg" || name == "Innsbruck") assertTrue(levels.keys.any { it != TrustLevel.NOT_VERIFIABLE })
    }

    @Test fun heidelberg() = place("Heidelberg", 49.41, 8.69, DwdHistory(BrightSkyClient(http, json)))
    @Test fun bologna() = place("Bologna", 44.49, 11.34, MeteoHubHistory(MeteoHubClient(http, json)))
    @Test fun innsbruck() = place("Innsbruck", 47.27, 11.39, TawesHistory(AlpineStationsClient(http, json)))
    @Test fun zurich() = place("Zürich", 47.38, 8.54, SmnHistory(AlpineStationsClient(http, json)))
}
