package com.millibar.app.domain

import com.millibar.app.domain.model.ModelId
import com.millibar.app.domain.model.RegionTag
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class RegionResolverTest {

    @Test
    fun resolvesGermanyAndItalySubRegionsAccurately() {
        assertEquals(RegionTag.DE_SOUTH, RegionResolver.resolveRegion(48.14, 11.58, "DE"))
        assertEquals(RegionTag.DE_NORTH, RegionResolver.resolveRegion(53.55, 9.99, "DE"))
        assertEquals(RegionTag.IT_NORTH, RegionResolver.resolveRegion(45.46, 9.19, "IT"))
        assertEquals(RegionTag.IT_CENTRAL, RegionResolver.resolveRegion(41.90, 12.50, "IT"))
        assertEquals(RegionTag.IT_SOUTH, RegionResolver.resolveRegion(38.12, 13.36, "IT"))
    }

    @Test
    fun northernItalyGetsMultiCoreHighResRoster() {
        val models = RegionResolver.openMeteoModelsFor(RegionTag.IT_NORTH, 45.46, 9.19)
        assertTrue(ModelId.ICON_2I in models)
        assertTrue(ModelId.AROME in models)
        assertTrue(ModelId.ICON_CH1 in models)
        assertTrue(ModelId.C_LAEF in models)
        assertTrue(ModelId.ECMWF_IFS in models)
        assertTrue(ModelId.ECMWF_AIFS in models)
    }

    @Test
    fun aifsNeverEntersTheGustsOrTheHourlyRain() {
        // AIFS has no native gusts and delivers rain in 6-hour steps spread evenly over the hours (dev app Phase 0, 3a).
        val base = 1_763_798_400L
        val loc = com.millibar.app.domain.model.SavedLocation(1, "Munich", "", "DE", 48.14, 11.58, 520.0, RegionTag.DE_SOUTH)
        fun model(id: ModelId, gust: Double, rain: Double) = com.millibar.app.domain.model.RawModelForecast(
            id, base, points = (0..2).map { com.millibar.app.domain.model.RawHourlyPoint(base + it * 3600L, temperature2m = 5.0, windSpeed10mKmh = 10.0, windGusts10mKmh = gust, precipitationMm = rain) },
        )
        val fused = WeatherFusionEngine.fuse(
            loc, base,
            listOf(model(ModelId.ICON_D2, 30.0, 0.0), model(ModelId.ECMWF_IFS, 32.0, 0.0), model(ModelId.AROME, 34.0, 0.0), model(ModelId.ECMWF_AIFS, 120.0, 0.5)),
        )
        val h = fused.hourly.first()
        assertEquals(32.0, h.windGustMedianKmh, 1e-9)
        assertTrue(h.windGustPeakKmh < 40.0)
        assertEquals(0, h.precipProbPct)
    }
}
