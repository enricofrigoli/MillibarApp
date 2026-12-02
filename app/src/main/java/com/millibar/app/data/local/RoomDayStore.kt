package com.millibar.app.data.local

import com.millibar.app.domain.trust.DayRow
import com.millibar.app.domain.trust.DayStore
import com.millibar.app.domain.trust.TrustVariable
import java.nio.ByteBuffer
import java.nio.ByteOrder

/** The station archive's rows in Room. Called from background threads only (the trust code is synchronous). */
class RoomDayStore(private val dao: StationHourDao) : DayStore {
    override fun read(station: String, variable: TrustVariable, days: LongRange): Map<Long, FloatArray> =
        dao.read(station, variable.name, days.first, days.last).associate { it.day to floats(it.hours) }

    override fun write(rows: List<DayRow>) = dao.upsert(rows.map { StationHourEntity(it.station, it.variable.name, it.day, bytes(it.hours)) })

    override fun deleteBefore(day: Long) = dao.deleteBefore(day)

    companion object {
        fun bytes(f: FloatArray): ByteArray = ByteBuffer.allocate(f.size * 4).order(ByteOrder.LITTLE_ENDIAN).also { b -> f.forEach { b.putFloat(it) } }.array()
        fun floats(b: ByteArray): FloatArray = ByteBuffer.wrap(b).order(ByteOrder.LITTLE_ENDIAN).let { bb -> FloatArray(b.size / 4) { bb.getFloat() } }
    }
}
