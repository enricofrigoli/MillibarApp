package com.millibar.app.live

import com.millibar.app.data.remote.OpenMeteoClient
import com.millibar.app.domain.RegionResolver
import com.millibar.app.domain.model.ModelId
import com.millibar.app.domain.model.RegionTag
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import okhttp3.OkHttpClient
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.util.concurrent.TimeUnit

/**
 * Real Open-Meteo, only with -Plive (about 10 requests). Guards against the service turning a name into an alias of
 * another: two different entries of the blend must not carry the same temperatures. Between genuinely different
 * forecasts 0–8% of values agree exactly by chance (dev app Phase 0, 3a); 15% is the alarm.
 */
class LiveRosterTest {
    private val places = mapOf("Heidelberg" to (49.41 to 8.69), "Munich" to (48.14 to 11.58), "Hamburg" to (53.55 to 9.99), "Piancogno" to (45.92 to 10.22),
        "Milan" to (45.46 to 9.19), "Bologna" to (44.49 to 11.34), "Teramo" to (42.66 to 13.70), "Innsbruck" to (47.27 to 11.39), "Zurich" to (47.37 to 8.54), "Vienna" to (48.21 to 16.37))

    @Test
    fun everyEntryAnswersSomewhereAndNoTwoAreTheSameData() = runBlocking {
        assumeTrue(System.getProperty("live") == "true")
        val client = OpenMeteoClient(OkHttpClient.Builder().readTimeout(60, TimeUnit.SECONDS).build(), Json { ignoreUnknownKeys = true })
        val roster = RegionResolver.openMeteoModelsFor(RegionTag.EU_OTHER, 0.0, 0.0)
        val same = HashMap<Pair<ModelId, ModelId>, IntArray>()
        val answered = HashSet<ModelId>()
        for ((name, ll) in places) {
            val f = client.fetchMultiModelForecast(ll.first, ll.second, roster, forecastDays = 3)
            println("$name: " + f.joinToString(" ") { "${it.modelId.shortName}(${it.points.count { p -> p.temperature2m != null }})" })
            answered += f.map { it.modelId }
            val t = f.associate { m -> m.modelId to m.points.associate { it.epochHour to it.temperature2m } }
            for (a in t.keys) for (b in t.keys) {
                if (a >= b || setOf(a, b) == setOf(ModelId.ICON_CH1, ModelId.ICON_CH2)) continue
                val pairs = t.getValue(a).mapNotNull { (h, x) -> val y = t.getValue(b)[h]; if (x != null && y != null) (x == y) else null }
                val c = same.getOrPut(a to b) { IntArray(2) }
                c[0] += pairs.count { it }; c[1] += pairs.size
            }
            Thread.sleep(1500)
        }
        val shares = same.filterValues { it[1] >= 48 }.mapValues { it.value[0].toDouble() / it.value[1] }
        shares.entries.sortedByDescending { it.value }.take(6).forEach { println("identical ${it.key.first.shortName} / ${it.key.second.shortName}: ${"%.1f".format(it.value * 100)}%") }
        assertTrue("never answered: ${roster - answered}", answered.containsAll(roster))
        shares.forEach { (k, v) -> assertTrue("${k.first} and ${k.second} share $v of their temperatures", v <= 0.15) }
    }
}
