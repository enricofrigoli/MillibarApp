# Meteorological Design & Mathematical Specification

This document details every physical, statistical, and astronomical algorithm implemented in Millibar's pure-Kotlin domain layer.

---

## 1. Models, Measured Weights & Anti-Double-Counting

Since the accuracy port (December 2026) the blend follows the measured method of the dev weather app: weights, ranges and rain chances come from a year of forecast errors at 60 stations (`statistics.json`, shipped as a resource and read by [`Statistics`](../app/src/main/java/com/millibar/app/domain/engine/Statistics.kt)), and every rule was replayed against the frozen v0.1.1 engine on stations its figures were not fitted on (`ReplayTest`).

1. **One member per distinct forecast:** Open-Meteo serves some models under several names. Each [`ModelId`](../app/src/main/java/com/millibar/app/domain/model/WeatherModels.kt) lists all its names (`openMeteoNames`) and the names are merged into one series per hour (first non-null value), so no forecast counts twice: ICON-D2 = D2-RUC for the first 27 h, ICON-EU = its native grid, then ICON global; AROME HD then AROME France; HARMONIE KNMI then DMI; GFS = `gfs_global`. A live check (`LiveRosterTest`) confirms no two members return identical series.
2. **Near twins share one vote:** ICON-CH1 and ICON-CH2 are one member (CH1 while it runs, then CH2). Over 30 daily runs at 35 Alpine stations CH1 beat CH2 by 2.5–5.5% on temperature, so it comes first.
3. **Coverage without hand-drawn boxes:** every distinct Open-Meteo model is requested everywhere; outside its domain a model returns empty series and drops out. New members: ARPEGE Europe, UKMO and GEM.
4. **Minimum-variance weights:** temperature and dew point use the shipped weights for the models present at that lead time (leads 1, 3, 5, 7 days; shrunk 30% towards equal weights; difficulty-normalised). Unknown models, or fewer than two known ones, mean equal weights. Wind speed uses the temperature weights (replay: −1.3% error one day ahead against +0.8% for a plain mean).
5. **No jumps where a model ends:** a model whose forecast ends before the others loses its weight linearly over its last 12 hours.
6. **Variable masks:** ECMWF AIFS publishes no gusts and only 6-hourly rain, so it is left out of gusts and of the hourly rain share.
7. **Baselines outside the blend:** `DWD MOSMIX` (station statistics) and `GOOGLE_WEATHER` (`isBenchmarkOnly`) are plotted and scored but never weighted: MOSMIX is not in the measured statistics, and adding an unmeasured member would undo what the weights were fitted for.

The v0.1.1 rules this replaced (hand-written prior weights per region, the AROME box, ICON-EU damping, extreme-event damping of AIFS/GFS) were not measured; the replay found the shipped weights better at 1, 3, 5 and 7 days in almost every area.

---

## 2. Elevation Downscaling & Live Valley Inversion Detection

### Model Grid Elevation Matching
Mountain villages often sit hundreds of meters above or below the mean elevation of a 2–9 km NWP grid cell. Millibar handles this at two levels:
1. **Upstream DEM Downscaling:** Every Open-Meteo forecast, 15-minute, previous-runs, and past-analysis call passes `&elevation=<location.elevationM>`, instructing Open-Meteo to lapse-adjust model grid levels to the city's exact altitude.
2. **Station / Model Elevation Adjustment:** For any model carrying an explicit `stationElevationM` (such as `DWD MOSMIX`) whose elevation differs from `location.elevationM` by `> 25 m`, temperature is adjusted using the active lapse rate $\Gamma$ (clamped to $[-1.0, +0.8]\text{ °C}/100\text{ m}$):

$$T_{\text{target}} = T_{\text{source}} + \frac{z_{\text{target}} - z_{\text{source}}}{100} \cdot \Gamma$$

### Live Vertical Lapse Rate ($\mathrm{d}T/\mathrm{d}z$)
[`CalibrationEngine.estimateLiveLapseRate`](../app/src/main/java/com/millibar/app/domain/CalibrationEngine.kt) inspects all fresh (`≤ 3h`) official reference stations within `40 km` that have both temperature and elevation:
* Evaluates every ordered pair $(s_{\text{low}}, s_{\text{high}})$ satisfying:
  * Vertical relief: $\Delta z = z_{\text{high}} - z_{\text{low}} \ge 250\text{ m}$
  * **Horizontal proximity guard:** $\mathrm{haversine}(s_{\text{low}}, s_{\text{high}}) \le 25\text{ km}$ (prevents cross-crest Alpine Foehn/Stau temperature contrasts from falsely triggering a valley inversion).
  * Physical sanity bound: $\Gamma = \frac{T_{\text{high}} - T_{\text{low}}}{\Delta z / 100} \in [-1.6, +1.8]\text{ °C}/100\text{ m}$.
* Selects the highest-scoring same-slope pair maximizing $\Delta z - 15 \cdot d_{\text{pair}}$ and flags a **Valley Inversion / Isothermal Regime** whenever $\Gamma > -0.15\text{ °C}/100\text{ m}$.

### Elevation-Aware Station Selection Score
When choosing the best nearby station for the shown observation or ground truth, [`CalibrationEngine.stationSelectionScore`](../app/src/main/java/com/millibar/app/domain/CalibrationEngine.kt) counts `100 m` of altitude mismatch like `5 km` of distance, and every minute of age beyond 20 like `100 m` (dev app; a station more than 200 m higher or lower was almost never closer to the truth than the models, however near). Stations of unknown height come last:

$$\text{score}(s) = d_{\text{km}}(s) + 0.05\,|z_s - z_{\text{city}}| + 0.1\,\max(0,\ \text{age}_{\text{min}} - 20)$$

An airport METAR within `5 km` and `50 m` of a national station is the same air and is merged onto it.

A station stands for the place itself (the past-24h chart, the Forecast tab's station line, the Now tab's reference station for the model-vs-station card and the humidity tile, and the automatic ground truth of the verification scorecard) only within `20 km` and `250 m` of height (`StationConstants.standsForPlace`); otherwise the model analysis is shown and labelled as such. Replay on the dev app's 47 Lombardy and Black Forest stations (Jul–Nov 2026), each in turn as the place, the chosen station height-corrected, against the model at the place, hourly error: any station within 40 km `1.26°C`; 20 km and 200 m `1.21°C`; **20 km and 250 m `1.20°C`** (Black Forest `1.79 → 1.49`, Lombardy plain `0.96` both, Lombardy valleys `1.21 → 1.24`); 300 m `1.22°C`; the dev app's 10 km and 100 m `1.33°C` (the model too often). 250 m keeps Bienno (472 m) for the Val Camonica floor: standing for Darfo (215 m, 11 km) it was `0.75°C` off against the models' `1.65°C`, by day and by night. A station the user pinned or chose keeps its own limits.

Other variables (European archive, a year, every station pair within 40 km, the neighbour as shown against the models' 1-day-ahead forecast at the place, which flatters the neighbours): dew point behaves like temperature (neighbour better in 2 of 2 pairs within 10 km and 100 m, 5 of 10 at 10–20 km, 6 of 23 at 20–40 km, 3 of 94 with more than 200 m of height); wind was worse at every distance (0 of 2, 1 of 5, 4 of 19, 7 of 74), so the wind tile shows Millibar's model wind and gusts. Sea-level pressure changes slowly across space and keeps the best station within 40 km (only 4 pairs to measure). The station list, map pins and the inversion estimate keep 40 km: they show stations as themselves or weigh height on their own.

### Station Trust (On-Device Checks)
Ported from the dev app ([`domain/trust`](../app/src/main/java/com/millibar/app/domain/trust)). Millibar keeps an hourly archive of the stations around each saved place (`station_hours`, 70 days): what every live refresh fetches, plus the history DWD (Bright Sky), MeteoHub, GeoSphere and MeteoSwiss serve without a login (see DATA_SOURCES). From 60 days of it, each station is compared with up to eight neighbours within `60 km` and `150 m` of height (moved to its height at `0.65°/100 m`) and with the sun:

| Check | Fault it looks for | Limit (dev app) |
| --- | --- | --- |
| Stuck | The same value for 12 hours (36 for whole-degree airport reports) | — |
| Neighbours | The last day off its own usual difference to the neighbours | `3.3°` (`5°` before the usual difference is known) |
| Step | The last 14 days against the 46 before | `1.3°` |
| Overheating | Warmer on clear middays than on dull ones, against the neighbours | `1.0°` |
| Clock / shift | Hourly radiation against the sun's height ("clock"), or the whole temperature curve shifted against the neighbours ("shift") | correlation gain `0.03` |
| Rain total | 30-day rain below 20% or above 5× the neighbours' | — |
| Now | The current reading more than `9°` from at least five neighbours (needs no history) | `9°` |

In mountains every limit compared with neighbours widens to four robust standard deviations of the same figure over the area. A failed check makes the station **suspect**: it leaves the pooled correction and is never the reference or the Forecast tab's station. Fewer than five comparable neighbours or under about a month of history leave it **not verifiable**. Not ported: the models as witnesses for stations without neighbours (needs an archive of forecasts at every station).

**Millibar deviations in the neighbour-based clock check:** (1) a correlation gain of `0.03` instead of the dev app's `0.01` (flat German land); (2) a wrong clock moves the whole day, so a shift counts only when the warmest and the coldest hour of the station's mean day both move with it, by about as much. A slope that gets the sun early moves only the peak: Sellero (1000 m, Val Camonica) peaked 1–3 h before its neighbours while its overnight low stayed within an hour, every month; clocks one or two hours off moved both, every month. Lombardy replay, healthy stations held suspect: `5.7%` of ratings with the dev app's rule, `3.4%` with (1), `1.2%` with (1) and (2); Sellero from 96% to 19%; an injected two-hour clock error is still found at once. The line names what was measured ("its readings run about 1 hour behind its neighbours'"), not a cause.

**Replay** (`TrustReplayTest`, dev app data: 37 Lombardy and 10 Black Forest stations, 20 Aug – 20 Nov 2026, the pooled correction now to +12 h at healthy stations):

| | Clean data, pool + trust vs. pool | With faults at 4 stations per area, pool + trust vs. pool |
| --- | --- | --- |
| Lombardy | −0.1% now and at +1–3 h, ±0.0% later | 0.0% now, −1.2% at +1–3 h, −0.7% at +4–6 h |
| Black Forest | 0.0% (nothing held suspect) | −30% now, −23% at +1–3 h, −11% at +4–6 h |

(With deviation (1) alone, Lombardy's clean data gave −0.5% now: leaving out Sellero, a healthy station on a sunny slope, slightly helped its neighbours; the honest label was chosen over that.) Injected faults: a frozen sensor was found within half a day in both areas, a clock two hours late at once in Lombardy; a `+2°` step was not found in either area and a `+3°` sun error only after 40 days in Lombardy, never in the Black Forest, where few stations have five neighbours within 150 m. The app's real networks are denser than these sets (16 DWD stations, dozens of MeteoHub stations), so they reach the five neighbours more often; the replay cannot show how much more.

---

## 3. Variable-Specific Fusion Mathematics

Implemented in [`WeatherFusionEngine.fuse`](../app/src/main/java/com/millibar/app/domain/WeatherFusionEngine.kt):

### 3.1 Temperature (`2 m`)
1. Merged temperature is the weighted mean with the shipped weights $w_m$ (section 1): $\hat{T}_h = \sum_m w_m T_{m,h}$.
2. **Pooled current-error correction (now and the next 12 h):** each trusted official station within `60 km` (up to 12; at least 5, otherwise nothing is done) gives its latest error against the models at its own spot and height. The errors are pooled with kriging weights from a covariance in distance and height with a large "does not transfer" share ([`CurrentAdjustment`](../app/src/main/java/com/millibar/app/domain/engine/Pooling.kt): 160 km, 4000 m, nugget 0.5) and faded by age (93% after 1 h, 37% after 6 h, 0 after 12 h). Dev app test: error −26%, −17%, −8% in three areas. Single-station corrections are never used: the nearest station's correction made forecasts worse in every area tested, and v0.1.1's 0–3 h station anchor and EWMA bias were worse at 17 of 23 stations in the replay. The Models tab's "apply calibration" switch turns this correction off.
3. **Calibrated 80% range:** half-width $1.2816\sqrt{a + b\,s^2}$, where $s$ is the models' standard deviation and $a, b$ were fitted on forecast errors by area (DE, IT, rest of Europe) and lead time. In the replay this range held the truth 78–89% of the time; v0.1.1's 10th–90th model percentiles held it 19–56%.

### 3.2 Dew Point & Thermodynamically Consistent Humidity
Averaging relative humidity directly produces physically inconsistent states when models disagree on temperature. Millibar instead merges **Dew Point ($T_d$)** via weighted mean with its own shipped weights (clamped $\hat{T}_d \le \hat{T}$), then recomputes **Relative Humidity** via Magnus-Tetens:

$$\text{RH} = \mathrm{clamp}\!\left(100 \cdot \exp\!\left(\frac{17.625\,\hat{T}_d}{243.04 + \hat{T}_d} - \frac{17.625\,\hat{T}}{243.04 + \hat{T}}\right),\, 1,\, 100\right)$$

### 3.3 Precipitation (Anti-Drizzle-Smearing)
Simple arithmetic averaging turns a sharp 10 mm convective shower with 1-hour timing jitter into 3 hours of fake 2 mm drizzle. Millibar separates **probability** from **conditional intensity**:
1. **Hourly PoP:** the share of members with hourly rain that give $\ge 0.1\text{ mm}$ in that hour.
2. **Conditional Wet Intensity:** Let $W = \{P_{m,h} \mid P_{m,h} \ge 0.1\text{ mm}\}$.
   * If $\text{PoP} \ge 30\%$ and $W \neq \emptyset$: $\hat{P}_h = \mathrm{median}(W)$.
   * If $20\% \le \text{PoP} \le 29\%$ and $W \neq \emptyset$: smooth linear taper $\hat{P}_h = \mathrm{median}(W) \cdot \frac{\text{PoP} - 15}{15}$.
   * Otherwise: $\hat{P}_h = 0.0\text{ mm}$.
3. **Peak Upper Bound:** $\hat{P}_{\text{peak},h} = \max(\mathrm{quantile}_{0.90}(P_m),\, \hat{P}_h)$.
4. **Daily chance of rain (calibrated):** the chance of at least `1 mm` in the local day is a logistic function of the share of members wet that day and the cube root of their mean total, fitted on a year of station data (dev app; checked up to 5 days ahead). Shown in 5% steps between 5% and 95%. In the replay its Brier skill beat v0.1.1's maximum hourly PoP in every area.
5. **Daily totals:** the median of the members' own full-day totals (members that cover only part of the day are left out), and the 90th percentile of those totals as the upper bound. An hourly total belongs to the hour before its label, so a local day's totals (and its highest gust) are the labels from 01:00 to 24:00, as in the dev app (the port took 00:00 to 23:00 until the audit). Replay: rain amount error −6% to −25% at 1–5 days (after the audit's 01:00–24:00 fix; −5% to −24% before).
6. **Germany Radar Cross-Fade:** At hours `0` and `1`, live DWD 5-min radar replaces hour `0` and cross-fades `65% radar / 35% NWP` at hour `1`.

### 3.4 Wind Speed, Circular Vector Direction & Gusts
* **Sustained Wind Speed:** Scalar mean with the temperature weights (preserves kinetic energy magnitude when directions vary).
* **Wind Direction:** Circular vector mean using weighted horizontal components:
  $$u = \sum_m w_m (-v_m \sin\theta_m), \quad v = \sum_m w_m (-v_m \cos\theta_m), \quad \hat{\theta} = (\mathrm{atan2}(-u, -v) + 360^\circ) \bmod 360^\circ$$
  Directional consistency $R = \frac{\sqrt{(\sum w_m \sin\theta_m)^2 + (\sum w_m \cos\theta_m)^2}}{\sum w_m}$. If $R < 0.60$ or $\hat{v} < 5\text{ km/h}$, wind direction is flagged **Variable**.
* **Wind Gusts:** Median of native-gust models (`windGustMedianKmh`) plus their 90th percentile as the peak (`windGustPeakKmh`, maximum when fewer than four). The day's gust is the median of each member's own highest gust of the day.

### 3.5 Clouds, Radiation & Freezing Level
Cloud cover, solar radiation and freezing level are the median of the members (dev app; replay: clouds and radiation better than v0.1.1's weighted mean in every area). When members split into `≤ 20%` and `≥ 80%` cloud (Po Valley and basin stratus), `cloudBimodalFogRisk` is still set and lowers the confidence score, but the value is no longer taken from the single highest-resolution model.

### 3.5a Daily Sunshine Hours
Each day of the 10-day outlook shows hours of sunshine (`☀ 6 h`): the median of the models' daily totals of `sunshine_duration`, each model counted only where it covers every hour of the local day (at least two models), times a measured share from the shipped statistics (`0.69` at 1 day, `0.64` at 3, `0.60` at 5; between them interpolated, outside them the nearest). The models show about 45% too much sunshine everywhere while their radiation is only 3% too high: the excess comes from how sunshine is derived from radiation (dev app Phase 0, 6i). Replay (Dec 2026, `SunshineReplayTest`), mean absolute error of the daily hours: Austria −25/−28/−30% and Switzerland −30/−30/−31% at 1/3/5 days (16 stations the fit never saw, every one better, bias from +2.8–3.8 h to about 0), Germany −12 to −34% (14 stations, mostly the ones the factor was fitted on; all better at 3 and 5 days, 12 of 14 at 1 day: not München-Stadt and Weihenstephan-Dürnast). Not checked in Italy.

### 3.6 Wet-Bulb Snow Phase, Apparent Temp & Condition Synthesis
* **Wet-Bulb Temperature ($T_w$):** Stull (2011) empirical formula from merged $(\hat{T}, \text{RH})$. Snow phase triggers when $T_w \le 0.8^\circ\text{C}$ or freezing level $\le z_{\text{city}} + 200\text{ m}$.
* **Apparent Temperature:** Australian BOM / Steadman formula incorporating water vapor pressure and wind chill.
* **Deterministic Weather Icon:** Synthesized purely from merged physical state (`THUNDERSTORM` if `PoP ≥ 40%` & `CAPE ≥ 500 J/kg`, `SNOW` if $T_w \le 0.5^\circ\text{C}$, `SLEET` if $T_w \le 1.5^\circ\text{C}$, `HEAVY_RAIN` / `RAIN` / `DRIZZLE`, `FOG` if $T - T_d < 1.5^\circ\text{C}$ & $v < 7\text{ km/h}$, else cloud-cover threshold).

### 3.7 City Local Timezone & Full 24h "Today"
Open-Meteo queries pass `past_hours=24&timezone=auto&timeformat=unixtime`. `WeatherFusionEngine` fuses past 24 hours + future hours, strips past hours from `bundle.hourly` so `hourly.first().epochHour == currentHour`, and groups `bundle.daily` by local calendar date in the city's IANA `ZoneId`. This guarantees:
* `"Today"` stays visible even at `23:45` local time.
* `"Today"` High and Low reflect the full local day (including afternoon highs already observed earlier in the day).

---

## 4. On-Device 21-Day EWMA Verification (Scorecard Only)

Since the accuracy port these per-place records only feed the Models tab scorecard; they no longer change the blend. Replayed over a year, the v0.1.1 single-station bias correction and weight multipliers below made forecasts worse at 17 of 23 stations (even with a station 7.6 km away), because one station's error is mostly its own. Local corrections now come only from pooled stations (section 3.1). Implemented across [`CalibrationEngine`](../app/src/main/java/com/millibar/app/domain/CalibrationEngine.kt) and [`WeatherRepository.runVerificationCycle`](../app/src/main/java/com/millibar/app/data/repository/WeatherRepository.kt):

### 4.1 Snapshot Capture & Verification
* Every forecast refresh saves immutable `+24h` and `+48h` snapshots aligned to synoptic `00/06/12/18 UTC` hours.
* Once `targetEpochHour ≤ currentHour - 3600`, snapshots mature and are verified against observed ground truth (`AUTO_DEFAULT`: DWD SYNOP in Germany, elevation-matched regional ARPA in Italy, MeteoSwiss/GeoSphere in Alps, each only within `20 km` and `250 m` of height; otherwise Open-Meteo Analysis).
* **Inversion-Safe Temperature Guard:** If the verifying ground-truth station sits `> 250 m` higher or lower than `location.elevationM`, temperature calibration is **skipped** for that snapshot so ridge stations never corrupt valley cold-pool EWMA bias. For `15 m < |Δz| ≤ 250 m`, daytime uses `-0.65°C/100m` while nighttime uses a damped nocturnal boundary-layer rate of `-0.30°C/100m`.
* **3D Horizon Day/Night Classification:** Each verified temperature snapshot checks sun elevation against the cached 30 m Copernicus horizon angle at that azimuth to route valley-shaded morning hours cleanly into `TEMPERATURE_NIGHT` vs. `TEMPERATURE_DAY`.

### 4.2 EWMA Update
For signed error $e_t = \hat{y}_t - y_t$:
* Step size $\alpha_n = \frac{1}{n}$ for $n \le 10$ (exact running mean during cold start), and $\alpha = 0.09 \approx \frac{2}{21+1}$ (~21-day EWMA window) thereafter:
  $$\text{Bias}_n = (1 - \alpha_n)\text{Bias}_{n-1} + \alpha_n e_t, \qquad \text{MAE}_n = (1 - \alpha_n)\text{MAE}_{n-1} + \alpha_n |e_t|$$
* The Models tab shows each model's `Bias`, `MAE` and sample count next to its shipped weight.

v0.1.1 also corrected the blend with a damped bias ($0.70\,\lambda(n)\,\mathrm{clamp}(\text{Bias}, \pm 4.5)$, cold-start shrinkage $\lambda(n) = \min(1, n/10)$) and reweighted models by clamped inverse-MAE² multipliers ($0.35$–$2.20\times$). Both were removed from the app; a frozen copy remains in the replay (`test/.../replay/legacy`) so every change can still be compared with v0.1.1.

---

## 5. Astronomy, 3D Mountain Horizon & Alpine Wind Diagnostics

* **Solar & Lunar Ephemeris ([`AstronomyEngine`](../app/src/main/java/com/millibar/app/domain/AstronomyEngine.kt)):** Pure-Kotlin NOAA/Meeus equations compute sunrise/sunset (refracted `-0.833°`), civil twilight (`-6°`), golden hour (`+6°`), solar noon, exact daylight change vs. yesterday (seconds), and synodic moon illumination (`29.530588853` days).
* **3D Mountain Horizon Shading:** Samples 24 compass rays (`15°` spacing) at `0.5, 1.5, 3, 5, 8, 12, 18, 28 km` (193 Copernicus DEM points) to determine max elevation blocking angle $\phi(\text{az})$. Intersects the daily sun path at 30-second precision to report **first and last direct valley sunlight**.
* **Foehn (`Favonio`) & Adriatic `Bora` ([`AlpineAndRegionalWindEngine`](../app/src/main/java/com/millibar/app/domain/AlpineAndRegionalWindEngine.kt)):**
  * **Trans-Alpine Gradient ($\Delta P = P_{\text{Lugano}} - P_{\text{Munich}}$):** $\Delta P \le -4.0\text{ hPa}$ flags active **North Foehn (`Favonio`)** descending into Northern Italy; $\Delta P \ge +4.0\text{ hPa}$ flags **South Foehn** descending into Bavaria/Tyrol.
  * **Adriatic Gradient ($\Delta P = P_{\text{Ljubljana}} - P_{\text{Venice}}$):** $\Delta P \ge +4.0\text{ hPa}$ flags active **Bora** outflow across the Upper Adriatic.
* **Wet-Bulb Snow Line:** Estimated from merged `freezingLevelM`, surface $T$, and $T_w$ so dry Alpine air masses accurately project snow lines below the `0°C` isotherm.
