# Meteorological Design & Mathematical Specification

This document details every physical, statistical, and astronomical algorithm implemented in Millibar's pure-Kotlin domain layer.

---

## 1. Independent Model Selection & Anti-Double-Counting

Most consumer weather apps average APIs that secretly share the same underlying numerical model (e.g., blending multiple wrappers around ECMWF IFS or ICON). [`RegionResolver`](../app/src/main/java/com/millibar/app/domain/RegionResolver.kt) and [`WeatherFusionEngine.resolveWeights`](../app/src/main/java/com/millibar/app/domain/WeatherFusionEngine.kt) enforce core independence:

1. **Nested ICON Sibling Suppression:**
   * When `ICON-CH1` (`1.0 km`, `0–33h`) is present at a given hour, sibling `ICON-CH2` (`2.1 km`, `0–120h`) receives `0.0` fusion weight. At `+34h`, when `ICON-CH1` ends, `ICON-CH2` seamlessly takes over without discontinuity.
   * When `ICON-D2` (`2.2 km`) or `ICON-2I` (`2.2 km`) is present at an hour, parent `ICON-EU` (`7 km`) prior weight is multiplied by `0.25`.
2. **Strict Domain Boundaries:**
   * Météo-France `AROME HD` (`1.5 km`) stops returning valid points east of `~12.6°E` and south of `~39.5°N`. `RegionResolver` includes `AROME` for Tyrrhenian/Rome (`lon ≤ 12.6`, `lat ≥ 39.5`) and skips empty requests for Adriatic/Southern Italy.
3. **Variable-Capability Masks:**
   * `ECMWF AIFS` (AI) does not publish native wind gusts (`supportsNativeGusts = false`) and receives `0.0` weight for `WIND_GUSTS`.
   * `FREEZING_LEVEL` assigns non-zero priors only to models publishing native `freezing_level_height` on Open-Meteo (`ICON-CH1`, `ICON-CH2`, `ICON-D2`, `ICON-2I`, `HARMONIE`, `ICON-EU`, `GFS`).
4. **Extreme-Event Damping:**
   * When preliminary median temperature is `≤ -5.0°C` or `≥ 33.0°C`, or any model predicts sustained wind `≥ 54 km/h` (`15 m/s` gale), `ECMWF AIFS` and `NOAA GFS` weights are multiplied by `0.25×` to prevent AI smoothing of extreme tails.
5. **Strict Benchmark Isolation:**
   * `ModelId.GOOGLE_WEATHER` has `isBenchmarkOnly = true`. `WeatherFusionEngine.fuse` filters it out before indexing or weighting (`priorWeight == 0.0`). It is only plotted as an independent overlay and verified against local stations in SQLite.

---

## 2. Elevation Downscaling & Live Valley Inversion Detection

### Model Grid Elevation Matching
Mountain villages often sit hundreds of meters above or below the mean elevation of a 2–9 km NWP grid cell. Millibar handles this at two levels:
1. **Upstream DEM Downscaling:** Every Open-Meteo forecast, 15-minute, ensemble, previous-runs, and past-analysis call passes `&elevation=<location.elevationM>`, instructing Open-Meteo to lapse-adjust model grid levels to the city's exact altitude.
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
When choosing the best nearby station for anchoring or ground truth, [`CalibrationEngine.stationSelectionScore`](../app/src/main/java/com/millibar/app/domain/CalibrationEngine.kt) penalizes every `80 m` of altitude mismatch as `1 km` of extra distance:

$$\text{score}(s) = d_{\text{km}}(s) + \frac{|z_s - z_{\text{city}}|}{80.0}$$

---

## 3. Variable-Specific Fusion Mathematics

Implemented in [`WeatherFusionEngine.fuse`](../app/src/main/java/com/millibar/app/domain/WeatherFusionEngine.kt):

### 3.1 Temperature (`2 m`)
1. Each model's raw value is elevation-adjusted if needed, then corrected using its diurnal (`Day` vs. `Night`) EWMA bias record when calibration is enabled.
2. Merged temperature is the normalized weighted mean $\hat{T}_h = \sum_m w_m T_{m,h}$.
3. **0–3h SYNOP / Official Station Anchor:** If a fresh (`≤ 90 min`) official station within `40 km` exists, an anchor offset $\Delta_{\text{obs}} = \mathrm{clamp}(T_{\text{obs,adj}} - \bar{T}_{h=0}, -4.0, +4.0)$ is blended with exponential decay over hours `0..3` only (never applied to past hours):
   $$\hat{T}_h \leftarrow \hat{T}_h + \Delta_{\text{obs}} \cdot e^{-h / 1.5}, \quad h \in \{0, 1, 2, 3\}$$
4. **Uncertainty Ribbon:** $p_{10} = \min(\mathrm{quantile}_{0.10}(T_m),\, p_{10,\text{ens}})$ and $p_{90} = \max(\mathrm{quantile}_{0.90}(T_m),\, p_{90,\text{ens}})$.

### 3.2 Dew Point & Thermodynamically Consistent Humidity
Averaging relative humidity directly produces physically inconsistent states when models disagree on temperature. Millibar instead merges **Dew Point ($T_d$)** via weighted mean (clamped $\hat{T}_d \le \hat{T}$), then recomputes **Relative Humidity** via Magnus-Tetens:

$$\text{RH} = \mathrm{clamp}\!\left(100 \cdot \exp\!\left(\frac{17.625\,\hat{T}_d}{243.04 + \hat{T}_d} - \frac{17.625\,\hat{T}}{243.04 + \hat{T}}\right),\, 1,\, 100\right)$$

### 3.3 Precipitation (Anti-Drizzle-Smearing)
Simple arithmetic averaging turns a sharp 10 mm convective shower with 1-hour timing jitter into 3 hours of fake 2 mm drizzle. Millibar separates **probability** from **conditional intensity**:
1. **Sliding `±1h` Window PoP:** For each model $m$, check $\max(P_{m,h-1}, P_{m,h}, P_{m,h+1}) \ge 0.2\text{ mm}$, sum precipitation weights of wet models, and blend with ensemble/explicit PoP.
2. **Conditional Wet Intensity:** Let $W = \{P_{m,h} \mid P_{m,h} \ge 0.1\text{ mm}\}$.
   * If $\text{PoP} \ge 30\%$ and $W \neq \emptyset$: $\hat{P}_h = \mathrm{median}(W)$.
   * If $20\% \le \text{PoP} \le 29\%$ and $W \neq \emptyset$: smooth linear taper $\hat{P}_h = \mathrm{median}(W) \cdot \frac{\text{PoP} - 15}{15}$.
   * Otherwise: $\hat{P}_h = 0.0\text{ mm}$.
3. **Peak Upper Bound:** $\hat{P}_{\text{peak},h} = \max(\mathrm{quantile}_{0.90}(P_m),\, p_{90,\text{ens}},\, \hat{P}_h)$.
4. **Daily 24h Rain Totals:** Computed as $\max\left(\sum_h \hat{P}_h,\; \mathrm{median}_m\!\left(\sum_h P_{m,h}\right)\right)$ when daily max $\text{PoP} \ge 20\%$, preventing scattered showers across hours from collapsing to `0.0 mm`.
5. **Germany Radar Cross-Fade:** At hours `0` and `1`, live DWD 5-min radar replaces hour `0` and cross-fades `65% radar / 35% NWP` at hour `1`.

### 3.4 Wind Speed, Circular Vector Direction & Gusts
* **Sustained Wind Speed:** Scalar weighted mean (preserves kinetic energy magnitude when directions vary).
* **Wind Direction:** Circular vector mean using weighted horizontal components:
  $$u = \sum_m w_m (-v_m \sin\theta_m), \quad v = \sum_m w_m (-v_m \cos\theta_m), \quad \hat{\theta} = (\mathrm{atan2}(-u, -v) + 360^\circ) \bmod 360^\circ$$
  Directional consistency $R = \frac{\sqrt{(\sum w_m \sin\theta_m)^2 + (\sum w_m \cos\theta_m)^2}}{\sum w_m}$. If $R < 0.60$ or $\hat{v} < 5\text{ km/h}$, wind direction is flagged **Variable**.
* **Wind Gusts:** Weighted median of native-gust models (`windGustMedianKmh`) plus worst-case peak (`windGustPeakKmh`).

### 3.5 Bimodal Low Stratus / Fog Detector
In Po Valley and German basin inversions, coarse models often predict `5%` clear skies while 1 km models predict `98%` stratus fog. Averaging them creates a nonsensical `50%` partly cloudy forecast. Whenever at least one model is `≤ 20%` and another is `≥ 80%`, Millibar sets `cloudBimodalFogRisk = true` and adopts the **highest-resolution (`min resolutionKm`)** model's cloud cover instead of averaging.

### 3.6 Wet-Bulb Snow Phase, Apparent Temp & Condition Synthesis
* **Wet-Bulb Temperature ($T_w$):** Stull (2011) empirical formula from merged $(\hat{T}, \text{RH})$. Snow phase triggers when $T_w \le 0.8^\circ\text{C}$ or freezing level $\le z_{\text{city}} + 200\text{ m}$.
* **Apparent Temperature:** Australian BOM / Steadman formula incorporating water vapor pressure and wind chill.
* **Deterministic Weather Icon:** Synthesized purely from merged physical state (`THUNDERSTORM` if `PoP ≥ 40%` & `CAPE ≥ 500 J/kg`, `SNOW` if $T_w \le 0.5^\circ\text{C}$, `SLEET` if $T_w \le 1.5^\circ\text{C}$, `HEAVY_RAIN` / `RAIN` / `DRIZZLE`, `FOG` if $T - T_d < 1.5^\circ\text{C}$ & $v < 7\text{ km/h}$, else cloud-cover threshold).

### 3.7 City Local Timezone & Full 24h "Today"
Open-Meteo queries pass `past_hours=24&timezone=auto&timeformat=unixtime`. `WeatherFusionEngine` fuses past 24 hours + future hours, strips past hours from `bundle.hourly` so `hourly.first().epochHour == currentHour`, and groups `bundle.daily` by local calendar date in the city's IANA `ZoneId`. This guarantees:
* `"Today"` stays visible even at `23:45` local time.
* `"Today"` High and Low reflect the full local day (including afternoon highs already observed earlier in the day).

---

## 4. On-Device 21-Day EWMA Self-Calibration Loop

Implemented across [`CalibrationEngine`](../app/src/main/java/com/millibar/app/domain/CalibrationEngine.kt) and [`WeatherRepository.runVerificationCycle`](../app/src/main/java/com/millibar/app/data/repository/WeatherRepository.kt):

### 4.1 Snapshot Capture & Verification
* Every forecast refresh saves immutable `+24h` and `+48h` snapshots aligned to synoptic `00/06/12/18 UTC` hours.
* Once `targetEpochHour ≤ currentHour - 3600`, snapshots mature and are verified against observed ground truth (`AUTO_DEFAULT`: DWD SYNOP in Germany, elevation-matched regional ARPA in Italy, MeteoSwiss/GeoSphere in Alps, or Open-Meteo Analysis fallback).
* **Inversion-Safe Temperature Guard:** If the verifying ground-truth station sits `> 250 m` higher or lower than `location.elevationM`, temperature calibration is **skipped** for that snapshot so ridge stations never corrupt valley cold-pool EWMA bias. For `15 m < |Δz| ≤ 250 m`, daytime uses `-0.65°C/100m` while nighttime uses a damped nocturnal boundary-layer rate of `-0.30°C/100m`.
* **3D Horizon Day/Night Classification:** Each verified temperature snapshot checks sun elevation against the cached 30 m Copernicus horizon angle at that azimuth to route valley-shaded morning hours cleanly into `TEMPERATURE_NIGHT` vs. `TEMPERATURE_DAY`.

### 4.2 EWMA Update & Weight Multiplier Equations
For signed error $e_t = \hat{y}_t - y_t$:
* Step size $\alpha_n = \frac{1}{n}$ for $n \le 10$ (exact running mean during cold start), and $\alpha = 0.09 \approx \frac{2}{21+1}$ (~21-day EWMA window) thereafter:
  $$\text{Bias}_n = (1 - \alpha_n)\text{Bias}_{n-1} + \alpha_n e_t, \qquad \text{MAE}_n = (1 - \alpha_n)\text{MAE}_{n-1} + \alpha_n |e_t|$$
* **Cold-Start Shrinkage:** $\lambda(n) = \min\!\left(1.0,\; \frac{n}{10.0}\right)$.
* **Damped Bias Correction** (continuous `TEMPERATURE` and `DEW_POINT` only — never additive on precipitation or gusts):
  $$y_{\text{corr}} = y_{\text{raw}} - 0.70 \cdot \lambda(n) \cdot \mathrm{clamp}(\text{Bias}_n, -4.5, +4.5)$$
* **Clamped Inverse-MAE² Weight Multipliers:**
  $$s_m = \frac{1}{\max(\text{MAE}_m, \text{MAE}_{\text{floor}})^2}, \qquad r_m = \mathrm{clamp}\!\left(\frac{s_m}{\bar{s}},\, 0.35,\, 2.20\right), \qquad M_m = 1.0 + \lambda(n_m)(r_m - 1.0)$$
  Peer floors: `0.6°C` (temp/dew point), `0.5 mm` (precip), `2.0 km/h` (wind/gusts), `1.0` (others).

---

## 5. Astronomy, 3D Mountain Horizon & Alpine Wind Diagnostics

* **Solar & Lunar Ephemeris ([`AstronomyEngine`](../app/src/main/java/com/millibar/app/domain/AstronomyEngine.kt)):** Pure-Kotlin NOAA/Meeus equations compute sunrise/sunset (refracted `-0.833°`), civil twilight (`-6°`), golden hour (`+6°`), solar noon, exact daylight change vs. yesterday (seconds), and synodic moon illumination (`29.530588853` days).
* **3D Mountain Horizon Shading:** Samples 24 compass rays (`15°` spacing) at `0.5, 1.5, 3, 5, 8, 12, 18, 28 km` (193 Copernicus DEM points) to determine max elevation blocking angle $\phi(\text{az})$. Intersects the daily sun path at 30-second precision to report **first and last direct valley sunlight**.
* **Foehn (`Favonio`) & Adriatic `Bora` ([`AlpineAndRegionalWindEngine`](../app/src/main/java/com/millibar/app/domain/AlpineAndRegionalWindEngine.kt)):**
  * **Trans-Alpine Gradient ($\Delta P = P_{\text{Lugano}} - P_{\text{Munich}}$):** $\Delta P \le -4.0\text{ hPa}$ flags active **North Foehn (`Favonio`)** descending into Northern Italy; $\Delta P \ge +4.0\text{ hPa}$ flags **South Foehn** descending into Bavaria/Tyrol.
  * **Adriatic Gradient ($\Delta P = P_{\text{Ljubljana}} - P_{\text{Venice}}$):** $\Delta P \ge +4.0\text{ hPa}$ flags active **Bora** outflow across the Upper Adriatic.
* **Wet-Bulb Snow Line:** Estimated from merged `freezingLevelM`, surface $T$, and $T_w$ so dry Alpine air masses accurately project snow lines below the `0°C` isotherm.
