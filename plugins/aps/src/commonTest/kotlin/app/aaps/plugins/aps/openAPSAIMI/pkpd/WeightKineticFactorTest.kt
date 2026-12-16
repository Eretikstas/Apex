package app.aaps.plugins.aps.openAPSAIMI.pkpd

import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * The weight kinetic factor must be even: no step anywhere, and a real difference between one
 * child weight and the next. The old form had a step of 8 % at 40 kg and gave every child from
 * 10 to 69 kg the same number.
 */
class WeightKineticFactorTest {

    private val evaKg = 24.4

    @Test
    fun the_adult_reference_is_neutral() {
        assertEquals(1.0, WeightKineticFactor.of(75.0), 1e-9)
    }

    @Test
    fun the_lightest_weight_is_the_ceiling() {
        assertEquals(WeightKineticFactor.MAX_FACTOR, WeightKineticFactor.of(10.0), 1e-9)
    }

    @Test
    fun a_child_sits_between_the_ends() {
        val eva = WeightKineticFactor.of(evaKg)
        assertTrue(eva > 1.0, "a light child asks for less insulin, got $eva")
        assertTrue(eva < WeightKineticFactor.MAX_FACTOR, "only 10 kg reaches the ceiling, got $eva")
        // Even ramp: 1.0 + 0.08 * (75 - 24.4) / 65
        assertEquals(1.0 + 0.08 * (75.0 - evaKg) / 65.0, eva, 1e-9)
    }

    @Test
    fun growing_lowers_the_factor_step_by_step() {
        // Every child weight must give its own number, which the old form did not do.
        val weights = listOf(10.0, 15.0, 20.0, 24.4, 30.0, 40.0, 50.0, 60.0, 75.0)
        val factors = weights.map { WeightKineticFactor.of(it) }
        factors.zipWithNext { heavierSide, lighterSide ->
            assertTrue(heavierSide > lighterSide, "the factor must fall as weight grows: $factors")
        }
    }

    @Test
    fun there_is_no_step_anywhere() {
        // Walk 5 g at a time across the whole child range and over the old 40 kg cut-off. No single
        // step may move the factor by more than a hair: a jump is what the old form had.
        var w = 5.0
        var previous = WeightKineticFactor.of(w)
        while (w <= 120.0) {
            w += 0.005
            val now = WeightKineticFactor.of(w)
            assertTrue(abs(now - previous) < 1e-4, "step at ${w}kg: $previous -> $now")
            previous = now
        }
    }

    @Test
    fun the_two_halves_meet_at_the_reference() {
        // The two halves have different slopes, so they are compared very close to the reference.
        val justUnder = WeightKineticFactor.of(75.0 - 1e-6)
        val justOver = WeightKineticFactor.of(75.0 + 1e-6)
        assertTrue(abs(justUnder - justOver) < 1e-7, "$justUnder vs $justOver")
    }

    @Test
    fun a_heavy_patient_is_unchanged() {
        // Inside the band the old ratio is kept exactly.
        assertEquals(75.0 / 85.0, WeightKineticFactor.of(85.0), 1e-9)
        // Past the band the floor holds, as it always did: 75/100 = 0.75 is below 0.84.
        assertEquals(WeightKineticFactor.MIN_FACTOR, WeightKineticFactor.of(100.0), 1e-9)
        assertEquals(WeightKineticFactor.MIN_FACTOR, WeightKineticFactor.of(250.0), 1e-9)
    }

    @Test
    fun the_factor_never_leaves_its_band() {
        val weights = listOf(0.1, 1.0, 5.0, 10.0, 24.4, 75.0, 150.0, 250.0, 9000.0)
        weights.forEach { w ->
            val f = WeightKineticFactor.of(w)
            assertTrue(f in WeightKineticFactor.MIN_FACTOR..WeightKineticFactor.MAX_FACTOR, "$w kg gave $f")
        }
    }

    @Test
    fun a_weight_that_is_not_a_number_leaves_the_scale_alone() {
        assertEquals(1.0, WeightKineticFactor.of(null), 1e-9)
        assertEquals(1.0, WeightKineticFactor.of(Double.NaN), 1e-9)
        assertEquals(1.0, WeightKineticFactor.of(Double.POSITIVE_INFINITY), 1e-9)
    }
}
