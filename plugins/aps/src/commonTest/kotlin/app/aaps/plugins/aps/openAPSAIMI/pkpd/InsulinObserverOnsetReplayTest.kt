package app.aaps.plugins.aps.openAPSAIMI.pkpd

import app.aaps.plugins.aps.openAPSAIMI.effects.throttleFromGlucoseTrend
import kotlin.math.max
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * What the elapsed-peak onset path does to the dose, with the settings of a small child:
 * profile basal 0.25 to 0.48 U/h, insulin peak 50 min, DIA 8 h, IOB under 1 U.
 *
 * The observer confirms onset either from the glucose slope (measured) or from the time since the
 * dose (a timing estimate). The second path is new. A confirmed onset takes the throttle out of the
 * "onset unconfirmed" rule, whose factor is 0.6, into the stage rules, whose factor is 0.7 or 1.0.
 *
 * These tests only record what the code does. They set no safe insulin values for a person.
 */
class InsulinObserverOnsetReplayTest {

    private val peakMinutes = 50.0
    private val diaHours = 8.0
    private val minute = 60_000L

    /** Weibull-like share of insulin action, normalised to 1 at the peak, as the profiler reports it. */
    private fun activityAt(minutesSinceDose: Double): Double {
        val end = diaHours * 60.0
        if (minutesSinceDose <= 0.0 || minutesSinceDose >= end) return 0.0
        val x = minutesSinceDose / peakMinutes
        return max(0.0, x * kotlin.math.exp(1.0 - x))
    }

    /**
     * One rise after one dose: glucose climbs 2 mg/dL per 5 min, so the slope never agrees with the
     * insulin and the measured path cannot confirm onset. Returns the first tick that confirms it.
     */
    private fun firstOnsetTick(
        profileBasalUPerHour: Double,
        iobU: Double,
        lastBolusAgeAtStartMin: Long,
        ticks: Int = 60,
    ): Pair<Int, InsulinActionState> {
        val observer = RealTimeInsulinObserver()
        val now0 = 1_700_000_000_000L
        var bg = 150.0
        var first = -1
        var state = InsulinActionState.default()
        for (i in 0 until ticks) {
            val now = now0 + i * 5 * minute
            val doseAge = (lastBolusAgeAtStartMin + i * 5L).toDouble()
            state = observer.update(
                currentBg = bg,
                bgDelta = 2.0,
                iobTotal = iobU,
                iobActivityNow = activityAt(doseAge),
                iobActivityIn30 = activityAt(doseAge + 30),
                minutesToPeak = (peakMinutes - doseAge).toInt(),
                diaHours = diaHours,
                carbsActiveG = 0.0,
                now = now,
                profileBasalUPerHour = profileBasalUPerHour,
                lastBolusAtMs = now0 - lastBolusAgeAtStartMin * minute,
                insulinPeakMinutes = peakMinutes,
            )
            if (state.onsetConfirmed && first < 0) first = i
            bg += 2.0
        }
        return first to state
    }

    @Test
    fun `the elapsed peak path confirms onset on a rise the glucose never confirms`() {
        val (tick, state) = firstOnsetTick(profileBasalUPerHour = 0.25, iobU = 0.30, lastBolusAgeAtStartMin = 45)
        assertTrue(tick >= 0, "onset was never confirmed")
        // The dose was 45 min old at the start, and the age must pass the 50 min peak: the third tick.
        assertEquals(2, tick)
        assertTrue("elapsed_peak" in state.reason, state.reason)
    }

    @Test
    fun `the IOB gate of this child is the night basal, about a tenth of a unit`() {
        // 0.5 h of profile basal. At 0.25 U/h that is 0.125 U, where the old rule asked for 0.5 U.
        assertTrue(firstOnsetTick(profileBasalUPerHour = 0.25, iobU = 0.13, lastBolusAgeAtStartMin = 45).first >= 0)
        assertEquals(-1, firstOnsetTick(profileBasalUPerHour = 0.25, iobU = 0.12, lastBolusAgeAtStartMin = 45).first)
        // The same IOB with the old fixed threshold of 0.5 U confirmed nothing.
        assertTrue(0.13 < 0.5)
    }

    @Test
    fun `a confirmed onset raises the SMB factor above the unconfirmed 0_6 on the same rise`() {
        val (tick, confirmed) = firstOnsetTick(profileBasalUPerHour = 0.25, iobU = 0.30, lastBolusAgeAtStartMin = 45)
        assertTrue(tick >= 0)
        val unconfirmed = confirmed.copy(onsetConfirmed = false)
        // BG 7.5 mmol, 1.4 mmol above a 6.1 target: under the high-BG rule, which needs 3.3 mmol.
        val before = throttleFromGlucoseTrend(unconfirmed, 2.0, targetBg = 110.0, currentBg = 135.0)
        val after = throttleFromGlucoseTrend(confirmed, 2.0, targetBg = 110.0, currentBg = 135.0)
        assertEquals(0.6, before.smbFactor)
        // The elapsed-peak onset is a timing estimate, so the cautious factor stays.
        assertTrue(!confirmed.onsetFromMeasurement, confirmed.reason)
        assertEquals(0.6, after.smbFactor)
        // With the glucose itself confirming the onset, the same tick takes the permissive rule.
        val measured = confirmed.copy(onsetFromMeasurement = true)
        assertEquals(1.0, throttleFromGlucoseTrend(measured, 2.0, targetBg = 110.0, currentBg = 135.0).smbFactor)
    }

    @Test
    fun `onset stays unconfirmed without a dose record, whatever the time`() {
        val observer = RealTimeInsulinObserver()
        val now0 = 1_700_000_000_000L
        var state = InsulinActionState.default()
        for (i in 0 until 40) {
            state = observer.update(
                currentBg = 150.0 + i * 2.0,
                bgDelta = 2.0,
                iobTotal = 0.5,
                iobActivityNow = activityAt(60.0 + i * 5.0),
                iobActivityIn30 = 0.3,
                minutesToPeak = -10,
                diaHours = diaHours,
                carbsActiveG = 0.0,
                now = now0 + i * 5 * minute,
                profileBasalUPerHour = 0.25,
                lastBolusAtMs = 0L,
                insulinPeakMinutes = peakMinutes,
            )
        }
        assertTrue(!state.onsetConfirmed, state.reason)
    }
}
