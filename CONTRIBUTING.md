# Contributing to TRIDENT

Thanks for considering a contribution. This project is a measurement tool:
a wrong number that looks plausible is worse than a crash. The rules below
exist to keep that property intact.

## Ground rules

1. **Never trade correctness for a nicer demo.** No simulated data may be
   presented as a real-device result. If it was not measured, say so.
2. **Quantities stay honest.** Any change that alters an error figure must
   come with a before/after number produced by `:bench:run` or `:core:test`,
   not by eyeballing the UI.
3. **Bilingual UI is mandatory.** Every user-facing string goes through
   `tr("中文", "English")`. A screenshot in EN mode must contain no CJK.
4. **No secrets, ever.** Signing keys live in `keystore/` and are ignored by
   git. Do not paste passwords into code, commit messages, or issues.

## Development setup

Prerequisites: JDK 17, Android SDK with platform 34 and build-tools 34.0.0.

```bash
git clone <repo-url> trident && cd trident
echo "sdk.dir=$ANDROID_SDK_ROOT" > local.properties   # once per machine
./gradlew :core:test          # pure-JVM tests, no device needed
./gradlew :app:assembleDebug  # build the APK
./gradlew :app:lintDebug      # must stay at 0 errors
```

Install on a device: `adb install -r app/build/outputs/apk/debug/app-debug.apk`.

## Module boundaries

| Module | Allowed to depend on | Must not contain |
| --- | --- | --- |
| `:core` | JDK only | `android.*`, Compose, logging |
| `:bench` | `:core`, JDK | Android APIs |
| `:app` | `:core`, AndroidX, ARCore | duplicated estimator math |

If you need a new estimator feature, implement it in `:core` and test it in
`core/src/test`. The app is a view over `:core`, not a second implementation.

## Code style

- Kotlin official style, 4-space indent, trailing commas allowed.
- Public APIs in `:core` carry KDoc: units, frame conventions, and the
  observable failure mode.
- Prefer `Double` in the estimator, `Float` only at the render boundary.
- No wildcard imports; no new dependency without a note in the PR.

## Tests

- `:core:test` must pass. Add an invariant test for any new estimator rule
  (a rule without a test is a comment).
- UI changes: attach one screenshot per affected tab, in both languages.
- Device-dependent behaviour (ARCore, real IMU) must be listed as
  "verified on device" or "code-level only" in the PR description.

## Commit messages

Conventional Commits, imperative mood, scope = module:

```
fix(core): clamp yaw innovation before the Mahalanobis gate
feat(app): add 45 s auto-stop when leaving during export
docs: state the ARCore frame-rate trade-off
```

## Pull requests

- One logical change per PR; keep refactors away from behaviour changes.
- Fill the PR template, including the "how it was verified" section.
- CI must be green: core tests, lint (0 errors), debug assemble.
- Update `CHANGELOG.md` under `[Unreleased]` for user-visible changes.

## Reporting bugs

Use the issue templates. For measurement errors include: device model, build
stamp, stride calibration value, ground truth (tape distance), and the exported
CSV when possible. "It drifted" is not reproducible; "10 m tape, walked 10 m,
reported 11.2 m, three runs" is.
