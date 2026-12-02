# Contributing to Millibar

Contributions that improve meteorological accuracy, regional European open-data coverage, privacy, performance, or test coverage are welcome.

---

## Development Setup

1. Install **JDK 17** and **Android SDK 35**.
2. Point Gradle to your Android SDK via `ANDROID_HOME` or by creating `local.properties` in the repo root (ignored by Git):
   ```properties
   sdk.dir=/path/to/Android/Sdk
   ```
3. Verify the full build and test suite before making changes:
   ```bash
   ./gradlew testDebugUnitTest lintRelease assembleDebug --no-daemon
   ```

---

## Engineering & Meteorological Guidelines

* **Preserve Privacy & Zero-Backend Principles:** Never add analytics, crash trackers, location permissions, or cloud-backup dependencies. All processing must remain 100% on-device.
* **Protect Model Independence:** When adding new NWP models to `RegionResolver`, avoid double-counting nested siblings from the same dynamical core at identical lead times, and keep commercial BYOK feeds strictly isolated (`isBenchmarkOnly = true`).
* **Enforce Spatial & Freshness Discipline:** Never display stations beyond `StationConstants.MAX_STATION_DISTANCE_KM` (`40 km`), and let a station stand for the place's own temperature or humidity only within `20 km` and `250 m` of height (`StationConstants.standsForPlace`). Never correct a forecast from a single station: corrections pool at least five stations (`engine/Pooling.kt`, `engine/StationErrors.kt`, out to `60 km`). Always validate observation timestamps against explicit staleness windows.
* **Measure Before Changing the Blend:** Any change to weights, ranges, rain chances or corrections must be replayed against the frozen v0.1.1 engine on held-out stations (`./gradlew testDebugUnitTest --tests '*ReplayTest*' -Preplay=<phase0 archive>`) and must not make 1-day temperature worse in any area group. Regenerate `statistics.json` from the dev app's analysis, never by hand.
* **Non-Destructive Room Migrations:** Never re-introduce `.fallbackToDestructiveMigration()`. If you change a Room `@Entity`, increment `MillibarDatabase` version and write an explicit `Migration(old, new)` preserving `saved_locations` and `model_calibration_stats`.
* **BYOK Cache & Header Isolation:** Any optional authenticated request must send credentials via HTTP headers (never URL query parameters) and attach `CacheControl.Builder().noStore().build()`.
* **Keep Compose Charts Allocation-Free:** Canvas charts in `WeatherCharts.kt` must precompute `Path` and `Stroke` objects inside `drawWithCache` / `remember` blocks to maintain smooth 90–120 Hz scrolling.
* **Attribute Open Data:** Any new public API must be documented in [`docs/DATA_SOURCES.md`](docs/DATA_SOURCES.md) and included in the in-app Open Data attribution card in `PowerUserScreen.kt`.

---

## Pull Request Checklist

- [ ] `./gradlew testDebugUnitTest --no-daemon` passes (`0` failures).
- [ ] `./gradlew lintRelease --no-daemon` passes (`0` errors, `0` new compiler warnings).
- [ ] `./gradlew assembleRelease --no-daemon` succeeds cleanly with R8 minification.
- [ ] New pure-Kotlin domain logic or parsers include unit tests under `app/src/test/java/com/millibar/app/`.
- [ ] Documentation in `README.md` / `docs/` updated if endpoints, fusion rules, or settings changed.
