package app.aaps.plugins.aps.openAPSAIMI.basal

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * The context basal ceiling must only ever lower a rate. A child profile is used on purpose:
 * 0.20 U/h, the same basal as the bench test of the situation levers.
 */
class ContextBasalCapTest {

    private val childBasalUph = 0.20

    @Test
    fun neutral_factor_changes_nothing() {
        val r = ContextBasalCap.apply(rateUph = 0.60, profileBasalUph = childBasalUph, factor = 1.0)
        assertFalse(r.applied)
        assertEquals(0.60, r.rateUph, 1e-9)
        assertNull(r.capUph)
    }

    @Test
    fun a_factor_above_one_can_never_add_basal() {
        // Illness asks for ×1.10. The ceiling object must ignore it, not raise the rate.
        val r = ContextBasalCap.apply(rateUph = 0.20, profileBasalUph = childBasalUph, factor = 1.10)
        assertFalse(r.applied)
        assertEquals(0.20, r.rateUph, 1e-9)
    }

    @Test
    fun strong_activity_halves_the_profile_basal() {
        // The schedule wanted 0.60 U/h, activity HIGH asks for at most 0.50 × profile = 0.10 U/h.
        val r = ContextBasalCap.apply(rateUph = 0.60, profileBasalUph = childBasalUph, factor = 0.50)
        assertTrue(r.applied)
        assertEquals(0.10, r.rateUph, 1e-9)
        assertEquals(0.10, r.capUph!!, 1e-9)
    }

    @Test
    fun hypo_recovery_cuts_hardest() {
        val r = ContextBasalCap.apply(rateUph = 0.50, profileBasalUph = childBasalUph, factor = 0.30)
        assertTrue(r.applied)
        assertEquals(0.06, r.rateUph, 1e-9)
    }

    @Test
    fun a_rate_already_below_the_ceiling_is_left_alone() {
        val r = ContextBasalCap.apply(rateUph = 0.05, profileBasalUph = childBasalUph, factor = 0.50)
        assertFalse(r.applied)
        assertEquals(0.05, r.rateUph, 1e-9)
    }

    @Test
    fun a_zero_rate_is_never_touched() {
        // A zero rate is a safety decision (LGS, hypo guard). The ceiling must not reopen it.
        val r = ContextBasalCap.apply(rateUph = 0.0, profileBasalUph = childBasalUph, factor = 0.30)
        assertFalse(r.applied)
        assertEquals(0.0, r.rateUph, 1e-9)
    }

    @Test
    fun a_broken_number_is_ignored() {
        assertFalse(ContextBasalCap.apply(0.60, childBasalUph, Double.NaN).applied)
        assertFalse(ContextBasalCap.apply(Double.NaN, childBasalUph, 0.50).applied)
        assertFalse(ContextBasalCap.apply(0.60, childBasalUph, -1.0).applied)
        assertFalse(ContextBasalCap.apply(0.60, 0.0, 0.50).applied)
    }

    @Test
    fun a_zero_factor_suspends_the_basal() {
        val r = ContextBasalCap.apply(rateUph = 0.60, profileBasalUph = childBasalUph, factor = 0.0)
        assertTrue(r.applied)
        assertEquals(0.0, r.rateUph, 1e-9)
    }
}
