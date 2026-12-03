package com.millibar.app.data.repository

import androidx.room.withTransaction
import com.millibar.app.data.local.ApiKeysConfigSnapshot
import com.millibar.app.data.local.ApiKeysStore
import com.millibar.app.data.local.BackupCalibrationRow
import com.millibar.app.data.local.BackupGroundTruthRow
import com.millibar.app.data.local.BackupSnapshotRow
import com.millibar.app.data.local.CachedForecastEntity
import com.millibar.app.data.local.CachedLiveTelemetryEntity
import com.millibar.app.data.local.EncryptedBackupManager
import com.millibar.app.data.local.ForecastSnapshotEntity
import com.millibar.app.data.local.MillibarBackupPayload
import com.millibar.app.data.local.MillibarDatabase
import com.millibar.app.data.local.ModelCalibrationEntity
import com.millibar.app.data.local.ObservedGroundTruthEntity
import com.millibar.app.data.local.SavedLocationEntity
import com.millibar.app.data.remote.AlpineStationsClient
import com.millibar.app.data.remote.BrightSkyClient
import com.millibar.app.data.remote.GitHubUpdateClient
import com.millibar.app.data.remote.GoogleWeatherClient
import com.millibar.app.data.remote.ItalianArpaClient
import com.millibar.app.data.remote.MetarClient
import com.millibar.app.data.remote.MeteoHubClient
import com.millibar.app.data.remote.MeteoAlarmClient
import com.millibar.app.data.remote.OfficialAirQualityClient
import com.millibar.app.data.remote.OpenMeteoClient
import com.millibar.app.data.remote.RadarMapClient
import com.millibar.app.data.remote.RainbowAiClient
import com.millibar.app.data.remote.RegionalAlpineClient
import com.millibar.app.data.remote.SensorCommunityClient
import com.millibar.app.domain.AlpineAndRegionalWindEngine
import com.millibar.app.domain.AstronomyEngine
import com.millibar.app.domain.CalibrationEngine
import com.millibar.app.domain.ForecastTrendEngine
import com.millibar.app.domain.NowTelemetryEngine
import com.millibar.app.domain.RegionResolver
import com.millibar.app.domain.WeatherFusionEngine
import com.millibar.app.domain.i18n.AppLanguagePref
import com.millibar.app.domain.i18n.plural
import com.millibar.app.domain.i18n.tr
import com.millibar.app.domain.model.AirQualitySnapshot
import com.millibar.app.domain.model.ApiKeyTestResult
import com.millibar.app.domain.model.ArpaStationInfo
import com.millibar.app.domain.model.CurrentObservation
import com.millibar.app.domain.engine.Anchoring
import com.millibar.app.domain.engine.StationOverviewBuilder
import com.millibar.app.domain.engine.StationErrors
import com.millibar.app.domain.model.FusedForecastBundle
import com.millibar.app.domain.model.GroundTruthSourceType
import com.millibar.app.domain.model.LiveStationKind
import com.millibar.app.domain.model.LiveStationReading
import com.millibar.app.domain.model.ModelId
import com.millibar.app.domain.model.Past24hHourlyPoint
import com.millibar.app.domain.model.PreviousRunHourlyPoint
import com.millibar.app.domain.model.RadarMapMetadata
import com.millibar.app.domain.model.RadarNowcastPoint
import com.millibar.app.domain.model.RawHourlyPoint
import com.millibar.app.domain.model.RawLiveTelemetry
import com.millibar.app.domain.model.RawMinutely15ModelSeries
import com.millibar.app.domain.model.RawModelForecast
import com.millibar.app.domain.model.RawPreviousRunsSeries
import com.millibar.app.domain.model.RawRegionalContext
import com.millibar.app.domain.model.RegionTag
import com.millibar.app.domain.model.SavedLocation
import com.millibar.app.domain.model.StationConstants
import com.millibar.app.domain.model.TerrainHorizonProfile
import com.millibar.app.domain.model.UpdateCheckOutcome
import com.millibar.app.domain.model.WeatherAlert
import com.millibar.app.domain.model.WeatherVariable
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withContext
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.time.ZoneId
import java.time.ZoneOffset
import java.util.Locale
import kotlin.math.abs

data class VerificationReport(
    val newlyVerifiedSnapshots: Int,
    val pendingSnapshots: Int,
    val groundTruthLabel: String,
    val observationsStored: Int,
)

class WeatherRepository(
    private val db: MillibarDatabase,
    private val openMeteo: OpenMeteoClient,
    private val brightSky: BrightSkyClient,
    private val meteoAlarm: MeteoAlarmClient,
    private val italianArpa: ItalianArpaClient,
    private val alpineStations: AlpineStationsClient,
    private val metarClient: MetarClient,
    private val sensorCommunityClient: SensorCommunityClient,
    private val officialAqClient: OfficialAirQualityClient,
    private val regionalAlpineClient: RegionalAlpineClient,
    val radarMapClient: RadarMapClient,
    private val googleWeatherClient: GoogleWeatherClient,
    private val rainbowAiClient: RainbowAiClient,
    val apiKeysStore: ApiKeysStore,
    private val json: Json,
    private val gitHubUpdateClient: GitHubUpdateClient? = null,
    private val onBackgroundSyncChanged: ((Boolean) -> Unit)? = null,
    /** Italian civil-protection stations, only for pooling the stations' current errors. */
    private val meteoHub: MeteoHubClient? = null,
    /** The on-device station archive and checks (domain/trust). Null in tests: no station is held under suspicion. */
    private val stationTrust: com.millibar.app.data.trust.StationTrustKeeper? = null,
    /** Italy: the Civil Protection radar's last hour, shown in the Now tab only. */
    private val dpcRadar: com.millibar.app.data.remote.DpcRadarClient? = null,
    /** Optional Foreca key: its chance of rain as a Models tab benchmark, never blended. */
    private val forecaClient: com.millibar.app.data.remote.ForecaClient? = null,
) {
    private val cacheTtlSec = 25 * 60L // 25 minutes for NWP forecast grids
    private val liveTelemetryTtlSec = 15 * 60L // 15 minutes for live stations & street AQ

    val apiKeysConfig: StateFlow<ApiKeysConfigSnapshot> = apiKeysStore.config

    fun setBackgroundSyncEnabled(enabled: Boolean) {
        apiKeysStore.setBackgroundSyncEnabled(enabled)
        onBackgroundSyncChanged?.invoke(enabled)
    }

    suspend fun checkForAppUpdates(currentVersionName: String): UpdateCheckOutcome? {
        val client = gitHubUpdateClient ?: return null
        val outcome = client.checkForUpdates(currentVersionName)
        if (outcome !is UpdateCheckOutcome.Error) {
            apiKeysStore.recordUpdateCheckTimestamp(System.currentTimeMillis() / 1000L)
        }
        return outcome
    }

    suspend fun testGoogleWeatherKey(candidateKey: String, location: SavedLocation): ApiKeyTestResult {
        val result = googleWeatherClient.testApiKey(candidateKey, location.lat, location.lon)
        if (result.statusCode != null && result.statusCode in 200..299) {
            apiKeysStore.recordGoogleWeatherCalls(1)
        }
        return result
    }

    suspend fun testRainbowAiKey(candidateKey: String, location: SavedLocation): ApiKeyTestResult {
        val (result, callsMade) = rainbowAiClient.testApiKey(candidateKey, location.lat, location.lon)
        if (callsMade > 0) {
            apiKeysStore.recordRainbowAiCalls(callsMade)
        }
        return result
    }

    suspend fun testForecaKey(candidateKey: String, location: SavedLocation): ApiKeyTestResult {
        val client = forecaClient ?: return ApiKeyTestResult(false, null, "Foreca is not available in this build.")
        val (result, callsMade) = client.testApiKey(candidateKey, location.lat, location.lon)
        if (callsMade > 0) apiKeysStore.recordForecaCalls(callsMade)
        if (result.success) apiKeysStore.setForecaKeyRefused(false)
        return result
    }

    fun observeLocations(): Flow<List<SavedLocation>> =
        db.locationDao().observeAll().map { list -> list.map { it.toDomain(json) } }

    suspend fun ensureDefaultLocations(): List<SavedLocation> {
        val existing = db.locationDao().getAll()
        if (existing.isNotEmpty()) return existing.map { it.toDomain(json) }

        val defaults = listOf(
            SavedLocation(
                name = "Munich",
                adminRegion = "Bavaria",
                countryCode = "DE",
                lat = 48.1372,
                lon = 11.5756,
                elevationM = 519.0,
                regionTag = RegionTag.DE_SOUTH,
                groundTruthType = GroundTruthSourceType.AUTO_DEFAULT,
                isPrimary = true,
            ),
            SavedLocation(
                name = "Milan",
                adminRegion = "Lombardy",
                countryCode = "IT",
                lat = 45.4642,
                lon = 9.1900,
                elevationM = 122.0,
                regionTag = RegionTag.IT_NORTH,
                groundTruthType = GroundTruthSourceType.AUTO_DEFAULT,
                isPrimary = false,
            ),
            SavedLocation(
                name = "Rome",
                adminRegion = "Lazio",
                countryCode = "IT",
                lat = 41.9028,
                lon = 12.4964,
                elevationM = 21.0,
                regionTag = RegionTag.IT_CENTRAL,
                groundTruthType = GroundTruthSourceType.AUTO_DEFAULT,
                isPrimary = false,
            ),
        )
        defaults.forEach { db.locationDao().insert(SavedLocationEntity.fromDomain(it, json)) }
        return db.locationDao().getAll().map { it.toDomain(json) }
    }

    suspend fun addLocation(loc: SavedLocation): Long =
        db.locationDao().insert(SavedLocationEntity.fromDomain(loc, json))

    /** The stations' first history download now, also on mobile data (the "Download" button in the Now tab). */
    suspend fun fillStationHistoryNow(location: SavedLocation) {
        stationTrust?.fillNow(location.id, location.lat, location.lon)
    }

    suspend fun deleteLocation(locationId: Long) {
        db.locationDao().deleteById(locationId)
        db.forecastCacheDao().delete(locationId)
        db.liveTelemetryCacheDao().delete(locationId)
        db.snapshotDao().deleteForLocation(locationId)
        db.groundTruthDao().deleteForLocation(locationId)
        db.calibrationDao().deleteForLocation(locationId)
    }

    suspend fun setPrimaryLocation(locationId: Long) {
        db.locationDao().setPrimary(locationId)
    }

    suspend fun searchCities(query: String): List<SavedLocation> = openMeteo.searchCities(query)

    suspend fun discoverNearbyArpaStations(location: SavedLocation): List<ArpaStationInfo> =
        italianArpa.discoverNearbyStations(
            lat = location.lat,
            lon = location.lon,
            maxDistanceKm = StationConstants.MAX_STATION_DISTANCE_KM,
        )

    suspend fun fetchRadarMapMetadata(forceRefresh: Boolean = false): RadarMapMetadata? =
        radarMapClient.fetchRadarMetadata(forceRefresh)

    suspend fun updateGroundTruthSource(
        locationId: Long,
        sourceType: GroundTruthSourceType,
        arpaStation: ArpaStationInfo?,
    ) {
        val entity = db.locationDao().getById(locationId) ?: return
        val updated = entity.toDomain(json).copy(
            groundTruthType = sourceType,
            arpaStation = arpaStation,
        )
        db.locationDao().update(SavedLocationEntity.fromDomain(updated, json))
    }

    suspend fun resetCalibration(locationId: Long) {
        db.calibrationDao().deleteForLocation(locationId)
        db.snapshotDao().deleteForLocation(locationId)
        db.groundTruthDao().deleteForLocation(locationId)
    }

    suspend fun countPendingSnapshots(locationId: Long): Int =
        db.snapshotDao().countPending(locationId)

    /**
     * Loads and fuses multi-model weather data + 15m hyper-short nowcast + dProg/dt trend +
     * astronomy (with 3D mountain horizon) + Alpine/regional-wind diagnostics + live <= 40 km Now telemetry
     * + optional BYOK Google Weather benchmark & Rainbow.ai 4h AI radar nowcast.
     */
    suspend fun getFusedForecast(
        locationId: Long,
        applyCalibration: Boolean = true,
        forceRefresh: Boolean = false,
    ): Result<FusedForecastBundle> = withContext(Dispatchers.Default) {
        val locEntity = db.locationDao().getById(locationId)
            ?: return@withContext Result.failure(IllegalArgumentException("Location not found"))
        val location = locEntity.toDomain(json)
        val nowSec = System.currentTimeMillis() / 1000L

        val cached = db.forecastCacheDao().get(locationId)
        val cachedRegionalContext = cached?.regionalContextJson?.let {
            runCatching { json.decodeFromString<RawRegionalContext>(it) }.getOrNull()
        }
        // Re-fetch once if upgraded from DB v2 or if Google Weather BYOK was enabled after caching this city
        val hasV3Fields = cached?.minutely15Json != null
        val missingGoogleInCache = apiKeysStore.currentSnapshot().isGoogleActive && cachedRegionalContext?.googleBenchmark == null
        val isCacheFresh = cached != null && hasV3Fields && !missingGoogleInCache && (nowSec - cached.fetchedAtEpochSec) < cacheTtlSec

        val forecastDeferred = async {
            if (!forceRefresh && isCacheFresh) cached
            else runCatching {
                fetchAndCacheRemote(
                    location = location,
                    nowSec = nowSec,
                    existingTerrainHorizon = cachedRegionalContext?.terrainHorizon,
                )
            }.getOrNull() ?: cached
        }
        val liveTelemetryDeferred = async {
            getOrFetchLiveTelemetry(location, nowSec, forceRefresh)
        }

        val bundleSource = forecastDeferred.await()
            ?: return@withContext Result.failure(
                IllegalStateException(
                    tr(
                        "Unable to fetch weather data and no offline cache is available.",
                        "Wetterdaten konnten nicht geladen werden und kein Offline-Cache ist verfügbar.",
                        "Impossibile scaricare i dati meteo e nessuna cache offline è disponibile.",
                    ),
                ),
            )
        val liveTelemetry = liveTelemetryDeferred.await()

        val rawModels = decodeOrDefault(bundleSource.rawModelsJson, emptyList<RawModelForecast>())
        val bsCurrentObs = bundleSource.currentObsJson?.let {
            runCatching { json.decodeFromString<CurrentObservation>(it) }.getOrNull()
        }?.takeIf {
            // Only a station that stands for the place: within 20 km and 250 m of height (StationConstants).
            StationConstants.standsForPlace(it.stationDistanceKm, it.stationElevationM, location.elevationM)
        }?.takeIf { obs ->
            // Bright Sky's nearest station is never the main figure while the checks hold it under suspicion.
            liveTelemetry?.stations.orEmpty().none { it.kind == LiveStationKind.DWD_SYNOP && it.name == obs.stationName && it.suspect }
        }
        // In Italy, Alps & rest of Europe, promote best elevation-matched official station strictly <= 40 km
        val effectiveCurrentObs = bsCurrentObs ?: promoteOfficialStationToCurrentObs(liveTelemetry, location.elevationM)

        val alerts = decodeOrDefault(bundleSource.alertsJson, emptyList<WeatherAlert>())
        val rawRadar = liveTelemetry?.radarNowcast?.takeIf { it.isNotEmpty() }
            ?: decodeOrDefault(bundleSource.radarJson, emptyList<RadarNowcastPoint>())
        val radar = rawRadar.filter { it.epochSec >= nowSec - 360L }
        val aq = bundleSource.airQualityJson?.let {
            runCatching { json.decodeFromString<AirQualitySnapshot>(it) }.getOrNull()
        }
        val minutely15 = bundleSource.minutely15Json?.let {
            decodeOrDefault(it, emptyList<RawMinutely15ModelSeries>())
        }.orEmpty()
        val previousRuns = bundleSource.previousRunsJson?.let {
            runCatching { json.decodeFromString<RawPreviousRunsSeries>(it) }.getOrNull()
        } ?: buildPreviousRunsFromLocalSnapshots(locationId, nowSec, rawModels)
        val regionalContext = bundleSource.regionalContextJson?.let {
            runCatching { json.decodeFromString<RawRegionalContext>(it) }.getOrNull()
        }

        val calRecords = loadCalibrationMap(locationId)
        val liveLapseEstimate = CalibrationEngine.estimateLiveLapseRate(
            stations = liveTelemetry?.stations.orEmpty(),
            nowEpochSec = nowSec,
        )

        val baseFused = WeatherFusionEngine.fuse(
            location = location,
            nowEpochSec = nowSec,
            rawModels = rawModels,
            currentObservation = effectiveCurrentObs,
            alerts = alerts,
            radarNowcast = radar,
            airQuality = aq,
            calibrationRecords = calRecords,
            terrainHorizon = regionalContext?.terrainHorizon,
            liveLapseRateCPer100m = liveLapseEstimate?.rateCPer100m,
            applyCalibration = applyCalibration,
            activeGroundTruthLabel = describeGroundTruth(location),
            currentSamples = StationErrors.toEngine(liveTelemetry?.currentErrorSamples.orEmpty()),
        )

        val cityZone = runCatching { ZoneId.of(baseFused.timezoneId) }.getOrDefault(ZoneOffset.UTC)

        val nowSummary = NowTelemetryEngine.buildSummary(
            location = location,
            nowEpochSec = nowSec,
            hourlyConsensus = baseFused.hourly,
            rawModels = rawModels,
            airQuality = aq,
            liveTelemetry = liveTelemetry,
            timeZone = cityZone,
        )

        val rainbowPts = if (apiKeysStore.currentSnapshot().rainbowAiEnabled &&
            apiKeysStore.currentSnapshot().hasRainbowAiKey
        ) {
            liveTelemetry?.rainbowNowcast.orEmpty()
        } else {
            emptyList()
        }
        val rainbowSummary = RainbowAiClient.buildSummary(
            points = rainbowPts,
            intensitySummary = liveTelemetry?.rainbowIntensity,
            nowEpochSec = nowSec,
            fetchedAtEpochSec = liveTelemetry?.fetchedAtEpochSec ?: nowSec,
        )

        val hyperShort = WeatherFusionEngine.fuseHyperShortNowcast(
            nowEpochSec = nowSec,
            minutelySeries = minutely15,
            radarNowcast = radar,
            hourlyConsensus = baseFused.hourly,
            rainbowNowcast = rainbowPts,
        )

        val (trendSummary, annotatedDaily) = ForecastTrendEngine.buildTrendAndAnnotateDaily(
            nowEpochSec = nowSec,
            hourlyConsensus = baseFused.hourly,
            dailyConsensus = baseFused.daily,
            previousRuns = previousRuns,
            timeZone = cityZone,
        )

        val alpineSummary = AlpineAndRegionalWindEngine.buildSummary(
            location = location,
            hourly = baseFused.hourly,
            nearbyStations = nowSummary?.nearbyStations.orEmpty(),
            rawContext = regionalContext,
        )

        val googleBench = if (apiKeysStore.currentSnapshot().googleWeatherEnabled &&
            apiKeysStore.currentSnapshot().hasGoogleWeatherKey
        ) {
            regionalContext?.googleBenchmark?.let { rawGoogle ->
                val gCal = calRecords[ModelId.GOOGLE_WEATHER to WeatherVariable.TEMPERATURE]
                GoogleWeatherClient.annotateComparison(
                    raw = rawGoogle,
                    millibarHourly = baseFused.hourly,
                    verifiedSampleCount = gCal?.sampleCount ?: 0,
                    verifiedEwmaBias = gCal?.takeIf { it.sampleCount > 0 }?.ewmaBias,
                    verifiedEwmaMae = gCal?.takeIf { it.sampleCount > 0 }?.ewmaMae,
                )
            }
        } else {
            null
        }

        Result.success(
            baseFused.copy(
                daily = annotatedDaily,
                nowSummary = nowSummary,
                hyperShortNowcast = hyperShort,
                forecastTrend = trendSummary,
                alpineSummary = alpineSummary,
                googleBenchmark = googleBench,
                rainbowNowcast = rainbowSummary,
                forecaBenchmark = liveTelemetry?.foreca?.takeIf {
                    apiKeysStore.currentSnapshot().let { c -> c.hasForecaKey && c.forecaEnabled }
                },
            ),
        )
    }

    private suspend fun getOrFetchLiveTelemetry(
        location: SavedLocation,
        nowSec: Long,
        forceRefresh: Boolean,
    ): RawLiveTelemetry? = coroutineScope {
        val cached = db.liveTelemetryCacheDao().get(location.id)
        if (!forceRefresh && cached != null && (nowSec - cached.fetchedAtEpochSec) < liveTelemetryTtlSec) {
            val decoded = runCatching {
                json.decodeFromString<RawLiveTelemetry>(cached.telemetryJson)
            }.getOrNull()
            val missingRainbow = apiKeysStore.currentSnapshot().isRainbowActive &&
                decoded?.rainbowNowcast.isNullOrEmpty() &&
                decoded?.rainbowIntensity == null
            // A Foreca key added after this city was cached (a refused key is not retried before the cache expires).
            val missingForeca = forecaClient != null && apiKeysStore.currentSnapshot().let { it.isForecaActive && !it.forecaKeyRefused } &&
                decoded?.foreca == null
            if (decoded != null && decoded.past24hPoints.isNotEmpty() && !missingRainbow && !missingForeca) {
                return@coroutineScope decoded
            }
        }

        val isGermany = RegionResolver.supportsBrightSky(location.regionTag)
        val isItaly = RegionResolver.isItaly(location.regionTag)
        val rainbowKey = if (apiKeysStore.hasRainbowQuotaRemaining(1)) apiKeysStore.getRainbowAiKey() else null
        val forecaKey = if (forecaClient != null && apiKeysStore.hasForecaQuotaRemaining(2)) apiKeysStore.getForecaKey() else null

        val dwdDef = async {
            if (isGermany) runCatching { brightSky.fetchNearbySynopStations(location.lat, location.lon) }
                .getOrDefault(emptyList())
            else emptyList()
        }
        // MeteoHub's civil-protection networks give central and southern Italy stations to pool (not shown in the Now tab).
        val meteoHubDef = async {
            if (isItaly && meteoHub != null) runCatching { meteoHub.fetchLive(location.lat, location.lon, StationErrors.POOL_KM, nowSec) }
                .getOrDefault(MeteoHubClient.Live(emptyList(), emptyMap(), emptyList()))
            else MeteoHubClient.Live(emptyList(), emptyMap(), emptyList())
        }
        // More DWD stations, out to 60 km, only for pooling the stations' current errors (not shown in the Now tab).
        val dwdPoolDef = async {
            if (isGermany) runCatching {
                brightSky.fetchTemperatureStationsNear(location.lat, location.lon, StationErrors.POOL_KM, StationErrors.MOST)
            }.getOrDefault(emptyList())
            else emptyList()
        }
        val arpaDef = async {
            if (isItaly) runCatching {
                italianArpa.fetchLiveNearbyReadings(location.lat, location.lon, location.arpaStation)
            }.getOrDefault(emptyList())
            else emptyList()
        }
        val alpineDef = async {
            runCatching {
                alpineStations.fetchNearbyStations(
                    lat = location.lat,
                    lon = location.lon,
                    targetElevationM = location.elevationM,
                )
            }.getOrDefault(emptyList())
        }
        val metarDef = async {
            runCatching {
                metarClient.fetchNearbyMetars(
                    lat = location.lat,
                    lon = location.lon,
                    maxDistanceKm = StationConstants.MAX_STATION_DISTANCE_KM,
                )
            }.getOrDefault(emptyList())
        }
        val streetDef = async {
            runCatching { sensorCommunityClient.fetchStreetCluster(location.lat, location.lon) }
                .getOrNull()
        }
        val officialAqDef = async {
            runCatching {
                officialAqClient.fetchNearestOfficialAq(location.lat, location.lon, location.countryCode)
            }.getOrNull()
        }
        val satRadDef = async {
            runCatching { openMeteo.fetchSatelliteTotalRadiation(location.lat, location.lon) }
                .getOrDefault(emptyList())
        }
        val dwdRadarDef = async {
            if (BrightSkyClient.supportsDwdRadarGrid(location.lat, location.lon)) {
                runCatching { brightSky.fetchRadarNowcast(location.lat, location.lon) }
                    .getOrDefault(emptyList())
            } else {
                emptyList()
            }
        }
        val rainbowDef = async {
            if (!rainbowKey.isNullOrBlank()) {
                runCatching {
                    val outcome = rainbowAiClient.fetch4hNowcast(location.lat, location.lon, rainbowKey)
                    if (outcome.callsMade > 0) apiKeysStore.recordRainbowAiCalls(outcome.callsMade)
                    outcome
                }.getOrNull()
            } else {
                null
            }
        }
        val forecaDef = async {
            if (forecaClient != null && !forecaKey.isNullOrBlank()) {
                runCatching {
                    val outcome = forecaClient.fetchBenchmark(location.lat, location.lon, forecaKey, nowSec)
                    apiKeysStore.recordForecaCalls(outcome.callsMade)
                    apiKeysStore.setForecaKeyRefused(outcome.keyRefused)
                    outcome.benchmark
                }.getOrNull()
            } else {
                null
            }
        }
        val dpcDef = async {
            if (isItaly && dpcRadar != null) runCatching { dpcRadar.fetchLastHour(location.lat, location.lon, nowSec) }.getOrNull() else null
        }
        val past24hOmDef = async {
            runCatching { openMeteo.fetchPast24hAnalysis(location.lat, location.lon, location.elevationM) }
                .getOrDefault(emptyList())
        }
        val past24hDwdDef = async {
            if (isGermany) {
                runCatching { brightSky.fetchPast24hSynopHistory(location.lat, location.lon, location.elevationM) }.getOrNull()?.takeIf { it.points.isNotEmpty() }
            } else {
                null
            }
        }
        // Stations the last rating held under suspicion are not the past-24h station (this refresh's rating comes later).
        val knownSuspects = stationTrust?.suspects(location.id).orEmpty()
        val past24hArpaDef = async {
            if (isItaly) {
                runCatching { fetchPast24hItalianArpaHistory(location, knownSuspects) }.getOrNull()
            } else {
                null
            }
        }
        val past24hAlpineDef = async {
            if (!isGermany && !isItaly) {
                runCatching { fetchPast24hAlpineHistory(location, knownSuspects) }.getOrNull()
            } else {
                null
            }
        }

        val fetchedStations = buildList {
            addAll(dwdDef.await())
            addAll(arpaDef.await())
            addAll(alpineDef.await())
            addAll(metarDef.await())
            streetDef.await()?.let { add(it) }
        }
        // The on-device checks (dev app TrustService): stations under suspicion adjust nothing and are never the main figure.
        val meteoHubLive = meteoHubDef.await()
        val meteoHubStations = meteoHubLive.stations
        val meteoHubHours = meteoHubLive.hours
        val poolInput = fetchedStations + dwdPoolDef.await() + meteoHubStations
        val trust = stationTrust?.let { k -> runCatching { k.update(location.id, location.lat, location.lon, poolInput, nowSec, meteoHubHours) }.getOrNull() }
            ?: com.millibar.app.domain.trust.TrustBook.EMPTY
        val rawStations = fetchedStations.filter { it.distanceKm <= StationConstants.MAX_STATION_DISTANCE_KM }
        // Regional Italian readings take the temperature of their MeteoHub copy when it is newer (ARPA Lombardia publishes
        // hours late); the station correction above keeps its own inputs.
        val stations = deduplicateColocatedStations(rawStations).map { com.millibar.app.domain.engine.MeteoHubCopies.freshen(it, meteoHubStations) }.map { st ->
            if (stationTrust == null || !st.kind.isOfficialReference || st.temperatureC == null) st
            else st.copy(trust = trust[st.id, com.millibar.app.domain.trust.TrustVariable.TEMPERATURE], trustChecked = true)
        }

        // Current errors of the stations around, each against the models at its own spot (dev app Phase 0, 6c).
        val (poolCandidates, poolStatus) = StationErrors.assess(poolInput, nowSec, trust)
        val currentErrorSamples = if (poolCandidates.size < Anchoring.MINIMUM_STATIONS) emptyList() else runCatching {
            val temps = openMeteo.fetchTemperatureAtStations(poolCandidates.map { Triple(it.lat, it.lon, it.elevationM!!) }, StationErrors.models)
            poolCandidates.zip(temps).mapNotNull { (st, perModel) -> StationErrors.sample(st, perModel) }
        }.getOrDefault(emptyList())

        val satRad = satRadDef.await()
        val offAq = officialAqDef.await()?.takeIf {
            it.distanceKm <= StationConstants.MAX_STATION_DISTANCE_KM
        }
        val liveRadar = dwdRadarDef.await()
        val rainbowOutcome = rainbowDef.await()
        val past24hOm = past24hOmDef.await()
        // A station this refresh's rating holds under suspicion is not shown as the past 24 hours either (the label names it:
        // "DWD SYNOP · Name (…)", "MeteoSwiss: Name", "GeoSphere AT: Name", "<network> · Name (…)"); the model analysis stands in.
        val past24hStation = (past24hDwdDef.await() ?: past24hArpaDef.await() ?: past24hAlpineDef.await())?.takeIf { hist ->
            val l = hist.label.orEmpty()
            val names = hist.sources?.stations.orEmpty()
            poolInput.none { st ->
                st.heldSuspectBy(trust) && st.name.substringBefore(" (").trim().let { n ->
                    n.isNotBlank() && (l.contains(" · $n (") || l.endsWith(": $n") || names.any { it.equals(n, ignoreCase = true) })
                }
            }
        }
        val lapseStations = com.millibar.app.domain.engine.MeteoHubCopies.lapseCandidates(meteoHubStations, location.elevationM) { it.heldSuspectBy(trust) }
        // The same estimate as the Now tab's inversion box (with MeteoHub's stations in Italy).
        val liveLapseRate = CalibrationEngine.estimateLiveLapseRate(stations.filter { !it.suspect } + lapseStations, nowSec)?.rateCPer100m

        val (mergedPast24h, past24hSource, past24hObserved) = mergePast24hHistory(
            location = location,
            nowSec = nowSec,
            omPoints = past24hOm,
            station = past24hStation,
            satRad = satRad,
            liveLapseRateCPer100m = liveLapseRate,
        )

        if (stations.isEmpty() && satRad.isEmpty() && offAq == null && liveRadar.isEmpty() && mergedPast24h.isEmpty()) {
            return@coroutineScope cached?.let {
                runCatching { json.decodeFromString<RawLiveTelemetry>(it.telemetryJson) }.getOrNull()
            }
        }

        val telemetry = RawLiveTelemetry(
            fetchedAtEpochSec = nowSec,
            stations = stations,
            satelliteRadiation = satRad,
            officialAqStation = offAq,
            radarNowcast = liveRadar,
            rainbowNowcast = rainbowOutcome?.points.orEmpty(),
            rainbowIntensity = rainbowOutcome?.intensitySummary,
            past24hPoints = mergedPast24h,
            past24hSourceLabel = past24hSource,
            past24hIsStationObserved = past24hObserved,
            past24hSources = past24hStation?.sources?.takeIf { past24hObserved },
            lapseStations = lapseStations,
            currentErrorSamples = currentErrorSamples,
            dpcRadar = dpcDef.await(),
            foreca = forecaDef.await(),
            stationHistoryOfferMb = stationTrust?.historyOfferMb(location.id, location.lat, location.lon),
            stationOverview = runCatching {
                StationOverviewBuilder.build(
                    place = com.millibar.app.domain.engine.Site("place", location.lat, location.lon, location.elevationM),
                    fetched = poolInput,
                    shownIds = stations.map { it.id }.toSet(),
                    poolStatus = poolStatus,
                    samples = StationErrors.toEngine(currentErrorSamples),
                    nowEpochSec = nowSec,
                    trust = trust,
                    trustChecked = stationTrust != null,
                    archived = stationTrust?.archivedStations(location.id).orEmpty(),
                    volunteers = meteoHubLive.volunteers,
                )
            }.getOrNull(),
        )
        db.liveTelemetryCacheDao().upsert(
            CachedLiveTelemetryEntity(
                locationId = location.id,
                fetchedAtEpochSec = nowSec,
                telemetryJson = json.encodeToString(telemetry),
            ),
        )
        telemetry
    }

    /**
     * Merges co-located AIRPORT_METAR observations (within 5 km and 50 m) onto the primary national
     * weather station (DWD SYNOP, MeteoSwiss, GeoSphere AT, Italian ARPA) so airports never appear twice.
     */
    private fun LiveStationReading.heldSuspectBy(book: com.millibar.app.domain.trust.TrustBook) =
        book.suspect(id, com.millibar.app.domain.trust.TrustVariable.TEMPERATURE)

    private fun deduplicateColocatedStations(stations: List<LiveStationReading>): List<LiveStationReading> {
        val primaries = stations.filter { it.kind != LiveStationKind.AIRPORT_METAR }
        val metars = stations.filter { it.kind == LiveStationKind.AIRPORT_METAR }
        if (metars.isEmpty() || primaries.isEmpty()) return stations

        val consumedMetarIds = HashSet<String>()
        val enrichedPrimaries = primaries.map { prim ->
            if (!prim.kind.isOfficialReference) return@map prim
            val colocatedMetar = metars.firstOrNull { m ->
                m.id !in consumedMetarIds &&
                    // The same airfield is often both; positions differ by up to a few km (Frankfurt: 3.5 km). Dev app rule: 5 km, 50 m.
                    CalibrationEngine.haversineKm(prim.lat, prim.lon, m.lat, m.lon) <= 5.0 &&
                        (prim.elevationM == null || m.elevationM == null || abs(prim.elevationM - m.elevationM) <= 50.0)
            } ?: return@map prim
            consumedMetarIds += colocatedMetar.id
            prim.copy(
                cloudCeilingM = prim.cloudCeilingM ?: colocatedMetar.cloudCeilingM,
                flightCategory = prim.flightCategory ?: colocatedMetar.flightCategory,
                wxSummary = prim.wxSummary ?: colocatedMetar.wxSummary,
            )
        }
        val remainingMetars = metars.filter { it.id !in consumedMetarIds }
        return enrichedPrimaries + remainingMetars
    }

    private suspend fun fetchPast24hAlpineHistory(
        location: SavedLocation,
        exclude: Set<String> = emptySet(),
    ): com.millibar.app.domain.model.StationHistory? {
        val (label, elevM, rawObs) = alpineStations.fetchHistoricalGroundTruth(
            lat = location.lat,
            lon = location.lon,
            targetElevationM = location.elevationM,
            maxDistanceKm = StationConstants.OWN_STATION_MAX_KM,
            exclude = exclude,
            maxHeightDiffM = StationConstants.OWN_STATION_MAX_HEIGHT_DIFF_M,
        ) ?: return null
        if (rawObs.size < 6) return null
        val points = rawObs.map { pt ->
            val rh = pt.relativeHumidity2m ?: if (pt.temperature2m != null && pt.dewPoint2m != null) {
                WeatherFusionEngine.relativeHumidityFromTempDewPoint(pt.temperature2m, pt.dewPoint2m)
            } else null
            Past24hHourlyPoint(
                epochHour = pt.epochHour,
                tempC = pt.temperature2m,
                precipMm = pt.precipitationMm?.coerceAtLeast(0.0),
                relativeHumidityPct = rh,
                solarRadiationWm2 = pt.solarRadiationWm2?.coerceAtLeast(0.0),
                windSpeedKmh = pt.windSpeed10mKmh,
                windGustKmh = pt.windGusts10mKmh,
            )
        }
        return com.millibar.app.domain.model.StationHistory(label, elevM, points)
    }

    /**
     * Pulls real hourly past-24h station observations from the best elevation-matched Italian ARPA station
     * within 40 km (pinned station if configured, otherwise automatically selected from regional catalogs). Complete
     * hours the region has not published yet come from the same station's copy on MeteoHub, when it has one.
     */
    private suspend fun fetchPast24hItalianArpaHistory(
        location: SavedLocation,
        exclude: Set<String> = emptySet(),
    ): com.millibar.app.domain.model.StationHistory? {
        val pinned = location.arpaStation?.let { st ->
            val d = CalibrationEngine.haversineKm(location.lat, location.lon, st.lat, st.lon)
            if (d <= StationConstants.MAX_STATION_DISTANCE_KM) st.copy(distanceKm = d) else null
        }
        val bestStation = pinned ?: italianArpa.discoverNearbyStations(
            lat = location.lat,
            lon = location.lon,
            maxDistanceKm = StationConstants.MAX_STATION_DISTANCE_KM,
        ).filter { italianArpa.readingIdOf(it) !in exclude && StationConstants.standsForPlace(it.distanceKm, it.elevationM, location.elevationM) }.minByOrNull {
            CalibrationEngine.stationSelectionScore(it.distanceKm, it.elevationM, location.elevationM)
        } ?: return null

        val rawObs = italianArpa.fetchStationObservations(bestStation)
        if (rawObs.size < 6) return null

        val points = rawObs.map { pt ->
            val rh = pt.relativeHumidity2m ?: if (pt.temperature2m != null && pt.dewPoint2m != null) {
                WeatherFusionEngine.relativeHumidityFromTempDewPoint(pt.temperature2m, pt.dewPoint2m)
            } else {
                null
            }
            Past24hHourlyPoint(
                epochHour = pt.epochHour,
                tempC = pt.temperature2m,
                precipMm = pt.precipitationMm?.coerceAtLeast(0.0),
                relativeHumidityPct = rh,
                solarRadiationWm2 = pt.solarRadiationWm2?.coerceAtLeast(0.0),
                windSpeedKmh = pt.windSpeed10mKmh,
                windGustKmh = pt.windGusts10mKmh,
            )
        }
        val label = "${bestStation.network.label} · ${bestStation.name} (${"%.1f".format(Locale.US, bestStation.distanceKm)} km)"
        val (filled, fromMeteoHub) = fillFromMeteoHub(bestStation, points)
        val run = com.millibar.app.domain.model.Past24hSourceRun(bestStation.name, bestStation.distanceKm, 0L, bestStation.elevationM)
        val runs = com.millibar.app.domain.model.Past24hSources.runsOf(
            filled.map { it.epochHour to if (it.epochHour in fromMeteoHub) run.copy(via = "MeteoHub") else run },
        )
        return com.millibar.app.domain.model.StationHistory(
            label = label,
            heightM = bestStation.elevationM,
            points = filled,
            sources = com.millibar.app.domain.model.Past24hSources(bestStation.network.label, runs),
        )
    }

    /**
     * The hours after the region's last one (and that last hour, which can be part of an hour) from the station's MeteoHub
     * copy, only hours MeteoHub has complete. Returns the points and the hours that came from MeteoHub after the last one.
     */
    private suspend fun fillFromMeteoHub(
        station: com.millibar.app.domain.model.ArpaStationInfo,
        points: List<Past24hHourlyPoint>,
    ): Pair<List<Past24hHourlyPoint>, Set<Long>> {
        val hub = meteoHub ?: return points to emptySet()
        val lastHour = points.maxOfOrNull { it.epochHour } ?: return points to emptySet()
        val lastCompleteStart = (System.currentTimeMillis() / 1000L / 3600L) * 3600L - 3600L
        if (lastHour >= lastCompleteStart) return points to emptySet()
        val recent = runCatching {
            hub.fetchStationRecent(station.lat, station.lon, java.time.Instant.ofEpochSecond(lastHour - 600L), java.time.Instant.now())
        }.getOrNull() ?: return points to emptySet()
        val byHour = points.associateBy { it.epochHour }.toMutableMap()
        val added = HashSet<Long>()
        for (m in recent.hours) {
            if (m.epochHour < lastHour || m.epochHour > lastCompleteStart) continue
            val a = byHour[m.epochHour]
            byHour[m.epochHour] = Past24hHourlyPoint(
                epochHour = m.epochHour,
                tempC = m.tempC ?: a?.tempC,
                precipMm = m.precipMm ?: a?.precipMm,
                relativeHumidityPct = m.relativeHumidityPct ?: a?.relativeHumidityPct,
                solarRadiationWm2 = a?.solarRadiationWm2,
                windSpeedKmh = m.windSpeedKmh ?: a?.windSpeedKmh,
                windGustKmh = a?.windGustKmh,
            )
            if (m.epochHour > lastHour) added += m.epochHour
        }
        return byHour.values.sortedBy { it.epochHour } to added
    }

    private fun mergePast24hHistory(
        location: SavedLocation,
        nowSec: Long,
        omPoints: List<Past24hHourlyPoint>,
        station: com.millibar.app.domain.model.StationHistory?,
        satRad: List<com.millibar.app.domain.model.SatelliteRadiationPoint>,
        liveLapseRateCPer100m: Double? = null,
    ): Triple<List<Past24hHourlyPoint>, String?, Boolean> {
        val nowHour = (nowSec / 3600L) * 3600L
        val cutoffHour = nowHour - 24 * 3600L
        val omByHour = omPoints.filter { it.epochHour in cutoffHour..nowHour }.associateBy { it.epochHour }
        val stationList = station?.points.orEmpty().filter { it.epochHour in cutoffHour..nowHour }
        val stationByHour = stationList.associateBy { it.epochHour }
        val satByHour = satRad.filter { it.epochHour in cutoffHour..nowHour }.associate { it.epochHour to it.shortwaveWm2 }

        val allHours = (omByHour.keys + stationByHour.keys).distinct().sorted().takeLast(25)
        if (allHours.isEmpty()) return Triple(emptyList(), null, false)

        val useStation = stationByHour.size >= 8
        // The station's line ends at its last report: hours after it are not filled with a model, which would look like a
        // measurement at "now" (ARPA Lombardia publishes about three hours late; the MeteoHub copy fills what it has).
        val lastStationHour = if (useStation) stationByHour.keys.max() else null
        // Each hour's temperature is moved to the place's height from the height of the station that gave it.
        fun stElevAt(h: Long) = station?.sources?.heightAt(h) ?: station?.heightM
        val effectiveLapse = liveLapseRateCPer100m ?: CalibrationEngine.STANDARD_LAPSE_RATE_C_PER_100M

        val merged = allHours.map { h ->
            val d = if (useStation) stationByHour[h] else null
            val o = if (lastStationHour != null && h > lastStationHour) null else omByHour[h]
            val sat = satByHour[h]
            val stElev = stElevAt(h)
            val dTemp = d?.tempC?.let { t ->
                if (stElev != null && abs(stElev - location.elevationM) > 20.0) {
                    CalibrationEngine.adjustTempWithLapseRate(t, stElev, location.elevationM, effectiveLapse)
                } else {
                    t
                }
            }
            Past24hHourlyPoint(
                epochHour = h,
                tempC = dTemp ?: o?.tempC,
                precipMm = d?.precipMm ?: o?.precipMm,
                relativeHumidityPct = d?.relativeHumidityPct ?: o?.relativeHumidityPct,
                solarRadiationWm2 = d?.solarRadiationWm2 ?: sat ?: o?.solarRadiationWm2,
                windSpeedKmh = d?.windSpeedKmh ?: o?.windSpeedKmh,
                windGustKmh = d?.windGustKmh ?: o?.windGustKmh,
            )
        }

        val hasSatCoverage = satByHour.keys.any { it in allHours }
        val stationHasSolar = useStation && stationList.any { it.solarRadiationWm2 != null }
        val sourceLabel = when {
            useStation && !stationHasSolar && hasSatCoverage ->
                "${station?.label ?: "Ground Station"}${NowTelemetryEngine.SAT_SOLAR_SUFFIX}"
            useStation -> station?.label ?: "Ground Station"
            hasSatCoverage -> "Open-Meteo Analysis · Meteosat Sat Solar"
            else -> "Open-Meteo High-Res Analysis"
        }
        return Triple(merged, sourceLabel, useStation)
    }

    private fun promoteOfficialStationToCurrentObs(
        telemetry: RawLiveTelemetry?,
        targetElevationM: Double,
    ): CurrentObservation? {
        val st = telemetry?.stations.orEmpty()
            .filter {
                it.kind.isOfficialReference &&
                    it.temperatureC != null &&
                    !it.suspect &&
                    StationConstants.standsForPlace(it.distanceKm, it.elevationM, targetElevationM)
            }
            .minByOrNull { CalibrationEngine.stationSelectionScore(it.distanceKm, it.elevationM, targetElevationM, (System.currentTimeMillis() / 1000L - it.observedAtEpochSec) / 60.0) }
            ?: return null
        return CurrentObservation(
            sourceLabel = st.kind.badge,
            stationName = st.name,
            stationDistanceKm = st.distanceKm,
            stationElevationM = st.elevationM,
            observedAtEpochSec = st.observedAtEpochSec,
            temperatureC = st.temperatureC ?: return null,
            dewPointC = st.dewPointC,
            relativeHumidityPct = st.relativeHumidityPct,
            windSpeedKmh = st.windSpeedKmh,
            windDirectionDeg = st.windDirectionDeg,
            windGustKmh = st.windGustKmh,
            pressureMslHpa = st.pressureMslHpa,
        )
    }

    private suspend fun fetchAndCacheRemote(
        location: SavedLocation,
        nowSec: Long,
        existingTerrainHorizon: TerrainHorizonProfile? = null,
    ): CachedForecastEntity? = coroutineScope {
        val region = location.regionTag
        val omModelIds = RegionResolver.openMeteoModelsFor(region, location.lat, location.lon)
        val isGermany = RegionResolver.supportsBrightSky(region)
        val googleKey = if (apiKeysStore.hasGoogleQuotaRemaining(2)) apiKeysStore.getGoogleWeatherKey() else null

        val omForecastDef = async {
            openMeteo.fetchMultiModelForecast(
                lat = location.lat,
                lon = location.lon,
                models = omModelIds,
                forecastDays = 10,
                elevationM = location.elevationM,
            )
        }
        val minutely15Def = async {
            runCatching {
                openMeteo.fetchMinutely15Nowcast(location.lat, location.lon, omModelIds, location.elevationM)
            }.getOrDefault(emptyList())
        }
        val previousRunsDef = async {
            runCatching {
                openMeteo.fetchPreviousRunsTrend(location.lat, location.lon, forecastDays = 5, elevationM = location.elevationM)
            }.getOrNull()
        }
        val regionalAlpineDef = async {
            runCatching { regionalAlpineClient.fetchRegionalContext(location) }.getOrNull()
        }
        // Sample 30 m Copernicus DEM 360° horizon ring AT MOST ONCE per city and persist in RawRegionalContext
        val terrainHorizonDef = async {
            existingTerrainHorizon ?: runCatching {
                openMeteo.fetchTerrainHorizonProfile(location.lat, location.lon, location.elevationM)
            }.getOrNull()
        }
        val googleDef = async {
            if (!googleKey.isNullOrBlank()) {
                runCatching {
                    val outcome = googleWeatherClient.fetchHourlyBenchmark(location.lat, location.lon, googleKey, maxPages = 2)
                    if (outcome.callsMade > 0) apiKeysStore.recordGoogleWeatherCalls(outcome.callsMade)
                    outcome.summary
                }.getOrNull()
            } else {
                null
            }
        }
        // The ensemble API is no longer used: the 80% range is calibrated from the models' own spread, and the day's rain
        // chance from the share of models (dev app Phase 0, 6d and 6f). Dropping it saves a heavy request per refresh.
        val aqDef = async {
            runCatching { openMeteo.fetchAirQuality(location.lat, location.lon) }.getOrNull()
        }
        val bsObsDef = async {
            if (isGermany) runCatching { brightSky.fetchCurrentObservation(location.lat, location.lon) }.getOrNull()
            else null
        }
        val bsMosmixDef = async {
            if (isGermany) runCatching { brightSky.fetchMosmixForecast(location.lat, location.lon) }.getOrNull()
            else null
        }
        val bsAlertsDef = async {
            if (isGermany) runCatching { brightSky.fetchAlerts(location.lat, location.lon) }.getOrDefault(emptyList())
            else emptyList()
        }
        val maAlertsDef = async {
            runCatching {
                meteoAlarm.fetchAlerts(
                    countryCode = location.countryCode,
                    adminRegion = location.adminRegion,
                    cityName = location.name,
                    elevationM = location.elevationM,
                    lat = location.lat,
                    lon = location.lon,
                )
            }.getOrDefault(emptyList())
        }

        val models = buildList {
            addAll(omForecastDef.await())
            bsMosmixDef.await()?.let { add(it) }
        }
        if (models.isEmpty()) return@coroutineScope null

        val alerts = (bsAlertsDef.await() + maAlertsDef.await())
            .distinctBy { it.event.lowercase() + "|" + it.severity.lowercase() }

        val terrainHorizon = terrainHorizonDef.await()
        val googleBenchmark = googleDef.await()
        val baseRegional = regionalAlpineDef.await()
        val mergedRegional = when {
            baseRegional != null -> baseRegional.copy(
                terrainHorizon = terrainHorizon ?: baseRegional.terrainHorizon,
                googleBenchmark = googleBenchmark,
            )
            terrainHorizon != null || googleBenchmark != null -> RawRegionalContext(
                fetchedAtEpochSec = nowSec,
                terrainHorizon = terrainHorizon,
                googleBenchmark = googleBenchmark,
            )
            else -> null
        }

        // DWD 5-min radar nowcast is fetched in getOrFetchLiveTelemetry (15-min TTL) so we never double-request it
        val entity = CachedForecastEntity(
            locationId = location.id,
            fetchedAtEpochSec = nowSec,
            rawModelsJson = json.encodeToString(models),
            ensembleJson = "{}",
            currentObsJson = bsObsDef.await()?.let { json.encodeToString(it) },
            alertsJson = json.encodeToString(alerts),
            radarJson = "[]",
            airQualityJson = aqDef.await()?.let { json.encodeToString(it) },
            minutely15Json = json.encodeToString(minutely15Def.await()),
            previousRunsJson = previousRunsDef.await()?.let { json.encodeToString(it) },
            regionalContextJson = mergedRegional?.let { json.encodeToString(it) },
        )
        db.forecastCacheDao().upsert(entity)

        // Capture +24h/+48h snapshots for fusion models + independent Google Weather benchmark scoring
        val modelsForVerification = if (googleBenchmark != null && googleBenchmark.hourlyPoints.isNotEmpty()) {
            models + RawModelForecast(
                modelId = ModelId.GOOGLE_WEATHER,
                fetchedAtEpochSec = googleBenchmark.fetchedAtEpochSec,
                points = googleBenchmark.hourlyPoints,
            )
        } else {
            models
        }
        captureVerificationSnapshots(location.id, modelsForVerification, nowSec)
        entity
    }

    /**
     * Offline fallback for dProg/dt trends using Millibar's own local SQLite forecast_snapshots
     * captured during prior 24h/48h refreshes when Open-Meteo Previous Runs is unreachable.
     */
    private suspend fun buildPreviousRunsFromLocalSnapshots(
        locationId: Long,
        nowSec: Long,
        rawModels: List<RawModelForecast>,
    ): RawPreviousRunsSeries? {
        val currentHour = (nowSec / 3600L) * 3600L
        val snaps = db.snapshotDao().getFutureSnapshots(locationId, currentHour)
            .filter { (nowSec - it.issuedAtEpochSec) >= 12 * 3600L }
        if (snaps.isEmpty()) return null

        val snapsByHour = snaps.groupBy { it.targetEpochHour }
        val pts = snapsByHour.entries.sortedBy { it.key }.mapNotNull { (hour, rows) ->
            val curTemps = rawModels.filter { !it.modelId.isBenchmarkOnly }.mapNotNull { m ->
                m.points.firstOrNull { it.epochHour == hour }?.temperature2m
            }
            val prevTemps = rows.filter { it.modelId != ModelId.GOOGLE_WEATHER.name }.mapNotNull { it.temp2m }
            if (curTemps.isEmpty() || prevTemps.isEmpty()) return@mapNotNull null
            val curRain = rawModels.filter { !it.modelId.isBenchmarkOnly }.mapNotNull { m ->
                m.points.firstOrNull { it.epochHour == hour }?.precipitationMm
            }.takeIf { it.isNotEmpty() }?.average()
            val prevRain = rows.filter { it.modelId != ModelId.GOOGLE_WEATHER.name }.mapNotNull { it.precipMm }
                .takeIf { it.isNotEmpty() }?.average()

            PreviousRunHourlyPoint(
                epochHour = hour,
                currentTempC = curTemps.average(),
                prev24hTempC = prevTemps.average(),
                currentPrecipMm = curRain,
                prev24hPrecipMm = prevRain,
            )
        }
        return if (pts.size < 4) null
        else RawPreviousRunsSeries(
            fetchedAtEpochSec = nowSec,
            sourceLabel = "Local SQLite Snapshot History",
            points = pts,
        )
    }

    suspend fun captureVerificationSnapshots(
        locationId: Long,
        models: List<RawModelForecast>,
        nowEpochSec: Long,
    ) {
        val currentHour = (nowEpochSec / 3600L) * 3600L
        val snapshots = mutableListOf<ForecastSnapshotEntity>()
        val targetOffsets = listOf(24, 48)

        for (model in models) {
            val byHour = model.points.associateBy { it.epochHour }
            for (lead in targetOffsets) {
                val baseTarget = currentHour + lead * 3600L
                val candidateHours = (-2..2).map { baseTarget + it * 3600L }
                for (h in candidateHours) {
                    val hourOfDayUtc = ((h / 3600L) % 24L).toInt()
                    if (hourOfDayUtc % 6 != 0) continue
                    val pt = byHour[h] ?: continue
                    snapshots += ForecastSnapshotEntity(
                        locationId = locationId,
                        modelId = model.modelId.name,
                        issuedAtEpochSec = nowEpochSec,
                        targetEpochHour = h,
                        leadBucketHours = lead,
                        temp2m = pt.temperature2m,
                        dewPoint2m = pt.dewPoint2m,
                        windSpeed10m = pt.windSpeed10mKmh,
                        windGust10m = pt.windGusts10mKmh,
                        precipMm = pt.precipitationMm,
                        solarRadWm2 = pt.solarRadiationWm2,
                        verified = false,
                    )
                }
            }
        }
        if (snapshots.isNotEmpty()) {
            db.snapshotDao().insertAllIgnore(snapshots)
        }
    }

    /**
     * Opportunistic zero-background verification triggered silently on foreground app open/refresh:
     * runs at most once every 6 hours per city when matured +24h/+48h snapshots are ready.
     */
    suspend fun maybeRunOpportunisticVerification(locationId: Long): VerificationReport? {
        val nowSec = System.currentTimeMillis() / 1000L
        val nowHour = (nowSec / 3600L) * 3600L
        val maturedCount = db.snapshotDao().countMaturedUnverified(locationId, nowHour - 3600L)
        if (maturedCount <= 0) return null
        val lastVer = db.calibrationDao().getLastVerifiedEpochSec(locationId) ?: 0L
        if ((nowSec - lastVer) < 6 * 3600L) return null
        return runVerificationCycle(locationId)
    }

    suspend fun runVerificationCycle(locationId: Long): VerificationReport {
        val locEntity = db.locationDao().getById(locationId)
            ?: return VerificationReport(0, 0, "Unknown", 0)
        val location = locEntity.toDomain(json)
        val nowSec = System.currentTimeMillis() / 1000L
        val nowHour = (nowSec / 3600L) * 3600L

        val cachedHorizon = db.forecastCacheDao().get(locationId)?.regionalContextJson?.let {
            runCatching { json.decodeFromString<RawRegionalContext>(it) }.getOrNull()?.terrainHorizon
        }

        val (gtSourceLabel, gtElevM, obsPoints) = fetchGroundTruthForLocation(location)
        val obsEntities = obsPoints.map { pt ->
            ObservedGroundTruthEntity(
                locationId = locationId,
                epochHour = pt.epochHour,
                sourceType = gtSourceLabel,
                stationElevationM = gtElevM,
                temp2m = pt.temperature2m,
                dewPoint2m = pt.dewPoint2m,
                windSpeed10m = pt.windSpeed10mKmh,
                windGust10m = pt.windGusts10mKmh,
                precipMm = pt.precipitationMm,
                solarRadWm2 = pt.solarRadiationWm2,
                recordedAtEpochSec = nowSec,
            )
        }
        if (obsEntities.isNotEmpty()) {
            db.groundTruthDao().upsertAll(obsEntities)
        }

        val minTarget = nowHour - 7 * 24 * 3600L
        val maxTarget = nowHour - 3600L
        val matured = db.snapshotDao().getMaturedUnverified(locationId, minTarget, maxTarget)
        val gtByHour = db.groundTruthDao().getRange(locationId, minTarget, maxTarget)
            .associateBy { it.epochHour }

        val calMap = loadCalibrationMap(locationId).toMutableMap()
        val diurnalMap = loadDiurnalTempCalibrationMap(locationId).toMutableMap()
        var verifiedCount = 0

        for (snap in matured) {
            val gt = gtByHour[snap.targetEpochHour] ?: continue
            val modelId = runCatching { ModelId.valueOf(snap.modelId) }.getOrNull() ?: continue

            // Account for local 3D mountain horizon ridge blocking when classifying Day vs. Night bias
            val (sunElev, sunAz) = AstronomyEngine.solarPositionAt(location.lat, location.lon, snap.targetEpochHour)
            val blockDeg = cachedHorizon?.horizonAnglesDeg
                ?.takeIf { it.size >= 8 }
                ?.let { AstronomyEngine.interpolateHorizonAngle(it, sunAz) }
                ?: 0.0
            val isDaySnap = sunElev > blockDeg

            // Inversion-safe temperature adjustment: reject > 250 m altitude gap for temperature calibration
            // so mountain-pass stations never corrupt valley cold-pool EWMA bias with -0.65°C/100m
            val observedTemp = gt.temp2m?.let { t ->
                val stElev = gt.stationElevationM
                when {
                    stElev == null || abs(stElev - location.elevationM) <= 15.0 -> t
                    abs(stElev - location.elevationM) > 250.0 -> null
                    else -> {
                        val lapseRate = if (isDaySnap) {
                            CalibrationEngine.STANDARD_LAPSE_RATE_C_PER_100M
                        } else {
                            -0.30 // Damped nocturnal boundary-layer lapse rate
                        }
                        CalibrationEngine.adjustTempWithLapseRate(t, stElev, location.elevationM, lapseRate)
                    }
                }
            }

            updateMetric(calMap, modelId, WeatherVariable.TEMPERATURE, snap.temp2m, observedTemp)
            if (snap.temp2m != null && observedTemp != null) {
                val dKey = modelId to isDaySnap
                diurnalMap[dKey] = CalibrationEngine.updateRecord(
                    existing = diurnalMap[dKey],
                    modelId = modelId,
                    variable = WeatherVariable.TEMPERATURE,
                    predicted = snap.temp2m,
                    observed = observedTemp,
                )
            }
            updateMetric(calMap, modelId, WeatherVariable.DEW_POINT, snap.dewPoint2m, gt.dewPoint2m)
            updateMetric(calMap, modelId, WeatherVariable.WIND_SPEED, snap.windSpeed10m, gt.windSpeed10m)
            updateMetric(calMap, modelId, WeatherVariable.WIND_GUSTS, snap.windGust10m, gt.windGust10m)
            updateMetric(calMap, modelId, WeatherVariable.PRECIPITATION, snap.precipMm, gt.precipMm)
            updateMetric(calMap, modelId, WeatherVariable.SOLAR_RADIATION, snap.solarRadWm2, gt.solarRadWm2)

            db.snapshotDao().markVerified(
                locationId = snap.locationId,
                modelId = snap.modelId,
                targetEpochHour = snap.targetEpochHour,
                leadBucketHours = snap.leadBucketHours,
            )
            verifiedCount++
        }

        if (verifiedCount > 0) {
            val overallEntities = calMap.values.map { rec ->
                ModelCalibrationEntity(
                    locationId = locationId,
                    modelId = rec.modelId.name,
                    variable = rec.variable.name,
                    sampleCount = rec.sampleCount,
                    ewmaBias = rec.ewmaBias,
                    ewmaMae = rec.ewmaMae,
                    ewmaRmseSq = rec.ewmaRmseSq,
                    lastVerifiedEpochSec = nowSec,
                )
            }
            val diurnalEntities = diurnalMap.entries.map { (key, rec) ->
                val (modelId, isDay) = key
                ModelCalibrationEntity(
                    locationId = locationId,
                    modelId = modelId.name,
                    variable = if (isDay) CalibrationEngine.DIURNAL_TEMP_DAY_KEY else CalibrationEngine.DIURNAL_TEMP_NIGHT_KEY,
                    sampleCount = rec.sampleCount,
                    ewmaBias = rec.ewmaBias,
                    ewmaMae = rec.ewmaMae,
                    ewmaRmseSq = rec.ewmaRmseSq,
                    lastVerifiedEpochSec = nowSec,
                )
            }
            db.calibrationDao().upsertAll(overallEntities + diurnalEntities)
        }

        val cutoff = nowHour - 45L * 24L * 3600L
        db.snapshotDao().pruneOlderThan(cutoff)
        db.groundTruthDao().pruneOlderThan(cutoff)

        val pending = db.snapshotDao().countPending(locationId)
        return VerificationReport(
            newlyVerifiedSnapshots = verifiedCount,
            pendingSnapshots = pending,
            groundTruthLabel = gtSourceLabel,
            observationsStored = obsEntities.size,
        )
    }

    /**
     * Used ONLY if the user explicitly opts in to 24h Wi-Fi background calibration sync:
     * captures lightweight keyless Open-Meteo + MOSMIX snapshots and runs verification with ZERO BYOK API calls.
     */
    suspend fun runVerificationForAllLocations() {
        val locs = db.locationDao().getAll()
        val nowSec = System.currentTimeMillis() / 1000L
        for (entity in locs) {
            runCatching {
                val loc = entity.toDomain(json)
                val omIds = RegionResolver.openMeteoModelsFor(loc.regionTag, loc.lat, loc.lon)
                val omModels = openMeteo.fetchMultiModelForecast(
                    lat = loc.lat,
                    lon = loc.lon,
                    models = omIds,
                    forecastDays = 3,
                    elevationM = loc.elevationM,
                )
                val mosmix = if (RegionResolver.supportsBrightSky(loc.regionTag)) {
                    runCatching { brightSky.fetchMosmixForecast(loc.lat, loc.lon) }.getOrNull()
                } else null
                val models = if (mosmix != null) omModels + mosmix else omModels
                if (models.isNotEmpty()) {
                    captureVerificationSnapshots(loc.id, models, nowSec)
                }
                runVerificationCycle(loc.id)
            }
        }
    }

    private suspend fun fetchGroundTruthForLocation(
        location: SavedLocation,
    ): Triple<String, Double?, List<RawHourlyPoint>> {
        when (location.groundTruthType) {
            GroundTruthSourceType.DWD_SYNOP -> {
                val (elev, synop) = brightSky.fetchPastSynopGroundTruth(location.lat, location.lon)
                if (synop.isNotEmpty()) {
                    return Triple("DWD SYNOP (Bright Sky)", elev, synop)
                }
            }

            GroundTruthSourceType.ARPA_LOMBARDIA,
            GroundTruthSourceType.ARPA_ALTO_ADIGE,
            GroundTruthSourceType.ARPA_TRENTINO,
            GroundTruthSourceType.ARPA_METEO3R,
            GroundTruthSourceType.ARPA_VENETO,
            -> {
                val st = location.arpaStation
                if (st != null) {
                    val arpaObs = italianArpa.fetchStationObservations(st)
                    if (arpaObs.isNotEmpty()) {
                        return Triple("${st.network.label}: ${st.name}", st.elevationM, arpaObs)
                    }
                }
            }

            GroundTruthSourceType.AUTO_DEFAULT -> {
                if (RegionResolver.supportsBrightSky(location.regionTag)) {
                    // Automatic ground truth only from a station that stands for the place (20 km and 250 m); otherwise the analysis.
                    val (elev, synop) = brightSky.fetchPastSynopGroundTruth(location.lat, location.lon, StationConstants.OWN_STATION_MAX_KM)
                    if (synop.isNotEmpty() && elev != null && abs(elev - location.elevationM) <= StationConstants.OWN_STATION_MAX_HEIGHT_DIFF_M) {
                        return Triple("DWD SYNOP (Bright Sky)", elev, synop)
                    }
                } else if (RegionResolver.isItaly(location.regionTag)) {
                    val candidate = location.arpaStation ?: runCatching {
                        italianArpa.discoverNearbyStations(
                            lat = location.lat,
                            lon = location.lon,
                            maxDistanceKm = StationConstants.MAX_STATION_DISTANCE_KM,
                        ).filter { StationConstants.standsForPlace(it.distanceKm, it.elevationM, location.elevationM) }
                            .minByOrNull {
                                CalibrationEngine.stationSelectionScore(it.distanceKm, it.elevationM, location.elevationM)
                            }
                    }.getOrNull()
                    if (candidate != null) {
                        val arpaObs = runCatching { italianArpa.fetchStationObservations(candidate) }.getOrDefault(emptyList())
                        if (arpaObs.size >= 6) {
                            return Triple("${candidate.network.label}: ${candidate.name}", candidate.elevationM, arpaObs)
                        }
                    }
                } else {
                    val alpineGt = runCatching {
                        alpineStations.fetchHistoricalGroundTruth(
                            location.lat, location.lon, location.elevationM,
                            maxDistanceKm = StationConstants.OWN_STATION_MAX_KM,
                            maxHeightDiffM = StationConstants.OWN_STATION_MAX_HEIGHT_DIFF_M,
                        )
                    }.getOrNull()
                    if (alpineGt != null && alpineGt.third.size >= 6 && alpineGt.second != null) {
                        return alpineGt
                    }
                }
            }

            GroundTruthSourceType.OPEN_METEO_ANALYSIS -> Unit
        }

        val analysis = openMeteo.fetchPastAnalysisGroundTruth(location.lat, location.lon, location.elevationM)
        return Triple("Open-Meteo High-Res Analysis", location.elevationM, analysis)
    }

    fun describeGroundTruth(location: SavedLocation): String = when (location.groundTruthType) {
        GroundTruthSourceType.AUTO_DEFAULT -> {
            val cc = location.countryCode.uppercase()
            when {
                RegionResolver.supportsBrightSky(location.regionTag) ->
                    tr("Auto · DWD SYNOP Station", "Auto · DWD-SYNOP-Station", "Auto · Stazione DWD SYNOP")
                location.arpaStation != null -> "Auto · ${location.arpaStation.name} (${location.arpaStation.province})"
                RegionResolver.isItaly(location.regionTag) ->
                    tr("Auto · Regional ARPA / High-Res Analysis", "Auto · Regionale ARPA / Analyse", "Auto · ARPA Regionale / Analisi HD")
                cc == "CH" || cc == "LI" -> "Auto · MeteoSwiss SwissMetNet"
                cc == "AT" -> "Auto · GeoSphere Austria TAWES"
                else -> tr("Auto · Open-Meteo High-Res Analysis", "Auto · Open-Meteo Analyse", "Auto · Analisi Open-Meteo")
            }
        }
        GroundTruthSourceType.OPEN_METEO_ANALYSIS ->
            tr("Open-Meteo High-Res Analysis", "Open-Meteo Hochauflösende Analyse", "Analisi ad alta risoluzione Open-Meteo")
        GroundTruthSourceType.DWD_SYNOP ->
            tr("DWD SYNOP Station", "DWD-SYNOP-Station", "Stazione DWD SYNOP")
        GroundTruthSourceType.ARPA_LOMBARDIA,
        GroundTruthSourceType.ARPA_ALTO_ADIGE,
        GroundTruthSourceType.ARPA_TRENTINO,
        GroundTruthSourceType.ARPA_METEO3R,
        GroundTruthSourceType.ARPA_VENETO,
        -> {
            location.arpaStation?.let { "${it.name} (${it.province})" } ?: location.groundTruthType.label
        }
    }

    /**
     * Exports all saved cities, 21-day EWMA calibration statistics, queued snapshots, ground-truth rows,
     * and (optionally) personal API keys into a PBKDF2-HMAC-SHA256 + AES-256-GCM encrypted .mbar payload.
     */
    suspend fun exportEncryptedBackup(
        passphrase: String,
        includeApiKeys: Boolean,
    ): Result<ByteArray> = withContext(Dispatchers.IO) {
        runCatching {
            val nowSec = System.currentTimeMillis() / 1000L
            val locEntities = db.locationDao().getAll()
            val domainLocations = locEntities.map { it.toDomain(json).copy(id = 0) }

            val calRows = mutableListOf<BackupCalibrationRow>()
            val snapRows = mutableListOf<BackupSnapshotRow>()
            val gtRows = mutableListOf<BackupGroundTruthRow>()

            locEntities.forEachIndexed { index, locEntity ->
                val locId = locEntity.id
                db.calibrationDao().getForLocation(locId).forEach { c ->
                    calRows += BackupCalibrationRow(
                        locationIndex = index,
                        modelId = c.modelId,
                        variable = c.variable,
                        sampleCount = c.sampleCount,
                        ewmaBias = c.ewmaBias,
                        ewmaMae = c.ewmaMae,
                        ewmaRmseSq = c.ewmaRmseSq,
                        lastVerifiedEpochSec = c.lastVerifiedEpochSec,
                    )
                }
                db.snapshotDao().getAllForLocation(locId).forEach { s ->
                    snapRows += BackupSnapshotRow(
                        locationIndex = index,
                        modelId = s.modelId,
                        issuedAtEpochSec = s.issuedAtEpochSec,
                        targetEpochHour = s.targetEpochHour,
                        leadBucketHours = s.leadBucketHours,
                        temp2m = s.temp2m,
                        dewPoint2m = s.dewPoint2m,
                        windSpeed10m = s.windSpeed10m,
                        windGust10m = s.windGust10m,
                        precipMm = s.precipMm,
                        solarRadWm2 = s.solarRadWm2,
                        verified = s.verified,
                    )
                }
                db.groundTruthDao().getAllForLocation(locId).forEach { g ->
                    gtRows += BackupGroundTruthRow(
                        locationIndex = index,
                        epochHour = g.epochHour,
                        sourceType = g.sourceType,
                        stationElevationM = g.stationElevationM,
                        temp2m = g.temp2m,
                        dewPoint2m = g.dewPoint2m,
                        windSpeed10m = g.windSpeed10m,
                        windGust10m = g.windGust10m,
                        precipMm = g.precipMm,
                        solarRadWm2 = g.solarRadWm2,
                        recordedAtEpochSec = g.recordedAtEpochSec,
                    )
                }
            }

            val cfg = apiKeysStore.currentSnapshot()
            val (rawGoogle, rawRainbow) = if (includeApiKeys) {
                apiKeysStore.peekRawKeysForBackup()
            } else {
                null to null
            }
            val rawForeca = if (includeApiKeys) apiKeysStore.peekRawForecaKeyForBackup() else null

            val payload = MillibarBackupPayload(
                formatVersion = 1,
                exportedAtEpochSec = nowSec,
                locations = domainLocations,
                calibrationRows = calRows,
                snapshotRows = snapRows,
                groundTruthRows = gtRows,
                includedApiKeys = includeApiKeys,
                googleWeatherKey = rawGoogle,
                googleWeatherEnabled = cfg.googleWeatherEnabled,
                googleMonthlyCap = cfg.googleMonthlyCap,
                rainbowAiKey = rawRainbow,
                rainbowAiEnabled = cfg.rainbowAiEnabled,
                rainbowMapTilesEnabled = cfg.rainbowMapTilesEnabled,
                rainbowMonthlyCap = cfg.rainbowMonthlyCap,
                forecaKey = rawForeca,
                forecaEnabled = cfg.forecaEnabled,
                forecaDailyCap = cfg.forecaDailyCap,
                backgroundSyncEnabled = cfg.backgroundSyncEnabled,
                languagePrefCode = cfg.languagePref.code,
                autoCheckUpdates = cfg.autoCheckUpdates,
            )

            EncryptedBackupManager.encryptPayload(payload, passphrase, json)
        }
    }

    /**
     * Decrypts and atomically restores a .mbar backup file into SQLite and Android Keystore.
     */
    suspend fun importEncryptedBackup(
        encryptedBytes: ByteArray,
        passphrase: String,
    ): Result<String> = withContext(Dispatchers.IO) {
        runCatching {
            val payload = EncryptedBackupManager.decryptPayload(encryptedBytes, passphrase, json)
            require(payload.locations.isNotEmpty()) {
                tr(
                    "Backup contains no saved locations.",
                    "Das Backup enthält keine gespeicherten Orte.",
                    "Il backup non contiene località salvate.",
                )
            }

            val newIdByIndex = HashMap<Int, Long>()
            db.withTransaction {
                db.forecastCacheDao().deleteAll()
                db.liveTelemetryCacheDao().deleteAll()
                db.calibrationDao().deleteAll()
                db.snapshotDao().deleteAll()
                db.groundTruthDao().deleteAll()
                db.locationDao().deleteAll()

                payload.locations.forEachIndexed { idx, loc ->
                    val insertedId = db.locationDao().insert(
                        SavedLocationEntity.fromDomain(loc.copy(id = 0), json),
                    )
                    newIdByIndex[idx] = insertedId
                }

                val calEntities = payload.calibrationRows.mapNotNull { row ->
                    val locId = newIdByIndex[row.locationIndex] ?: return@mapNotNull null
                    ModelCalibrationEntity(
                        locationId = locId,
                        modelId = row.modelId,
                        variable = row.variable,
                        sampleCount = row.sampleCount,
                        ewmaBias = row.ewmaBias,
                        ewmaMae = row.ewmaMae,
                        ewmaRmseSq = row.ewmaRmseSq,
                        lastVerifiedEpochSec = row.lastVerifiedEpochSec,
                    )
                }
                if (calEntities.isNotEmpty()) db.calibrationDao().upsertAll(calEntities)

                val snapEntities = payload.snapshotRows.mapNotNull { row ->
                    val locId = newIdByIndex[row.locationIndex] ?: return@mapNotNull null
                    ForecastSnapshotEntity(
                        locationId = locId,
                        modelId = row.modelId,
                        issuedAtEpochSec = row.issuedAtEpochSec,
                        targetEpochHour = row.targetEpochHour,
                        leadBucketHours = row.leadBucketHours,
                        temp2m = row.temp2m,
                        dewPoint2m = row.dewPoint2m,
                        windSpeed10m = row.windSpeed10m,
                        windGust10m = row.windGust10m,
                        precipMm = row.precipMm,
                        solarRadWm2 = row.solarRadWm2,
                        verified = row.verified,
                    )
                }
                if (snapEntities.isNotEmpty()) db.snapshotDao().upsertAll(snapEntities)

                val gtEntities = payload.groundTruthRows.mapNotNull { row ->
                    val locId = newIdByIndex[row.locationIndex] ?: return@mapNotNull null
                    ObservedGroundTruthEntity(
                        locationId = locId,
                        epochHour = row.epochHour,
                        sourceType = row.sourceType,
                        stationElevationM = row.stationElevationM,
                        temp2m = row.temp2m,
                        dewPoint2m = row.dewPoint2m,
                        windSpeed10m = row.windSpeed10m,
                        windGust10m = row.windGust10m,
                        precipMm = row.precipMm,
                        solarRadWm2 = row.solarRadWm2,
                        recordedAtEpochSec = row.recordedAtEpochSec,
                    )
                }
                if (gtEntities.isNotEmpty()) db.groundTruthDao().upsertAll(gtEntities)
            }

            if (payload.includedApiKeys) {
                payload.googleWeatherKey?.takeIf { it.isNotBlank() }?.let {
                    apiKeysStore.saveGoogleWeatherKey(it)
                    apiKeysStore.setGoogleWeatherEnabled(payload.googleWeatherEnabled)
                }
                apiKeysStore.setGoogleMonthlyCap(payload.googleMonthlyCap)
                payload.rainbowAiKey?.takeIf { it.isNotBlank() }?.let {
                    apiKeysStore.saveRainbowAiKey(it)
                    apiKeysStore.setRainbowAiEnabled(payload.rainbowAiEnabled)
                    apiKeysStore.setRainbowMapTilesEnabled(payload.rainbowMapTilesEnabled)
                }
                apiKeysStore.setRainbowMonthlyCap(payload.rainbowMonthlyCap)
                payload.forecaKey?.takeIf { it.isNotBlank() }?.let {
                    apiKeysStore.saveForecaKey(it)
                    apiKeysStore.setForecaEnabled(payload.forecaEnabled)
                }
                apiKeysStore.setForecaDailyCap(payload.forecaDailyCap)
            }
            apiKeysStore.setLanguagePref(AppLanguagePref.fromCode(payload.languagePrefCode))
            apiKeysStore.setAutoCheckUpdates(payload.autoCheckUpdates)
            setBackgroundSyncEnabled(payload.backgroundSyncEnabled)

            tr(
                buildString {
                    append("Restored ${payload.locations.size} ${plural(payload.locations.size, "city", "cities")}")
                    if (payload.calibrationRows.isNotEmpty()) append(", ${payload.calibrationRows.size} ${plural(payload.calibrationRows.size, "calibration record", "calibration records")}")
                    if (payload.snapshotRows.isNotEmpty()) append(", ${payload.snapshotRows.size} ${plural(payload.snapshotRows.size, "snapshot", "snapshots")}")
                    if (payload.includedApiKeys) append(" & API settings")
                    append(".")
                },
                buildString {
                    append("${payload.locations.size} ${plural(payload.locations.size, "Ort", "Orte")}")
                    if (payload.calibrationRows.isNotEmpty()) append(", ${payload.calibrationRows.size} ${plural(payload.calibrationRows.size, "Kalibrierungswert", "Kalibrierungswerte")}")
                    if (payload.snapshotRows.isNotEmpty()) append(", ${payload.snapshotRows.size} ${plural(payload.snapshotRows.size, "Snapshot", "Snapshots")}")
                    if (payload.includedApiKeys) append(" & API-Einstellungen")
                    append(" wiederhergestellt.")
                },
                buildString {
                    append("${plural(payload.locations.size, "Ripristinata", "Ripristinate")} ${payload.locations.size} località")
                    if (payload.calibrationRows.isNotEmpty()) append(", ${payload.calibrationRows.size} ${plural(payload.calibrationRows.size, "calibrazione", "calibrazioni")}")
                    if (payload.snapshotRows.isNotEmpty()) append(", ${payload.snapshotRows.size} snapshot")
                    if (payload.includedApiKeys) append(" e impostazioni API")
                    append(".")
                },
            )
        }
    }

    private suspend fun loadCalibrationMap(
        locationId: Long,
    ): Map<Pair<ModelId, WeatherVariable>, CalibrationEngine.CalibrationRecord> {
        return db.calibrationDao().getForLocation(locationId).mapNotNull { e ->
            val m = runCatching { ModelId.valueOf(e.modelId) }.getOrNull() ?: return@mapNotNull null
            val v = runCatching { WeatherVariable.valueOf(e.variable) }.getOrNull() ?: return@mapNotNull null
            (m to v) to CalibrationEngine.CalibrationRecord(
                modelId = m,
                variable = v,
                sampleCount = e.sampleCount,
                ewmaBias = e.ewmaBias,
                ewmaMae = e.ewmaMae,
                ewmaRmseSq = e.ewmaRmseSq,
            )
        }.toMap()
    }

    private suspend fun loadDiurnalTempCalibrationMap(
        locationId: Long,
    ): Map<Pair<ModelId, Boolean>, CalibrationEngine.CalibrationRecord> {
        return db.calibrationDao().getForLocation(locationId).mapNotNull { e ->
            val isDay = when (e.variable) {
                CalibrationEngine.DIURNAL_TEMP_DAY_KEY -> true
                CalibrationEngine.DIURNAL_TEMP_NIGHT_KEY -> false
                else -> return@mapNotNull null
            }
            val m = runCatching { ModelId.valueOf(e.modelId) }.getOrNull() ?: return@mapNotNull null
            (m to isDay) to CalibrationEngine.CalibrationRecord(
                modelId = m,
                variable = WeatherVariable.TEMPERATURE,
                sampleCount = e.sampleCount,
                ewmaBias = e.ewmaBias,
                ewmaMae = e.ewmaMae,
                ewmaRmseSq = e.ewmaRmseSq,
            )
        }.toMap()
    }

    private fun updateMetric(
        map: MutableMap<Pair<ModelId, WeatherVariable>, CalibrationEngine.CalibrationRecord>,
        modelId: ModelId,
        variable: WeatherVariable,
        predicted: Double?,
        observed: Double?,
    ) {
        if (predicted == null || observed == null) return
        val key = modelId to variable
        map[key] = CalibrationEngine.updateRecord(
            existing = map[key],
            modelId = modelId,
            variable = variable,
            predicted = predicted,
            observed = observed,
        )
    }

    private inline fun <reified T> decodeOrDefault(raw: String, fallback: T): T =
        runCatching { json.decodeFromString<T>(raw) }.getOrDefault(fallback)
}
