# Step 1 — source-level differential audit

App engine blob `98209386be179af3d2783c3d4dd87d652408cde7`; replay blob `a8f7ff30e1b2a550607a911635411a136d708e2d`.

The following synthetic fixture outcomes are derived by inspection of the existing branches; they are NOT executed paired tests. Replay column assumes RGAPP2, meal release enabled, and 180 minute window, except the last row which records the earlier matched run configuration. Other guard flags are excluded. No delivery code changed.

| Fixture | App | Replay | Finding |
|---|---|---|---|
| Ordinary recorded treatment, no meal, available stable CGM | hold | hold | match at state level |
| Treatment and separately recorded meal at identical timestamp | meal | hold | mismatch: replay timestamp exclusion |
| Recorded treatment with unavailable historical glucose | no-hypo-treatment | hold | mismatch: replay uses event label |
| Known treatment, absent current CGM | hold | outside-window | mismatch: replay evaluates only inside gs != null |
| Exact end of 180-minute window | no-hypo-treatment | outside-window | equivalent inactive state, distinct reason labels |
| Known treatment and later ordinary meal, distinct timestamps | meal | meal | match at state level |
| Active guard in previously matched replay run | profile cap 1.0 | profile cap 0.8 | configuration mismatch |

Executed evidence: CI 47883001251 engine tests 23/23; CI 48011057037 emulator VirtualBenchTest and ApexScenarioTest 22/22, driver and build success. Neither establishes paired equivalence. Prior matched replay 47866230961 uses a different cap. Current acceptance: FAIL (known semantic/configuration differences); audit complete at source level, equivalence open. Required independent verification: executed paired traces of actual implementations, input adapter and constraint ordering, missing/stale data, restart and clinical/device safety review. No patient data, no clinical acceptance.
