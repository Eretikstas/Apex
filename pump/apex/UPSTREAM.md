# Apex driver v4 (vendored)

Source: [aaps-apex-driver v4 2026.12.29.3](https://github.com/russoturisto2026-create/aaps-apex-driver/tree/20d177ef75ea036e081d0b9f9b1ed4a09a3da072/pump/apex).

Every file not listed below is exactly the author's. The emulator is a test dependency only.

## Our changes to this module

Put them back after every driver update, until the author has them.

| File | Change | Why |
|---|---|---|
| `pulse/HeartbeatOverdue.kt` | the watch counts from the last status read, not from the last heartbeat frame | a frame can be dropped with nothing read; then the state stood still for 34 minutes |
| `manager/ApexBasalProfiles.kt` | `writeBasalProfile`: with no answer the profile is read back, only a refusal fails at once | a lost answer is not a failed write |
| the tests of these two | the same | |
