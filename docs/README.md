# Documentation

| Document | Language | What it answers |
| --- | --- | --- |
| [architecture.md](architecture.md) | EN | module layout, frames/units, estimator pipeline, lifecycle rules, testing strategy |
| [experiment-report.html](experiment-report.html) | ZH | full Monte-Carlo results: 7 sensor combinations × 2 trajectories, assumptions and boundaries |
| [review-report-v1.5.0.md](review-report-v1.5.0.md) | ZH | three rounds of production review: defects by severity, fixes, release spec, residual risks |
| [test-record-v1.5.0.md](test-record-v1.5.0.md) | ZH | what was executed, on which build, with which evidence, and what remains device-only |
| [field-manual.zh-CN.md](field-manual.zh-CN.md) | ZH | operating procedure: calibration, capture, reading results, fault table, acceptance checklist |

## A note on evidence

The review and test documents cite local paths such as `logs/`, `shots/`, and
`bench-out/`. Those are **run artifacts and are not committed** (see
`.gitignore`); they exist on the machine that produced the build. The
committed repository contains the code, the reproducible benchmark, the
screenshots used in the README, and the documents themselves.

To regenerate the evidence:

```bash
./gradlew :bench:run --args="20 bench-out/benchmark.json"   # statistics
./gradlew :bench:run --args="fid 8 bench-out/fiducial.json" # marker study
./gradlew :core:test                                        # invariants
./gradlew :app:lintDebug                                    # static gate
```

Screenshots in `images/` were captured from release
`1.5.0#20261202-202103` on a 1080×2400 emulator; `images/legacy/` are the
frames cited by the experiment report (earlier build, older tab layout).
