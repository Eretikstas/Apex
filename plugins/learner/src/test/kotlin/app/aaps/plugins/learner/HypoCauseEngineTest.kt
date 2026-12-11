package app.aaps.plugins.learner

import com.google.common.truth.Truth.assertThat
import org.junit.jupiter.api.Test

/** The cause of each low, on made-up 5 minute histories. */
class HypoCauseEngineTest {

    private fun steps(bg: List<Double>, edit: (Int, LearnerStep) -> LearnerStep = { _, s -> s }): List<LearnerStep> =
        bg.mapIndexed { k, v -> edit(k, LearnerStep(k * 300_000L, (k / 12) % 24, (k % 12) * 5, v, 0.025, 0.0, 0.0, 30.0)) }

    /** 3 h at 120, then down to 60 for 20 min, then back at 110. */
    private val dip = List(36) { 120.0 } + listOf(100.0, 85.0, 72.0, 65.0, 60.0, 62.0, 66.0) + List(10) { 110.0 }

    @Test
    fun `no bolus and no carbs is fasting`() {
        val e = HypoCauseEngine.events(steps(dip))
        assertThat(e).hasSize(1)
        assertThat(e[0].cause).isEqualTo(HypoCause.FASTING)
        assertThat(e[0].minMgdl).isEqualTo(60.0)
        assertThat(e[0].minutes).isEqualTo(20)
    }

    @Test
    fun `hypo carbs before make it a rebound`() {
        val e = HypoCauseEngine.events(steps(dip) { k, s -> if (k == 10) s.copy(hypoG = 5.0) else s })
        assertThat(e.single().cause).isEqualTo(HypoCause.REBOUND)
    }

    @Test
    fun `a meal bolus before is found, SMB apart`() {
        assertThat(HypoCauseEngine.events(steps(dip) { k, s -> if (k == 20) s.copy(bolusU = 1.0, mealG = 20.0) else s }).single().cause).isEqualTo(HypoCause.MEAL_BOLUS)
        assertThat(HypoCauseEngine.events(steps(dip) { k, s -> if (k in 25..28) s.copy(smbU = 0.1) else s }).single().cause).isEqualTo(HypoCause.SMB)
    }

    @Test
    fun `a sudden drop that comes back is the sensor`() {
        val bg = List(36) { 120.0 } + listOf(60.0, 115.0, 118.0, 120.0) + List(5) { 120.0 }
        assertThat(HypoCauseEngine.events(steps(bg)).single().cause).isEqualTo(HypoCause.SENSOR)
    }

    @Test
    fun `day score counts range, lows and swings`() {
        // 24 h: 12 h at 120, then up to 200 and down to 60 twice.
        val bg = List(144) { 120.0 } + List(36) { 200.0 } + List(36) { 60.0 } + List(36) { 200.0 } + List(36) { 120.0 }
        val d = DayScoreEngine.score(0L, steps(bg))!!
        assertThat(d.inRangePct).isWithin(0.1).of(100.0 * 180 / 288)
        assertThat(d.lowPct).isWithin(0.1).of(100.0 * 36 / 288)
        assertThat(d.lows).isEqualTo(1)
        assertThat(d.swings).isEqualTo(3)
    }
}
