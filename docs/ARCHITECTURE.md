# Architecture Guide

This document describes Millibar's package structure, runtime data flow, concurrency guarantees, Room SQLite schema, caching strategy, verification lifecycle, and Compose rendering architecture.

---

## 1. Package Layout

All code lives inside the single Android application module `:app` under `com.millibar.app`:

```text
app/src/main/java/com/millibar/app/
├── MillibarApp.kt                   # Application singleton: OkHttp disk cache, Room DB, ApiKeysStore, DI wiring, legacy BYOK cache scrubber
├── MainActivity.kt                  # Edge-to-edge Compose host instantiating MillibarViewModel
├── data/
│   ├── local/
│   │   ├── ApiKeysStore.kt          # Thread-safe Android Keystore (AES-GCM) BYOK store, O(1) masked previews, monthly caps, background sync preference
│   │   ├── EncryptedBackupManager.kt# Portable MBAR1 binary envelope (PBKDF2-HMAC-SHA256 + AES-256-GCM over GZIP JSON)
│   │   ├── Entities.kt              # Room SQLite v4 entities (7 tables)
│   │   ├── Daos.kt                  # Room DAOs with transactional backup/restore & matured snapshot queries
│   │   ├── RoomDayStore.kt          # The station archive's rows (24 floats per station, variable and UTC day)
│   │   └── MillibarDatabase.kt      # Room database v4 with non-destructive MIGRATION_1_2, MIGRATION_2_3 and MIGRATION_3_4
│   ├── remote/
│   │   ├── OpenMeteoClient.kt       # Multi-model NWP (twin names merged per model), minutely_15, previous runs, model temperature at pooled stations, CAMS AQ, Meteosat solar, DEM horizon, geocoding
│   │   ├── BrightSkyClient.kt       # DWD SYNOP current/past, DWD temperature-station list (pooling), MOSMIX, DWD alerts, 1 km 5-min radar nowcast
│   │   ├── DpcRadarClient.kt        # Italian Civil Protection radar (Radar-DPC SRI): last hour at a place from GeoTIFF byte ranges (display only)
│   │   ├── MeteoHubClient.kt        # Agenzia ItaliaMeteo MeteoHub civil-protection stations (CC-BY), latest temperature for pooling; heights from a shipped list
│   │   ├── ItalianArpaClient.kt     # 5 Italian regional APIs (Lombardia, Alto Adige, Trentino, Meteo 3R, XXE-hardened Veneto SAX stream)
│   │   ├── AlpineStationsClient.kt  # MeteoSwiss SwissMetNet (live + 72h recent CSV) & GeoSphere Austria TAWES (live + 72h historical)
│   │   ├── LiveNowClients.kt        # NOAA AviationWeather METAR, Sensor.Community street cluster, UBA Germany v4 & ARPA Lombardia AQ
│   │   ├── MeteoAlarmClient.kt      # EUMETNET MeteoAlarm CAP JSON with bilingual exonym aliases & altitude/ceiling filtering
│   │   ├── RegionalAlpineClient.kt  # Trans-Alpine Foehn/Bora ΔP & Euregio CAAMLv6 / ARPAV Dolomiti / LWD Bayern avalanche bulletins
│   │   ├── RadarMapClient.kt        # RainViewer metadata + OSM/RainViewer/Rainbow.ai Web-Mercator tile loader with LruCache
│   │   ├── GoogleWeatherClient.kt   # Optional BYOK Google Weather v1 benchmark (X-Goog-Api-Key + Cache-Control: no-store)
│   │   ├── RainbowAiClient.kt       # Optional BYOK Rainbow.ai 0-4h minute-by-minute precip nowcast (Cache-Control: no-store)
│   │   └── ForecaClient.kt          # Optional BYOK Foreca chance of rain, 15-min for 3 h + hourly for 12 h (benchmark only, no-store)
│   ├── trust/
│   │   └── StationTrustKeeper.kt    # Fills each place's station archive (live readings + DWD, MeteoHub, GeoSphere, MeteoSwiss history) and rates its stations
│   ├── repository/
│   │   └── WeatherRepository.kt     # Central coordinator: parallel async fan-out, caching, station deduplication, verification, .mbar export/import
│   └── worker/
│       └── CalibrationWorker.kt     # Optional 24h unmetered Wi-Fi WorkManager worker (disabled by default; 0 BYOK calls)
├── domain/
│   ├── model/WeatherModels.kt       # @Immutable @Serializable domain models & enums (ModelId, RegionTag, WeatherVariable, FusedForecastBundle, etc.)
│   ├── engine/                      # Ported from the dev weather app (Dec 2026 accuracy port)
│   │   ├── Statistics.kt            # Shipped error statistics (statistics.json): minimum-variance weights, calibrated ranges, daily rain chance
│   │   ├── SpreadModel.kt, Weights.kt, Merge.kt # Range model, weight solver, merging a model's Open-Meteo names
│   │   ├── Pooling.kt               # Kriging-style pooling of station errors (Anchoring, CurrentAdjustment)
│   │   ├── StationErrors.kt         # Pool candidates (60 km, gross-error check, network twins, suspect stations left out) and their errors against the models
│   │   ├── StationOverviewBuilder.kt # Every station around and its part (correcting with its share, not used and why, checks only, volunteer) for the Models tab
│   │   └── Sunshine.kt              # Daily sunshine hours: the models' median times the measured share
│   ├── trust/                       # Ported from the dev app: on-device station checks (Trust, TrustService, StationArchive, Collector)
│   ├── RegionResolver.kt            # Sub-region classifier, model roster (every distinct Open-Meteo model), country default timezones
│   ├── CalibrationEngine.kt         # 21-day EWMA verification records for the scorecard, station selection score, live vertical lapse rate
│   ├── WeatherFusionEngine.kt       # Core variable-specific multi-model fusion (measured weights, pooled corrections), daily aggregation, disagreement highlights, 15-min nowcast cross-fade
│   ├── NowTelemetryEngine.kt        # Live station residuals, 3-tier AQ deltas, Meteosat solar & UV window, past-24h history summary
│   ├── ForecastTrendEngine.kt       # Run-to-run dProg/dt shifts anchored to consensus (Open-Meteo Previous Runs + SQLite fallback)
│   ├── AstronomyEngine.kt           # 100% offline NOAA/Jean Meeus solar & lunar math + 3D Copernicus mountain horizon ray intersection
│   └── AlpineAndRegionalWindEngine.kt# Wet-bulb snow line, snowpack depth, Foehn (Favonio) & Bora pressure-gradient diagnostics
└── ui/
    ├── theme/Theme.kt               # Dark-first meteorological color palette & typography
    ├── viewmodel/MillibarViewModel.kt# Single StateFlow<MillibarUiState>, coroutine job guards, opportunistic verification trigger
    ├── components/
    │   ├── WeatherIcons.kt          # Condition icons, confidence pills, O(1) city-timezone-aware date/time formatters
    │   ├── WeatherCharts.kt         # Zero-allocation drawWithCache Canvas charts (36h confidence, 72h spaghetti, 6h nowcast, dProg/dt, past 24h, sun arc)
    │   ├── RadarMapComponents.kt    # Embedded & full-screen slippy radar map (Zoom 5..12, GPU pinch sub-zoom, station overlays)
    │   └── MetricHelpAndScales.kt   # Plain-English (?) metric dialogs & segmented EEA pollutant / UV scale bars
    └── screens/
        ├── MillibarRootScreen.kt    # TopAppBar, tab switcher, modal dialog routing
        ├── EverydayGlanceScreen.kt  # Forecast tab
        ├── NowScreen.kt             # Now tab
        ├── PowerUserScreen.kt       # Models tab + Open Data attribution footer
        ├── StationOverviewCard.kt   # Models tab: every station around, what it does, on a map and as a list
        ├── CityAndGroundTruthSheets.kt # Geocoding city manager & ground-truth / ARPA station picker
        └── ApiKeysSettingsDialog.kt # Settings dialog: Encrypted .mbar Backup, Background Sync toggle, BYOK keys & caps
```

---

## 2. Unidirectional Data Flow & Concurrency

Millibar uses a strict unidirectional architecture (`UI -> MillibarViewModel -> WeatherRepository -> Domain Engines / Data Sources -> StateFlow<MillibarUiState>`):

1. **No View-Layer Network or Math:** Composables render immutable `@Immutable` data classes from `FusedForecastBundle` and emit callbacks to `MillibarViewModel`.
2. **City-Switch Race Protection:** `MillibarViewModel.loadForecast` stores and cancels `forecastJob` and `opportunisticVerifyJob` before launching a new request, and verifies `_uiState.value.selectedLocationId == locationId` before committing state. Rapidly switching cities can never overwrite the newly selected city with a slow response from the previous city.
3. **Parallel Network Fan-Out:** Inside `WeatherRepository.fetchAndCacheRemote` and `WeatherRepository.getOrFetchLiveTelemetry`, every independent HTTP source runs concurrently via `coroutineScope { async { ... } }` with per-source `runCatching` isolation so a slow or failing regional portal (e.g., an ARPA server outage) never blocks or fails the overall forecast.
4. **Thread-Safe Quota & Cache State:**
   * `ApiKeysStore` serializes all read-modify-write quota updates, key saves, and snapshot reads behind `synchronized(lock)` and caches non-sensitive masked previews (`AIza••••1234`) so UI snapshots and tile fetches execute in `O(1)` without repeated hardware Keystore Binder IPC.
   * `WeatherIcons.kt` caches formatted hour/day strings in bounded `ConcurrentHashMap` instances keyed to the viewed city's IANA `ZoneId` (updated via `setActiveForecastZone(bundle.timezoneId)`), preventing `DateTimeFormatter` allocations during 90 Hz / 120 Hz `LazyColumn` flings.

---

## 3. Room SQLite v4 Schema & Caching Strategy

[`MillibarDatabase`](../app/src/main/java/com/millibar/app/data/local/MillibarDatabase.kt) runs at `version = 4` with explicit non-destructive migrations (`MIGRATION_1_2`, `MIGRATION_2_3`, `MIGRATION_3_4`, which only adds `station_hours`) and **no** `.fallbackToDestructiveMigration()`, ensuring user cities and EWMA calibration histories are never silently wiped on upgrade.

### Tables

| Table | Primary Key | Purpose | Retention / TTL |
| --- | --- | --- | --- |
| `saved_locations` | `id` (auto) | Saved cities, coordinates, elevation (`m`), `RegionTag`, ground-truth preference, optional pinned `ArpaStationInfo` JSON, `isPrimary`. | Permanent until deleted by user |
| `cached_forecasts` | `locationId` | Serialized multi-model NWP payload, ensemble column (kept empty since the accuracy port; schema unchanged), DWD obs, alerts, CAMS AQ, 15-min series, previous runs, and `RawRegionalContext` (including cached 3D mountain horizon & Google benchmark). | **25 min** TTL (`cacheTtlSec`); falls back to stale cache if offline |
| `cached_live_telemetry` | `locationId` | Deduplicated `≤ 40 km` stations, pooled stations' current temperature errors (`currentErrorSamples`, up to 60 km), Meteosat satellite radiation, official AQ station, DWD 5-min radar, Rainbow.ai 0–4h nowcast, Foreca chance of rain (benchmark), merged past-24h observed history, the Italian DPC radar's last hour, and the station-history download offer. | **15 min** TTL (`liveTelemetryTtlSec`); falls back to stale cache if offline |
| `forecast_snapshots` | `(locationId, modelId, targetEpochHour, leadBucketHours)` | Immutable `+24h` and `+48h` forecasts captured at `00/06/12/18 UTC` synoptic hours for every active model (including `GOOGLE_WEATHER` when configured). Indexed on `(locationId, verified, targetEpochHour)`. | Pruned after **45 days** |
| `observed_ground_truth` | `(locationId, epochHour)` | Historical hourly observations fetched from DWD SYNOP, Italian ARPA, MeteoSwiss, GeoSphere AT, or Open-Meteo Analysis. | Pruned after **45 days** |
| `station_hours` | `(station, variable, day)` | The on-device station archive for the station checks (`domain/trust`): one UTC day of hourly temperature, rain or radiation per station as 24 floats. Keyed by station id, shared by all saved places; not part of backups. | Pruned after **70 days** |
| `model_calibration_stats` | `(locationId, modelId, variable)` | Rolling 21-day EWMA `sampleCount`, `ewmaBias`, `ewmaMae`, `ewmaRmseSq`, and `lastVerifiedEpochSec`. Stores standard `WeatherVariable` names plus `TEMPERATURE_DAY` and `TEMPERATURE_NIGHT` without requiring schema changes. | Permanent until user resets city |

### Persistent Copernicus 3D Horizon Cache
Sampling the 24-ray 30 m Copernicus DEM elevation ring around a city requires one `/v1/elevation` call (193 coordinates). Because terrain does not change, `WeatherRepository` extracts `existingTerrainHorizon` from `cached_forecasts.regionalContextJson` and reuses it across all subsequent refreshes for that city.

### OkHttp HTTP Disk Cache
`MillibarApp` configures a 28 MB OkHttp disk cache (`cacheDir/http_cache`) for static open-data catalogs (station metadata, OSM tiles, RainViewer tiles). Every personal BYOK request (`GoogleWeatherClient`, `RainbowAiClient`, `ForecaClient`, `RadarMapClient` Rainbow tiles) attaches `CacheControl.Builder().noStore().build()` so personal API payloads and headers never touch disk cache.

---

## 4. Verification Lifecycle (Zero-Background Default)

```mermaid
sequenceDiagram
    participant User
    participant VM as MillibarViewModel
    participant Repo as WeatherRepository
    participant DB as Room SQLite
    participant GT as Ground Truth (SYNOP/ARPA/Alpine/Analysis)

    User->>VM: Opens app / switches city / refreshes
    VM->>Repo: getFusedForecast(locationId)
    Repo->>DB: Capture immutable +24h / +48h snapshots
    Repo-->>VM: Return FusedForecastBundle immediately
    VM-->>User: Render UI immediately (non-blocking)

    VM->>Repo: maybeRunOpportunisticVerification(locationId)
    Repo->>DB: countMaturedUnverified(target <= now - 1h) & getLastVerifiedEpochSec()
    alt Matured snapshots > 0 AND last verification >= 6h ago
        Repo->>GT: Fetch past 72h ground truth
        Repo->>DB: Upsert observations, update EWMA + Day/Night stats, mark snapshots verified
        Repo-->>VM: VerificationReport(newlyVerified > 0)
        VM->>Repo: Re-fuse from cache (the scorecard changed; the blend does not use it)
        VM-->>User: Update the Models tab scorecard
    end
```

* **Default Mode (0% Background Battery):** `MillibarApp.onCreate()` cancels `CalibrationWorker` whenever `backgroundSyncEnabled == false` (default). Daily foreground opens automatically keep calibration up to date.
* **Optional 24h Wi-Fi Background Mode:** Enabling **24h Wi-Fi Background Sync** in Settings schedules `CalibrationWorker` (`PeriodicWorkRequest` every 24h, `NetworkType.UNMETERED` + `setRequiresBatteryNotLow(true)`). Its `runVerificationForAllLocations()` path fetches **only** lightweight keyless Open-Meteo (3-day) + MOSMIX snapshots and ground truth — **zero Google Weather calls, zero Rainbow.ai calls, zero Foreca calls, and zero live-telemetry calls**.

---

## 5. Interactive Radar Map Rendering Pipeline

[`RadarMapClient`](../app/src/main/java/com/millibar/app/data/remote/RadarMapClient.kt) and [`RadarMapComponents.kt`](../app/src/main/java/com/millibar/app/ui/components/RadarMapComponents.kt) implement a lightweight custom slippy-map engine without heavyweight Mapbox/Google Maps SDK dependencies:

1. **Web-Mercator Projection:** Exact tile coordinate and pixel math (`latLonToGlobalPixel`, `globalPixelToLatLon`) for zoom levels `5..12`.
2. **Dark-Slate Base Map:** OpenStreetMap `256×256` tiles are inverted/tinted off the UI thread into `Bitmap.Config.RGB_565` (50% RAM reduction) and cached in an in-memory `LruCache`.
3. **Radar Overlays & Overzoom Cropping:**
   * **RainViewer (`-2h → LIVE`):** Native tiles up to Zoom `7`. At Zoom `8..12`, `buildRadarTileRequest` automatically requests the parent Zoom `7` tile and computes exact `(srcX, srcY, srcSize)` sub-quadrant pixel crops so zoomed views stay aligned without HTTP 404/400 errors.
   * **Rainbow.ai (`+10m → +4h`, opt-in):** Native `1 km` tiles up to Zoom `12` (`precip-global`), with automatic overzoom cropping above Zoom `12`. Map always opens on the `LIVE` observed frame (`0` Rainbow tile calls until the user explicitly scrubs or plays forward).
4. **Station Pin Deduplication:** Before rendering station pins on the radar map or in the Now tab, `WeatherRepository.deduplicateColocatedStations` merges co-located `AIRPORT_METAR` readings within `5 km` and `50 m` of height onto the primary national station (preserving METAR cloud ceiling, flight category, and weather summary without duplicating pins).
