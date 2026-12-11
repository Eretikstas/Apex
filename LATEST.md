# App CI run 48835768092

- Link: https://github.com/Eretikstas/Apex/actions/runs/48835768092
- Branch `autoisf-atc3-401`, commit `f02f0bb3`, event `workflow_dispatch`, started 2026-12-11T17:23:48Z
- Result: **FAILURE: driver**

## Job `driver`: failure
- Failed steps: Apex v4 driver (the driver of the app now) and its tests, Compile the driver, Native Sibionics source tests (and the new SourceSensor entry), Ring overview tests (and the preference key list), Build the app, Bench APK (own package info.nightscout.androidaps.bench, installs next to AAPS)

```text
> Task :core:interfaces:packageAndroidMainResources FAILED
> Task :core:keys:packageAndroidMainResources FAILED
> Task :implementation:packageAndroidMainResources FAILED
> Task :core:ui:packageAndroidMainResources FAILED
> Task :plugins:aps:packageAndroidMainResources FAILED
* What went wrong:
BUILD FAILED in 4m 6s
BUILD FAILED in 6s
BUILD FAILED in 15s
> Task :plugins:sync:packageAndroidMainResources FAILED
> Task :ui:packageAndroidMainResources FAILED
BUILD FAILED in 10s
BUILD FAILED in 20s
```

## Job `emulator`: skipped

## Artifacts (download from the run page)
- `autoisf-atc3-test-reports` (14 KB)
