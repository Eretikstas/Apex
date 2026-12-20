package app.aaps.plugins.aps.openAPSAIMI.pkpd

import app.aaps.plugins.aps.openAPSAIMI.MapPreferences
import app.aaps.plugins.aps.openAPSAIMI.keys.AimiLongKey
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class RealTimeInsulinObserverCommonTest {

    private val now = 1_700_000_000_000L
    private val minute = 60_000L

    private fun update(
        observer: RealTimeInsulinObserver,
        at: Long = now,
        iob: Double = 0.25,
        basal: Double = 0.25,
        delta: Double = 4.0,
        activity: Double = 0.5,
        bolusAt: Long = now - 36 * minute,
        peak: Double = 35.0,
        dia: Double = 5.0,
        carbs: Double = 30.0,
    ) = observer.update(
        currentBg = 240.0,
        bgDelta = delta,
        iobTotal = iob,
        iobActivityNow = activity,
        iobActivityIn30 = activity,
        minutesToPeak = 0,
        diaHours = dia,
        carbsActiveG = carbs,
        now = at,
        profileBasalUPerHour = basal,
        lastBolusAtMs = bolusAt,
        insulinPeakMinutes = peak,
    )

    @Test
    fun pastPeakCanEstimateOnsetWhenCarbsHideTheSlope() {
        val state = update(RealTimeInsulinObserver())
        assertTrue(state.onsetConfirmed)
        assertEquals(0.0, state.onsetConfidenceScore)
        assertTrue("source=elapsed_peak" in state.reason)
    }

    @Test
    fun noTimeEstimateBeforeOrAtTheProfilePeak() {
        for (age in listOf(0L, 10L, 35L)) {
            assertFalse(update(RealTimeInsulinObserver(), bolusAt = now - age * minute).onsetConfirmed)
        }
    }

    @Test
    fun onsetNeedsMoreThanHalfAnHourOfProfileBasal() {
        for (basal in listOf(0.1, 0.25, 1.0, 2.0)) {
            val limit = basal * RealTimeInsulinObserver.ONSET_IOB_BASAL_HOURS
            assertFalse(update(RealTimeInsulinObserver(), basal = basal, iob = limit).onsetConfirmed)
            assertTrue(update(RealTimeInsulinObserver(), basal = basal, iob = limit + 0.001).onsetConfirmed)
        }
    }

    @Test
    fun noOnsetWithZeroNegativeOrInvalidIob() {
        for (iob in listOf(0.0, -0.1, Double.NaN, Double.POSITIVE_INFINITY)) {
            assertFalse(update(RealTimeInsulinObserver(), iob = iob).onsetConfirmed)
        }
    }

    @Test
    fun missingFutureOrOldDoseHistoryCannotEnableTheTimePath() {
        for (bolus in listOf(0L, -1L, now + minute, now - 300 * minute, now - 600 * minute)) {
            assertFalse(update(RealTimeInsulinObserver(), bolusAt = bolus).onsetConfirmed)
        }
    }

    @Test
    fun missingOrInvalidProfileCannotEnableTheTimePath() {
        for (peak in listOf(0.0, -1.0, 300.0, Double.NaN, Double.POSITIVE_INFINITY)) {
            assertFalse(update(RealTimeInsulinObserver(), peak = peak).onsetConfirmed)
        }
        for (basal in listOf(0.0, -1.0, Double.NaN, Double.POSITIVE_INFINITY)) {
            assertFalse(update(RealTimeInsulinObserver(), basal = basal).onsetConfirmed)
        }
        for (dia in listOf(0.0, -1.0, Double.NaN, Double.POSITIVE_INFINITY)) {
            assertFalse(update(RealTimeInsulinObserver(), dia = dia).onsetConfirmed)
        }
    }

    @Test
    fun noTimeEstimateWithoutPredictedActivity() {
        for (activity in listOf(0.0, -0.1, Double.NaN, Double.POSITIVE_INFINITY)) {
            assertFalse(update(RealTimeInsulinObserver(), activity = activity).onsetConfirmed)
        }
    }

    @Test
    fun threeSlopeObservationsStillConfirmOnsetWithoutDoseHistory() {
        val observer = RealTimeInsulinObserver()
        for (tick in 0..2) {
            val state = update(observer, at = now + tick * 5 * minute, delta = -5.0,
                activity = 0.1, bolusAt = 0L, carbs = 0.0)
            assertEquals(tick == 2, state.onsetConfirmed)
            if (tick == 2) assertTrue("source=slope_alignment" in state.reason)
        }
    }

    @Test
    fun newSmbsDoNotKeepRestartingTheEpisodeTimer() {
        val prefs = MapPreferences()
        var observer = RealTimeInsulinObserver(prefs)
        for (elapsed in 0L..40L step 5L) {
            if (elapsed == 20L) observer = RealTimeInsulinObserver(prefs)
            val state = update(observer, at = now + elapsed * minute, bolusAt = now + elapsed * minute)
            assertEquals(elapsed > 35L, state.onsetConfirmed)
            assertEquals(now, prefs.longs[AimiLongKey.InsulinObserverEpisodeBolusAt])
        }
        assertFalse(AimiLongKey.InsulinObserverEpisodeBolusAt.exportable)
    }

    @Test
    fun anExpiredEpisodeCannotConfirmANewDose() {
        val prefs = MapPreferences().apply {
            longs[AimiLongKey.InsulinObserverEpisodeBolusAt] = now - 300 * minute
            longs[AimiLongKey.InsulinObserverOnsetAt] = now - 260 * minute
        }
        assertFalse(update(RealTimeInsulinObserver(prefs), bolusAt = now).onsetConfirmed)
        assertEquals(0L, prefs.longs[AimiLongKey.InsulinObserverOnsetAt])
        assertEquals(now, prefs.longs[AimiLongKey.InsulinObserverEpisodeBolusAt])
    }

    @Test
    fun confirmationIsStoredAndReadAfterRestart() {
        val prefs = MapPreferences()
        assertTrue(update(RealTimeInsulinObserver(prefs)).onsetConfirmed)
        assertEquals(now, prefs.longs[AimiLongKey.InsulinObserverOnsetAt])
        val restored = update(RealTimeInsulinObserver(prefs), at = now + 5 * minute, bolusAt = 0L)
        assertTrue(restored.onsetConfirmed)
        assertEquals(5.0, restored.timeSinceOnsetMin)
        assertTrue("source=restored" in restored.reason)
        assertFalse(AimiLongKey.InsulinObserverOnsetAt.exportable)
    }

    @Test
    fun resetClearsTheStoredMark() {
        val prefs = MapPreferences()
        val observer = RealTimeInsulinObserver(prefs)
        update(observer)
        observer.reset()
        assertEquals(0L, prefs.longs[AimiLongKey.InsulinObserverEpisodeBolusAt])
        assertEquals(0L, prefs.longs[AimiLongKey.InsulinObserverOnsetAt])
        assertFalse(update(RealTimeInsulinObserver(prefs), bolusAt = 0L).onsetConfirmed)
    }

    @Test
    fun zeroIobAfterRestartClearsTheStoredMark() {
        val prefs = MapPreferences().apply { longs[AimiLongKey.InsulinObserverOnsetAt] = now - minute }
        assertFalse(update(RealTimeInsulinObserver(prefs), iob = 0.0).onsetConfirmed)
        assertEquals(0L, prefs.longs[AimiLongKey.InsulinObserverOnsetAt])
    }

    @Test
    fun futureAndExpiredMarksAreDropped() {
        for (saved in listOf(now + minute, now - 300 * minute, -1L)) {
            val prefs = MapPreferences().apply { longs[AimiLongKey.InsulinObserverOnsetAt] = saved }
            assertFalse(update(RealTimeInsulinObserver(prefs), bolusAt = 0L).onsetConfirmed)
            assertEquals(0L, prefs.longs[AimiLongKey.InsulinObserverOnsetAt])
        }
    }
}
