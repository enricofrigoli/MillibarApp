package com.millibar.app.domain

import com.millibar.app.data.local.BackupCalibrationRow
import com.millibar.app.data.local.EncryptedBackupManager
import com.millibar.app.data.local.MillibarBackupPayload
import com.millibar.app.data.remote.GoogleWeatherClient
import com.millibar.app.data.remote.ItalianArpaClient
import com.millibar.app.data.remote.MeteoAlarmClient
import com.millibar.app.data.remote.OfficialAirQualityClient
import com.millibar.app.data.remote.RegionalAlpineClient
import com.millibar.app.domain.model.LiveStationKind
import com.millibar.app.domain.model.LiveStationReading
import com.millibar.app.domain.model.ModelId
import com.millibar.app.domain.model.RawHourlyPoint
import com.millibar.app.domain.model.RawModelForecast
import com.millibar.app.domain.model.RegionTag
import com.millibar.app.domain.model.SavedLocation
import com.millibar.app.domain.model.WeatherVariable
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.StringReader
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.ZoneOffset

class AuditRemediationTest {

    private val json = Json {
        ignoreUnknownKeys = true
        isLenient = true
        encodeDefaults = true
    }

    @Test
    fun encryptedBackupRoundTripsAndRejectsWrongPassphraseOrTampering() {
        val payload = MillibarBackupPayload(
            exportedAtEpochSec = 1_764_500_000L,
            locations = listOf(
                SavedLocation(
                    name = "San Nicolò a Tordino",
                    adminRegion = "Abruzzo",
                    countryCode = "IT",
                    lat = 42.685,
                    lon = 13.785,
                    elevationM = 185.0,
                    regionTag = RegionTag.IT_CENTRAL,
                    isPrimary = true,
                ),
            ),
            calibrationRows = listOf(
                BackupCalibrationRow(
                    locationIndex = 0,
                    modelId = ModelId.ICON_2I.name,
                    variable = WeatherVariable.TEMPERATURE.name,
                    sampleCount = 14,
                    ewmaBias = -0.85,
                    ewmaMae = 0.92,
                    ewmaRmseSq = 1.10,
                    lastVerifiedEpochSec = 1_764_490_000L,
                ),
            ),
            includedApiKeys = true,
            googleWeatherKey = "AIzaSyTestSecretKey12345",
            rainbowAiKey = "rbw_test_secret_key_98765",
            rainbowMapTilesEnabled = true,
            googleMonthlyCap = 4500,
            rainbowMonthlyCap = 6000,
        )

        val encrypted = EncryptedBackupManager.encryptPayload(payload, "correct-horse-battery", json)
        assertEquals("MBAR1", encrypted.copyOfRange(0, 5).toString(Charsets.US_ASCII))
        // Raw secret keys must never appear in plaintext inside the encrypted .mbar envelope
        val rawStr = encrypted.toString(Charsets.ISO_8859_1)
        assertFalse(rawStr.contains("AIzaSyTestSecretKey12345"))
        assertFalse(rawStr.contains("San Nicol"))

        val restored = EncryptedBackupManager.decryptPayload(encrypted, "correct-horse-battery", json)
        assertEquals(payload, restored)

        // Wrong passphrase must fail GCM authentication
        assertThrows(IllegalArgumentException::class.java) {
            EncryptedBackupManager.decryptPayload(encrypted, "wrong-passphrase", json)
        }

        // Single flipped bit in ciphertext must fail AES-GCM 128-bit tag verification
        val tampered = encrypted.copyOf()
        tampered[tampered.lastIndex - 3] = (tampered[tampered.lastIndex - 3].toInt() xor 0x01).toByte()
        assertThrows(IllegalArgumentException::class.java) {
            EncryptedBackupManager.decryptPayload(tampered, "correct-horse-battery", json)
        }
    }

    @Test
    fun googleWeatherRequestUsesHeaderInsteadOfUrlQueryAndDisablesDiskCache() {
        val secret = "AIzaSySuperSecretPersonalKey"
        val req = GoogleWeatherClient.buildHourlyRequest(
            lat = 45.4642,
            lon = 9.1900,
            apiKey = secret,
            totalHours = 48,
            pageSize = 24,
            pageToken = "tok_next",
        )

        assertFalse("API key must never appear in request URL", req.url.toString().contains(secret))
        assertNull(req.url.queryParameter("key"))
        assertEquals(secret, req.header("X-Goog-Api-Key"))
        assertTrue("BYOK requests must set Cache-Control: no-store", req.cacheControl.noStore)
    }

    @Test
    fun meteoAlarmMatchesBilingualRegionsAndFiltersHighMountainAltitudeAlerts() {
        val nowSec = 1_764_500_000L
        val sampleJson = """
            {
              "warnings": [
                {
                  "alert": {
                    "info": [
                      {
                        "language": "en-GB",
                        "event": "Dense Fog",
                        "severity": "Moderate",
                        "headline": "Yellow Fog Warning",
                        "description": "Dense fog across Po Valley",
                        "onset": "2025-11-30T00:00:00Z",
                        "expires": "2026-12-31T23:59:00Z",
                        "area": [
                          { "areaDesc": "Lombardia", "altitude": "0", "ceiling": "1968" }
                        ]
                      }
                    ]
                  }
                },
                {
                  "alert": {
                    "info": [
                      {
                        "language": "en-GB",
                        "event": "Alpine Gale",
                        "severity": "Severe",
                        "headline": "High Ridge Storm",
                        "description": "Storm above 2000m",
                        "onset": "2025-11-30T00:00:00Z",
                        "expires": "2026-12-31T23:59:00Z",
                        "area": [
                          { "areaDesc": "Lombardia", "altitude": "6562", "ceiling": "13123" }
                        ]
                      }
                    ]
                  }
                },
                {
                  "alert": {
                    "info": [
                      {
                        "language": "en-GB",
                        "event": "Heavy Rain",
                        "severity": "Moderate",
                        "headline": "Emilia Rain",
                        "expires": "2026-12-31T23:59:00Z",
                        "area": [
                          { "areaDesc": "Emilia e Romagna" }
                        ]
                      }
                    ]
                  }
                }
              ]
            }
        """.trimIndent()

        // Lowland Milan (122 m, English adminRegion="Lombardy") matches "Lombardia" Fog (0..600m)
        // and filters out the >2000m (6562 ft) Alpine Gale warning!
        val milanAlerts = MeteoAlarmClient.parseWarningsJson(
            json = json,
            body = sampleJson,
            adminRegion = "Lombardy",
            cityName = "Milan",
            elevationM = 122.0,
            nowSec = nowSec,
        )
        assertEquals(1, milanAlerts.size)
        assertEquals("Dense Fog", milanAlerts.single().event)

        // High-altitude Livigno (1816 m, within 250 m tolerance of 2000 m floor) receives Alpine Gale!
        val livignoAlerts = MeteoAlarmClient.parseWarningsJson(
            json = json,
            body = sampleJson,
            adminRegion = "Lombardy",
            cityName = "Livigno",
            elevationM = 1850.0,
            nowSec = nowSec,
        )
        assertEquals(1, livignoAlerts.size)
        assertEquals("Alpine Gale", livignoAlerts.single().event)

        // Hyphenated "Emilia-Romagna" matches native CAP "Emilia e Romagna"
        val bolognaAlerts = MeteoAlarmClient.parseWarningsJson(
            json = json,
            body = sampleJson,
            adminRegion = "Emilia-Romagna",
            cityName = "Bologna",
            elevationM = 54.0,
            nowSec = nowSec,
        )
        assertEquals(1, bolognaAlerts.size)
        assertEquals("Heavy Rain", bolognaAlerts.single().event)
    }

    @Test
    fun fusionStartsAtCurrentHourRetainsTodayLateAtNightAndHandoffsIconCh1ToCh2() {
        val romeZone = ZoneId.of("Europe/Rome")
        // 23:20 CET -> only 1 future hour (23:00 CET) remains in Today!
        val lateNightEpoch = LocalDateTime.of(2026, 11, 29, 23, 20).atZone(romeZone).toEpochSecond()
        val currentHour = (lateNightEpoch / 3600L) * 3600L

        val loc = SavedLocation(
            id = 1,
            name = "Milan",
            adminRegion = "Lombardy",
            countryCode = "IT",
            lat = 45.4642,
            lon = 9.1900,
            elevationM = 122.0,
            regionTag = RegionTag.IT_NORTH,
        )

        // Include past 12 hours of Nov 29 (afternoon high 16.0°C at -9h) + 40 future hours
        val ch1Points = (-12..33).map { h ->
            RawHourlyPoint(
                epochHour = currentHour + h * 3600L,
                temperature2m = if (h == -9) 16.0 else if (h < 0) 10.0 else 5.0,
                precipitationMm = 0.0,
            )
        }
        val ch2Points = (-12..40).map { h ->
            RawHourlyPoint(
                epochHour = currentHour + h * 3600L,
                // Deliberately +10°C higher than CH1 so we can verify CH2 has 0.0 weight while CH1 is present
                temperature2m = if (h == -9) 16.0 else if (h < 0) 10.0 else 15.0,
                precipitationMm = 0.0,
            )
        }

        val fused = WeatherFusionEngine.fuse(
            location = loc,
            nowEpochSec = lateNightEpoch,
            rawModels = listOf(
                RawModelForecast(
                    modelId = ModelId.ICON_CH1,
                    fetchedAtEpochSec = lateNightEpoch,
                    timezoneId = "Europe/Rome",
                    points = ch1Points,
                ),
                RawModelForecast(
                    modelId = ModelId.ICON_CH2,
                    fetchedAtEpochSec = lateNightEpoch,
                    timezoneId = "Europe/Rome",
                    points = ch2Points,
                ),
            ),
        )

        // 1. Hourly consensus starts at currentHour (never leaks currentHour - 3600L!)
        assertEquals(currentHour, fused.hourly.first().epochHour)

        // 2. At h=0..33h, ICON-CH1 suppresses sibling ICON-CH2 (consensus == 5.0°C, not 10.0°C!)
        assertEquals(5.0, fused.hourly[0].tempC, 0.01)
        // At h=+35h (after ICON-CH1 ends at +33h), ICON-CH2 seamlessly takes over (15.0°C)!
        val h35 = fused.hourly.first { it.epochHour == currentHour + 35 * 3600L }
        assertEquals(15.0, h35.tempC, 0.01)

        // 3. Today ("2026-11-29") is retained at 23:20 CET AND reflects afternoon 16.0°C High!
        assertEquals("2026-11-29", fused.daily.first().dateIso)
        assertEquals(16.0, fused.daily.first().tempMaxC, 0.05)
    }

    @Test
    fun liveLapseRateRejectsCrossCrestPairsBeyond25KmAndRegionResolverTrimsAdriaticArome() {
        val now = 1_764_500_000L
        val southSide = LiveStationReading(
            id = "s1",
            name = "South Valley",
            kind = LiveStationKind.ITALIAN_ARPA,
            lat = 46.40,
            lon = 11.30,
            elevationM = 300.0,
            distanceKm = 22.0,
            observedAtEpochSec = now,
            temperatureC = 2.0,
        )
        // 55 km north across the Alpine crest (Foehn/Stau contrast, > 25 km horizontal separation)
        val northCrest = LiveStationReading(
            id = "s2",
            name = "North Crest",
            kind = LiveStationKind.GEOSPHERE_AT,
            lat = 46.90,
            lon = 11.35,
            elevationM = 1400.0,
            distanceKm = 34.0,
            observedAtEpochSec = now,
            temperatureC = 5.0,
        )
        assertNull(CalibrationEngine.estimateLiveLapseRate(listOf(southSide, northCrest), now))

        // Rome (12.50°E) is inside AROME domain; San Nicolò a Tordino (13.79°E, Adriatic) is outside!
        // Every forecast is requested everywhere; outside a model's domain Open-Meteo answers with empty series, which the client
        // drops. No hand-drawn domain box (the AROME box at 12.6°E used to cut a model that does answer near the Adriatic).
        val romeModels = RegionResolver.openMeteoModelsFor(RegionTag.IT_CENTRAL, 41.90, 12.50)
        val adriaticModels = RegionResolver.openMeteoModelsFor(RegionTag.IT_CENTRAL, 42.68, 13.79)
        assertTrue(ModelId.AROME in romeModels)
        assertEquals(romeModels, adriaticModels)
        assertFalse(ModelId.GOOGLE_WEATHER in romeModels)
        assertFalse(ModelId.DWD_MOSMIX in romeModels)
    }

    @Test
    fun venetoSaxStreamDolomitiAvalancheAndUba24HourTimestampsParseCleanly() {
        val venetoSampleXml = """
            <CONTENITORE>
              <STAZIONE>
                <IDSTAZ>104</IDSTAZ>
                <NOME>Cortina d'Ampezzo</NOME>
                <TIPOSTAZ>METEO</TIPOSTAZ>
                <X>12.1357</X>
                <Y>46.5405</Y>
                <QUOTA>1224</QUOTA>
                <PROVINCIA>BL</PROVINCIA>
                <SENSORE>
                  <TYPE>TEMP</TYPE>
                  <DATI ISTANTE="202611301200"><VM>3.4</VM></DATI>
                </SENSORE>
                <SENSORE>
                  <TYPE>VVENTO</TYPE>
                  <DATI ISTANTE="202611301200"><VM>2.0</VM></DATI>
                </SENSORE>
              </STAZIONE>
            </CONTENITORE>
        """.trimIndent()

        val (stations, series) = ItalianArpaClient.parseVenetoXmlStream(StringReader(venetoSampleXml))
        assertEquals(1, stations.size)
        assertEquals("Cortina d'Ampezzo", stations.single().name)
        val pt = series.getValue("104").single()
        assertEquals(3.4, pt.tempC!!, 0.01)
        assertEquals(7.2, pt.windKmh!!, 0.01) // 2.0 m/s -> 7.2 km/h

        val dolomitiXml = """
            <bollettino>
              <data_emissione date="29/11/2026"/>
              <situazione>Neve ventata in quota.</situazione>
              <scadenza data="29 novembre">
                <area nome="DOLOMITI">
                  <pericolo>grado 2 moderato</pericolo>
                  <quote>Oltre i &gt; 2000m</quote>
                  <tipodivalanga>Valanghe: lastroni da vento</tipodivalanga>
                </area>
              </scadenza>
              <scadenza data="30 novembre">
                <area nome="DOLOMITI">
                  <pericolo>grado 3 marcato</pericolo>
                  <quote>Oltre i > 1800m</quote>
                  <tipodivalanga>Valanghe: neve fresca</tipodivalanga>
                </area>
              </scadenza>
            </bollettino>
        """.trimIndent()

        val nov30Noon = LocalDateTime.of(2026, 11, 30, 12, 0).atZone(ZoneId.of("Europe/Rome")).toEpochSecond()
        val freshBul = RegionalAlpineClient.parseVenetoDolomitiXml(dolomitiXml, lat = 46.54, nowEpochSec = nov30Noon)
        assertNotNull(freshBul)
        assertEquals(3, freshBul!!.dangerLevel) // Picked 30 novembre (grado 3), NOT first block (grado 2)!
        assertEquals("Above 1800m", freshBul.elevationBand)

        // 10 days later with no new bulletin -> suppressed as stale!
        val dec10Noon = nov30Noon + 10 * 86_400L
        assertNull(RegionalAlpineClient.parseVenetoDolomitiXml(dolomitiXml, lat = 46.54, nowEpochSec = dec10Noon))

        // UBA "24:00:00" end-of-day CET timestamp parses to 00:00 CET of next day
        val ubaEpoch = OfficialAirQualityClient.parseUbaTimestampEpochSec("2026-11-30 24:00:00")
        val expectedEpoch = LocalDateTime.of(2026, 12, 1, 0, 0).toEpochSecond(ZoneOffset.ofHours(1))
        assertEquals(expectedEpoch, ubaEpoch)
    }
}
