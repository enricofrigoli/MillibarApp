package com.millibar.app.data.remote

import com.millibar.app.domain.model.DpcRadarStep
import com.millibar.app.domain.model.DpcRadarSummary
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.atan2
import kotlin.math.hypot

/**
 * Rain measured by the national radar network of the Italian Civil Protection Department (Radar-DPC, product SRI,
 * CC BY-SA 4.0), ported from the dev app (core Radar.kt, ItalyRadar). Measured only: nothing is moved ahead, and it is not
 * used in any forecast. Each picture is a GeoTIFF of 1200 x 1400 cells of 1 km (transverse Mercator around 42° N, 12.5° E)
 * with one LZW-compressed row per strip, so only the directory and the rows around the place are fetched: about 20 kB a
 * picture instead of 1.1 MB. Rain rate in mm/h, -9999 outside the radars' reach.
 */
class DpcRadarClient(private val httpClient: OkHttpClient, private val json: Json) {
    private val base = "https://radar-api.protezionecivile.it"

    /** The last hour at the place, one step per picture (every ten minutes), and the nearest rain on the newest picture. */
    suspend fun fetchLastHour(lat: Double, lon: Double, nowEpochSec: Long, frames: Int = 7, reachKm: Int = 25): DpcRadarSummary? =
        withContext(Dispatchers.IO) {
            val (col, row) = Grid.cell(lat, lon) ?: return@withContext null
            val last = json.parseToJsonElement(get("$base/findLastProductByType?type=SRI")).jsonObject["lastProducts"]?.jsonArray
                ?.firstOrNull()?.jsonObject?.get("time")?.jsonPrimitive?.longOrNull ?: return@withContext null
            val times = (0 until frames).map { last - it * 600_000L }.filter { it > (nowEpochSec - 80 * 60L) * 1000L }
            if (times.isEmpty()) return@withContext null
            val pictures = coroutineScope {
                times.map { t -> async { t to runCatching { rows(t, row, if (t == times.first()) reachKm else 3) }.getOrNull() } }.awaitAll()
            }
            val steps = pictures.mapNotNull { (t, rows) ->
                rows ?: return@mapNotNull null
                fun at(dr: Int, dc: Int) = rows[row + dr]?.getOrNull(col + dc)?.toDouble()?.takeIf { it >= 0 }
                val centre = (-1..1).flatMap { dr -> (-1..1).mapNotNull { dc -> at(dr, dc) } }
                if (at(0, 0) == null || centre.isEmpty()) return@mapNotNull null
                val near = (-3..3).flatMap { dr -> (-3..3).mapNotNull { dc -> at(dr, dc) } }
                DpcRadarStep(t / 1000L, centre.average(), near.maxOrNull() ?: 0.0)
            }.sortedBy { it.epochSec }
            if (steps.isEmpty()) return@withContext null
            val newest = pictures.first().second
            // The closest cell of at least 0.6 mm/h (0.05 mm in five minutes, the dev app's wet limit) on the newest picture.
            val nearest = newest?.entries?.flatMap { (r, v) ->
                (maxOf(0, col - reachKm)..minOf(v.size - 1, col + reachKm)).filter { v[it] >= WET_MM_H }.map { c -> (c - col).toDouble() to (r - row).toDouble() }
            }?.map { (dx, dy) -> hypot(dx, dy) to (Math.toDegrees(atan2(dx, -dy)) + 360) % 360 }?.filter { it.first <= reachKm }?.minByOrNull { it.first }
            DpcRadarSummary(
                pictureEpochSec = times.first() / 1000L,
                steps = steps,
                nearestKm = nearest?.first,
                nearestBearingDeg = nearest?.second,
                reachKm = reachKm,
            )
        }

    /** Rows [row] ± [half] of the picture at [t] (epoch ms), or null when there is none. */
    private fun rows(t: Long, row: Int, half: Int): Map<Int, FloatArray>? {
        val reply = post("$base/downloadProduct", """{"productType":"SRI","productDate":$t}""") ?: return null
        val url = json.parseToJsonElement(reply).jsonObject["url"]?.jsonPrimitive?.contentOrNull ?: return null
        val tiff = Tiff.read({ range -> bytes(url, range) })
        val wanted = (row - half..row + half).filter { it in 0 until tiff.height }
        if (wanted.isEmpty()) return null
        return tiff.strips({ range -> bytes(url, range) }, wanted.first(), wanted.last())
    }

    private fun get(url: String): String {
        val req = Request.Builder().url(url).header("User-Agent", UA).build()
        return httpClient.newCall(req).execute().use { r -> if (!r.isSuccessful) throw java.io.IOException("DPC ${r.code}"); r.body?.string() ?: "" }
    }

    /** Null when the picture does not exist (404). */
    private fun post(url: String, body: String): String? {
        val req = Request.Builder().url(url).header("User-Agent", UA).post(body.toRequestBody("application/json".toMediaType())).build()
        return httpClient.newCall(req).execute().use { r ->
            when {
                r.code == 404 -> null
                !r.isSuccessful -> throw java.io.IOException("DPC ${r.code}")
                else -> r.body?.string()
            }
        }
    }

    private fun bytes(url: String, range: String): ByteArray {
        val req = Request.Builder().url(url).header("User-Agent", UA).header("Range", "bytes=$range").build()
        return httpClient.newCall(req).execute().use { r -> if (!r.isSuccessful) throw java.io.IOException("DPC picture ${r.code}"); r.body?.bytes() ?: ByteArray(0) }
    }

    /** Transverse Mercator on WGS 84 (Snyder 1987, 8-9), origin 42° N 12.5° E, scale 1; cells of 1 km from 600 km west and 650 km north. */
    internal object Grid {
        private const val A = 6378137.0
        private const val F = 1 / 298.257223563
        private val E2 = F * (2 - F)
        private val EP2 = E2 / (1 - E2)
        private fun meridian(phi: Double) = A * ((1 - E2 / 4 - 3 * E2 * E2 / 64 - 5 * E2 * E2 * E2 / 256) * phi - (3 * E2 / 8 + 3 * E2 * E2 / 32 + 45 * E2 * E2 * E2 / 1024) * Math.sin(2 * phi) +
            (15 * E2 * E2 / 256 + 45 * E2 * E2 * E2 / 1024) * Math.sin(4 * phi) - 35 * E2 * E2 * E2 / 3072 * Math.sin(6 * phi))
        private val M0 = meridian(Math.toRadians(42.0))

        fun metres(lat: Double, lon: Double): Pair<Double, Double> {
            val phi = Math.toRadians(lat); val n = A / Math.sqrt(1 - E2 * Math.sin(phi).let { it * it }); val t = Math.tan(phi).let { it * it }
            val c = EP2 * Math.cos(phi).let { it * it }; val a = Math.toRadians(lon - 12.5) * Math.cos(phi)
            val x = n * (a + (1 - t + c) * a * a * a / 6 + (5 - 18 * t + t * t + 72 * c - 58 * EP2) * Math.pow(a, 5.0) / 120)
            val y = meridian(phi) - M0 + n * Math.tan(phi) * (a * a / 2 + (5 - t + 9 * c + 4 * c * c) * Math.pow(a, 4.0) / 24 + (61 - 58 * t + t * t + 600 * c - 330 * EP2) * Math.pow(a, 6.0) / 720)
            return x to y
        }

        /** Column and row, or null outside the picture. */
        fun cell(lat: Double, lon: Double): Pair<Int, Int>? {
            val (x, y) = metres(lat, lon)
            val c = Math.floor((x + 600_000) / 1000).toInt(); val r = Math.floor((650_000 - y) / 1000).toInt()
            return if (c in 0 until 1200 && r in 0 until 1400) c to r else null
        }
    }

    /** Just enough of TIFF for one band of 32-bit floats in LZW-compressed strips, read with byte ranges. */
    internal class Tiff(val width: Int, val height: Int, private val offsets: LongArray, private val counts: LongArray, private val little: Boolean) {
        fun strips(bytes: (String) -> ByteArray, first: Int, last: Int): Map<Int, FloatArray> {
            val from = offsets[first]; val to = (first..last).maxOf { offsets[it] + counts[it] }
            require((first..last).all { offsets[it] in from until to }) { "strips out of order" }
            val b = bytes("$from-${to - 1}")
            return (first..last).associateWith { r ->
                val raw = lzw(b, (offsets[r] - from).toInt(), counts[r].toInt(), width * 4)
                val bb = ByteBuffer.wrap(raw).order(if (little) ByteOrder.LITTLE_ENDIAN else ByteOrder.BIG_ENDIAN)
                FloatArray(minOf(width, raw.size / 4)) { bb.getFloat(it * 4) }
            }
        }

        companion object {
            fun read(bytes: (String) -> ByteArray): Tiff {
                val head = bytes("0-7")
                val little = head[0] == 'I'.code.toByte()
                fun num(b: ByteArray, at: Int, size: Int): Long = (0 until size).fold(0L) { acc, i -> val k = if (little) size - 1 - i else i; (acc shl 8) or (b[at + k].toLong() and 0xff) }
                require(num(head, 2, 2) == 42L) { "not a TIFF" }
                val ifd = num(head, 4, 4)
                // The directory and its arrays usually sit at the end of the file: one request for all of it.
                val block = bytes("$ifd-")
                val entries = num(block, 0, 2).toInt()
                class Tag(val type: Int, val count: Int, val value: Long)
                val tags = (0 until entries).associate { i -> val at = 2 + 12 * i; num(block, at, 2).toInt() to Tag(num(block, at + 2, 2).toInt(), num(block, at + 4, 4).toInt(), num(block, at + 8, 4)) }
                fun one(t: Int) = tags[t]?.let { if (it.type == 3) (if (little) it.value and 0xffff else it.value ushr 16) else it.value }
                require(one(259) == 5L && (one(258) ?: 32L) == 32L && (one(339) ?: 3L) == 3L && (one(317) ?: 1L) == 1L && (one(277) ?: 1L) == 1L && (one(278) ?: 1L) == 1L) { "unexpected TIFF layout" }
                fun array(t: Int): LongArray {
                    val tag = tags.getValue(t); val size = if (tag.type == 3) 2 else 4
                    if (tag.count == 1) return longArrayOf(one(t)!!)
                    val start = tag.value - ifd
                    val inBlock = start >= 0 && start + tag.count * size <= block.size
                    val b = if (inBlock) block else bytes("${tag.value}-${tag.value + tag.count * size - 1}")
                    val at = if (inBlock) start.toInt() else 0
                    return LongArray(tag.count) { num(b, at + it * size, size) }
                }
                return Tiff(one(256)!!.toInt(), one(257)!!.toInt(), array(273), array(279), little)
            }

            /** TIFF's LZW: codes of 9 to 12 bits, most significant bit first, the width growing one code early. */
            fun lzw(input: ByteArray, from: Int, length: Int, expected: Int): ByteArray {
                val out = java.io.ByteArrayOutputStream(expected)
                val dict = arrayOfNulls<ByteArray>(4096); for (i in 0 until 256) dict[i] = byteArrayOf(i.toByte())
                var next = 258; var width = 9; var bit = 0L; val end = length * 8L; var prev: ByteArray? = null
                while (bit + width <= end) {
                    var code = 0
                    repeat(width) { val byte = input[from + (bit ushr 3).toInt()].toInt() and 0xff; code = (code shl 1) or ((byte shr (7 - (bit and 7).toInt())) and 1); bit++ }
                    if (code == 257) break
                    if (code == 256) { next = 258; width = 9; prev = null; continue }
                    val p = prev
                    val entry = when { code < next && dict[code] != null -> dict[code]!!; p != null && code == next -> p + p[0]; else -> error("broken LZW data") }
                    out.write(entry)
                    if (p != null && next < 4096) dict[next++] = p + entry[0]
                    prev = entry
                    if (next + 1 >= (1 shl width) && width < 12) width++
                }
                return out.toByteArray()
            }
        }
    }

    companion object {
        const val CREDIT = "Radar-DPC (SRI) © Dipartimento della Protezione Civile, CC BY-SA 4.0"
        private const val UA = "MillibarAndroid/1.1 (personal-weather-app)"
        /** 0.05 mm in five minutes (dev app Nowcast.WET): light rain; less is mostly noise at the edge of echoes. */
        const val WET_MM_H = 0.6
    }
}
