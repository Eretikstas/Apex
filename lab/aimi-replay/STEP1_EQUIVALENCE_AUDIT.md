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

## Executed isolated Kotlin differential fixtures (2026-12-10)

Actual local execution with kotlinc and java, exit code 0. App engine state function and constants copied unchanged from the pinned source blob (comments omitted); replay RGAPP2 branch copied into a standalone harness with synthetic event labels, a stub glucose status, explicit absent-status case, and no other guard flags. This is not a full app/replay execution and does not exercise history adapters, pump delivery or constraint ordering. The fixture assertions check predicted outcomes, not safety or equivalence.

| Fixture | App | Replay | Normalized state/reason |
|---|---|---|---|
| ordinary | hold | hold | MATCH |
| same_timestamp_meal | meal | hold | MISMATCH |
| missing_treatment_history | no-hypo-treatment | hold | MISMATCH |
| missing_current_CGM | hold | outside-window | MISMATCH |
| exact_expiry | no-hypo-treatment | outside-window | MATCH |
| later_meal | meal | meal | MATCH |
| no_treatment | no-hypo-treatment | outside-window | MATCH |
| repeated_treatment | hold | hold | MATCH |
| meal_precedence | meal | meal | MATCH |
| small_food_low_glucose | hold | meal | MISMATCH |
| rise | rise | rise | MATCH |
| high | high | high | MATCH |

Assertions: 12/12 as predicted; normalized state/reason matches 8/12; mismatches 4/12. For matching purposes the two inactive no-treatment/outside-window reason labels were normalized; raw labels remain above. Missing treatment history uses a synthetic recorded treatment with absent historical app glucose and present synthetic raw replay reading. The simultaneous meal and small food fixtures preserve distinct event labels for replay. These are selected diagnostic cases, not a population estimate. Separate prior-run configuration comparison: app cap 1.0, replay cap 0.8 (mismatch, not included in 12 fixtures). No production algorithm modifications or dosing recommendations. Equivalence acceptance remains FAIL; executed isolated state comparison is now complete. Full integration and independent safety review remain open.

## Independently reproduced isolated test (2026-12-10)

Local container execution: kotlinc compiled Audit.kt to a standalone JAR; java executed all twelve fixtures, all assertions passed. The output reproduced the table above: 8 normalized matches and 4 mismatches. The earlier report did not include independently verifiable command output; this execution provides it. The source was transcribed from the fetched pinned code, not built from a complete repository checkout (raw GitHub download was unavailable in the container). Neither adapter parity nor full cycle delivery parity is established. The four discrepancies remain open; the basal cap difference is separate configuration evidence. No changes were made to production or replay delivery policy. Keep equivalence acceptance FAIL until reviewed and verified.
