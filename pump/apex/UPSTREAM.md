# Apex driver v4 (vendored)

Source: https://github.com/russoturisto2026-create/aaps-apex-driver, branch `main`, commit
fcda896f6e3fe5ec6f667206c43c048e965855b6 ("Apex driver v4 2026.12.07.1", 07.12.2026), folder `pump/apex`
(with its test emulator `pump/apex/emulator`). Built by the author on AAPS 4.0.1, the same base as this branch.
Its registration lines (`aaps-4.0.1-registration.patch`) are added by hand next to the old ATC3 ones in core
(see docs/OUR_CHANGES.md). The author's change list is CHANGES.md in that repository.

Before (18.11 to 11.12) this folder held 89d91d8 ("2026.11.18.3") with our edits for the device tests.

## Our changes to this module

| File | Change | Why |
|---|---|---|
| `manager/ApexBasalProfiles.kt` | a basal profile write with no answer is read back instead of failing at once; only a refusal fails | the pump may have stored it: AAPS and pump would differ (our ATC3 finding 3). The settings write already does this in the author's code. |

## Not carried over

- `link/ApexBLE.kt` open + `link/ApexRadioBindings.kt`: the author replaced `ApexBLE` by `ApexBleTransport`.
  Our device tests that swap the radio (`app/src/androidTest/.../ApexEmulatedRadio.kt`, `ApexScenarioTest`,
  `VirtualBenchTest`, `RealScreensTest`) do not compile until they are moved to the new transport or to the
  author's emulator. The app itself does not use them.
