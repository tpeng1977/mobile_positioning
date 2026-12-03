# Security Policy

## Supported versions

| Version | Supported |
| --- | --- |
| 1.5.x | ✅ |
| < 1.5 | ❌ |

Only release builds signed with the project key are supported. Debug builds
are development artifacts and are not distributed.

## Reporting a vulnerability

Please **do not** open a public issue for security problems. Report privately
through GitHub's "Report a vulnerability" (Security → Advisories) or by
contacting the maintainers of this repository directly. Include:

- affected version (`versionName` from the in-app version card),
- device model and Android version,
- steps to reproduce, and the impact you believe it has.

We aim to acknowledge within 5 working days and to ship a fix or mitigation
within 30 days for confirmed issues.

## Scope

In scope:

- the Android app (`:app`), including the `FileProvider` export path,
  permission handling, and crash-log writing;
- the pure-Kotlin estimator and benchmark (`:core`, `:bench`) where a defect
  can corrupt a measurement or a stored trace.

Out of scope:

- accuracy claims caused by physical setup (wrong stride calibration, phone
  held loosely, GNSS indoors) — these are documented limits, not vulnerabilities;
- ARCore, Google Play services, and Android platform bugs (report upstream);
- attacks requiring a rooted device or physical extraction of app-private data.

## Handling of signing material

The release key (`keystore/*.jks`, `keystore/keystore.properties`) is **never**
committed and is excluded by `.gitignore`. If the key is lost, no further
upgrade with the same signature can be produced; if it leaks, every published
APK must be considered compromised. Treat the keystore as the single most
sensitive artifact of this project.

## Data the app handles

The app collects no telemetry and performs no network requests. Sensor data,
capture history, and exported CSVs stay on the device (or wherever the user
sends them). Android cloud backup and device-to-device transfer are disabled
for all app domains via `res/xml/data_extraction_rules.xml`.
