# External Data Sources & Licensing Catalog

Millibar communicates **directly** with public European meteorological, environmental, and mapping endpoints over HTTPS. No Millibar backend sits in the middle.

---

## 1. Core Keyless NWP, AQ & Terrain (Open-Meteo)

All Open-Meteo requests pass explicit `&elevation=<elevationM>` (where applicable) and `timeformat=unixtime`.

| Purpose | Endpoint | Client | Key Parameters & Notes |
| --- | --- | --- | --- |
| Multi-model hourly NWP (10 days + past 24h) | `https://api.open-meteo.com/v1/forecast` | `OpenMeteoClient` | `models=...` (every name of every distinct model; twins merged per `ModelId`), 15 hourly variables including `sunshine_duration`, `past_hours=24`, `timezone=auto`, `elevation=...` |
| Model temperature at pooled stations | `https://api.open-meteo.com/v1/forecast` | `OpenMeteoClient.fetchTemperatureAtStations` | One multi-location call per live refresh: the stations' own coordinates and heights, `temperature_2m`, `past_hours=4`, `forecast_hours=2` |
| 15-minute hyper-short NWP (6h) | `https://api.open-meteo.com/v1/forecast` | `OpenMeteoClient` | `minutely_15=...` (ICON-D2, ICON-2I, AROME, ICON-CH1), `forecast_minutely_15=24`, `elevation=...` |
| Past 24h / 72h analysis ground-truth | `https://api.open-meteo.com/v1/forecast` | `OpenMeteoClient` | `models=best_match`, `past_days=3`, `elevation=...` |
| Run-to-run evolution (`dProg/dt`) | `https://previous-runs-api.open-meteo.com/v1/forecast` | `OpenMeteoClient` | Compares current vs. `previous_day1` (-24h) & `previous_day2` (-48h) |
| Air Quality, UV & Pollen (Copernicus CAMS) | `https://air-quality-api.open-meteo.com/v1/air-quality` | `OpenMeteoClient` | `european_aqi`, `pm2_5`, `pm10`, `no2`, `ozone`, `dust`, `uv_index`, 6 pollens |
| EUMETSAT Meteosat satellite radiation | `https://satellite-api.open-meteo.com/v1/archive` | `OpenMeteoClient` | `models=satellite_radiation_seamless`, `shortwave_radiation` |
| 30 m Copernicus DEM 3D horizon ring | `https://api.open-meteo.com/v1/elevation` | `OpenMeteoClient` | Called **at most once per city** (193 points: center + 24 rays × 8 rings) and persisted |
| City geocoding search | `https://geocoding-api.open-meteo.com/v1/search` | `OpenMeteoClient` | Manual city lookup (`language` = the app's language) |

**License:** [Open-Meteo.com](https://open-meteo.com/) — **CC-BY 4.0** (free for non-commercial use; commercial redistribution requires an Open-Meteo commercial license).

---

## 2. National & Regional Weather Station Networks

Stations shown in the app are filtered strictly to `distanceKm ≤ 40.0` and guarded by freshness thresholds. A station stands for the place itself (past-24h chart, station line, model-vs-station card, humidity tile, automatic scorecard ground truth) only within `20 km` and `250 m` of height (`StationConstants.standsForPlace`). For the pooled current-error correction, official stations with a temperature, a known height and a reading `≤ 3 h` old are used out to `60 km` (12 nearest; at least 5 or no correction). A reading more than 9 °C from the median of five or more comparable neighbours is dropped, and the same station from two networks counts once.

| Network / Region | Endpoints | Client | Freshness & Parsing Notes |
| --- | --- | --- | --- |
| **DWD Germany (Bright Sky)** | `https://api.brightsky.dev/current_weather`, `/weather`, `/synop`, `/sources`, `/alerts`, `/radar` | `BrightSkyClient` | Live SYNOP, 24h/72h historical SYNOP, MOSMIX 10-day statistical blend, DWD alerts, 5-min 1 km RADARCOMP RV (`46.0°–55.5°N, 4.5°–16.5°E`). Past 24 hours: `/weather` plus `/synop?dwd_station_id=` (10-minute data) of the nearest three stations that stand for the place; each value comes from the nearest station that has it, and hours the hourly reports do not have yet are completed from the station's six 10-minute values (its own hour total only when one is missing: the two can disagree). |
| **DWD temperature station list** | `https://opendata.dwd.de/climate_environment/CDC/observations_germany/climate/10_minutes/air_temperature/now/zehn_now_tu_Beschreibung_Stationen.txt` | `BrightSkyClient.fetchTemperatureStationsNear` | Fixed-width ISO-8859-1 list (~470 KB), cached in memory for 7 days; picks stations that really measure temperature (Bright Sky's `/sources` mostly returns rain gauges), then `current_weather?dwd_station_id=` for each. Pooling only. |
| Italian rain radar (Now tab, Italy only, display only) | `https://radar-api.protezionecivile.it` `findLastProductByType?type=SRI`, `downloadProduct` (POST), then byte ranges of the GeoTIFF | `DpcRadarClient` | Radar-DPC SRI rain rate, 1 km grid, every 10 min, the last hour (7 pictures): only the file's directory and the rows around the place are read (about 20 kB a picture). Measured only; never used in a forecast. CC BY-SA 4.0. |
| Station history for the station checks | Bright Sky `/weather?dwd_station_id=` (hourly, ≤ 62 days, 16 DWD temperature stations within 60 km); MeteoHub `/api/observations` (`B12101`, `B13011`, `B14198`, ≤ 3 days per request, ≈ 9 days back; the live refresh's own 3-hour MeteoHub reply is archived too); GeoSphere `historical/tawes-v1-10min` (`TL,RR,GLOW`, all stations within 60 km in one request, 8 days per request); MeteoSwiss `ogd-smn_<abbr>_t_now.csv` (today only, up to 12 SwissMetNet stations from `ogd-smn_meta_stations.csv`; the year files of ≈ 1 MB per station are not fetched, so Swiss stations need about a month of regular use before they are rated) | `StationTrustKeeper` (+ `BrightSkyClient`, `MeteoHubClient`, `AlpineStationsClient`) | Hourly temperature, rain and radiation into the `station_hours` archive. Fetched in the background, never inside a refresh: at most hourly on Wi-Fi (the first filling reaches as far back as each network serves: about 10 MB for 16 DWD stations, 4 MB for GeoSphere around Innsbruck, 10 MB for MeteoHub around Bologna) and every 6 h on mobile data, which only asks for the last 30 h (about 0.2 MB DWD, 0.1 MB GeoSphere, 0.1 MB MeteoSwiss, 3 MB MeteoHub around Bologna: at most about 12 MB a day in Italy). |
| **MeteoHub (Agenzia ItaliaMeteo, IT)** | `https://meteohub.agenziaitaliameteo.it/api/observations` | `MeteoHubClient` | Regional civil-protection networks, `license:CCBY_COMPLIANT` only, latest 2 m temperature (`B12101`) of the last 3 h in a box around the place; values MeteoHub flags unreliable are skipped, and MeteoNetwork volunteer stations from the same reply are never pooled or checked, only listed in the Models tab's station overview. No heights in the feed: heights from a shipped Copernicus 30 m list (4,310 stations). Italy only; pooled for the station correction, and for display: the Now tab's regional station readings take a copy's newer temperature (within 0.3 km and 50 m), and stations within 25 km and 1,000 m of the place's height join the valley inversion estimate. Past 24 hours: the MeteoHub copy of the chart's ARPA station (within 0.3 km; `B12101`, `B13003`, `B13011` 10-minute, `B11002`) completes the hours the region has not published yet (ARPA Lombardia about 3 h late, MeteoHub under 1 h, 3 Dec 2026), only complete hours. |
| **ARPA Lombardia (IT)** | `https://www.dati.lombardia.it/resource/nf78-nj6b.json` (metadata), `647i-nhxk.json` (live/recent) | `ItalianArpaClient` | Socrata Open Data API; sensor-grouped hourly/10-min observations including snow depth (`Altezza Neve`). Times are UTC+1 all year (dev app, measured), not Italian local time; the air-quality datasets too. |
| **Meteo Alto Adige / Bolzano (IT)** | `https://mobility.api.opendatahub.com/v2/flat/MeteoStation` | `ItalianArpaClient` | Open Data Hub v2 (`limit=4500` for full multi-sensor time-series coverage across South Tyrol). |
| **MeteoTrentino (IT)** | `https://dati.meteotrentino.it/service.asmx/listaStazioni`, `/ultimiDatiStazione` | `ItalianArpaClient` | Official Trentino XML station catalog & recent readings. |
| **Meteo 3R (Piemonte, Liguria, Valle d'Aosta — IT)** | `https://staticm3r.arpa.piemonte.it/meteo3r_production/misure/misureAnagrafica.json`, `misure_<id>.json` | `ItalianArpaClient` | 670+ northwest Italian stations; `VV`/`VVR` natively in `km/h` + snow depth `HS`. |
| **ARPAV Veneto (IT)** | `https://www.arpa.veneto.it/api/risorse/data-meteo/xml/Ultime48ore.xml` | `ItalianArpaClient` | ~3.3 MB 48h XML parsed via **streaming XXE-hardened SAXParser** (`parseVenetoXmlStream`) — zero full-document String/DOM allocation. |
| **MeteoSwiss SwissMetNet (CH)** | `https://data.geo.admin.ch/ch.meteoschweiz.messnetz-automatisch/...`, `VQHA80.csv`, `ogd-smn_<abbr>_h_recent.csv` | `AlpineStationsClient` | Live 10-min SMN readings + keyless 72h hourly recent CSVs for SQLite calibration & past-24h history. |
| **GeoSphere Austria TAWES (AT)** | `https://dataset.api.hub.geosphere.at/v1/station/current/tawes-v1-10min`, `/metadata`, `/historical/tawes-v1-10min` | `AlpineStationsClient` | Live 10-min TAWES + 72h historical hourly aggregation for SQLite calibration & past-24h history. |
| **NOAA AviationWeather METAR (EU)** | `https://aviationweather.gov/api/data/metar` | `MetarClient` | Requires valid `obsTime` within **≤ 4 hours**; co-located METARs within `5 km` and `50 m` of a national SYNOP/ARPA station are merged onto it. |

---

## 3. Warnings, Avalanche Bulletins & Regulatory Air Quality

| Domain | Endpoints | Client | Robustness Guards |
| --- | --- | --- | --- |
| **EUMETNET MeteoAlarm CAP** | `https://feeds.meteoalarm.org/api/v1/warnings/feeds-<country>` | `MeteoAlarmClient` | Where the feed gives an area's CAP `polygon`, the place is placed by point-in-polygon; otherwise NFD diacritic/hyphen normalization, bilingual exonym alias table (all 20 Italian regions + DACH/EU cities), expiration filtering, and CAP `altitude`/`ceiling` (ft → m) filtering against `location.elevationM`. |
| **Euregio Avalanche Report** | `https://static.avalanche.report/bulletins/latest/EUREGIO_en_CAAMLv6.json` | `RegionalAlpineClient` | Covers Tyrol, South Tyrol, and Trentino (`55 km` southern border guard). |
| **ARPAV Dolomiti / Prealpi** | `https://www.arpa.veneto.it/risorse/data-bollettini/nevevalanghe/bollettini/it/xml/dolomiti_nevevalanghe.xml` | `RegionalAlpineClient` | Parses `<data_emissione>` with a **6-day staleness guard** (suppresses leftover spring bulletins in summer), matches today's `<scadenza>` date block, and normalizes Italian altitude labels. |
| **Lawinenwarndienst Bayern** | `https://static.lawinen-warnung.eu/bulletins/latest/DE-BY_en_CAAMLv6.json` (+ `.xml` fallback) | `RegionalAlpineClient` | Bavarian Alps EAWS danger ratings & highlights. |
| **Umweltbundesamt (UBA v4 — DE)** | `https://luftdaten.umweltbundesamt.de/api/air-data/v4/stations/json`, `/airquality/json` | `OfficialAirQualityClient` | Handles UBA `"YYYY-MM-DD 24:00:00"` CET timestamps (`parseUbaTimestampEpochSec`), rejects readings `> 6h` old, prefers urban/suburban background stations within `15 km`. |
| **ARPA Lombardia AQ (IT)** | `https://www.dati.lombardia.it/resource/9xaz-9vbz.json`, `ykhg-b8rs.json` | `OfficialAirQualityClient` | Regulatory NRT PM2.5, PM10, NO₂, O₃, SO₂, CO with `≤ 6h` staleness check. |
| **Sensor.Community (EU)** | `https://data.sensor.community/airrohr/v1/filter/area=<lat>,<lon>,<r>` | `SensorCommunityClient` | Outdoor citizen cluster median (`PM2.5`, `PM10`, `T`, `RH`) with `RH ≥ 75%` hygroscopic bias warning. |

---

## 4. Radar & Map Tiles

| Provider | Endpoints | Notes & License |
| --- | --- | --- |
| **RainViewer** | `https://api.rainviewer.com/public/weather-maps.json`, `https://tilecache.rainviewer.com/...` | Keyless observed European Doppler radar scans (`-2h → LIVE`), native up to Zoom `7` with automatic sub-quadrant overzoom cropping for Zoom `8..12`. |
| **OpenStreetMap** | `https://tile.openstreetmap.org/{z}/{x}/{y}.png` | Standard raster tiles tinted dark-slate on-device (`RGB_565`). Attribution: **© OpenStreetMap contributors (ODbL)**. |

---

## 5. Optional BYOK Feeds (Dormant Unless User Saves a Key)

| Provider | Endpoints | Auth & Privacy | Quota Control |
| --- | --- | --- | --- |
| **Google Maps Platform Weather API v1** | `https://weather.googleapis.com/v1/forecast/hours:lookup` | Sent strictly via **`X-Goog-Api-Key` header** (never in URL query string); `Cache-Control: no-store`. Kept 100% isolated as a benchmark. | Default cap `8,000 / mo` (user-configurable `0..1,000,000` in Settings); 2 pages (48h) per forecast refresh. Free tier: 10,000 calls/mo. |
| **Rainbow.ai Nowcast & Tiles v1** | `https://api.rainbow.ai/nowcast/v1/precip-global/{lon}/{lat}`, `https://api.rainbow.ai/tiles/v1/snapshot`, `https://api.rainbow.ai/tiles/v1/precip-global/{snap}/{offset}/{z}/{x}/{y}` | Sent via **`Ocp-Apim-Subscription-Key` header**; `Cache-Control: no-store`. Future radar map tiles are **opt-in** and map opens on `LIVE` (`0` tile calls until scrubbed/played). | Default cap `8,000 / mo` (user-configurable `0..1,000,000` in Settings); 1 call per 15-min live telemetry refresh + ~9–12 calls per newly viewed future map frame. |
| **Foreca Weather API v1** | `https://weatherapi.foreca.net/api/v1/forecast/15minutely/{lon},{lat}`, `https://weatherapi.foreca.net/api/v1/forecast/hourly/{lon},{lat}` | Sent via **`Authorization: Bearer` header**; `Cache-Control: no-store`. Chance of rain shown on the Models tab as a benchmark only, never blended; "Weather data: Foreca" shown with it. Freemium plan: non-commercial use only. | Default cap `1,500 / day` (user-configurable; Foreca counts per UTC day, free plan 2,000); 2 calls per 15-min live telemetry refresh. |

### App Update Checker (GitHub Releases)

| Endpoint | Purpose | Privacy | Frequency |
| --- | --- | --- | --- |
| `https://api.github.com/repos/enricofrigoli/MillibarApp/releases?per_page=10` | Detects newer published (non-draft) releases, including `0.x` pre-releases, and the attached `*-release.apk` asset. | Anonymous, no token, no coordinates; only the `User-Agent: MillibarAndroid/<version>` header is sent. `Cache-Control: no-store`. Downloads open in the system browser — the app never installs anything itself. | At most once per 24 h on app open (toggle in **Settings → App Updates**), plus manual **Check now**. Well below GitHub's 60 req/h anonymous limit. |

---

## 6. Attribution & License Summary

| Source | License / Terms |
| --- | --- |
| Open-Meteo (NWP, AQ, Solar, DEM, Geocoding) | CC-BY 4.0 (Non-commercial free tier) |
| Agenzia ItaliaMeteo MeteoHub (regional civil-protection networks) | CC-BY compliant data only (`license:CCBY_COMPLIANT`) |
| Dipartimento della Protezione Civile, Radar-DPC (SRI) | CC BY-SA 4.0, credited in the radar card and the licences text |
| DWD / Bright Sky | GeoNutzV / MIT |
| MeteoSwiss OGD | Open Government Data Switzerland (Attribution required) |
| GeoSphere Austria | CC-BY 4.0 |
| ARPA Lombardia / Regione Lombardia | IODL 2.0 / CC-BY 4.0 |
| Provincia Autonoma di Bolzano (Open Data Hub) | CC0 / CC-BY 4.0 |
| MeteoTrentino, Meteo 3R, ARPAV Veneto | Italian Open Government Data (IODL / CC-BY) |
| EUMETNET MeteoAlarm & Avalanche.report (Euregio) | CC-BY 4.0 / Public Warning Data |
| Umweltbundesamt (UBA) & Sensor.Community | DL-DE-BY-2.0 / ODbL |
| OpenStreetMap | ODbL 1.0 |
| RainViewer | RainViewer API Terms (Attribution required) |
