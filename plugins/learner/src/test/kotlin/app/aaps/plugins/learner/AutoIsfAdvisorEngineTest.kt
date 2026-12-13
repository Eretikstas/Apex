package app.aaps.plugins.learner

import com.google.common.truth.Truth.assertThat
import org.junit.jupiter.api.Test

/** The AutoISF settings advisor and the SMB burst report, on made-up histories. */
class AutoIsfAdvisorEngineTest {

    private val step = 300_000L

    private fun steps(bg: (Int) -> Double) = (0 until 288 * 7).map { k -> LearnerStep(k * step, (k / 12) % 24, (k % 12) * 5, bg(k), 0.025, 0.0, 0.0, 30.0) }

    private val settings = AutoIsfSettings(
        smbDeliveryRatio = 0.6, smbMaxRangeExtension = 2.0, maxSmbMinutes = 60, uamMaxSmbMinutes = 45, iobThresholdPct = 100, autoIsfMax = 1.5
    )

    private fun low(cause: HypoCause) = HypoEvent(0L, 60.0, 20, cause)

    private val noBursts = RiseBurstReport(emptyList(), 0, 0)

    @Test
    fun `many lows after SMB propose less SMB in small steps`() {
        // 1 in 20 readings under 70: 5 %.
        val card = AutoIsfAdvisorEngine.card(steps { if (it % 20 == 0) 60.0 else 120.0 }, List(4) { low(HypoCause.SMB) } + low(HypoCause.MEAL_BOLUS), noBursts, settings)
        assertThat(card.below70Pct).isWithin(0.1).of(5.0)
        assertThat(card.smbLows).isEqualTo(4)
        val by = card.advice.associateBy { it.setting }
        assertThat(by.getValue(AutoIsfSetting.SMB_DELIVERY_RATIO).to).isWithin(1e-9).of(0.5)
        assertThat(by.getValue(AutoIsfSetting.MAX_SMB_MINUTES).to).isWithin(1e-9).of(45.0)
        assertThat(by.getValue(AutoIsfSetting.UAM_MAX_SMB_MINUTES).to).isWithin(1e-9).of(30.0)
        assertThat(by.getValue(AutoIsfSetting.SMB_MAX_RANGE_EXTENSION).to).isWithin(1e-9).of(1.5)
        assertThat(by.getValue(AutoIsfSetting.IOB_THRESHOLD).to).isWithin(1e-9).of(85.0)
        assertThat(by.getValue(AutoIsfSetting.AUTOISF_MAX).to).isWithin(1e-9).of(1.3)
        assertThat(card.advice.all { it.lower && it.why == AdviceWhy.LOWS_WITH_SMB }).isTrue()
    }

    @Test
    fun `settings already at the floor are not proposed`() {
        val floor = AutoIsfSettings(0.3, 1.0, 30, 30, 60, 1.2)
        val card = AutoIsfAdvisorEngine.card(steps { if (it % 20 == 0) 60.0 else 120.0 }, List(4) { low(HypoCause.SMB) }, noBursts, floor)
        assertThat(card.advice).isEmpty()
    }

    @Test
    fun `lows not after SMB propose nothing`() {
        val card = AutoIsfAdvisorEngine.card(steps { if (it % 20 == 0) 60.0 else 120.0 }, List(5) { low(HypoCause.MEAL_BOLUS) }, noBursts, settings)
        assertThat(card.advice).isEmpty()
    }

    @Test
    fun `bad bursts alone are enough with many lows`() {
        val bursts = RiseBurstReport(List(4) { RiseBurst(0L, 3, 0.9, lowAfter = it < 3) }, 10, 1)
        val card = AutoIsfAdvisorEngine.card(steps { if (it % 20 == 0) 60.0 else 120.0 }, List(5) { low(HypoCause.MEAL_BOLUS) }, bursts, settings)
        assertThat(card.advice).isNotEmpty()
        assertThat(card.advice.first().why).isEqualTo(AdviceWhy.SMB_BURSTS)
    }

    @Test
    fun `many highs and few lows propose a little more SMB`() {
        val card = AutoIsfAdvisorEngine.card(steps { if (it % 3 == 0) 200.0 else 120.0 }, emptyList(), noBursts, settings.copy(maxSmbMinutes = 30))
        val by = card.advice.associateBy { it.setting }
        assertThat(by.keys).containsExactly(AutoIsfSetting.SMB_DELIVERY_RATIO, AutoIsfSetting.MAX_SMB_MINUTES)
        assertThat(by.getValue(AutoIsfSetting.SMB_DELIVERY_RATIO).to).isWithin(1e-9).of(0.7)
        assertThat(by.getValue(AutoIsfSetting.MAX_SMB_MINUTES).to).isWithin(1e-9).of(45.0)
        assertThat(card.advice.none { it.lower }).isTrue()
    }

    @Test
    fun `a burst is the same SMB three runs in a row in a fast rise`() {
        // Glucose rises 10 per 5 min from step 100 to 112, then falls to 60 at step 140.
        val st = steps { k ->
            when {
                k < 100 -> 120.0
                k <= 112 -> 120.0 + (k - 100) * 10.0
                k <= 140 -> 240.0 - (k - 112) * (180.0 / 28)
                else -> 120.0
            }
        }
        val runs = listOf(103, 104, 105, 106).map { ApsRun(it * step, "", smbU = 0.3) } + ApsRun(108 * step, "", smbU = 0.5)
        val r = RiseBurstEngine.report(runs, st)
        assertThat(r.bursts).hasSize(1)
        assertThat(r.bursts.first().runs).isEqualTo(4)
        assertThat(r.bursts.first().units).isWithin(1e-9).of(1.2)
        assertThat(r.bursts.first().lowAfter).isTrue()
        assertThat(r.otherRuns).isEqualTo(1)
        // The same SMB with glucose flat is no burst.
        assertThat(RiseBurstEngine.report(listOf(10, 11, 12).map { ApsRun(it * step, "", smbU = 0.3) }, st).bursts).isEmpty()
    }
}
