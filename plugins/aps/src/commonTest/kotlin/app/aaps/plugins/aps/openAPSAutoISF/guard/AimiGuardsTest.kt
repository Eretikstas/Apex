package app.aaps.plugins.aps.openAPSAutoISF.guard

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class AimiGuardsTest {

    private val target = 100.0

    @Test
    fun everythingOffByDefault() {
        val input = AutoIsfGuardInput(minutesSinceLow = 5, minutesSinceMeal = 5)
        assertEquals(CalmReason.NONE, AimiGuards.calm(input, 90.0, target, 3.0))
        assertFalse(AimiGuards.stacking(input, 150.0, 0.0, 0.0, target, 3.0, 6.0, 120.0, 110.0, 0.0))
        assertFalse(AimiGuards.basalStackCap(input, 120.0, 2.0, 50.0))
    }

    @Test
    fun calmAfterLowLasts45Minutes() {
        val on = AutoIsfGuardInput(afterLowOn = true)
        assertEquals(CalmReason.AFTER_LOW, AimiGuards.calm(on.copy(minutesSinceLow = 0), 75.0, target, 4.0))
        assertEquals(CalmReason.AFTER_LOW, AimiGuards.calm(on.copy(minutesSinceLow = 45), 110.0, target, 4.0))
        assertEquals(CalmReason.NONE, AimiGuards.calm(on.copy(minutesSinceLow = 46), 110.0, target, 4.0))
        assertEquals(CalmReason.NONE, AimiGuards.calm(on.copy(minutesSinceLow = null), 110.0, target, 4.0))
    }

    @Test
    fun calmAfterMealUsesItsOwnMinutes() {
        val on = AutoIsfGuardInput(afterMealOn = true, afterMealMinutes = 90)
        assertEquals(CalmReason.AFTER_MEAL, AimiGuards.calm(on.copy(minutesSinceMeal = 60), 140.0, target, 5.0))
        assertEquals(CalmReason.AFTER_MEAL, AimiGuards.calm(on.copy(minutesSinceMeal = 90), 140.0, target, 5.0))
        assertEquals(CalmReason.NONE, AimiGuards.calm(on.copy(minutesSinceMeal = 91), 140.0, target, 5.0))
    }

    @Test
    fun strongRiseEndsTheCalm() {
        val on = AutoIsfGuardInput(afterLowOn = true, afterMealOn = true, minutesSinceLow = 10, minutesSinceMeal = 10)
        // target + 30 and more than 15 mg/dL in 5 min: act normally
        assertEquals(CalmReason.NONE, AimiGuards.calm(on, 130.0, target, 16.0))
        // a rise of exactly 15 is not enough
        assertEquals(CalmReason.AFTER_LOW, AimiGuards.calm(on, 130.0, target, 15.0))
        // a fast rise under target + 30 is a rebound: stay calm
        assertEquals(CalmReason.AFTER_LOW, AimiGuards.calm(on, 120.0, target, 20.0))
    }

    @Test
    fun mealCalmEndsOnASofterRise() {
        val meal = AutoIsfGuardInput(afterMealOn = true, minutesSinceMeal = 20)
        // target + 30 and more than 0.5 mmol/L (9 mg/dL) in 5 min
        assertEquals(CalmReason.NONE, AimiGuards.calm(meal, 130.0, target, 10.0))
        assertEquals(CalmReason.AFTER_MEAL, AimiGuards.calm(meal, 130.0, target, 9.0))
        // 9.0 mmol/L or more and rising at all (the case of 13.12: 9.3 and +0.6)
        assertEquals(CalmReason.NONE, AimiGuards.calm(meal, 168.0, target, 1.0))
        assertEquals(CalmReason.AFTER_MEAL, AimiGuards.calm(meal, 168.0, target, 0.0))
        assertEquals(CalmReason.AFTER_MEAL, AimiGuards.calm(meal, 160.0, target, 5.0))
        // the calm after a low keeps only the strong exit
        val low = AutoIsfGuardInput(afterLowOn = true, minutesSinceLow = 20)
        assertEquals(CalmReason.AFTER_LOW, AimiGuards.calm(low, 168.0, target, 10.0))
    }

    @Test
    fun predictionIsCapped() {
        // glucose 90, small rise: ceiling = min(90 + 25, 100 + 45) = 115
        assertEquals(115.0, AimiGuards.capPrediction(250.0, 90.0, target, 1.0))
        // a lower prediction stays
        assertEquals(100.0, AimiGuards.capPrediction(100.0, 90.0, target, 1.0))
        // glucose already above the band: no cap
        assertEquals(300.0, AimiGuards.capPrediction(300.0, 150.0, target, 1.0))
    }

    @Test
    fun stackingBrakeWhenIobHighAndPredictionDown() {
        val on = AutoIsfGuardInput(stackingBrakeOn = true)
        // IOB 3 >= max(1, 0.26 * 6), plateau, eventual below glucose
        assertTrue(AimiGuards.stacking(on, 150.0, 1.0, 1.0, target, 3.0, 6.0, 120.0, 110.0, 0.0))
        // not enough IOB
        assertFalse(AimiGuards.stacking(on, 150.0, 1.0, 1.0, target, 1.2, 6.0, 120.0, 110.0, 0.0))
        // still rising
        assertFalse(AimiGuards.stacking(on, 150.0, 5.0, 5.0, target, 3.0, 6.0, 120.0, 110.0, 0.0))
        // prediction not going down
        assertFalse(AimiGuards.stacking(on, 150.0, 1.0, 1.0, target, 3.0, 6.0, 160.0, 150.0, 0.0))
        // a meal that still makes glucose rise is not touched
        assertFalse(AimiGuards.stacking(on, 150.0, 2.0, 1.0, target, 3.0, 6.0, 120.0, 110.0, 20.0))
        // caution band 70..130 without a meal
        assertTrue(AimiGuards.stacking(on, 110.0, 0.5, 0.5, target, 2.0, 6.0, 95.0, 90.0, 0.0))
        // under target + 18 with COB: no brake
        assertFalse(AimiGuards.stacking(on, 110.0, 0.5, 0.5, target, 2.0, 6.0, 95.0, 90.0, 10.0))
    }

    @Test
    fun brakeSmbCutsAndCaps() {
        assertEquals(0.3, AimiGuards.brakeSmb(1.0, 0.1), 1e-9)
        assertEquals(0.35, AimiGuards.brakeSmb(2.0, 0.05), 1e-9)
        assertEquals(0.05, AimiGuards.brakeSmb(0.2, 0.05), 1e-9)
    }

    @Test
    fun basalStopAtLargeIob() {
        val on = AutoIsfGuardInput(basalStackCapOn = true)
        // 1 U x 50 = 50 >= 110 - 70
        assertTrue(AimiGuards.basalStackCap(on, 110.0, 1.0, 50.0))
        // 0.5 U x 50 = 25 < 40
        assertFalse(AimiGuards.basalStackCap(on, 110.0, 0.5, 50.0))
        // carbs in the last 3 hours: never
        assertFalse(AimiGuards.basalStackCap(on.copy(carbsLast3h = true), 110.0, 1.0, 50.0))
    }
}
