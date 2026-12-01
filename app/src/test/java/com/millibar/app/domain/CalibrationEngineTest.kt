package com.millibar.app.domain

import com.millibar.app.domain.model.ModelId
import com.millibar.app.domain.model.WeatherVariable
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class CalibrationEngineTest {

    @Test
    fun ewmaTracksSystematicWarmBiasAndAppliesDampedCorrection() {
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

        // Damped bias correction subtracts 0.7 * 1.0 * 2.0 = 1.4 C
        val corrected = CalibrationEngine.applyBiasCorrection(
            rawValue = 22.0,
            variable = WeatherVariable.TEMPERATURE,
            record = finalRec,
        )
        assertEquals(20.6, corrected, 0.05)

        // Precipitation is never additively bias-corrected
        val precipUnchanged = CalibrationEngine.applyBiasCorrection(
            rawValue = 5.0,
            variable = WeatherVariable.PRECIPITATION,
            record = finalRec,
        )
        assertEquals(5.0, precipUnchanged, 1e-9)
    }

    @Test
    fun weightMultipliersRewardAccurateModelAndRespectClamps() {
        val good = CalibrationEngine.CalibrationRecord(
            modelId = ModelId.ICON_D2,
            variable = WeatherVariable.TEMPERATURE,
            sampleCount = 15,
            ewmaBias = 0.1,
            ewmaMae = 0.6,
            ewmaRmseSq = 0.36,
        )
        val poor = CalibrationEngine.CalibrationRecord(
            modelId = ModelId.GFS,
            variable = WeatherVariable.TEMPERATURE,
            sampleCount = 15,
            ewmaBias = 3.0,
            ewmaMae = 4.0,
            ewmaRmseSq = 16.0,
        )
        val mults = CalibrationEngine.computeWeightMultipliers(
            mapOf(ModelId.ICON_D2 to good, ModelId.GFS to poor),
        )
        assertTrue(mults.getValue(ModelId.ICON_D2) > mults.getValue(ModelId.GFS))
        assertTrue(mults.getValue(ModelId.ICON_D2) <= CalibrationEngine.MAX_WEIGHT_MULTIPLIER + 1e-6)
        assertTrue(mults.getValue(ModelId.GFS) >= CalibrationEngine.MIN_WEIGHT_MULTIPLIER - 1e-6)
    }

    @Test
    fun elevationLapseRateAdjustsCorrectly() {
        // 1000 m higher should be 6.5 C colder
        val adj = CalibrationEngine.adjustTempForElevation(20.0, 200.0, 1200.0)
        assertEquals(13.5, adj, 0.01)
    }
}
