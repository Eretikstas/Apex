# App CI run 48837223173

- Link: https://github.com/Eretikstas/Apex/actions/runs/48837223173
- Branch `autoisf-atc3-401`, commit `be8491c0`, event `workflow_dispatch`, started 2026-12-11T17:31:34Z
- Result: **FAILURE: driver**

## Job `driver`: failure
- Failed steps: Apex v4 driver (the driver of the app now) and its tests, Compile the driver, Native Sibionics source tests (and the new SourceSensor entry), Ring overview tests (and the preference key list), Build the app, Bench APK (own package info.nightscout.androidaps.bench, installs next to AAPS)

```text
> Task :core:ui:packageAndroidMainResources FAILED
* What went wrong:
BUILD FAILED in 4m 16s
BUILD FAILED in 7s
BUILD FAILED in 13s
> Task :plugins:sync:packageAndroidMainResources FAILED
BUILD FAILED in 19s
BUILD FAILED in 6s
BUILD FAILED in 10s
```

## Job `emulator`: skipped

## Artifacts (download from the run page)
- `autoisf-atc3-test-reports` (14 KB)
