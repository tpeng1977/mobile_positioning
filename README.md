# TRIDENT

**How large is the error when you walk 100 m and come back — with only an IMU,
only GNSS, only vision, or all three fused?**

TRIDENT answers that question with one estimator and seven sensor combinations.
It is three things in one repository: a pure-Kotlin fusion library, a
Monte-Carlo benchmark, and an Android app that performs the same measurement in
the field with a phone held in your hand.

![platform](https://img.shields.io/badge/platform-Android%209%2B-3DDC84)
![kotlin](https://img.shields.io/badge/Kotlin-1.9-7F52FF)
![license](https://img.shields.io/badge/license-Apache--2.0-blue)
![apk](https://img.shields.io/badge/release%20APK-2.38%20MB-informational)
[![CI](https://github.com/tpeng1977/mobile_positioning/actions/workflows/ci.yml/badge.svg)](https://github.com/tpeng1977/mobile_positioning/actions/workflows/ci.yml)

[中文说明](README.zh-CN.md) · [Architecture](docs/architecture.md) ·
[Experiment report](docs/experiment-report.html) ·
[Field manual](docs/field-manual.zh-CN.md)

---

## The result in 30 seconds

Median loop-closure error over 20 randomised trials, same 15-state ESKF and the
same pose-graph back end for every column — only the available observations
change:

| Scenario | IMU only | GNSS only | Vision only | All three |
| --- | --- | --- | --- | --- |
| Block loop, 100 m perimeter | 1.11 m | 3.36 m | 0.64 m | **0.63 m** |
| Out-and-back, 100 m each way (203.5 m travelled) | 10.07 m | 2.81 m | 1.42 m | **1.43 m** |

The same IMU differs by 9× between the two paths. Loop closure is invariant to
a constant heading offset; an out-and-back doubles it into `2θ·D` at the
turnaround. "How big is the error" is therefore not a number — it is a number
*for a path*.

## Screenshots

| Overview | Live 3D track |
| --- | --- |
| ![overview](docs/images/overview.png) | ![3D track](docs/images/live-3d.png) |
| **Markers (fiducial chain)** | **Engine / calibration** |
| ![markers](docs/images/markers.png) | ![engine](docs/images/engine.png) |

Captured from release `1.5.0#20261203-081926`. English and Chinese are
switchable at runtime; every string goes through one `tr(zh, en)` helper.

## What is in the box

```
.
├── core/     pure Kotlin/JVM — math, sensor models, simulation, ESKF, PDR, pose graph
├── bench/    Monte-Carlo benchmark, writes JSON + percentile tables
├── app/      Android app (Compose): field capture, 3D track, markers, calibration
├── docs/     architecture, experiment report, reviews, test record, field manual
└── tools/    benchmark asset shrinker
```

`core` has no Android dependency, so the estimator is tested on a plain JVM in
milliseconds. `app` is a view over `core`, not a second implementation.

### Estimator highlights

- 15-state error-state Kalman filter (`δp, δv, δθ, δbg, δba`) with the
  `q ← q ⊗ exp(δθ)` convention and second-order covariance propagation.
- PDR with cadence-gated step detection, Weinberg stride, and **anisotropic**
  velocity noise (trusted along heading, relaxed across it) to avoid
  self-referencing the heading.
- ZUPT and gravity constrain roll/pitch only; the gravity null space is heading,
  so rejection inflates variance on roll/pitch and never on yaw.
- Robust layer: Mahalanobis gate with adaptive inflation, 3°/step heading clamp,
  covariance correlation sanitising.
- Pose graph `(x, y, θ)` with Levenberg–Marquardt and a loop edge.
- Numerical care: `solveSpd` instead of `Mat.inverse()`, `a − 2π·rint(a/2π)`
  for angles, per-state covariance caps.

### App highlights

- Free-path capture: the start point is the origin, any path shape works
  (out-and-back, loops, stairs).
- 3D track with time-gradient colouring (switchable to speed), direction
  arrows, adaptive grid, and height exaggeration. A point lands on every step,
  so an out-and-back path stays readable instead of collapsing into one line.
- Step-length calibration (5 / 10 / 20 m) persisted per device.
- CSV export through `FileProvider` + `ClipData` (no `file://` URIs). Two shapes:
  raw points (one per step, the measurement) or a 10 Hz grid with an `interp`
  column flagging every computed row; gaps over 3 s are listed as `# gap` lines
  with a `turn` / `pause` / `idle` reason instead of being quietly filled.
- Capture auto-stops when the app leaves the foreground; a 45 s fallback also
  covers "shared a CSV, then pressed Home".
- Bilingual UI, adaptive launcher icon with a monochrome layer, no telemetry,
  no network access, cloud backup disabled.

## Build and run

Prerequisites: JDK 17, Android SDK platform 34 + build-tools 34.0.0.

```bash
echo "sdk.dir=$ANDROID_SDK_ROOT" > local.properties   # once per machine

./gradlew :core:test          # 7 estimator invariants, no device needed
./gradlew :app:assembleDebug  # app/build/outputs/apk/debug/app-debug.apk
./gradlew :app:lintDebug      # gate: 0 errors
./gradlew :bench:run --args="20 bench-out/benchmark.json"
```

Install and launch:

```bash
adb install -r app/build/outputs/apk/debug/app-debug.apk
adb shell am start -n dev.trident.app/.MainActivity
```

### Release builds

The release config reads `keystore/keystore.properties` when present and is
skipped otherwise, so a fresh clone builds without any secret. See
[keystore/README.md](keystore/README.md) for the key setup.

```bash
./gradlew :app:assembleRelease
apksigner verify --print-certs app/build/outputs/apk/release/app-release.apk
```

Release `1.5.0#20261203-081926`: `versionCode 92189966`, 2.38 MB, APK Signature
Scheme v3, SHA-256
`3D51E5732962E4677392EC5EA40CB39E22E5C7FD4D82AD016088E28FEE099FC7`.
APKs are attached to GitHub Releases rather than committed.

## Supported devices

Google Pixel 3 and newer (Android 9 / API 28+). This is a capability statement,
not a preference: every Pixel since the 3 is ARCore-certified and carries a
barometer, and dual-frequency GNSS starts at the Pixel 4. The stride model and
error band were calibrated on this line only — other phones install and run, but
the magnitudes must be re-verified.

The app shows a "device and support" card; unsupported models get an explicit
warning above the capture bar. `minSdk` 28 was verified on an API 28 emulator
(install, icon, capture, export).

## Honest limits

- Benchmark numbers come from **simulation** (consumer MEMS, open-sky GNSS,
  texture-rich VIO). Urban canyons and low-texture scenes will be worse; treat
  them as an optimistic bound.
- Uncalibrated stride has a ±10–15 % systematic error over 1.5–10 m. Calibrate
  on a tape first.
- ARCore runs at 33 Hz on purpose (power); fast turns and weak texture still
  need a physical Pixel to judge.
- Track points are appended on the engine thread as steps are detected, not on
  the UI publish tick, so a slow frame cannot thin the trace. Sampling is
  event-timed: one point per step (≥ 0.35 m), plus one every 0.5 s while moving
  slowly. Going out and coming back therefore yields ~2× the steps in points,
  and intervals stay at one step (~0.7–0.9 s), not one UI frame.
- No foreground service: background capture is not supported. Leaving the app
  stops the run and saves it.
- `android.hardware.camera.ar required=true` blocks Play distribution to
  non-ARCore devices; sideloading is unaffected.

## Documentation

- [docs/architecture.md](docs/architecture.md) — frames, state, pipeline, lifecycle
- [docs/experiment-report.html](docs/experiment-report.html) — full results (ZH)
- [docs/review-report-v1.5.0.md](docs/review-report-v1.5.0.md) — production review (ZH)
- [docs/test-record-v1.5.0.md](docs/test-record-v1.5.0.md) — what was executed (ZH)
- [docs/test-record-v1.5.1.md](docs/test-record-v1.5.1.md) — out-and-back trace bug: cause, fix, numbers (ZH)
- [docs/export-format.md](docs/export-format.md) — the CSV contract: raw vs 10 Hz, gap reasons (ZH)
- [docs/field-manual.zh-CN.md](docs/field-manual.zh-CN.md) — operating procedure (ZH)
- [CHANGELOG.md](CHANGELOG.md) · [CONTRIBUTING.md](CONTRIBUTING.md) · [SECURITY.md](SECURITY.md)

## License

Apache License 2.0 — see [LICENSE](LICENSE). ARCore is a Google SDK and is used
under its own terms.
