# App CI run 48834860727

- Link: https://github.com/Eretikstas/Apex/actions/runs/48834860727
- Branch `autoisf-atc3-401`, commit `0fc9aeec`, event `workflow_dispatch`, started 2026-12-11T17:18:59Z
- Result: **FAILURE: driver**

## Job `driver`: failure
- Failed steps: Apex v4 driver (the driver of the app now) and its tests, Compile the driver, Core change tests (temporary basal safeguard), Native Sibionics source tests (and the new SourceSensor entry), Ring overview tests (and the preference key list), Build the app, Bench APK (own package info.nightscout.androidaps.bench, installs next to AAPS)

```text
e: file:///home/runner/work/Apex/Apex/pump/atc3/build.gradle.kts:27:45: Unresolved reference 'tooling' on receiver of type 'LibrariesForLibs.AndroidxComposeUiLibraryAccessors'.
e: file:///home/runner/work/Apex/Apex/pump/atc3/build.gradle.kts:28:50: Unresolved reference 'tooling' on receiver of type 'LibrariesForLibs.AndroidxComposeUiLibraryAccessors'.
* What went wrong:
BUILD FAILED in 2m 28s
BUILD FAILED in 4s
BUILD FAILED in 3s
```

## Job `emulator`: skipped

## Artifacts (download from the run page)
- `autoisf-atc3-test-reports` (5 KB)
