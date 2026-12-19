package app.aaps.plugins.aps.openAPSAIMI.ISF

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class TddEmaTest {
    @Test fun invalidSamplesClearEstimateAndRecoveryStartsFresh() {
        for (sample in listOf(null, 0.0, -1.0, Double.NaN, Double.POSITIVE_INFINITY)) {
            val afterGap = nextTddEma(20.0, sample, 0.2)
            assertNull(afterGap)
            assertEquals(25.0, nextTddEma(afterGap, 25.0, 0.2))
        }
    }

    @Test fun validSamplesKeepExistingSmoothing() {
        assertEquals(21.0, nextTddEma(20.0, 25.0, 0.2))
        assertEquals(25.0, nextTddEma(Double.NaN, 25.0, 0.2))
    }
    @Test fun fiveMinuteRecoveryRetainsTheEngineRateLimit() {
        val engine = IsfAdjustmentEngine()
        var ema: Double? = nextTddEma(null, 20.0, 0.2)
        val first = engine.compute(130.0, ema!!, 100.0, 0.0, 0.0, 0L)
        ema = nextTddEma(ema, null, 0.2)
        assertNull(ema)
        ema = nextTddEma(ema, 25.0, 0.2)
        assertEquals(25.0, ema)
        val recovered = engine.compute(130.0, ema!!, 100.0, 0.0, 0.0, 600_000L)
        kotlin.test.assertTrue(recovered in first * 0.95..first * 1.05)
    }

}
