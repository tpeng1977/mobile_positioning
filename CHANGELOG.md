# Changelog

All notable changes to this project are documented here.
The format follows [Keep a Changelog](https://keepachangelog.com/en/1.1.0/),
and the project adheres to [Semantic Versioning](https://semver.org/spec/v2.0.0.html).

Builds carry a timestamp in `versionName` (`1.5.0#yyyyMMdd-HHmmss`); every
compile produces a new `versionCode`, so two installs are never ambiguous.

## [Unreleased]

### Added

- `gradle/libs.versions.toml` version catalog; all plugin and dependency
  coordinates now live in one file.
- GitHub Actions CI: wrapper validation, JVM invariant tests, lint gate,
  debug assemble, APK artifact.
- English `README.md` with a Chinese counterpart (`README.zh-CN.md`).
- `docs/` with architecture notes, experiment report, production review,
  test record, and the field manual.

### Changed

- Benchmark fault-mode labels are localised in the app instead of leaking the
  Chinese names stored in `assets/fiducial.json` into the English UI.
- Release candidate rebuilt after the label fix:
  `1.5.0#20261203-081926` / `versionCode 92189966` / 2.38 MB / SHA-256
  `3D51E5732962E4677392EC5EA40CB39E22E5C7FD4D82AD016088E28FEE099FC7`;
  `:core:test`, `:app:lintDebug`, and `:app:assembleRelease` re-run green.

### Removed

- Dead `ScenarioData.title` field (never read, hard-coded Chinese).
- Unused single-layer `drawable/ic_launcher.xml`.

## [1.5.0] — 2026-12-02

### Added

- Offline benchmark assets (`assets/benchmark.json`, `assets/fiducial.json`)
  powering the in-app comparison charts.
- Step-length calibration (5 / 10 / 20 m) persisted per device.
- Free-path 3D track view with speed colouring and adaptive grid.
- Bilingual UI (Chinese / English) switchable at runtime, preference stored.
- 45 s auto-stop when the app goes to background during CSV export.
- Core invariant test suite (7 tests) covering PDR cadence, ESKF stationary
  drift, heading wrap, position-observation shrinkage, and marker projection.
- Adaptive launcher icon with a monochrome (themed) layer, plus `values-zh`
  and `values-en` app names.
- `data_extraction_rules.xml`: cloud backup and device transfer disabled for
  every app domain.

### Changed

- CSV export now snapshots the track on the main thread before writing on IO,
  removing a data race with the sampling thread.
- `LiveEngine.start()` is idempotent; a stale ARCore session is detached on
  entry instead of being registered twice.
- ARCore `fail()` releases the session and EGL surface; `lostRatio` resets
  after each 25-frame window; a late `"off"` state maps to `VIO OFF` rather
  than a vision error.
- GNSS Doppler speed is only trusted when accuracy ≤ 25 m and speed ≤ 3 m/s.
- Zero-step and very short sessions are persisted to recent captures.
- 3D drawing decimates to 1800 points before projection.

### Fixed

- Calibration interrupted by "stop capture" no longer leaves the engine stuck
  in "calibrating"; it resets the target and reports `CALIB_FAILED`.
- Cold-start white flash removed via a dark window theme.
- CSV share uses `ClipData.newRawUri` and a timestamped filename.
- Crash log reader moved off the main thread; installation is idempotent.
- Lint: 3 errors → 0 (location permission annotations, implied camera feature,
  Android 12+ backup rules).

### Verified

- Release `1.5.0#20261202-202103` / `versionCode 92146863`, 2.38 MB,
  APK Signature Scheme v3, SHA-256
  `996AAC3FE4789DBEDFF3507A95DE1379FB8D70D425A03DDCFBC3ECDC6A74E7D9`.
- Emulator API 34: full capture → export → background → auto-stop chain.
- Emulator API 28 (minimum supported): install, launch, adaptive icon,
  capture, `FileProvider` export.

### Known limits

- Track points are appended from the sensor callback on the main thread; under
  heavy recomposition the point spacing thins out (first/last point preserved).
- ARCore tracking quality, real-device stride bias (±10–15 % uncalibrated),
  and 30 min thermal behaviour are only verifiable on a physical Pixel.
- No foreground service: background capture is not supported by design.
