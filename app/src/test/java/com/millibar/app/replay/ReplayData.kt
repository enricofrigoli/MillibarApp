package com.millibar.app.replay

/*
 * Reads the dev weather app's Phase 0 archive (weatherapp/data/phase0/eu): hourly observations at 110 stations and
 * Open-Meteo Previous Runs forecasts at 1, 3, 5 and 7 days ahead, 10 Nov 2025 to 23 Nov 2026.
 */

import kotlinx.serialization.json.*
import java.io.File
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.util.zip.GZIPInputStream

/** Common hourly axis of the dev app's Phase 0 archive: 10 Nov 2025 00 UTC, 379 days. */
val T0: Instant = Instant.parse("2025-11-10T00:00:00Z")
const val ND = 379
const val NT = ND * 24
private val T0_HOUR = LocalDate.of(2025, 11, 10).toEpochDay() * 24

/** "2025-11-10T00" or "2025-11-10T00:00" -> index on the axis, or null outside it. */
fun hourIndex(k: String): Int? {
    val y = k.substring(0, 4).toInt(); val m = k.substring(5, 7).toInt(); val d = k.substring(8, 10).toInt(); val h = k.substring(11, 13).toInt()
    val i = (LocalDate.of(y, m, d).toEpochDay() * 24 + h - T0_HOUR).toInt()
    return if (i in 0 until NT) i else null
}

fun epochOf(h: Int): Long = T0.epochSecond + h * 3600L

class Stn(val id: String, val name: String, val lat: Double, val lon: Double, val h: Double, val grp: String, val obs: Map<String, FloatArray>) {
    fun o(k: String, i: Int): Double = obs[k]?.let { if (i in 0 until NT) it[i].toDouble() else Double.NaN } ?: Double.NaN
}

private fun gz(f: File): JsonElement = GZIPInputStream(f.inputStream()).bufferedReader().use { Json.parseToJsonElement(it.readText()) }

fun loadStations(dir: File): List<Stn> = dir.listFiles { f -> f.name.startsWith("obs_") }!!.sortedBy { it.name }.map { f ->
    val o = gz(f).jsonObject
    val obs = HashMap<String, FloatArray>()
    for ((k, v) in o.getValue("ob").jsonObject) {
        val i = hourIndex(k) ?: continue
        for ((key, x) in v.jsonObject) {
            val d = x.jsonPrimitive.doubleOrNull ?: continue
            obs.getOrPut(key) { FloatArray(NT) { Float.NaN } }[i] = d.toFloat()
        }
    }
    // Bright Sky reports hourly solar energy in kWh/m2: as a mean power that is x1000 W/m2.
    if (o.getValue("grp").jsonPrimitive.content.startsWith("DE")) obs["sw"]?.let { a -> for (i in a.indices) a[i] *= 1000f }
    Stn(o.getValue("id").jsonPrimitive.content, o.getValue("name").jsonPrimitive.content, o.getValue("lat").jsonPrimitive.double, o.getValue("lon").jsonPrimitive.double,
        o.getValue("h").jsonPrimitive.double, o.getValue("grp").jsonPrimitive.content, obs)
}

/** Archive files carry the old Open-Meteo names: one run resampled (dev app Phase 0, 3a), so they stand in for the Native ones. */
fun archiveModelName(openMeteoName: String) = when (openMeteoName) {
    "dwd_icon_d2_native", "icon_d2" -> "icon_d2"
    "dwd_icon_eu_native", "icon_eu" -> "icon_eu"
    "dwd_icon_global_native" -> "icon_global"
    "gfs_seamless" -> "gfs_global"
    else -> openMeteoName
}

/** model (archive name) -> variable (Open-Meteo name) -> lead day -> hourly values on the axis (NaN where missing). */
typealias Fc = Map<String, Map<String, Map<Int, FloatArray>>>

fun loadForecasts(dir: File, id: String): Fc {
    val out = HashMap<String, HashMap<String, HashMap<Int, FloatArray>>>()
    val prefix = "fc_${id}_"
    for (f in dir.listFiles { f -> f.name.startsWith(prefix) }!!) {
        val rest = f.name.removePrefix(prefix).removeSuffix(".json.gz")
        val model = rest.substringBeforeLast('_')
        val h = gz(f).jsonObject["hourly"]?.jsonObject ?: continue
        val idx = h.getValue("time").jsonArray.map { hourIndex(it.jsonPrimitive.content) }
        for ((key, arr) in h) {
            if (key == "time" || "_previous_day" !in key) continue
            val v = key.substringBefore("_previous_day"); val lead = key.substringAfter("_previous_day").toInt()
            val byLead = out.getOrPut(model) { HashMap() }.getOrPut(v) { HashMap() }
            if (lead in byLead) continue
            val a = FloatArray(NT) { Float.NaN }
            arr.jsonArray.forEachIndexed { j, e -> val i = idx[j] ?: return@forEachIndexed; e.jsonPrimitive.doubleOrNull?.let { a[i] = it.toFloat() } }
            byLead[lead] = a
        }
    }
    return out
}

private val FIPS = mapOf("UK" to ("GB" to "Europe/London"), "FR" to ("FR" to "Europe/Paris"), "SP" to ("ES" to "Europe/Madrid"), "NL" to ("NL" to "Europe/Amsterdam"),
    "SW" to ("SE" to "Europe/Stockholm"), "NO" to ("NO" to "Europe/Oslo"), "PL" to ("PL" to "Europe/Warsaw"), "EZ" to ("CZ" to "Europe/Prague"), "HU" to ("HU" to "Europe/Budapest"),
    "RO" to ("RO" to "Europe/Bucharest"), "GR" to ("GR" to "Europe/Athens"), "EI" to ("IE" to "Europe/Dublin"), "FI" to ("FI" to "Europe/Helsinki"), "HR" to ("HR" to "Europe/Zagreb"),
    "BU" to ("BG" to "Europe/Sofia"), "DA" to ("DK" to "Europe/Copenhagen"), "IT" to ("IT" to "Europe/Rome"))

fun countryOf(s: Stn): String = when {
    s.grp.startsWith("DE") -> "DE"; s.grp.startsWith("IT") -> "IT"; s.grp == "AT" -> "AT"; s.grp == "CH" -> "CH"
    else -> FIPS[s.id.take(2)]?.first ?: "XX"
}

fun zoneOf(s: Stn): ZoneId = ZoneId.of(when {
    s.grp.startsWith("DE") -> "Europe/Berlin"; s.grp.startsWith("IT") -> "Europe/Rome"; s.grp == "AT" -> "Europe/Vienna"; s.grp == "CH" -> "Europe/Zurich"
    else -> FIPS[s.id.take(2)]?.second ?: "UTC"
})

fun distKm(a: Stn, b: Stn): Double {
    val r = Math.PI / 180
    val x = Math.sin((b.lat - a.lat) * r / 2).let { it * it } + Math.cos(a.lat * r) * Math.cos(b.lat * r) * Math.sin((b.lon - a.lon) * r / 2).let { it * it }
    return 2 * 6371.0 * Math.asin(Math.sqrt(x))
}
