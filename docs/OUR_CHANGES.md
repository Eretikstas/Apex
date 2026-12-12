# Our changes on top of blaqone AAPS-autoISF

Branch `autoisf-atc3` is built on the real history of blaqone/AAPS-autoISF `aaps4-autoisf`, so an update
from blaqone comes in by a normal `git merge`. Keep our code in our own modules and keep edits in
blaqone files small and listed here. When a merge touches one of these places, check it by hand and run
the tests named next to it.

## Our own modules (blaqone never touches them)
- `pump/atc3` - ATC3 (Apex TruCare III) pump driver. Tests: `:pump:atc3:testDebugUnitTest`.
- `pump/atc3-emulator` - virtual ATC3 pump for tests only (excluded from the app). Its control API (`PumpEmulatorControl`, the official AAPS emulator shape) lives in the module (`app.aaps.pump.atc3.emulator.control`), blaqone has none.
- `tools/atc3_emulator_check.sh` - emulator check used by CI.
- `sibionics-core/` - NOT part of the AAPS build: a small plain Kotlin project with the Sibionics code taken from
  JugglucoNG (GPL-3.0, see its README) and its tests. It moves into AAPS only when the source plugin is made.
- `.github/workflows/autoisf-atc3-ci.yml`, `.github/workflows/upstream-check.yml` - our CI.

- `ui/.../overview/ring/` - the "Кольцо" overview: ring, period numbers, next hour, plain "why" of oref/AutoISF decisions (`RingWhyMapper`, tests in `ui/src/commonTest/.../ring`).
- `plugins/learner` - the learner, first part: basal card every 4 days at 06:00 (`BasalCardEngine`, the rules tested on the body model), proposal with "Внести" / "Отказаться"; apply edits the active profile in place and switches to it at 100 %.
- `plugins/sibionics` - native Sibionics 2 source + its calibration plugin; compiles `sibionics-core/` (JugglucoNG, GPL-3.0) in unchanged.

## Edits in blaqone files (keep this list complete)
| File | What | Test |
|---|---|---|
| `core/data/.../pump/defs/PumpType.kt` | `ATC3` entry, `Source.Atc3` | driver tests |
| `core/data/.../pump/defs/DoseStepSize.kt` | `Atc3` steps | driver tests |
| `core/data/.../pump/defs/ManufacturerType.kt` | `Atc3` | driver tests |
| `core/data/.../pump/defs/PumpCapability.kt` | `Atc3Capabilities` | driver tests |
| `database/impl/.../embedments/InterfaceIDs.kt` | `PumpType.ATC3` | driver tests |
| `database/persistence/.../PumpTypeExtension.kt` | ATC3 both ways | driver tests |
| `database/impl/.../SyncPumpTemporaryBasalTransaction.kt` | temp basal safeguard | `SyncPumpTemporaryBasalTransactionTest` |
| `core/data/.../model/SourceSensor.kt` | `SIBIONICS_NATIVE("SibionicsNative")` | sibionics job |
| `core/data/.../model/RawObservationSource.kt` | `SIBIONICS_NATIVE` in the one-minute set, like the other Sibionics | sibionics job |
| `database/impl/.../entities/GlucoseValue.kt` | `SIBIONICS_NATIVE` (stored by name, no migration) | `ConvertersSourceSensorTest` |
| `database/persistence/.../SourceSensorExtension.kt` | `SIBIONICS_NATIVE` both ways | `SourceSensorExtensionTest` |
| `core/keys/.../BooleanKey.kt` + `core/keys/src/androidMain/res/values/strings.xml` | `OverviewRingLayout` (default on), `OverviewRingShowGraphs` (default on: the big graphs under the ring) and their title/summary; Russian in `values-ru-rRU/strings_ring.xml` | `PreferenceKeySnapshotTest` |
| `app/src/testFull/resources/prefs-schema.txt` | `overview_ring_layout` | `PreferenceKeySnapshotTest` |
| `ui/.../search/BuiltInSearchables.kt` | the ring switch in Appearance | - |
| `ui/.../main/MainScreen.kt`, `ui/.../overview/OverviewScreen.kt` | read the switch, phone portrait -> `OverviewScreenRing` | `OverviewSizeSweepTest` |
| `ui/.../overview/OverviewChipsColumn.kt` | parameter `showIobCob` (default true): the ring screen hides the IOB/COB chips, they are at the ring | ring screenshot test |
| `ui/src/androidMain/res/values/strings.xml` | `ring_*` strings at the end; Russian in `values-ru-rRU/strings_ring.xml` | build |
| `settings.gradle` | include `:pump:atc3`, `:pump:atc3-emulator`, `:plugins:sibionics`, `:plugins:learner` | build |
| `app/build.gradle.kts` | `:pump:atc3-emulator` in `pumpExclusions`; full flavor depends on `:plugins:sibionics` and `:plugins:learner`; androidTest depends on `:pump:atc3` and `:pump:atc3-emulator`; `-PbenchApk` gives the full flavor the package suffix `.bench` and the name "AAPS bench" | build |
| `app/src/androidTest/.../di/Atc3EmulatedRadio.kt`, `.../e2e/Atc3EmulatorScenarioTest.kt` | our files in the app's device tests (radio swap through `Atc3RadioSwap`) | emulator job |
| `app/src/androidTest/.../di/BaseTestApp.kt` (+ our `TestDatabase.kt`) | the graph opens a database file when `TestDatabase.file` is set (else in memory, as before): the restart scenarios keep AAPS's records through a restart | emulator job (ApexScenarioTest restart_*) |
| `app/src/androidTest/.../ReplayApsResultsTest.kt` | blaqone bug: `activity_consoleLog = ""` added to the AutoISF call, or device tests do not compile | emulator job |
| `core/interfaces/.../aps/LoopNotes.kt` (new) + `core/objects/.../di/CoreObjectsGraph.kt` | one shared holder of plugin notes for the ring "why" (the learner writes, the ring reads) | `LoopNotesTest` |
| `*/res/values-ru-rRU/strings_ru_overlay.xml` (new files) | our Russian for strings that have no Russian yet (only names missing from the Crowdin `strings.xml`; if Crowdin adds the same name later, delete ours or the build fails with a duplicate) | app build |
| `plugins/sync/src/androidHostTest/.../IosClientNsRecordsTest.kt` (new) | the iOS client's real Nightscout records (carbs, profile switch) are taken when accepted, not when not | ring/sync test step |
| `core/nssdk/.../mapper/TreatmentMapper.kt` | keeps the record's `app` (who wrote it) | `IosClientNsRecordsTest` |
| `core/interfaces/.../notifications/NotificationId.kt` | `NS_IOS_CLIENT_SKIPPED`: own notice for a skipped iPhone client record (was `NS_MALFUNCTION`) | `IosClientNsRecordsTest` |
| `plugins/sync/.../nsclientV3/NsIncomingDataProcessor.kt` + `strings.xml` | a fresh record of the iPhone client (`AAPSClient-iOS`) that is not taken raises a notice (accept off / hardened mode), at most every 30 min | `IosClientNsRecordsTest` |
| `core/keys/.../BooleanNonKey.kt` + `prefs-schema.txt` | `OverviewRingPredictionOffDone`: the ring screen switches the big graph's prediction overlay off once (user can turn it on, PRED) | `PreferenceKeySnapshotTest` |
| `implementation/.../queue/CommandExecutor.kt` | taken from official AAPS dev 9221bf3385 (16.11): the connection limit counts from the last command, not from the start of the queue run (matters with a 3 min loop); drop when blaqone has it | queue tests in CI, ATC3 emulator scenarios |
| `core/interfaces/.../calibration/AddEntryResult.kt` + `implementation/.../bolus/MasterRecordWriter.kt` + `ui/.../calibrationDialog/CalibrationDialogViewModel.kt` + `core/ui` `strings.xml` | new rejection `TooFarFromSensor` (finger value more than 8 mmol/L from the sensor: a typing error); used by the Sibionics calibration | `SibionicsCalibrationPluginTest` |
| `ui/.../overview/chips/TbrChip.kt` | a temp basal of 0 (basal off) shows its rate "0,00" too, not only the down icon; the percent of the profile is always shown (100 % with no temp basal) | ring screenshots |
| `core/ui/.../compose/AapsRingTheme.kt` (new) + `ui/.../main/MainScreen.kt` | look of the «Кольцо» overview (cards and tiles like AIMI; light by day, dark navy by night, user 21.11): MainScreen is wrapped in `AapsRingThemeIf(ringLayout)` | ring screenshots |
| `core/keys/.../IntKey.kt` | status light defaults: `statuslights_res_critical` 40 U (was 10); sensor age warning 360 h / critical 480 h (15 / 20 days, was 216 / 240 h) | - |
| `pump/apex` (vendored, see pump/apex/UPSTREAM.md) + `settings.gradle` (also `:pump:apex:emulator`) + `app/build.gradle.kts` (emulator in `pumpExclusions`) + core `DoseStepSize`, `ManufacturerType`, `PumpCapability`, `PumpType`, `InterfaceIDs`, `PumpTypeExtension` | Apex v4 driver (russoturisto2026-create, fcda896 of 07.12, before 89d91d8) replaces our ATC3 in the app (user 21.11); its registration lines added next to the ATC3 ones; `:pump:atc3` stays only for its tests | `:pump:apex:testDebugUnitTest`, app build |
| `core/keys/.../StringKey.kt` + `core/keys/.../IntKey.kt` + `core/keys/src/androidMain/res/values/strings.xml` | ring look: `OverviewRingTheme` (auto / app / light / dark), `OverviewRingDarkFrom` 21 h and `OverviewRingDarkTo` 7 h (dark hours of "auto"), their titles and `ring_theme_*` names | `PreferenceKeySnapshotTest` |
| `app/src/testFull/resources/prefs-schema.txt` | also `overview_ring_show_graphs`, `overview_ring_theme`, `overview_ring_dark_from/to`, `overview_ring_prediction_off_done`, the `apex_*` keys, `learner_state`, `sibionics_native_state` | `PreferenceKeySnapshotTest` |
| `ui/.../search/BuiltInSearchables.kt` | also `OverviewRingShowGraphs`, `OverviewRingTheme`, `OverviewRingDarkFrom`, `OverviewRingDarkTo` in Appearance | - |
| `database/impl/.../SyncPumpTemporaryBasalTransactionTest.kt` | tests of our temp basal safeguard (closed / cut temp basals) | itself |
| `app/src/androidTest/.../di/ApexEmulatedRadio.kt`, `.../e2e/ApexScenarioTest.kt`, `.../e2e/VirtualBenchTest.kt`, `.../e2e/RealScreensTest.kt` (new) | our device tests: Apex v4 on the software pump (scenarios, virtual bench), real screens | emulator job (vbench, screens) |
| `ui/src/androidHostTest/.../main/MenuScreenshotTest.kt` (new) | screenshots of the menu with our entries | `:ui` host tests |
| `pump/apex` device-test radio swap | not carried over to fcda896 (the author moved to `ApexBleTransport`); our device tests need moving, see pump/apex/UPSTREAM.md | - |
| `pump/apex/.../manager/ApexBasalProfiles.kt` (our edit in the vendored v4 driver) | a basal profile write with a LOST answer is read back instead of failing at once (our ATC3 finding 3; settings: the author does it now) | virtual pump scenarios (to port) |
| `.github/workflows/*` | blaqone workflows removed on this branch | - |
| `plugins/sync/.../nsclientV3/NSClientV3Plugin.kt`, `.../ws/WorkManagerNsLoadExecutor.kt` | taken from official AAPS dev 7797fc9 (queued upload runs again in every start) and c55936a (a 410 answer no longer blocks the upload: boluses stuck until a restart, seen 09-10.12); drop when blaqone has them | `NSClientV3PluginTest`, `WorkManagerNsLoadExecutor` tests |
| `lab-signing/debug.keystore.enc` + CI step | a fixed debug key (encrypted with AIMI_REPLAY_KEY), so a new test APK installs over the old one | - |
| `core/keys/.../BooleanKey.kt`, `DoubleKey.kt`, `DoubleNonKey.kt`, `LongNonKey.kt` | `LearnerAimiBasal` (switch, off), `LearnerAimiBasalMax` (1.2), `LearnerAimiBasalMultiplier`, `LearnerAimiBasalAt`: the live AIMI basal learner | `prefs-schema.txt` |
| `core/keys/.../BooleanKey.kt` `LearnerAimiPeakDia` | live AIMI peak / DIA learner (off): once a day it writes the learned curve as the insulin of the profile (`createProfileSwitchWithNewInsulin`) when it moved 1 min / 0.1 h | `prefs-schema.txt` |
| `plugins/aps/.../openAPSAutoISF/DetermineBasalAutoISF.kt` maxDelta rule, `BooleanKey.ApsAutoIsfSoftMaxDelta` (on), `OapsProfileAutoIsf.soft_max_delta` | user 11.12: a fast rise (maxDelta) no longer stops SMB: under 5.0 mmol/L SMB x0.5, from 5.0 full; minGuardBG stop unchanged | - |
| `plugins/aps/.../openAPSAutoISF/ngr/` (AIMI `NightGrowthResistanceMonitor`, `NightGrowthResistanceLearner`, copied whole), NGR stage in `DetermineBasalAutoISF.kt`, keys `ApsAutoIsfNightGrowth*` (off), `OapsProfileAutoIsf.night_growth*` | user 11.12: AIMI night growth support for children. At night a long slow rise without carbs boosts SMB and basal a little and gives max IOB some extra room, then fades out. Same rules as AIMI `decideMealFirst30NgrHeadroomBasalSmb`; no boost with any temp target or while maxDelta cuts SMB | - |
| `plugins/aps/.../openAPSAutoISF/guard/AimiGuards.kt` (new), hooks in `DetermineBasalAutoISF.kt` (insulinReq prediction, SMB, high temp) and `OpenAPSAutoISFPlugin.kt` (`aimiGuardInput`, `autoISF(noLift)`), keys `ApsAutoIsfCalmAfterLow/CalmAfterMeal/CalmAfterMealMinutes/StackingBrake/BasalStackCap` (off) | user 12.12: AIMI protections, only less insulin. Calm 45 min after a low (AIMI post-hypo guard: no SMB, AutoISF factors not above 1, prediction capped); the same after carbs of 15 g or more (user); stacking brake (AIMI `InsulinStackingStance`: SMB x0.32, max 0.38 U); basal stop when IOB x ISF >= BG - 70 (AIMI `DynamicBasalStackCap`) | `AimiGuardsTest` |
| `plugins/aps/.../openAPSAutoISF/guard/BoostPolicy.kt` (new), hooks in `DetermineBasalAutoISF.kt` (AIMI basal learner, NGR basal / max IOB / SMB, basal ceiling) and `OpenAPSAutoISFPlugin.aimiGuardInput` (the last low is always read) | user 12.12: our modules never pull in opposite directions. Protection first: while calm, basal stop or stacking brake acts, or 45 min after a low under 70 mg/dL (also with the calm switch off), NGR and the AIMI basal learner above 1.0 are off. One ceiling: the boosts together never above x1.3 of the profile basal (autosens alone is not cut). Stock AutoISF unchanged | `BoostPolicyTest`, `DetermineBasalAutoISFTest` |
| `DetermineBasalAutoISF.kt` (stacking brake after minPredBG) | review 12.12: the stacking brake also takes back boosts already applied (AIMI basal learner up, NGR basal, NGR max IOB), checked after minPredBG, independent of SMB | `DetermineBasalAutoISFTest` (stacking, sharp rise after a low) |
| learner: `LearnerHistory` (profile at switch starts/ends, peak/DIA per step, pump and Nightscout ids), `CrCardEngine` / `ObservedIsfEngine` (skip a step of unknown profile, curve in effect per dose), `DeliveryCheckEngine` (one-to-one SMB match, dose, pump and Nightscout stage), `PredictionErrorEngine` (lowest curve) | review 12.12: report only, no change to dosing | `CrCardEngineTest`, `ObservedIsfAndHintsTest`, `SelfCheckEnginesTest` |
| `plugins/aps/.../openAPSAutoISF/ngr/RiseCeilingGuard.kt` (AIMI, copied whole), use in `DetermineBasalAutoISF.kt` | user 11.12: AIMI guard against repeating the maxBolus SMB 3 times during a fast rise. REPORT ONLY: it writes in the reason, the SMB is never changed (AIMI ships it disarmed too) | - |
| BolusDao.getNextModifiedOrNewAfterExclude | An Apex bolus is uploaded to Nightscout under its temporary number, not only after the driver reads the pump journal (SMBs came to NS in batches, hours late). The pump number comes later as an update. |
| `plugins/learner/.../aimi/ObservedSensitivityMeter.kt` (AIMI, copied whole), `ObservedIsfEngine.kt` | user 11.12: the real ISF of clean falls over 7 days of history, next to the profile ISF. Report only. No rate of appearance in the history (given as 0) | - |
| `plugins/learner/.../HypoCauseEngine.kt` (`HypoEvent.severe/reboundPeakMgdl/recoveryMinutes`) | user 11.12: what came after each low, AIMI `EpisodeDetector` rules (3 h after, rebound > 250, recovered at 100, slow > 45 min) | - |
| `plugins/learner/.../LearnerHintsEngine.kt` | user 11.12: the four AIMI advisor rules (`AdvisorMetricRules` thresholds) as hints; no setting is changed | - |
| `plugins/learner/.../HighCauseEngine.kt` (new), `HighsSection` in `LearnerComposeContent.kt` | the learner's causal map of highs, after the AIMI causal map (`patient/CausalStatePosterior.kt`): each high over 10.0 gets a weight for 9 causes (meal with / without bolus, meal not entered, long meal, morning rise, rebound after a low, resistance, old cannula, sensor), joined the AIMI way; the strongest wins from 0.20. Our signals, not the AIMI code (that needs the whole AIMI physiology). Report only | `HighCauseEngineTest` |
| `plugins/learner/.../LearnerQuickLaunch.kt`, `LearnerStringNonKey.QuickLaunchAdded` | user 11.12: the learner is put on the quick launch toolbar once per phone | - |
| dev cherry-picks 4299e1c (queue keeps the bolus progress while the BT watchdog waits), ee3fd19 (bolus amount on the graph), e46e445 (graph colours) | official AAPS dev 11.12 / 02.12, taken as they are | - |
| `core/interfaces/.../aps/OapsProfileAutoIsf.kt` | `aimi_basal_multiplier` (default 1.0) | AutoISF tests |
| `plugins/aps/.../openAPSAutoISF/OpenAPSAutoISFPlugin.kt`, `DetermineBasalAutoISF.kt` | AutoISF multiplies its basal by the AIMI basal learner like autosens (only when the switch is on and the value is under 15 min old; 0.70..max; never above 1.0 in exercise mode) | `AimiBasalLearnerTest` (rules) |
| `plugins/learner/.../aimi/AimiBasalLearner.kt` (new) | AIMI `learning/BasalLearner.kt` (447262b05), rules unchanged | `AimiBasalLearnerTest` |
| `plugins/learner/.../pkpd/*` (new) | AIMI `pkpd/AdaptivePkPdEstimator.kt`, `PkPdCore.kt`, `PkpdLearningWindowGate.kt`, `CleanPostBolusWindow.kt` (447262b05); estimator takes the ISF from its config instead of a global | `PeakDiaCardEngineTest` |
| `plugins/learner/.../CrCardEngine.kt`, `GuardReportEngine.kt` (new), CR card / protection report / "what was learned" in `LearnerPlugin` and its screen | user 12.12: real CR of clean meals by part of the day with a data quality filter (after AIMI `learningQuality`), proposal with «Внести» (10 % steps, never stronger when 20 % of meals end low); how often each AIMI protection acted and lows after; one view of the learned values | `CrCardEngineTest`, `GuardReportEngineTest` |
| `LearnerPlugin.runCard`, `maybeRunPctCard` | user 12.12: no basal proposal while the live AIMI basal learner is on (its scaling is in the history: it would count twice); one 3-day pause after any applied change, the percentage card included | - |
| `plugins/learner/.../SelfCheckEngines.kt` (new: change audit, prediction error, delivery observer), `CrCardEngine.check`, `LearnerStep.icG/isfMgdl/profileBasalU` (profile in effect, filled in `LearnerHistory`), `GuardReportEngine` boosts + `conflicts`, self-check section on the learner screen | user 12.12 (self-check proposal): the learner checks its own results. CR card: each meal against the profile in effect then; confidence from meals and spread; the CR from the older meals must predict the newer ones better; drift over 25 % = no proposal. Change audit 5 days before / after, a worse result is notified once (undo stays manual). Loop prediction 30 min ahead against the sensor (bias). What the loop asked against the pump history. Protection and boost in one run counted (should be 0). All report only | `CrCardEngineTest`, `SelfCheckEnginesTest`, `GuardReportEngineTest` |
| `ObservedIsfEngine` (falls kept with the profile ISF in effect then, `check`, `excludedAutoIsf`, `ratio`), `ApsRun.variableSensMgdl` | user 12.12: the same self-check for the real ISF. A fall during which the loop used another ISF (AutoISF or autosens, more than 5 % away) is left out, so AutoISF is never counted twice (the Autotune problem). Shown also as the real ISF for today's profile. Report only | `ObservedIsfAndHintsTest` |
| `plugins/sibionics` `SibionicsSession` (second algorithm context for the chosen model), `SibionicsStore` (algorithm, sensitivity set by hand), sensor algorithm card on its screen | user 12.12: choice of the sensor algorithm as in JugglucoNG (Sibionics default, Fast response, Light smoothing, Adaptive correction, Adaptive V2; calibration inside; sensitivity). Default stays Sibionics default + calibration (the value used before). Stock stays the pairing value of a finger stick. A change replays the journal and gives the last 6 h again | `SibionicsSessionTest` |

## Rules
- New features (learner, Sibionics source, ring, translation) go into new modules. A change in a blaqone
  file only as a small hook (an interface call), listed above, with a test that fails if the hook is lost.
- Russian translation stays an overlay layer, not edits of blaqone `values-ru` files.
- Update = run `upstream-check.yml`; merge only when it is green and the user agreed.
