package app.aaps.plugins.aps.openAPSAIMI.effects

import app.aaps.plugins.aps.openAPSAIMI.pkpd.InsulinActionState
import app.aaps.plugins.aps.openAPSAIMI.pkpd.SmbTbrThrottle
import app.aaps.plugins.aps.openAPSAIMI.pkpd.SmbTbrThrottleLogic

/** The finalizer uses the current glucose change, not the distance above target. */
internal fun throttleFromGlucoseTrend(
    actionState: InsulinActionState,
    bgDelta: Double,
    targetBg: Double,
    currentBg: Double,
): SmbTbrThrottle = SmbTbrThrottleLogic.computeThrottle(
    actionState = actionState,
    bgDelta = bgDelta,
    bgRising = bgDelta.isFinite() && bgDelta > 0.0,
    targetBg = targetBg,
    currentBg = currentBg,
)
