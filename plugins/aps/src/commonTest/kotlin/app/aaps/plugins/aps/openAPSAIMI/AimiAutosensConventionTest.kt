package app.aaps.plugins.aps.openAPSAIMI

import app.aaps.core.interfaces.aps.AutosensResult
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * AIMI builds its own ratio as `tdd2Days / tdd24Hrs`, where below 1 means resistant. AAPS core
 * reads the oref1 meaning, where above 1 means resistant. The boundary must turn one into the
 * other, or the insulin on board that core works out from temporary basals is wrong both ways.
 */
class AimiAutosensConventionTest {

    @Test
    fun resistantForAimiBecomesResistantForCore() {
        // AIMI 0.71 means resistant. Core needs a value above 1 to mean the same.
        val core = aimiRatioToAapsRatio(0.71)
        assertTrue(core > 1.0, "expected a value above 1, got $core")
        assertEquals(1.0 / 0.71, core, 1e-9)
    }

    @Test
    fun sensitiveForAimiBecomesSensitiveForCore() {
        // AIMI 2.71 means sensitive. Core needs a value below 1 to mean the same.
        val core = aimiRatioToAapsRatio(2.71)
        assertTrue(core < 1.0, "expected a value below 1, got $core")
        assertEquals(1.0 / 2.71, core, 1e-9)
    }

    @Test
    fun neutralStaysNeutral() {
        assertEquals(1.0, aimiRatioToAapsRatio(1.0), 1e-9)
    }

    @Test
    fun convertingTwiceGivesTheFirstValueBack() {
        for (ratio in listOf(0.71, 0.9, 1.0, 1.27, 2.71)) {
            assertEquals(ratio, aimiRatioToAapsRatio(aimiRatioToAapsRatio(ratio)), 1e-9)
        }
    }

    @Test
    fun aValueFarOutsideTheUsualRangeIsHeldAtTheBound() {
        assertEquals(AAPS_RATIO_MAX, aimiRatioToAapsRatio(0.01), 1e-9)
        assertEquals(AAPS_RATIO_MIN, aimiRatioToAapsRatio(100.0), 1e-9)
    }

    @Test
    fun aValueThatCannotBeUsedIsNeutral() {
        assertEquals(1.0, aimiRatioToAapsRatio(0.0), 1e-9)
        assertEquals(1.0, aimiRatioToAapsRatio(-1.5), 1e-9)
        assertEquals(1.0, aimiRatioToAapsRatio(Double.NaN), 1e-9)
        assertEquals(1.0, aimiRatioToAapsRatio(Double.POSITIVE_INFINITY), 1e-9)
    }

    @Test
    fun theWholeResultIsConvertedExceptCarbs() {
        val aimi = AutosensResult(ratio = 0.8, ratioFromTdd = 0.8, ratioFromCarbs = 1.0)
        val core = aimi.toAapsConvention()
        assertEquals(1.0 / 0.8, core.ratio, 1e-9)
        assertEquals(1.0 / 0.8, core.ratioFromTdd, 1e-9)
        assertEquals(1.0, core.ratioFromCarbs, 1e-9)
        // The value AIMI itself keeps using must not change.
        assertEquals(0.8, aimi.ratio, 1e-9)
    }
}
