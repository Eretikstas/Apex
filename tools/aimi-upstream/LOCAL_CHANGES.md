# Local changes on top of AIMI upstream

This branch is AIMI upstream (`MTR93600/OpenApsAIMI`, branch `dev_OAPSAIMI`) plus the changes
below. `BASE` holds the upstream commit we are built on. To take a new upstream version and keep
all of this, run `tools/aimi-upstream/update.sh` (see the comment at the top of the script).

After every update, check that each item below is still there. The tests named here fail if a
change was lost in a merge, so run them first:

```
./gradlew --no-daemon :plugins:aps:testAndroidHostTest :ui:testAndroidHostTest
```

When you add a new local change, add a line here and, if you can, a test that guards it.

## Pumps and app

- Apex v4 pump driver (`pump/apex`) and the ATC3 driver (`pump/atc3`, `pump/atc3-emulator`).
- Own package name, so the app installs next to the normal AAPS. Fixed debug signing key.
- Russian overlay strings: `app/src/main/res/values-ru-rRU/strings_ru_overlay.xml`.
- Short graph legend names that wrap to the next line.
- `.github/workflows` are ours (`atc3-kmp-ci.yml` builds the APK). The update script keeps them.
- The ML kernel (Rust) is built on CI: `plugins/ml/build.gradle.kts` adds the Android Rust targets
  with rustup when `CI=true`, because our workflow does not. Check: the APK has `libaimi_kernel.so`.

## AIMI behaviour

- PAI never cuts ISF below 0.85 when glucose rises and IOB is badly timed (upstream: 0.60).
  File: `effects/DecideBasalAimiTddPai.kt`. Guard: `ShellDecisionTraceTest` (PAI trace lines).
- The SMB interval setting (`IntKey.ApsMaxSmbFrequency`) is the shortest pause between SMBs on
  every path, also on a very fast rise. File: `safety/AimiHypoSmbSafety.kt` (`SmbIntervals.base`).
  Guard: `AimiHypoSmbSafetyTest` ("no path is shorter than the user's SMB interval").
- Switch to keep the target at or above the profile target.
- One time "safe start" when the app is first started (`aimi_safe_start_v7_done`):
  caps for SMB and prebolus, SMB interval at least 5 min, learning on. Basal is not touched.
  File: `OpenAPSAIMIPlugin.applySafeStartOnce`.
- One time "helpers on" at the first start of v9 (`aimi_helpers_on_v9_done`): learning and helper
  switches on (advisor ML, report AI button, tube advisor, the safe start learning list again).
  No switch there gives more insulin. File: `OpenAPSAIMIPlugin.applyHelpersOnOnce`.
- Glucose in the units of the person:
  - decision text (reason in the app and Nightscout) goes through `AimiBgText`
    (set each tick from `profile.out_units`); the maths stays in mg/dL;
  - AIMI glucose settings use the new `UnitType.GLUCOSE` (stored in mg/dL, shown and edited in the
    profile unit, `GlucoseMgdlSlider` in `AdaptiveDoublePreference.kt`). `UnitType.MGDL` stays
    mg/dL on purpose (rapid fall alarm);
  - learning state metrics and Hormonitor composite min use `ProfileUtil`;
  - Russian texts give mmol/L first and mg/dL in brackets.
- TDD based ISF the same as AAPS Dynamic ISF: `1800 / (TDD * DynISFAdjust% / 100 * ln(BG / divisor + 1))`,
  divisor 55/65/75 by insulin peak, TDD mix of AAPS (8 h weighted, 7 days, last day).
  Upstream used a plain `1800 / TDD`, and `DynISFAdjust` was shown but not used.
  Only the TDD ISF input of the fusion changed; the AIMI bounds (0.5 profile floor, +-50 %) are
  upstream and kept. Files: `ISF/AapsTddIsf.kt`, `PkPdIntegration.computeTddIsf`,
  `OpenAPSAIMIPlugin.tddIsf24hOr` (and the per tick `storeMixedTdd`).
  Guards: `AapsTddIsfTest`, `ShellDecisionTraceTest` (T9 golden).
- A failed write of `AIMI_Decisions.jsonl` is shown in the console error log.
  File: `DetermineBasalAIMI2.appendAimiDecisionsJsonlLine`.
- AutoDrive keeps the real body weight of a child. Upstream raised every weight below 40 kg to 40 kg,
  which made the MPC dose cap (weight x U/kg per 5 min) and the meal appearance cap looser, and wrote
  40 into `autodrive_dataset.csv`. Now the bounds are 10..250 kg, and the fallback state keeps the
  given weight (25 kg when it is not a number) instead of 70 kg. File: `AutoDriveModels.kt`.
  Guard: `AutoDriveChildWeightTest`.

## Fixes taken from official AAPS dev

Remove a line when AIMI upstream has merged an AAPS dev that holds the fix.

- `ca6908c` IOB/COB: the deviation slopes stop at the end of the table (a gap in the readings made
  the IOB and COB pass fail, and the loop skipped that reading). Guard: `PrepareGraphDataRunnerTest`.
- `be26217` (#5724) Command queue: a command whose driver throws an Error fails instead of hanging
  the loop. Guard: `CommandQueueImplementationTest`.

## Screens

- Section "AIMI and learning" in the Manage sheet: `ui/.../manageSheet/ManageAimiTiles.kt`.
  Guard: `ManageBottomSheetContentTest`.
- Status pills wrap to the next line (`FlowRow`) in `AimiLearnedScreen` and
  `AimiRuntimeHistoryCards`.
- All AIMI modes in the Treatments sheet (the Fastfood tab): `ui/.../treatmentsSheet/AimiModeItem.kt`,
  `TreatmentViewModel.startAimiMode` writes the NOTE therapy event with the mode keyword. A tap asks
  first and shows the prebolus from the prefs. Shown only when AIMI is the active APS.
