# Architecture

TRIDENT is three artifacts in one repository:

| Artifact | Module | Runs on | Purpose |
| --- | --- | --- | --- |
| Estimator library | `:core` | JVM (desktop, Android) | math, sensor models, simulation, ESKF, PDR, pose graph |
| Benchmark | `:bench` | desktop JVM | Monte-Carlo evaluation of 7 sensor combinations × 2 trajectories |
| Measurement app | `:app` | Android 9+ (Pixel 3+) | field capture, 3D track, markers view, CSV export |

The dependency direction is strictly one-way: `:app` → `:core`, `:bench` → `:core`.
`:core` has no Android imports, which is what makes the estimator testable on a
plain JVM in milliseconds.

---

## 1. Frames, units, conventions

Everything below refers to a **local tangent frame**: `x` east, `y` north,
`z` up, origin at the first sample of a capture. There is no global geodetic
frame in the estimator — GNSS enters only as origin, Doppler speed, and
altitude fallback.

| Quantity | Unit | Note |
| --- | --- | --- |
| position | m | local tangent, `z` from barometer when available |
| velocity | m/s | body-frame acceleration is rotated to the tangent frame |
| attitude | quaternion | `q` maps body → tangent; error is right-multiplied: `q ← q ⊗ exp(δθ)` |
| gyro bias | rad/s | estimated, 3 states |
| accel bias | m/s² | estimated, 3 states |
| heading | rad | wrapped with `a − 2π·rint(a/2π)`, never a `while` loop |

The right-multiplication convention is not cosmetic: the `A[v,θ] = −[a_w]× R`
term has the opposite sign under left multiplication. Flipping it makes the
IMU+GNSS combination diverge in heading, which is easy to miss on a short walk.

## 2. Estimator (`:core`)

### 2.1 State

15-dimensional error-state Kalman filter (`est/InsEkf.kt`):

```
δp(0..2)  δv(3..5)  δθ(6..8)  δbg(9..11)  δba(12..14)
```

Propagation uses the second-order form `F = I + A·dt + ½A²dt²` with preallocated
buffers, so a 100 Hz update allocates nothing. Covariance is capped per state
(`CAP`) to keep a numerically poisoned filter recoverable instead of locked.

### 2.2 Observations

| Source | Observation | Frequency | Guards |
| --- | --- | --- | --- |
| PDR | speed vector along heading, anisotropic noise | per step | cadence gate, 0.42 s refraction window |
| ZUPT | zero velocity | when still | variance inflation only on roll/pitch |
| Gravity | roll/pitch | continuous | yaw lies in the null space — never inflated |
| Vision (ARCore) | horizontal displacement as speed, yaw increment as relative heading | ~10 Hz | lost-tracking ratio, relocalisation jump rejection |
| GNSS | origin, Doppler speed, altitude | 1 Hz | accuracy ≤ 25 m and speed ≤ 3 m/s |
| Markers | position along a known chain | per detection | Mahalanobis gate, `max(0.6 m, 3σ)` |

GNSS absolute position is deliberately **never** fused: a 3–5 m absolute error
would dominate a 1.5–10 m displacement measurement.

### 2.3 Robustness layer

- Mahalanobis gate with variance inflation on rejection (recoverable, not deadlocked).
- Single-update clamp: heading correction ≤ 3° per step.
- Correlation sanitising of the covariance after each update.
- `solveSpd` (Gaussian–Jordan with partial pivoting) instead of `Mat.inverse()`
  for the Kalman gain; an explicit inverse on a near-singular `S` produces NaNs
  that propagate silently.

### 2.4 Back end

`est/PoseGraph.kt` — 2D pose graph `(x, y, θ)` with Levenberg–Marquardt and a
last→first loop edge. The LM gradient and step sign are validated by a test
because an inverted sign degrades closure from ~2 m to ~28 m while still
"converging".

## 3. App (`:app`)

```
MainActivity
 ├── LiveEngine            capture session, sensor registration, ESKF owner
 │    ├── ArCoreSource     ARCore session → displacement + yaw increment
 │    └── PdrEngine        step detection, stride, cadence
 ├── ui/LiveOverview       capture bar, this-run card, live state, recent runs
 ├── ui/LivePath3D         free-path 3D track (decimated to 1800 points)
 ├── ui/Markers            marker scheme, fault-injection charts
 ├── ui/Screens2           engine explanation, calibration, device support
 └── data/{Prefs,CrashLog,BenchRepository,FidRepository,DeviceSupport}
```

Lifecycle rules that matter:

- `LiveEngine.start()` is idempotent; it detaches a leftover ARCore session
  before registering listeners.
- Capture stops on `ON_STOP` and persists the run. If the app is in the share
  sheet (CSV export), a **45 s** timer takes over instead, so a user who goes
  home from the chooser still gets a saved run rather than a killed process.
- No foreground service: background capture is out of scope by design.
- The UI reads a `LiveState` snapshot at ~10 Hz; nothing in the render path
  touches sensor objects directly.

### Versioning

`versionCode = (now − 2024-01-01) / 1000` — monotonic, one per second.
`versionName = 1.5.0#yyyyMMdd-HHmmss`. `BuildConfig.BUILD_TIME` is shown in the
in-app version card, so a screenshot always identifies its binary.

### Size and performance budget

| Item | Budget | Current |
| --- | --- | --- |
| release APK | ≤ 3 MB | 2.38 MB |
| track points | 12 000 | decimated in place beyond that |
| draw calls per frame | 1 canvas pass | 1800 projected points max |
| per-sample allocation | 0 | preallocated ESKF buffers |

## 4. Simulation and benchmark (`:bench`)

`core/sim` generates ground truth (out-and-back 100 m, block loop 100 m,
2 km tunnel), injects IMU noise/bias/scale/misalignment, GNSS multipath, and
marker faults (misread, damage, dirt, dual paint, survey bias).

`Main.kt` runs 7 sensor combinations × 2 trajectories × N seeds, writes
`bench-out/benchmark.json` plus `fiducial.json`, and prints percentile tables.
`tools/shrink_bench.py` decimates the JSON into the app asset (1.4 MB → 120 KB)
without changing the statistics.

The benchmark is a *simulation*. Its numbers are an upper bound for real
devices; `docs/experiment-report.html` states which assumptions are optimistic.

## 5. Testing strategy

| Layer | Tool | What it protects |
| --- | --- | --- |
| invariants | `:core:test` (JVM, 7 tests) | cadence, drift-free statics, heading wrap, variance shrinkage, marker projection |
| static | `:app:lintDebug` | permissions, manifest consistency, unused resources (gate: 0 errors) |
| build | CI `assembleDebug` | Kotlin/Compose/AGP compatibility |
| device | manual protocol | ARCore tracking, real stride bias, thermal behaviour |

Anything that cannot be verified on an emulator is labelled "code-level only"
in `docs/review-report-v1.5.0.md`; it is never presented as measured.

## 6. Extension points

- **New sensor source** — implement the `VioSource`-style interface next to
  `ArCoreSource`, emit displacement + yaw increment, register in `LiveEngine`.
- **New observation** — add a `TYPE` constant, a `H` row, and an invariant test
  in `CoreInvariantsTest` before wiring it into `FusionRunner`.
- **New trajectory** — add to `sim/Trajectory.kt`; the benchmark picks it up by
  scenario key, and the app needs a corresponding asset entry only if it should
  appear in the comparison table.
