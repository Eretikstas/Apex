# AIMI v14 context and SMB review

## Context audit

`ContextManager.addPreset` now writes every preset as an `AIMI_CONTEXT:<id>:<json>` Nightscout note. This includes activity, illness, stress, meals, alcohol, travel, situations, and journal notes. The note keeps the intent start and duration, so `ReportBodyMath` can include the context in the daily report.

The local note has no remote PIN. `injectContextFromNS` rejects it when the PIN is missing. A note with a PIN is also rejected when its intent ID is already active. The tests cover both paths and verify that the note is decoded back to the same intent. This prevents a local Nightscout echo from creating a second context.

`Activity.expectedDurationPostEffect` was dead data. History shows it entered the base AIMI import without a consumer. It was removed. `endTimeMs`, `isActiveAt`, local storage JSON, and the Nightscout JSON format are unchanged. No post-exercise dose phase was added because the repository has no specified model for that phase.

## SMB chain changes

The onset observer now uses a relative IOB threshold of 0.5 profile-basal hours. It can use an elapsed-peak path only when all of these are present: a valid profile basal, a valid peak, a valid DIA, a known past dose, a dose age after the profile peak, and positive predicted activity. A missing or invalid value cannot confirm onset. The source is written into the diagnostic reason as `slope_alignment` or `elapsed_peak`.

The observer stores its onset mark and the first dose timestamp of the current IOB episode in non-exportable preferences. Repeated SMBs do not restart the episode timer. Zero or invalid IOB, future timestamps, and expired marks clear the state.

`FinalizeAndCapSmb` now derives `bgRising` from a finite positive delta. A glucose value above target while falling or flat no longer takes the rising-glucose throttle rule.

Throttle logs now contain the raw SMB factor, the applied factor, the floor, and whether the floor changed the value. The Control Barrier Shield now logs the requested SMB, requested five-minute TBR, barrier TBR share, remaining SMB budget, barrier SMB, maxIOB room, and final values. These are diagnostics only. The CBF allocation formula remains `safeU - tbr / 12`; no second subtraction was found in the production call chain, so the dose arithmetic was not changed.

## V3 terminal dose visibility

The V3 proposal is born in `rT.units`, while the authoritative one-shot path reads `rT.insulinReq`. `FinalizeAndCapSmb` now copies the final, capped AIMI delivery into both fields. This is the delivered AIMI value in units; it deliberately does not use the OpenAPS `insulinReq / 2` convention. RBT and advisor proposals therefore report the same terminal SMB that the cap actually allowed, instead of producing an apparent `SMB 0.00 U` after a non-zero proposal.

The Android shell traces were regenerated for the v14 diagnostics: raw/effective throttle fields, onset source, activity-cap wording, sport guard flags, terminal SMB values, and the parity fixture now describe the current implementation.

## IOB display consistency

The live Nightscout record exposed the cause of the reported mismatch: `openaps.iob.iob` was about `0.954 U`, while the AIMI dashboard calculated `profileDisplayedIob()` (the unscaled overview ledger) at about `0.58 U`. During autosens and zero-temp periods those are intentionally different ledgers, but presenting them as the same “IOB” is misleading. The AIMI dashboard now prefers the current APS result's `request.iob`, which is the same value serialized into `openaps.iob`; it falls back to the profile ledger only when no finite APS value is available. This changes presentation only, not dosing or the underlying safety calculation.

## Verification

The following checks passed on `aimi-v14`:

* `:plugins:aps:jvmTest`: 2476 tests, 0 failures, 0 errors, 2 existing skips.
* `:plugins:aps:compileAndroidMain`: successful.
* `:plugins:aps:testAndroidHostTest --tests '*ContextManagerAtomicityTest' --tests '*RealTimeInsulinObserver*'`: successful.

The focused `ShellDecisionTraceTest` was run during the update. A subsequent rerun was blocked by the managed runner losing permission to enumerate network interfaces; that is an environment limitation, not a product assertion. The source and fixture changes are kept together so the same test can be rerun in CI or on a normal Android build host.

The tests cover the old failure modes: activity preset delivery, Note delivery, local echo rejection, duplicate-ID rejection, relative IOB, elapsed-peak confirmation, missing-data rejection, persisted state, glucose trend direction, raw versus floored throttle logging, and the CBF five-minute budget terms.

This is a software and audit result. It does not establish safe insulin settings for a person. The Nightscout server delivery still needs confirmation from the owner on a live installation.
