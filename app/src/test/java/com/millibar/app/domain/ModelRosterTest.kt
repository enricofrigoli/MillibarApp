package com.millibar.app.domain

import com.millibar.app.data.remote.OpenMeteoClient
import com.millibar.app.domain.engine.Statistics
import com.millibar.app.domain.model.ModelId
import com.millibar.app.domain.model.RawHourlyPoint
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Phase 1: one entry per distinct forecast, never a mixture, twins only filling gaps. */
class ModelRosterTest {
    @Test
    fun noMixtureNameIsEverRequested() {
        val names = ModelId.entries.flatMap { it.openMeteoNames }
        assertTrue(names.none { it == "best_match" || it == "icon_d2" || it.endsWith("_seamless") })
        // ICON-D2 is the clean Native product; the old icon_d2 name is D2-RUC for 27 h and then D2 (checked live, 2 Dec 2026).
        assertEquals(listOf("dwd_icon_d2_native"), ModelId.ICON_D2.openMeteoNames)
        assertEquals("gfs_global", ModelId.GFS.openMeteoParam)
    }

    @Test
    fun noNameBelongsToTwoModels() {
        val names = ModelId.entries.flatMap { it.openMeteoNames }
        assertEquals(names.size, names.toSet().size)
    }

    @Test
    fun everyModelWithFiguresIsKnownToTheShippedStatistics() {
        for (m in ModelId.entries) m.statsId?.let { assertTrue("$m -> $it", Statistics.shipped.knows(it)) }
        // No archive exists for these, so they have no figures and get no weight until learned on the device.
        assertNull(ModelId.C_LAEF.statsId); assertNull(ModelId.DWD_MOSMIX.statsId); assertNull(ModelId.GOOGLE_WEATHER.statsId)
        // ICON-CH1 and CH2 are near twins: one vote, with CH2's figures.
        assertEquals(ModelId.ICON_CH2.statsId, ModelId.ICON_CH1.statsId)
    }

    @Test
    fun laterNamesOnlyFillGaps() {
        val hd = listOf(RawHourlyPoint(0, temperature2m = 5.0), RawHourlyPoint(3600, temperature2m = 6.0))
        val plain = listOf(RawHourlyPoint(0, temperature2m = 4.0, cloudCoverPct = 80.0), RawHourlyPoint(3600, temperature2m = 7.0, cloudCoverPct = 60.0), RawHourlyPoint(7200, temperature2m = 8.0))
        val m = OpenMeteoClient.mergeNames(listOf(hd, plain))
        assertEquals(listOf(5.0, 6.0, 8.0), m.map { it.temperature2m })
        assertEquals(listOf(80.0, 60.0, null), m.map { it.cloudCoverPct })
        assertEquals(hd, OpenMeteoClient.mergeNames(listOf(hd)))
    }

    @Test
    fun benchmarkAndMosmixAreNeverRequestedFromOpenMeteo() {
        val roster = RegionResolver.openMeteoModelsFor(com.millibar.app.domain.model.RegionTag.DE_NORTH, 53.55, 9.99)
        assertFalse(ModelId.GOOGLE_WEATHER in roster)
        assertFalse(ModelId.DWD_MOSMIX in roster)
        assertTrue(ModelId.ARPEGE in roster && ModelId.UKMO in roster && ModelId.GEM in roster)
    }
}
