## What changed

<!-- One paragraph: the behaviour before and after. -->

## Why

<!-- Link the issue, or state the field problem. -->

## How it was verified

- [ ] `./gradlew :core:test`
- [ ] `./gradlew :app:lintDebug` (0 errors)
- [ ] `./gradlew :app:assembleDebug`
- [ ] Device check (model / Android version): ______________________
- [ ] If a number changed: before → after, with the command that produced it

## Impact on measurements

<!-- Does any reported quantity (path, offset, Δz, band, error) move? If yes, say by how much and why. -->

## Checklist

- [ ] UI strings go through `tr(...)` in both languages
- [ ] No secrets, keystore files, APKs, or local paths added
- [ ] `CHANGELOG.md` updated under `[Unreleased]`
- [ ] Docs updated if behaviour or limits changed
- [ ] New estimator rule has an invariant test
