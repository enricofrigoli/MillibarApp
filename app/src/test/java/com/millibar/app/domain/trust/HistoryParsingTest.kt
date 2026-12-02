package com.millibar.app.domain.trust

import com.millibar.app.data.local.RoomDayStore
import com.millibar.app.data.remote.BrightSkyClient
import com.millibar.app.data.remote.MeteoHubClient
import kotlinx.serialization.json.Json
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDateTime
import java.time.ZoneOffset

/** The networks' replies turned into the archive's hourly values. */
class HistoryParsingTest {
    private fun at(s: String) = LocalDateTime.parse(s).toEpochSecond(ZoneOffset.UTC)

    @Test fun brightSkyKeepsOnlyTheStationsOwnValues() {
        val body = """{"sources":[{"id":1,"dwd_station_id":"02812","observation_type":"historical"},{"id":2,"dwd_station_id":"09999","observation_type":"historical"}],
          "weather":[
            {"timestamp":"2026-11-24T10:00:00+00:00","source_id":1,"temperature":5.0,"precipitation":0.3,"solar":0.2},
            {"timestamp":"2026-11-24T11:00:00+00:00","source_id":1,"temperature":6.0,"precipitation":0.0,"fallback_source_ids":{"temperature":2}},
            {"timestamp":"2026-11-24T12:00:00+00:00","source_id":2,"temperature":9.0}]}"""
        val h = BrightSkyClient.parseHourlyHistory(body, "02812")
        assertEquals(mapOf(at("2026-11-24T10:00") to 5.0), h[TrustVariable.TEMPERATURE])
        assertEquals(mapOf(at("2026-11-24T10:00") to 0.3, at("2026-11-24T11:00") to 0.0), h[TrustVariable.RAIN])
        assertEquals(200.0, h.getValue(TrustVariable.RADIATION).getValue(at("2026-11-24T10:00")), 1e-9)
    }

    @Test fun meteoHubHoursFromKelvinPiecesAndFlags() {
        fun v(ref: String, x: Double, rel: Int = 1) = """{"ref":"$ref","val":$x,"rel":$rel}"""
        val rain = (1..6).joinToString(",") { v("2026-11-24T10:%02d:00".format(it * 10 % 60).let { s -> if (it == 6) "2026-11-24T11:00:00" else s }, 0.5) }
        val body = """{"data":[
          {"stat":{"net":"agrmet","lat":44.5,"lon":11.3,"details":[{"var":"B07030","val":50}]},"prod":[
            {"var":"B12101","lev":"103,2000,0,0","trange":"254,0,0","val":[${v("2026-11-24T10:58:00", 283.15)},${v("2026-11-24T11:00:00", 284.15, 0)},${v("2026-11-24T12:00:00", 285.15)}]},
            {"var":"B13011","lev":"1,0,0,0","trange":"1,0,600","val":[$rain]},
            {"var":"B14198","lev":"1,0,0,0","trange":"0,0,3600","val":[${v("2026-11-24T11:00:00", 150.0)}]}]},
          {"stat":{"net":"mnw","lat":44.51,"lon":11.31},"prod":[{"var":"B12101","lev":"103,2000,0,0","trange":"254,0,0","val":[${v("2026-11-24T11:00:00", 280.0)}]}]},
          {"stat":{"net":"agrmet","lat":46.5,"lon":11.3},"prod":[{"var":"B12101","lev":"103,2000,0,0","trange":"254,0,0","val":[${v("2026-11-24T11:00:00", 280.0)}]}]}]}"""
        val (stations, hours) = MeteoHubClient.parseArchive(body, Json, 44.49, 11.34, 60.0)
        assertEquals(listOf("mh_agrmet_44.5_11.3"), stations.map { it.key })
        assertEquals(50.0, stations.single().elevationM!!, 1e-9)
        val h = hours.getValue("mh_agrmet_44.5_11.3")
        // 10:58 stands for 11:00 (the rejected 11:00 value does not); 12:00 as it is.
        assertEquals(mapOf(at("2026-11-24T11:00") to 10.0, at("2026-11-24T12:00") to 12.0), h.getValue(TrustVariable.TEMPERATURE).mapValues { Math.round(it.value * 100) / 100.0 })
        assertEquals(mapOf(at("2026-11-24T11:00") to 3.0), h[TrustVariable.RAIN])
        assertEquals(mapOf(at("2026-11-24T11:00") to 150.0), h[TrustVariable.RADIATION])
    }

    @Test fun tenMinutePiecesMakeHoursOnlyWhenComplete() {
        val t0 = at("2026-11-24T10:00")
        val six = (1..6).map { t0 + it * 600L to 0.2 }
        assertEquals(1.2, Hourly.sums(six).getValue(t0 + 3600), 1e-9)
        assertTrue(Hourly.sums(six.drop(1)).isEmpty())
        assertEquals(mapOf(t0 + 3600 to 0.2), Hourly.means(six.drop(1)))
        assertEquals(mapOf(t0 + 3600 to 2.0), Hourly.points(listOf(t0 + 3000 to 1.0, t0 + 3420 to 2.0, t0 + 4500 to 3.0)))
    }

    @Test fun roomRowsKeepTheirFloats() {
        val f = FloatArray(24) { if (it == 3) Float.NaN else it * 0.5f }
        assertArrayEquals(f, RoomDayStore.floats(RoomDayStore.bytes(f)), 0f)
    }
}
