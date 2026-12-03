# Millibar

**Millibar** (`com.millibar.app`) is a privacy-first, 100% on-device **Kotlin + Jetpack Compose** Android weather fusion application built specifically for **Germany, Italy, the Alpine arc, and the rest of Europe**.

Rather than trusting a single black-box commercial API or proxying your coordinates through a third-party server, Millibar queries **independent European numerical weather prediction (NWP) models**, national meteorological station networks, Doppler radar composites, satellite radiation archives, and official CAP warning feeds **directly from your phone**, fuses them with variable-specific meteorology, and **learns local model bias and skill on-device in SQLite**.

* **Current version:** `v0.2.4` (early preview, `0.x` series) — download APKs from [GitHub Releases](https://github.com/enricofrigoli/MillibarApp/releases).
* **Languages:** 🇬🇧 English · 🇩🇪 Deutsch · 🇮🇹 Italiano — follows your device language automatically, or pick one live in **Settings → App Language** (also localizes city search, MeteoAlarm CAP warnings, and Euregio/Bavaria avalanche bulletins where available).
* **Built-in update checker:** Millibar can query the public GitHub Releases API of [`enricofrigoli/MillibarApp`](https://github.com/enricofrigoli/MillibarApp) (at most once every 24 h on app open, or manually via **Settings → App Updates → Check now**) and shows a dismissible banner when a newer version exists. Tapping it opens the APK / release page in your browser — no extra permissions, no self-installing, and the auto-check can be switched off.

---

## Screenshots

*Scroll sideways to see all seven.*

<pre><img src="docs/screenshots/forecast.jpg" width="260" alt="Forecast tab: station-corrected consensus temperature with confidence pill, next 24 hours, and 36-hour temperature trend with model spread"> <img src="docs/screenshots/forecast-10-day.jpg" width="260" alt="10-day outlook with daily high/low ranges and per-day model temperature spread"> <img src="docs/screenshots/now-radar.jpg" width="260" alt="Now tab: wind, humidity, pressure and air quality tiles above the live precipitation radar map"> <img src="docs/screenshots/now-history-nowcast.jpg" width="260" alt="Past 24 hours of observed station temperature and the 6-hour nowcast in 15-minute steps"> <img src="docs/screenshots/now-models-vs-station.jpg" width="260" alt="Fog, rain/snow phase margin and CAPE, plus live error of each model against the nearest ARPA station"> <img src="docs/screenshots/now-air-quality.jpg" width="260" alt="Air quality pollutants on good-to-very-poor scales with the European AQI"> <img src="docs/screenshots/models-comparison.jpg" width="260" alt="Models tab: 72-hour temperature comparison of nine European models plus the Google benchmark"></pre>

---

## Core Philosophy

| Principle | Implementation |
| --- | --- |
| **100% On-Device, Zero Backend** | No Millibar server, no user accounts, no analytics, no crash-reporting SDKs, no ad trackers. |
| **Zero Mandatory API Keys** | All core NWP models, radar maps, stations, air quality, avalanche bulletins, and warnings work out of the box using open European public data. |
| **Zero Location Permissions** | Only `INTERNET` and `ACCESS_NETWORK_STATE` are requested in `AndroidManifest.xml`. Cities are selected manually via geocoding. |
| **Zero Cloud Auto-Backup** | `android:allowBackup="false"` and strict backup exclusion rules prevent Android Auto Backup / cloud sync from uploading your cities, calibration history, or keys. Portable backups use **passphrase-encrypted `.mbar` files** (`PBKDF2-HMAC-SHA256` + `AES-256-GCM`) saved to any drive you choose. |
| **Zero Background Battery Drain by Default** | Background `WorkManager` jobs are **disabled by default**. Millibar automatically verifies matured `+24h`/`+48h` forecast snapshots silently whenever you open the app (with an optional 24h Wi-Fi-only background toggle in Settings that makes `0` personal API calls). |
| **Strict Spatial Discipline** | Stations shown in the app and regulatory air quality monitors are limited to **40 km**; a station stands for your place's own temperature or humidity (past-24h chart, station line, model-vs-station card, scorecard ground truth) only within **20 km and 250 m of height**, a rule measured on a year of station data. Forecast corrections never come from a single station: they pool the current errors of at least five trusted stations within 60 km, weighted by distance and height, so a distant lowland airport cannot distort an Alpine valley. |
| **Measured, Not Hand-Tuned** | Model weights, uncertainty ranges and rain chances come from a year of forecast errors at 60 European stations, and every rule was replayed against the previous engine on stations it was not fitted on. |
| **Independent Benchmarking (Optional BYOK)** | Optional personal keys for **Google Weather** (WeatherNext / MetNet-3), **Rainbow.ai** (1 km AI radar `0–4h` + map frames) and **Foreca** (chance of rain) are encrypted in Android Keystore, isolated from disk HTTP cache, and **never blended** into Millibar's weighted consensus — letting you scientifically score commercial AI models against local stations. |

---

## Feature Overview

### 1. Forecast Tab (Everyday Glance)
* **Consensus Hero Card:** Elevation-downscaled temperature corrected by the pooled current errors of nearby stations, apparent temperature (Steadman), true 24-hour local-calendar High/Low, and a **Confidence Pill** (`agreeing / total models` + spread classification).
* **Official Weather Warnings:** Live **DWD** alerts (Germany) and bilingual, altitude-filtered **EUMETNET MeteoAlarm CAP** warnings (Italy & Europe — prevents >2000 m mountain-ridge alerts from spamming lowland cities).
* **Run-to-Run Shift Banner (`dProg/dt`):** Surfaces meaningful warmer, cooler, wetter, or drier shifts relative to yesterday's model runs.
* **Rainbow.ai 1 km AI Radar (0–4h):** First after the summary when you have a Rainbow.ai key.
* **6-Hour Hyper-Short Nowcast (15-Min):** Always right after the summary (and Rainbow.ai), fusing 15-minute high-res NWP with live 5-min DWD 1 km radar (Germany, its bars on request) or optional 1-min Rainbow.ai radar (all of Europe). Then the next 24 hours, the 36-hour trend and the 10-day outlook.
* **36-Hour Confidence Chart:** Zero-allocation `drawWithCache` canvas showing consensus temperature, shaded calibrated 80% uncertainty range (fitted on observed errors), and conditional vs. peak precipitation bars.
* **10-Day Outlook:** City-local calendar grouping (retained up to `23:59` local time), calibrated daily chance of at least 1 mm, per-model 24h precipitation sum medians (no scattered-shower zeroing), snowfall totals, daily sunshine hours corrected for the models' measured excess, model-split notes, and `dProg/dt` trend chips.
* **100% Offline Sun, Mountain Horizon & Moon Card:** Exact NOAA / Jean Meeus sunrise, solar noon, sunset, civil twilight, golden hour, daily daylight delta vs. yesterday, lunar phase/illumination, and **30 m Copernicus 3D Mountain Horizon** direct valley-floor sunshine shading.

### 2. Now Tab (Real-Time Situational Awareness)
* **Temperature Now:** The tab opens with Millibar's temperature for this hour and the feels-like temperature in large type, the sky, and today's high and low (the same numbers as the Forecast tab).
* **Interactive Live Precipitation Radar Map:** Animated `-2h → LIVE` European composite radar (RainViewer over dark-slate OpenStreetMap tiles) with expandable full-screen pinch-to-zoom/pan up to **Zoom 12 (`1 km`)**, `≤ 40 km` station pins, and optional **Rainbow.ai `+10m → +4h`** future radar map frames.
* **Past 24 Hours Observed History:** Scrubbable 5-variable chart (`Temp`, `Rain`, `Humidity`, `Solar`, `Wind + Gusts`) sourced from real hourly ground stations (DWD SYNOP, Italian regional ARPA, MeteoSwiss SwissMetNet, GeoSphere Austria TAWES) gap-filled with EUMETSAT Meteosat satellite radiation and elevation-matched Open-Meteo analysis. The station must be within `20 km` and `250 m` of height (otherwise the model analysis is shown); its line ends at its last complete hour rather than continuing with a model. In Germany each value comes from the nearest station that measures it (DWD's rain-only stations included) and the latest hours are completed from 10-minute data; in Italy the hours the region has not published yet (ARPA Lombardia: about three hours late) come from the same station's copy on MeteoHub. The source line names every station and from which hour it was used. Stations the station checks hold under suspicion are skipped.
* **Rain Radar Italy (Last Hour):** In Italy, the Civil Protection radar network's rain rate at your place for each 10 minutes of the last hour, and how far away the nearest rain is. Measured only; it does not change the forecast.
* **Station Trust:** Each nearby official station carries a short verdict from on-device checks against its neighbours and the sun (stuck sensor, sudden jump, step, overheating in sunshine, wrong clock), built from an hourly station archive kept on the phone. Suspect stations never correct the forecast and are never the reference or the past-24h station. On mobile data, a button offers the stations' two-month history download (about 10 MB in Germany, 4 MB in Austria) instead of waiting for Wi-Fi.
* **Modelled vs. Nearby Station Reality:** Audits every NWP model's current-hour forecast against the best elevation-matched official station within `20 km` and `250 m` of height, using live measured vertical lapse rate (`dT/dz`) when valley inversions are detected (`≤ 25 km` horizontal, `≥ 250 m` vertical pair). In Italy the regional readings take the newer temperature of the same station's MeteoHub copy (ARPA Lombardia's open data can be 4–5 hours late), and MeteoHub's stations within `25 km` and `1,000 m` of the place's height join the inversion estimate.
* **Contextual Alpine, Snow & Regional Wind Card:** Snowpack depth (model + live ARPA/Alpine snow gauges), wet-bulb snow line vs. `0°C` freezing level, trans-Alpine **South Foehn / North Foehn (`Favonio`)** and **Adriatic `Bora`** sea-level pressure gradient (`ΔP`) diagnostics, and official **Euregio CAAMLv6 / ARPAV Dolomiti / LWD Bayern** avalanche bulletins.
* **3-Tier Air Quality & Solar / UV:** Compares Copernicus CAMS (`11 km`) background against official regulatory monitors (**UBA Germany v4**, **ARPA Lombardia AQ**) and outdoor **Sensor.Community** street clusters (with high-humidity hygroscopic PM2.5 caution), plus live Meteosat satellite solar verification and UV protection windows.

### 3. Models Tab (Power-User Inspector & Verification)
* **72-Hour Interactive Spaghetti Chart:** Compare every individual NWP model across 8 variables (`Temp`, `Precip`, `Wind`, `Gusts`, `Dew Pt`, `Clouds`, `Solar`, `0°C Lvl`), toggle individual models on/off, scrub hour-by-hour, and overlay the independent **Google Weather Benchmark** curve if configured.
* **Run-to-Run Forecast Evolution (`dProg/dt`):** Overlays Current vs. `-24h` and `-48h` runs (anchored to Millibar consensus with automatic local SQLite snapshot fallback offline).
* **Model Disagreement Highlights:** Automatically surfaces the largest 72h precipitation, temperature, wind gust, and bimodal low-stratus/fog splits.
* **Stations and What They Do:** a map and list of every station around the place, coloured by its part: correcting the forecast (sized by its share of the pooled correction), standing for your place (past-24h chart, model-vs-station card), under suspicion, or not used now with the reason (stale, duplicate, street sensor, beyond the 12 nearest…). MeteoNetwork volunteer stations are shown for information only. Built from what each refresh already fetches; the Now tab links to it.
* **On-Device SQLite Verification Loop:** Displays per-variable model weights (measured, shipped with the app), EWMA bias, MAE, and verified sample count `N` against your ground-truth station; toggle the pooled station correction on/off; pick custom regional ARPA or SYNOP ground-truth stations; run manual verification or reset history per city.

---

## Optional Extras: Google Weather, Rainbow.ai & Foreca

Millibar works fully without any API keys. Three optional personal keys add extra data sources, and all three providers have a free allowance:

* **Rainbow.ai radar:** [sign up at Rainbow.ai](https://developer.rainbow.ai/signup/) for a free key (10,000 calls/month, no credit card). It adds Rainbow's 1 km AI radar nowcast for the next 0–4 hours across Europe, plus future radar frames on the live radar map.
* **Google weather model:** get a key for the [Google Maps Platform Weather API](https://developers.google.com/maps/documentation/weather). The quickest free option is a **Maps Demo Key**, which needs no billing details (Google intends it for testing, so its limits may change). Alternatively, enable billing on a Google Cloud project for a standard key, which comes with a monthly free allowance. Either way, it adds Google's forecast to the **Models** tab as an independent benchmark, never blended into Millibar's consensus.
* **Foreca chance of rain:** [sign up for Foreca's free plan](https://business.foreca.com/weather-api/free-weather-api) (2,000 calls/day, non-commercial use). The **Models** tab then shows Foreca's chance of rain every 15 minutes for the next 3 hours and for each of the next 12 hours, next to Millibar's. It is a benchmark only, never blended into Millibar's forecast. Foreca deletes free keys left unused for 30 days.

Paste each key in **Settings (⚙)** and set a call cap (monthly; daily for Foreca) so you stay within the free allowance. Step-by-step instructions are in [`docs/BYOK_AND_BACKUP_GUIDE.md`](docs/BYOK_AND_BACKUP_GUIDE.md).

---

## High-Level Architecture

```mermaid
flowchart TD
    UI["Jetpack Compose UI (Forecast | Now | Models | Settings)"] --> VM["MillibarViewModel (StateFlow + Coroutine Guards)"]
    VM --> REPO["WeatherRepository (Orchestration, TTL Caching, Verification & Backup)"]

    subgraph DOMAIN["Pure Kotlin Domain Engines (Unit-Tested)"]
        RR["RegionResolver (Sub-Region & Model Roster)"]
        WFE["WeatherFusionEngine (Variable-Specific Fusion)"]
        ST["engine/Statistics + Pooling (Measured Weights, Ranges, Pooled Station Errors)"]
        CE["CalibrationEngine (21-Day EWMA + Live Lapse Rate)"]
        NTE["NowTelemetryEngine (Residuals, 3-Tier AQ, Past 24h)"]
        TR["trust/ (On-Device Station Checks & Archive)"]
        FTE["ForecastTrendEngine (dProg/dt Evolution)"]
        AE["AstronomyEngine (NOAA/Meeus + 3D DEM Horizon)"]
        AWE["AlpineAndRegionalWindEngine (Foehn/Bora + Snow Line)"]
    end

    subgraph LOCAL["100% On-Device Persistence"]
        DB["Room SQLite v4 (MillibarDatabase, incl. station archive)"]
        KS["Android Keystore AES-256-GCM (ApiKeysStore)"]
        MBAR["EncryptedBackupManager (PBKDF2-SHA256 + AES-GCM .mbar)"]
        WM["CalibrationWorker (Disabled by Default; Optional 24h Wi-Fi)"]
    end

    subgraph REMOTE["Direct HTTPS Open Data + Optional BYOK"]
        OM["Open-Meteo (Multi-Model NWP, 15m, PrevRuns, CAMS, DEM)"]
        NAT["National/Regional Networks (DWD Bright Sky, 5 Italian ARPA, MeteoHub, MeteoSwiss, GeoSphere AT, UBA, METAR, Sensor.Community)"]
        WARN["Warnings & Radar (MeteoAlarm CAP, Avalanche Bulletins, RainViewer, DPC Italy, OSM)"]
        BYOK["Optional BYOK (Google Weather X-Goog-Api-Key, Rainbow.ai, Foreca) — Cache-Control: no-store"]
    end

    REPO --> DOMAIN
    REPO --> LOCAL
    REPO --> REMOTE
    WM --> REPO
```

---

## Multi-Model Roster

Millibar asks Open-Meteo for every distinct model everywhere; a model returns nothing outside its domain and drops out, so there are no hand-drawn region boxes. Models that Open-Meteo serves under several names (ICON-D2 and D2-RUC, ICON-EU on two grids, AROME HD and AROME France, HARMONIE KNMI and DMI) are merged into one forecast, and the near twins ICON-CH1 and ICON-CH2 share one vote, so no forecast counts twice.

| Kind | Models | In the blend |
| --- | --- | --- |
| **High-res convection-permitting (`1–2.5 km`)** | `ICON-D2`, `ItaliaMeteo ICON-2I`, `ICON-CH1` → `ICON-CH2`, `AROME`, `HARMONIE (KNMI/DMI)`, `C-LAEF` | Measured weights (C-LAEF: medians only, not yet measured) |
| **Global / medium-range** | `ECMWF IFS`, `ECMWF AIFS` (AI), `ICON-EU` → `ICON global`, `ARPEGE`, `UKMO`, `NOAA GFS`, `GEM` | Measured weights |
| **Baselines** | `DWD MOSMIX` (Germany), optional `Google Weather` | Plotted and scored, never blended |

Ground truth for the scorecard (`AUTO_DEFAULT`): DWD SYNOP (Germany), auto-matched regional ARPA (Italy), MeteoSwiss SwissMetNet / GeoSphere TAWES (Alps), each only within 20 km and 250 m of height; otherwise Open-Meteo analysis.

---

## Tech Stack

* **Language:** Kotlin `2.0.21` (JVM Target `17`)
* **UI:** Jetpack Compose (`compose-bom:2024.10.01`), Material 3, custom `drawWithCache` charts & slippy radar canvas
* **Persistence:** Room SQLite `2.6.1` (`ksp`), Android Keystore (`AES/GCM/NoPadding`), Storage Access Framework (SAF) `.mbar` backups
* **Networking & Serialization:** OkHttp `4.12.0`, `kotlinx-serialization-json` `1.7.3`, `kotlinx-coroutines-android` `1.9.0`
* **Background Work:** AndroidX WorkManager `2.9.1` (dormant unless user opts in)
* **Android SDK:** `minSdk = 26` (Android 8.0+), `targetSdk = 35`, `compileSdk = 35`

---

## Building, Testing & Installing

### Prerequisites
* **JDK 17**
* **Android SDK** (`compileSdk 35`, Android Build-Tools) configured via `ANDROID_HOME` or `local.properties` (`sdk.dir=/path/to/Android/Sdk`)

### Run Unit Tests & Release Lint
```bash
./gradlew testDebugUnitTest lintRelease --no-daemon
```

### Build & Install Debug APK
```bash
./gradlew assembleDebug --no-daemon
adb install -r app/build/outputs/apk/debug/app-debug.apk
```

### Build Signed R8-Minified Release APK
If `MILLIBAR_KEYSTORE_FILE` is set and points to a valid keystore, Gradle signs the release build with your production key; otherwise it falls back to the local debug key for `adb` testing:

```bash
export MILLIBAR_KEYSTORE_FILE="/path/to/millibar-release.jks"
export MILLIBAR_KEYSTORE_PASSWORD="your-store-password"
export MILLIBAR_KEY_ALIAS="millibar"
export MILLIBAR_KEY_PASSWORD="your-key-password"

./gradlew testDebugUnitTest lintRelease assembleRelease --no-daemon
```

Output APKs:
* Debug: `app/build/outputs/apk/debug/app-debug.apk`
* Release: `app/build/outputs/apk/release/app-release.apk` (~2.1 MB minified)

### Automated GitHub Actions APK Builds
[`.github/workflows/android-build.yml`](.github/workflows/android-build.yml) runs on every push and pull request:
* Executes `testDebugUnitTest`, `lintRelease`, `assembleDebug`, and `assembleRelease`.
* Uploads versioned Debug and Release APKs as downloadable **Workflow Artifacts** on every push.
* Automatically publishes a **GitHub Release** with the signed release APK whenever a version tag (`v0.1`, `v0.2`, `v0.2.1`, etc.) is pushed — the in-app update checker picks these up automatically.
* Signs release APKs with the production keystore from repository secrets `MILLIBAR_KEYSTORE_BASE64`, `MILLIBAR_KEYSTORE_PASSWORD`, `MILLIBAR_KEY_ALIAS`, and `MILLIBAR_KEY_PASSWORD`. Branch builds without these secrets fall back to a throwaway debug key; version-tag builds fail instead, so every published release is signed with the same key and installs as an update.
* Prints the release signing certificate's SHA-256 digest in each run's summary.

---

## Documentation Index

Detailed engineering, meteorological, security, and user guides are located under [`docs/`](docs/):

| Document | Contents |
| --- | --- |
| [**`docs/ARCHITECTURE.md`**](docs/ARCHITECTURE.md) | Package layout, unidirectional state flow, Room v4 schema, TTL caching, foreground vs. optional background verification lifecycle, and radar tile rendering pipeline. |
| [**`docs/METEOROLOGY.md`**](docs/METEOROLOGY.md) | Variable-specific fusion equations, elevation downscaling, live valley inversion detection, 21-day EWMA verification scorecard (display only), 3D mountain horizon astronomy, and Foehn/Bora diagnostics. |
| [**`docs/DATA_SOURCES.md`**](docs/DATA_SOURCES.md) | Complete catalog of all 25+ open-data & optional BYOK endpoints, request parameters, freshness/staleness guards, rate limits, and CC-BY 4.0 / ODbL attributions. |
| [**`docs/SECURITY_AND_PRIVACY.md`**](docs/SECURITY_AND_PRIVACY.md) | Threat model, zero-permission & zero-cloud-backup controls, Android Keystore API key isolation, XXE XML hardening, and full `.mbar` (`MBAR1`) cryptographic envelope specification. |
| [**`docs/BYOK_AND_BACKUP_GUIDE.md`**](docs/BYOK_AND_BACKUP_GUIDE.md) | Step-by-step instructions for optional Google Weather, Rainbow.ai & Foreca personal API keys, quota caps, future radar map frames, and exporting/restoring encrypted `.mbar` backups. |
| [**`CONTRIBUTING.md`**](CONTRIBUTING.md) | Development workflow, coding conventions, testing requirements, and pull request checklist. |
| [**`SECURITY.md`**](SECURITY.md) | Vulnerability reporting guidelines and security posture summary. |

---

## Open Data Attribution

Millibar relies on publicly funded European meteorological & environmental open data. Full per-source license details are listed in [`docs/DATA_SOURCES.md`](docs/DATA_SOURCES.md) and inside the app under **Models → Open Data Sources & Licenses**:

* Weather models, air quality, satellite solar & Copernicus DEM via **[Open-Meteo.com](https://open-meteo.com/)** (**CC-BY 4.0**), integrating **DWD**, **ItaliaMeteo / ARPAE**, **MeteoSwiss**, **GeoSphere Austria**, **Météo-France**, **KNMI / DMI**, **ECMWF**, **UK Met Office**, **Environment and Climate Change Canada**, **NOAA**, and **EUMETSAT**.
* German SYNOP observations, MOSMIX, alerts, and 1 km radar via **DWD Open Data / [Bright Sky](https://brightsky.dev/)** (**MIT / DWD GeoNutzV**).
* Italian regional observations & avalanche bulletins via **Agenzia ItaliaMeteo MeteoHub** (regional civil-protection networks, CC-BY), **ARPA Lombardia**, **Provincia Autonoma di Bolzano (Open Data Hub)**, **MeteoTrentino**, **Meteo 3R (ARPA Piemonte / ARPAL / Valle d'Aosta)**, and **ARPAV Veneto**.
* Swiss & Austrian observations via **MeteoSwiss OGD** and **GeoSphere Austria Data Hub** (**CC-BY 4.0**).
* Official severe weather & avalanche warnings via **EUMETNET MeteoAlarm**, **Avalanche.report (Euregio)**, and **Lawinenwarndienst Bayern**.
* Air quality & aviation observations via **Umweltbundesamt (UBA Germany)**, **Sensor.Community**, and **NOAA AviationWeather**.
* Italian rain radar **Radar-DPC (SRI) © Dipartimento della Protezione Civile** (**CC BY-SA 4.0**).
* Radar & base map tiles **© RainViewer**, **© OpenStreetMap contributors (ODbL)**, and optional user-provided **Google Weather**, **Rainbow.ai** & **Foreca** keys (weather data: Foreca, where shown).
