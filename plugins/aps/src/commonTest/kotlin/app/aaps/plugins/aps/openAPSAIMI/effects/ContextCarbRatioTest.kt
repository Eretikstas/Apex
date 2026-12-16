package app.aaps.plugins.aps.openAPSAIMI.effects

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * The direction here is the whole point. A factor below 1.0 must give LESS insulin for
 * the same carbs, which means a BIGGER carb ratio (more grams per unit). If this test
 * ever flips, a child would get more insulin for food from a protective situation.
 */
class ContextCarbRatioTest {

    @Test fun less_insulin_means_a_bigger_carb_ratio() {
        val updated = ContextCarbRatio.newCarbRatio(currentCrGPerU = 18.0, insulinFactor = 0.90)
        assertTrue(updated != null && updated > 18.0, "0.90 must raise the carb ratio, was $updated")
        assertEquals(20.0, updated!!, 1e-9)
    }

    @Test fun more_insulin_means_a_smaller_carb_ratio() {
        val updated = ContextCarbRatio.newCarbRatio(currentCrGPerU = 18.0, insulinFactor = 1.20)
        assertTrue(updated != null && updated < 18.0, "1.20 must lower the carb ratio, was $updated")
        assertEquals(15.0, updated!!, 1e-9)
    }

    @Test fun a_neutral_factor_changes_nothing() {
        assertNull(ContextCarbRatio.newCarbRatio(18.0, 1.0))
    }

    @Test fun broken_numbers_change_nothing() {
        assertNull(ContextCarbRatio.newCarbRatio(18.0, Double.NaN))
        assertNull(ContextCarbRatio.newCarbRatio(18.0, 0.0))
        assertNull(ContextCarbRatio.newCarbRatio(18.0, -0.5))
        assertNull(ContextCarbRatio.newCarbRatio(0.0, 0.9))
        assertNull(ContextCarbRatio.newCarbRatio(Double.NaN, 0.9))
    }

    @Test fun the_result_stays_inside_safe_bounds() {
        val huge = ContextCarbRatio.newCarbRatio(150.0, 0.1)
        assertEquals(ContextCarbRatio.MAX_CR_G_PER_U, huge!!, 1e-9)
        val tiny = ContextCarbRatio.newCarbRatio(2.0, 10.0)
        assertEquals(ContextCarbRatio.MIN_CR_G_PER_U, tiny!!, 1e-9)
    }
}
