package com.millibar.app.domain

import com.millibar.app.domain.model.ModelId
import com.millibar.app.domain.model.RegionTag
import com.millibar.app.domain.model.WeatherVariable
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
    fun aifsExcludedFromWindGustsAndDownweightedInExtremes() {
        val gustWeight = RegionResolver.priorWeight(
            region = RegionTag.DE_SOUTH,
            modelId = ModelId.ECMWF_AIFS,
            variable = WeatherVariable.WIND_GUSTS,
            leadHours = 12,
        )
        assertEquals(0.0, gustWeight, 1e-9)

        val normalAifs = RegionResolver.priorWeight(
            region = RegionTag.IT_NORTH,
            modelId = ModelId.ECMWF_AIFS,
            variable = WeatherVariable.TEMPERATURE,
            leadHours = 24,
            isExtremeTempOrGale = false,
        )
        val extremeAifs = RegionResolver.priorWeight(
            region = RegionTag.IT_NORTH,
            modelId = ModelId.ECMWF_AIFS,
            variable = WeatherVariable.TEMPERATURE,
            leadHours = 24,
            isExtremeTempOrGale = true,
        )
        assertTrue(extremeAifs < normalAifs * 0.5)
    }
}
