# User Guide: Encrypted Backups, Calibration & Optional Personal APIs (BYOK)

Millibar works 100% out of the box with **zero API keys**, **zero accounts**, and **zero cloud backups**. This guide covers the optional power-user features available under the top-right **Settings (⚙)** icon.

---

## 1. Encrypted Local Backups (`.mbar`)

Because Millibar disables Android Cloud Auto-Backup (`allowBackup="false"`), your saved cities, pinned regional ARPA stations, and months of 21-day EWMA verification history stay strictly on your device until you choose to export an encrypted archive.

### Exporting a Backup
1. Open **Settings (⚙)** from the top bar (or via **Models → Encrypted Backup & Optional Personal APIs**).
2. In **Encrypted Local Backup (`.mbar`)**, enter a strong **passphrase** (minimum 6 characters).
3. If you have saved personal API keys, toggle **"Include personal API keys in encrypted backup"** ON or OFF depending on whether you want keys included inside the encrypted file.
4. Tap **Export `.mbar`**. Android's system file picker opens — save the `.mbar` file to local storage, a USB drive, Nextcloud, Proton Drive, Syncthing, or any cloud drive of your choice.
   * Because the file is encrypted on-device (`PBKDF2-HMAC-SHA256` 210k iterations + `AES-256-GCM`) *before* leaving Millibar, the storage provider only sees opaque ciphertext.

### Restoring a Backup (e.g., on a New Phone)
1. Open **Settings (⚙)** on the destination device.
2. Enter the **exact passphrase** used during export.
3. Tap **Import `.mbar`** and select your `.mbar` file.
4. Millibar verifies the 128-bit GCM authentication tag, atomically restores your cities, calibration history, pending snapshots, and (if included) API keys/caps, and immediately refreshes the active city.

---

## 2. Daily Calibration Verification (Zero Background Battery)

Millibar learns which weather models perform best in your exact microclimate by comparing immutable `+24h` and `+48h` forecast snapshots against real observations.

* **Default Mode (`0%` background battery):** Background `WorkManager` sync is **OFF**. Whenever you open or refresh Millibar (e.g., once a day), it silently checks if matured `+24h`/`+48h` snapshots exist and last verification was `> 6h` ago, then runs verification non-blockingly in the background of your active session.
* **Manual Verification:** In the **Models** tab, tap **Verify Now** at any time to immediately score matured snapshots against your selected ground truth.
* **Custom Ground-Truth Station:** In the **Models** tab, tap **Ground Truth** to switch between `Automatic` (DWD SYNOP in Germany, auto-matched regional ARPA in Italy, MeteoSwiss/GeoSphere in CH/AT, each only within 20 km and 250 m of height, otherwise Open-Meteo analysis) or pin a specific Italian ARPA station within `40 km`.
* **Optional 24h Wi-Fi Background Sync:** If you rarely open the app for several days at a time and want continuous snapshot capture, enable **24h Wi-Fi Background Sync** in Settings. It runs at most once every 24 hours on **unmetered Wi-Fi** when battery is not low, and makes **0 personal BYOK API calls**.

---

## 3. Optional Personal API Keys (BYOK)

Both integrations below remain **completely dormant** (`0` network calls) until you paste a personal key and tap **Save**. You can pause either feed at any time or set any custom monthly call cap (`0` blocks all calls).

### A. Google Weather API (Independent Benchmark)
Adds Google's WeatherNext / MetNet-3 48-hour forecast as a **separate benchmark** on the **Models** tab (`Google · Benchmark` chip + side-by-side comparison card + SQLite MAE/bias scoring). It is **never blended** into Millibar's consensus.

1. In [Google Cloud Console](https://console.cloud.google.com/), create or select a project and enable **Weather API** (under Google Maps Platform — free tier includes 10,000 calls/month as of 2026).
2. Create an API key under **APIs & Services → Credentials**.
3. **Recommended security hardening:** Restrict the key under **API restrictions** to **Weather API only** so it cannot be used for any other Google Cloud service.
4. Open Millibar **Settings (⚙) → Google Weather API**, paste the key (`AIzaSy...`), tap **Test**, then tap **Save**.
5. Set your desired **Monthly call cap** (default: `9,000`; each forecast refresh uses `2` calls for 48 hours).

### B. Rainbow.ai Nowcast API (1 km AI Radar `0–4h` + Optional Future Radar Map Frames)
Extends minute-by-minute 1 km radar precipitation forecasting (`0 → +4h`) across **all of Europe & Italy** (beyond DWD's Germany/Northern Alps radar footprint).

1. Obtain a personal `Ocp-Apim-Subscription-Key` from [Rainbow.ai](https://rainbow.ai/) (free developer tier includes 10,000 calls/month).
2. Open Millibar **Settings (⚙) → Rainbow.ai Nowcast API**, paste the key, tap **Test**, then tap **Save**.
3. **Point Nowcast (Included automatically when enabled):** Uses `1` call per 15-minute live telemetry refresh to power the `0–4h` rain/snow bar and cross-fade into the 6-hour hyper-short nowcast curve.
4. **Future Radar Map Frames (`LIVE → +4h`, Optional Toggle):**
   * Toggle **"Future Radar Map Frames (LIVE → +4h)"** ON to append 16 Rainbow.ai `1 km` future radar frames (`+10m` to `+4h`) onto the Live Radar map in the **Now** tab (supports Zoom up to `12`).
   * **Quota-friendly design:** The radar map always opens on the keyless **LIVE** frame (`0` Rainbow tile calls). Rainbow tile calls (~9–12 calls per newly viewed future frame, cached in memory) are only made when you explicitly scrub right past `LIVE` or press **Play**.
5. Set a custom **Monthly call cap** (e.g., `5,000` or `9,000`) to guarantee you never exceed your free tier; tap **Reset Counters** at the bottom of Settings whenever you want to zero the local monthly tally.

### C. Foreca Weather API (Chance of Rain, Benchmark)
Shows Foreca's chance of rain next to Millibar's on the **Models** tab (`Millibar vs. Foreca: Chance of Rain` card): every 15 minutes for the next 3 hours and for each of the next 12 hours. It is **never blended** into Millibar's forecast.

1. Sign up for Foreca's free **Freemium** plan at [business.foreca.com](https://business.foreca.com/weather-api/free-weather-api) (2,000 calls/day, non-commercial use, no card) and copy the API key (a long token starting `eyJ…`).
2. Open Millibar **Settings (⚙) → Foreca Weather API**, paste the key, tap **Test**, then tap **Save**.
3. Each live refresh (at most every 15 minutes, for the city you are viewing) uses `2` calls: 15-minute steps for 3 hours and hourly steps for 12 hours. The place's coordinates are sent to Foreca.
4. Foreca counts calls per UTC day, so this card has a **Daily call cap** (default `1,500`, below the free `2,000`).
5. Foreca deletes free keys left unused for 30 days. If it refuses the key, the card in Settings says so; get a new key and paste it.
