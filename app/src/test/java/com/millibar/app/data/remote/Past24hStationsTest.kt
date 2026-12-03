package com.millibar.app.data.remote

import com.millibar.app.domain.model.Past24hSourceRun
import com.millibar.app.domain.model.Past24hSources
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test
import java.time.Instant
import java.time.ZoneOffset

class Past24hStationsTest {
    private val json = Json { ignoreUnknownKeys = true }
    private val h9 = Instant.parse("2026-12-03T09:00:00Z").epochSecond
    private fun iso(sec: Long) = Instant.ofEpochSecond(sec).atOffset(ZoneOffset.UTC).toString()
    private fun hhmm(sec: Long) = Instant.ofEpochSecond(sec).atOffset(ZoneOffset.UTC).toLocalTime().toString()

    /**
     * Shapes as Bright Sky returned them for Heidelberg on 3 Dec 2026: a near rain-only station whose temperature comes
     * from a farther station (fallback_source_ids), then the farther station's "current" reports for the latest hours.
     */
    private val weather = """{"weather":[
        {"timestamp":"${iso(h9 - 3 * 3600)}","source_id":1,"precipitation":0.0,"temperature":3.5,"relative_humidity":90,
         "fallback_source_ids":{"temperature":2,"relative_humidity":2}},
        {"timestamp":"${iso(h9 - 2 * 3600)}","source_id":3,"precipitation":0.0,"temperature":3.6,"relative_humidity":89},
        {"timestamp":"${iso(h9 - 3600)}","source_id":3,"precipitation":0.0,"temperature":3.8,"relative_humidity":89},
        {"timestamp":"${iso(h9)}","source_id":9,"precipitation":0.4,"temperature":4.0}],
      "sources":[
        {"id":1,"dwd_station_id":"15514","observation_type":"historical","station_name":"Heidelberg-Kurpfalzhof","distance":4665,"height":105.5},
        {"id":2,"dwd_station_id":"05906","observation_type":"historical","station_name":"Mannheim","distance":14535,"height":97.95},
        {"id":3,"dwd_station_id":"05906","observation_type":"current","station_name":"MANNHEIM","distance":16139,"height":96.0},
        {"id":9,"observation_type":"forecast","station_name":"HEIDELBERG","distance":1000,"height":110}]}"""

    private fun tenMinutes(from: Long, to: Long, rain: (Long) -> Double?, temp: (Long) -> Double?, hourTotal: (Long) -> Double? = { null }) =
        """{"weather":[""" + (from..to step 600L).joinToString(",") { t ->
            val r = rain(t)?.toString() ?: "null"; val tc = temp(t)?.toString() ?: "null"
            val p60 = if (t % 3600L == 0L) hourTotal(t)?.toString() ?: "null" else "null"
            """{"timestamp":"${iso(t)}","precipitation_10":$r,"precipitation_60":$p60,"temperature":$tc}"""
        } + "]}"

    @Test
    fun takesEachValueFromTheNearestStationAndCompletesHoursFromTenMinuteData() {
        val stations = BrightSkyClient.standingStations(json, weather, placeElevationM = 115.0)
        assertEquals(setOf(1, 2, 3), stations.keys) // the forecast source is no station
        assertEquals("Mannheim", stations.getValue(3).name) // written form, not the capitals of "current"
        val ten = mapOf(
            // Rain-only station: its 10-minute value at 09:00 is missing, its own hour total is there.
            "15514" to tenMinutes(h9 - 3 * 3600 + 600, h9, rain = { t -> if (t == h9) null else if (t > h9 - 3600) 0.1 else 0.0 }, temp = { null }, hourTotal = { t -> if (t == h9) 0.5 else if (t == h9 - 2 * 3600) 0.2 else null }),
            "05906" to tenMinutes(h9 - 3 * 3600 + 600, h9, rain = { 0.2 }, temp = { 3.0 }),
        )
        val hist = BrightSkyClient.combinePast24h(json, weather, stations, ten, nowHour = h9)
        assertEquals(listOf(h9 - 3 * 3600, h9 - 2 * 3600, h9 - 3600, h9), hist.points.map { it.epochHour })
        // Rain of every hour from the near station: its 10-minute sums (over a disagreeing hour total at 07:00), its hour total
        // at 09:00, where a 10-minute reading is missing.
        assertEquals(listOf(0.0, 0.0, 0.0, 0.5), hist.points.map { it.precipMm })
        // Temperature from Mannheim: hourly reports first, the 10-minute reading for the hour they do not have yet.
        assertEquals(listOf(3.5, 3.6, 3.8, 3.0), hist.points.map { it.tempC })
        val label = hist.sources!!.label(::hhmm)
        assertEquals("DWD SYNOP · Mannheim (14.5 km); rain: Heidelberg-Kurpfalzhof (4.7 km)", label)
        assertEquals(97.95, hist.sources!!.heightAt(h9)!!, 1e-9)
    }

    @Test
    fun leavesOutHoursWithoutAllSixRainReadings() {
        val stations = BrightSkyClient.standingStations(json, weather, placeElevationM = 115.0)
        val ten = mapOf("15514" to tenMinutes(h9 - 3600 + 600, h9 + 1800, rain = { t -> if (t == h9 - 1200) null else 0.3 }, temp = { null }))
        val hist = BrightSkyClient.combinePast24h(json, weather, stations, ten, nowHour = h9)
        // 09:00 has five readings and no hour total: the forecast's 0.4 is no observation, so the hour has no rain value.
        assertNull(hist.points.firstOrNull { it.epochHour == h9 }?.precipMm)
    }

    @Test
    fun namesTheServiceWhenTheSameStationContinuesThroughAnother() {
        val run = Past24hSourceRun("Darfo", 3.1, 0L, 220.0)
        val s = Past24hSources("ARPA Lombardia", Past24hSources.runsOf(listOf(h9 - 7200 to run, h9 - 3600 to run.copy(via = "MeteoHub"), h9 to run.copy(via = "MeteoHub"))))
        assertEquals("ARPA Lombardia · Darfo (3.1 km), from 08:00 via MeteoHub", s.label(::hhmm))
        assertEquals(setOf("Darfo"), s.stations)
    }

    @Test
    fun meteoHubCopyGivesCompleteHoursLabelledByTheirStart() {
        // Shape as MeteoHub returned it for Brescia ITAS Pastori (dpcn-lombardia) on 3 Dec 2026; a second station 1 km away.
        val h8 = h9 - 3600
        fun vals(from: Long, to: Long, v: (Long) -> Double) = (from..to step 600L).joinToString(",") {
            """{"ref":"${Instant.ofEpochSecond(it).atOffset(ZoneOffset.UTC).toLocalDateTime()}:00","val":${v(it)},"rel":1}"""
        }
        val body = """{"data":[
          {"stat":{"lat":45.52615,"lon":10.26138,"net":"dpcn-lombardia","details":[{"var":"B01019","val":"Brescia ITAS Pastori"}]},
           "prod":[{"var":"B13011","lev":"1,0,0,0","trange":"1,0,600","val":[${vals(h8 - 3600, h9 - 600) { 0.1 }},${vals(h9, h9 + 1200) { 0.2 }}]},
                   {"var":"B12101","lev":"103,2000,0,0","trange":"254,0,0","val":[${vals(h8 - 3600, h9 - 600) { 273.15 + 2.0 }}]}]},
          {"stat":{"lat":45.535,"lon":10.26138,"net":"dpcn-lombardia","details":[{"var":"B01019","val":"Other"}]},
           "prod":[{"var":"B13011","lev":"1,0,0,0","trange":"1,0,600","val":[${vals(h8, h9 - 600) { 9.0 }}]}]}]}"""
        val r = MeteoHubClient.parseStationRecent(body, json, 45.52614578, 10.26138219)
        assertNotNull(r)
        assertEquals("Brescia ITAS Pastori", r!!.name)
        // 07:00 and 08:00 complete; 09:00 has three of six rain readings and is left out.
        assertEquals(listOf(h8 - 3600, h8), r.hours.map { it.epochHour })
        assertEquals(0.6, r.hours.last().precipMm!!, 1e-9)
        assertEquals(2.0, r.hours.last().tempC!!, 1e-9)
        assertNull(MeteoHubClient.parseStationRecent(body, json, 45.60, 10.26))
    }
}
