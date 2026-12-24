package app.aaps.plugins.aps.openAPSAIMI.pkpd

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * The order of the throttle rules.
 *
 * The high BG rule used to be last, so the "onset unconfirmed" rule always took the decision first
 * and the high BG rule never ran. It is now first. At the peak of insulin action it keeps the same
 * numbers the "onset unconfirmed" rule gave, so no loop gets less insulin than before.
 */
class SmbTbrThrottleLogicTest {

    private fun state(
        stage: ActivityStage = ActivityStage.RISING,
        activityNow: Double = 0.2,
        onsetConfirmed: Boolean = false,
        residualEffect: Double = 0.5,
    ) = InsulinActionState(
        onsetConfirmed = onsetConfirmed,
        onsetFromMeasurement = onsetConfirmed,
        onsetConfidenceScore = 0.0,
        timeSinceOnsetMin = 20.0,
        activityNow = activityNow,
        activityStage = stage,
        timeToPeakMin = 15,
        timeToEndMin = 200,
        residualEffect = residualEffect,
        effectiveIob = 1.0,
        reason = "test"
    )

    @Test
    fun aHighBgWinsOverAnUnconfirmedOnset() {
        val throttle = SmbTbrThrottleLogic.computeThrottle(
            actionState = state(),
            bgDelta = 0.5,
            bgRising = true,
            targetBg = 100.0,
            currentBg = 100.0 + SmbTbrThrottleLogic.HIGH_BG_OVERRIDE_MGDL + 1.0
        )
        assertEquals(0.9, throttle.smbFactor)
        assertEquals(0, throttle.intervalAddMin)
        // preferTbr stays on: it is what makes the loop send a temp basal command every tick, and the
        // pump is only read when a command is sent.
        assertTrue(throttle.preferTbr)
    }

    @Test
    fun aHighBgAtTheInsulinPeakKeepsTheLowFactor() {
        val throttle = SmbTbrThrottleLogic.computeThrottle(
            actionState = state(stage = ActivityStage.PEAK),
            bgDelta = 0.5,
            bgRising = true,
            targetBg = 100.0,
            currentBg = 200.0
        )
        assertEquals(0.6, throttle.smbFactor)
        assertEquals(3, throttle.intervalAddMin)
        assertTrue(throttle.preferTbr)
    }

    @Test
    fun aHighShareOfInsulinActivityAlsoCountsAsThePeak() {
        val throttle = SmbTbrThrottleLogic.computeThrottle(
            actionState = state(activityNow = SmbTbrThrottleLogic.PEAK_ACTIVITY_SHARE + 0.05),
            bgDelta = 0.5,
            bgRising = true,
            targetBg = 100.0,
            currentBg = 200.0
        )
        assertEquals(0.6, throttle.smbFactor)
        assertTrue(throttle.preferTbr)
    }

    @Test
    fun justAboveTargetIsNotAHighBg() {
        val throttle = SmbTbrThrottleLogic.computeThrottle(
            actionState = state(),
            bgDelta = 0.5,
            bgRising = true,
            targetBg = 100.0,
            currentBg = 100.0 + SmbTbrThrottleLogic.HIGH_BG_OVERRIDE_MGDL
        )
        assertEquals(0.6, throttle.smbFactor)
        assertEquals("Onset unconfirmed, rising BG → TBR priority", throttle.reason)
    }

    @Test
    fun aNormalBgStillFollowsTheOtherRules() {
        val throttle = SmbTbrThrottleLogic.computeThrottle(
            actionState = state(stage = ActivityStage.PEAK, activityNow = 0.9, onsetConfirmed = true),
            bgDelta = 0.0,
            bgRising = false,
            targetBg = 100.0,
            currentBg = 120.0
        )
        assertEquals(0.3, throttle.smbFactor)
        assertEquals(5, throttle.intervalAddMin)
    }

    @Test
    fun anOnsetKnownOnlyFromTheTimeSinceTheDoseDoesNotRaiseTheSmb() {
        // Same tick twice: a tail stage on a rise, which the permissive rule would answer with 1.0.
        val measured = state(stage = ActivityStage.TAIL, activityNow = 0.1, onsetConfirmed = true, residualEffect = 0.1)
        val timedOnly = measured.copy(onsetFromMeasurement = false)
        fun factor(s: InsulinActionState) = SmbTbrThrottleLogic.computeThrottle(
            actionState = s,
            bgDelta = 2.0,
            bgRising = true,
            targetBg = 100.0,
            currentBg = 135.0,
        )
        assertEquals(1.0, factor(measured).smbFactor)
        assertEquals(0.6, factor(timedOnly).smbFactor)
        assertTrue("not measured" in factor(timedOnly).reason)
    }
}
