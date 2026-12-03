# Changelog

All notable changes to this project are documented here.
The format follows [Keep a Changelog](https://keepachangelog.com/en/1.1.0/),
and the project adheres to [Semantic Versioning](https://semver.org/spec/v2.0.0.html).

Builds carry a timestamp in `versionName` (`1.5.x#yyyyMMdd-HHmmss`); every
compile produces a new `versionCode`, so two installs are never ambiguous.

## [1.6.0] — 2026-12-03

Make the app install and work on ordinary Android phones sold in mainland China,
where Google Play services — and therefore ARCore — are simply absent.

### Changed

- **ARCore is no longer a requirement.** `android.hardware.camera.ar`,
  `android.hardware.camera(.any)` and `android.hardware.location(.gps)` are
  declared `required="false"`; the accelerometer is the only mandatory sensor.
  Installers and stores no longer filter the app out on phones without Play
  services. `aapt dump badging` on the release APK now lists
  `uses-feature-not-required: android.hardware.camera.ar`.
- **Support is graded instead of binary.** `SUPPORTED / AR_READY / IMU_ONLY /
  LIMITED / DEVELOPMENT`: calibrated Pixel, non-Pixel with ARCore, two-source
  phone without ARCore, no-gyroscope (distance only), emulator. The rule lives in
  `:core` as a pure function (`SupportPolicy.level`) and the device card reports
  the grade plus the sensors actually present (`ACC · GYRO · BARO · MAG`).
- **Wording stopped treating a missing AR service as a defect.** "Not capable" /
  "不可用（Pixel 3+ 应标配）" became "none (no Play services; measurement
  unaffected)", and the paragraph explains the two-source error band instead of
  telling the user their phone is out of scope.
- **Camera permission is no longer requested up front.** Location is the only
  core permission; the camera is asked for by the vision channel, i.e. only when
  ARCore actually exists and the user turns vision on.
- **Vision defaults off when ARCore is unavailable**, and the V chip is disabled
  and reads `no AR` — no dead switch, no pointless permission prompt.
- `<queries>` for `com.google.ar.core` and `com.google.android.gms` so the
  availability check is not silently "unknown" on Android 11+.

### Fixed

- Before the first capture the app showed "Location not granted" and an
  all-✗ channel line even with the permission granted: the published snapshot
  was never primed. `LiveEngine.prime()` now computes the idle state once the UI
  is wired.

### Verified (emulator, API 34, no `com.google.ar.core` installed)

- Out-and-back with vision off: 41 points / 18.7 m / 43 s / closure 0.86 m /
  `imu_hz 50.0` / `# gap … reason turn`; CSV exported through the share sheet.
- `adb shell dumpsys package` after the run: `CAMERA: granted=false` — the app
  never asked. Start/stop/export all work with no AR service present.
- `:core:test` 20 cases green, including 6 new `SupportPolicy` cases
  (notably: a no-GMS phone is `IMU_ONLY`, not "unsupported").

### Not verified

- No physical China-market phone was available in this environment; the
  two-source numbers above come from injected gait on an emulator, so the
  magnitudes are plumbing evidence, not accuracy evidence.
- Real `SENSOR_DELAY_GAME` rates on budget ROMs (20–30 Hz expected) and
  long-walk heading drift without a magnetometer still need a real device.

## [1.5.2] — 2026-12-03

Follow-up to the 1.5.1 sampling fix: name the gaps instead of hiding them, and
give downstream tools a grid they can align to without losing measurements.

### Added

- **Gap ledger.** A stretch with no track point for more than 3 s is recorded as
  `# gap <t0> <t1> span_s .. dist_m .. reason turn|pause|idle`. Turning in place
  produces no step event, so the silence is correct — the file now says so
  instead of leaving the reader to guess. The reason comes from the filter's own
  yaw delta (not the gyro Z component): a phone held upright turns about its Y
  axis, so taking Z would label an in-place turn as "standing".
- **Optional 10 Hz export.** `Export` now asks once: raw points, or a 10 Hz grid
  with an extra `interp` column. The resampler walks the samples and fills
  between them, so **every measured point survives byte-identically**
  (`interp = 0`, 43 of 43 in the test run); it refuses to bridge a gap wider
  than 3 s rather than drawing a straight line through a turn. Pure arithmetic
  in `:core` (`TrackResample`), covered by 7 JVM tests.
- `docs/export-format.md`: the CSV contract, both modes, how to recover the raw
  trace from the resampled file.

### Changed

- CSV headers gain explicit `# columns` lines; existing rows and field order are
  untouched, so parsers that skip `#` keep working. Gaps are additive too.

### Verified (emulator, API 34, injected gait)

- Same out-and-back: 42 steps / 19.64 m / 43 points / 43 measured rows in the
  10 Hz file / `# gap 19.56 27.24 span_s 7.68 dist_m 0.47 reason turn`.
- The 10 Hz file is 350 rows, 307 of them interpolated; the 7.68 s turn gap is
  left open with real samples on both sides.
- Gate: `:core:test` (now 12 tests incl. 7 for the resampler) + `:app:lintDebug`
  + `:app:assembleRelease` green. APK `1.5.2#20261203-102603` /
  `versionCode 92197563` / 2.38 MB / SHA-256
  `0F1E1D9D3994BDEC8C09BF6791D03DB3F4AFBA256E357050BD27D0AC50565194`.

## [1.5.1] — 2026-12-03

Field report: "walk 10 m forward, come back to the start — the trace does not
come out, and the sample interval looks too coarse." Two independent causes.

### Fixed

- **Sensor callbacks ran on the main thread.** `LiveEngine` registered its
  listeners with no handler, so every IMU sample queued behind Compose
  recomposition and the 3D canvas. `adb logcat` during a capture showed
  `Skipped 44/55/57/91 frames` and `Davey! duration=740–1622ms`: one frame per
  0.7–1.6 s. Sensors, GNSS, GNSS status and VIO deltas now run on a dedicated
  `HandlerThread("trident-engine")`; UI reads an immutable, coalesced snapshot,
  so a late frame is overwritten instead of queued.
- **Track points were tied to the UI publish tick.** A point was appended only
  inside `emit()`, which is gated at 10 Hz of *sensor* time — and sensor
  batches, plus the stalled main thread, turned 50 Hz input into a 1–3 Hz
  publish rate. Points now land in the step handler right after `pdrX/pdrY`
  advance, using the event timestamp; `emit()` keeps a 0.5 s / 0.05 m fallback
  for slow walking only.
- **`lastEmit` was not reset between captures.** The second and later captures
  of a session inherited the previous run's publish clock, so `t - lastEmit >=
  0.1` stayed false for the first tens of seconds: the HUD looked frozen and
  `emit_hz` read 0.8 even though points were fine. Reset in `startOnEngine()`.

### Changed

- Live 3D track colours by **time** (teal → amber) instead of speed, with a
  `Colour: time / speed` button; nine V-shaped arrows show travel direction.
  An out-and-back path is now two distinguishable legs instead of one
  overlapping line.
- CSV header gained `emit_hz` (publish rate) next to `imu_hz` (input rate) —
  the ratio is the fastest way to tell "sensor starved" from "publish starved".

### Verified (emulator, API 34, injected gait)

- 21 steps out, 3.14 s in-place turn, 21 steps back: **42 steps / 19.64 m /
  43 points / 0:46**, `imu_hz 50.0`, `emit_hz 10.1`, point spacing 0.80–0.96 s
  (one per step), return-leg endpoint offset 1.47 m.
- Before the fix the same input gave 25 points at 1.0–2.0 s spacing, with 1.4 m
  jumps (3 steps merged into one point).
- Gate: `:core:test` + `:app:lintDebug` + `:app:assembleRelease` green.
  APK `1.5.1#20261203-093045` / `versionCode 92194245` / 2.38 MB / SHA-256
  `60A1DE4C18ADAA942FD109933BB323427A56EF74918A6A937C27E2DF42D1FBF8`.
- Not verified on hardware: ARCore tracking quality, real 50 Hz delivery, and
  whether a physical Pixel shows the same frame stalls. See
  `docs/test-record-v1.5.1.md`.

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
