package com.millibar.app.domain

import com.millibar.app.domain.model.ModelId
import com.millibar.app.domain.model.WeatherVariable
import org.junit.Assert.assertEquals
import org.junit.Test

class CalibrationEngineTest {

    @Test
    fun ewmaTracksSystematicWarmBias() {
        var rec: CalibrationEngine.CalibrationRecord? = null
        // Simulate 15 days where ICON_2I predicts 2.0 C warmer than observed
        repeat(15) {
            rec = CalibrationEngine.updateRecord(
                existing = rec,
                modelId = ModelId.ICON_2I,
                variable = WeatherVariable.TEMPERATURE,
                predicted = 22.0,
                observed = 20.0,
            )
        }
        val finalRec = rec!!
        assertEquals(15, finalRec.sampleCount)
        assertEquals(2.0, finalRec.ewmaBias, 0.05)
        assertEquals(2.0, finalRec.ewmaMae, 0.05)
    }

    @Test
    fun elevationLapseRateAdjustsCorrectly() {
        // 1000 m higher should be 6.5 C colder
        val adj = CalibrationEngine.adjustTempWithLapseRate(20.0, 200.0, 1200.0, CalibrationEngine.STANDARD_LAPSE_RATE_C_PER_100M)
        assertEquals(13.5, adj, 0.01)
    }
}
