package com.millibar.app

import android.app.Application
import com.millibar.app.data.local.ApiKeysStore
import com.millibar.app.data.local.MillibarDatabase
import com.millibar.app.data.remote.AlpineStationsClient
import com.millibar.app.data.remote.BrightSkyClient
import com.millibar.app.data.remote.GitHubUpdateClient
import com.millibar.app.data.remote.GoogleWeatherClient
import com.millibar.app.data.remote.ItalianArpaClient
import com.millibar.app.data.remote.MetarClient
import com.millibar.app.data.remote.MeteoHubClient
import com.millibar.app.data.trust.StationTrustKeeper
import com.millibar.app.data.remote.MeteoAlarmClient
import com.millibar.app.data.remote.OfficialAirQualityClient
import com.millibar.app.data.remote.OpenMeteoClient
import com.millibar.app.data.remote.RadarMapClient
import com.millibar.app.data.remote.RainbowAiClient
import com.millibar.app.data.remote.RegionalAlpineClient
import com.millibar.app.data.remote.SensorCommunityClient
import com.millibar.app.data.repository.WeatherRepository
import com.millibar.app.data.worker.CalibrationWorker
import com.millibar.app.domain.i18n.I18n
import com.millibar.app.ui.components.setActiveAppLocale
import kotlinx.serialization.json.Json
import okhttp3.Cache
import okhttp3.OkHttpClient
import java.io.File
import java.util.concurrent.TimeUnit

class MillibarApp : Application() {

    lateinit var json: Json
        private set
    lateinit var httpClient: OkHttpClient
        private set
    lateinit var database: MillibarDatabase
        private set
    lateinit var apiKeysStore: ApiKeysStore
        private set
    lateinit var repository: WeatherRepository
        private set

    override fun onCreate() {
        super.onCreate()
        json = Json {
            ignoreUnknownKeys = true
            isLenient = true
            encodeDefaults = true
        }
        val httpDiskCache = Cache(File(cacheDir, "http_cache"), 28L * 1024L * 1024L)
        httpClient = OkHttpClient.Builder()
            .cache(httpDiskCache)
            .connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(20, TimeUnit.SECONDS)
            .writeTimeout(15, TimeUnit.SECONDS)
            .build()
        database = MillibarDatabase.build(this)
        apiKeysStore = ApiKeysStore(this)
        val startupLang = I18n.applyPreference(apiKeysStore.currentSnapshot().languagePref)
        setActiveAppLocale(startupLang)

        val brightSky = BrightSkyClient(httpClient, json)
        val alpineStations = AlpineStationsClient(httpClient, json)
        val meteoHub = MeteoHubClient(httpClient, json)
        repository = WeatherRepository(
            db = database,
            openMeteo = OpenMeteoClient(httpClient, json),
            brightSky = brightSky,
            meteoAlarm = MeteoAlarmClient(httpClient, json),
            italianArpa = ItalianArpaClient(httpClient, json),
            alpineStations = alpineStations,
            metarClient = MetarClient(httpClient, json),
            sensorCommunityClient = SensorCommunityClient(httpClient, json),
            officialAqClient = OfficialAirQualityClient(httpClient, json),
            regionalAlpineClient = RegionalAlpineClient(httpClient, json),
            radarMapClient = RadarMapClient(httpClient, json, apiKeysStore),
            googleWeatherClient = GoogleWeatherClient(httpClient, json),
            rainbowAiClient = RainbowAiClient(httpClient, json),
            forecaClient = com.millibar.app.data.remote.ForecaClient(httpClient, json),
            apiKeysStore = apiKeysStore,
            json = json,
            gitHubUpdateClient = GitHubUpdateClient(httpClient, json),
            onBackgroundSyncChanged = { enabled ->
                if (enabled) CalibrationWorker.schedule(this) else CalibrationWorker.cancel(this)
            },
            meteoHub = meteoHub,
            dpcRadar = com.millibar.app.data.remote.DpcRadarClient(httpClient, json),
            stationTrust = StationTrustKeeper(
                this,
                database.stationHourDao(),
                StationTrustKeeper.sources(brightSky, meteoHub, alpineStations),
                json,
            ),
        )
        if (apiKeysStore.currentSnapshot().backgroundSyncEnabled) {
            CalibrationWorker.schedule(this)
        } else {
            CalibrationWorker.cancel(this)
        }

        // Scrub any legacy BYOK URLs that may have been written to http_cache in prior versions
        Thread {
            runCatching {
                val it = httpDiskCache.urls()
                while (it.hasNext()) {
                    val u = it.next()
                    if (u.contains("googleapis.com", ignoreCase = true) ||
                        u.contains("rainbow.ai", ignoreCase = true) ||
                        u.contains("foreca.net", ignoreCase = true)
                    ) {
                        it.remove()
                    }
                }
            }
        }.start()
    }
}
