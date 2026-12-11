package app.aaps.plugins.learner

import com.google.common.truth.Truth.assertThat
import org.junit.jupiter.api.Test

/** The causal map of highs, on made-up 5 minute histories. */
class HighCauseEngineTest {

    /** [startHour] is the hour of the first step. */
    private fun steps(bg: List<Double?>, startHour: Int = 12, cannula: Double = 30.0, edit: (Int, LearnerStep) -> LearnerStep = { _, s -> s }): List<LearnerStep> =
        bg.mapIndexed { k, v -> edit(k, LearnerStep(k * 300_000L, (startHour + k / 12) % 24, (k % 12) * 5, v, 0.025, 0.0, 0.0, cannula)) }

    /** 3 h at 110, a rise of 10 mg/dL every 5 min to 230, 1 h there, then down to 120. */
    private val fastRise = List(36) { 110.0 } + (1..12).map { 110.0 + it * 10 } + List(12) { 230.0 } + List(6) { 120.0 }

    /** 3 h at 110, a slow rise of 2.5 mg/dL every 5 min to 200, 1 h there, then down. */
    private val slowRise = List(36) { 110.0 } + (1..36).map { 110.0 + it * 2.5 } + List(12) { 200.0 } + List(6) { 120.0 }

    @Test
    fun `nothing over 10 is no high`() {
        assertThat(HighCauseEngine.events(steps(List(100) { 150.0 }))).isEmpty()
        // Two readings over 10 are not a high, three are.
        assertThat(HighCauseEngine.events(steps(List(20) { 150.0 } + listOf(190.0, 190.0) + List(10) { 150.0 }))).isEmpty()
        assertThat(HighCauseEngine.events(steps(List(20) { 150.0 } + listOf(190.0, 190.0, 190.0) + List(10) { 150.0 }))).hasSize(1)
    }

    @Test
    fun `a meal with a bolus and a meal without one`() {
        val bolused = HighCauseEngine.events(steps(fastRise) { k, s -> if (k == 36) s.copy(mealG = 30.0, bolusU = 1.5) else s }).single()
        assertThat(bolused.cause).isEqualTo(HighCause.MEAL_BOLUSED)
        assertThat(bolused.peakMgdl).isEqualTo(230.0)
        val noBolus = HighCauseEngine.events(steps(fastRise) { k, s -> if (k == 36) s.copy(mealG = 30.0) else s }).single()
        assertThat(noBolus.cause).isEqualTo(HighCause.MEAL_NO_BOLUS)
    }

    @Test
    fun `a fast rise by day without carbs is a meal not entered, by night it is not`() {
        assertThat(HighCauseEngine.events(steps(fastRise)).single().cause).isEqualTo(HighCause.MEAL_NOT_ENTERED)
        assertThat(HighCauseEngine.events(steps(fastRise, startHour = 23)).single().cause).isNotEqualTo(HighCause.MEAL_NOT_ENTERED)
    }

    @Test
    fun `a slow rise early in the morning is dawn, after a low it is the rebound`() {
        // The rise begins at 03:55 (35 steps after 01:00).
        assertThat(HighCauseEngine.events(steps(slowRise, startHour = 1)).single().cause).isEqualTo(HighCause.DAWN)
        val afterLow = List(30) { 110.0 } + listOf(80.0, 65.0, 60.0, 70.0, 90.0, 100.0) + (1..12).map { 100.0 + it * 11 } + List(12) { 232.0 } + List(6) { 120.0 }
        val e = HighCauseEngine.events(steps(afterLow, startHour = 0)).single()
        assertThat(e.cause).isEqualTo(HighCause.AFTER_LOW)
    }

    @Test
    fun `carbs hours before and a slow rise is a long meal`() {
        val e = HighCauseEngine.events(steps(slowRise) { k, s -> if (k == 10) s.copy(mealG = 40.0, bolusU = 2.0) else s }).single()
        assertThat(e.cause).isEqualTo(HighCause.LONG_MEAL)
    }

    @Test
    fun `a long high that insulin does not bring down is resistance, with an old cannula too`() {
        val bg = List(36) { 110.0 } + (1..12).map { 110.0 + it * 8 } + List(48) { 210.0 } + List(6) { 120.0 }
        val dose: (Int, LearnerStep) -> LearnerStep = { k, s -> if (k in 50..90 step 10) s.copy(smbU = 0.2) else s }
        val young = HighCauseEngine.events(steps(bg, startHour = 0, edit = dose)).single()
        assertThat(young.probs[HighCause.RESISTANCE]).isGreaterThan(0.5)
        assertThat(young.probs[HighCause.OLD_CANNULA]).isEqualTo(0.0)
        val old = HighCauseEngine.events(steps(bg, startHour = 0, cannula = 80.0, edit = dose)).single()
        assertThat(old.probs[HighCause.OLD_CANNULA]).isGreaterThan(0.5)
        assertThat(old.cause).isAnyOf(HighCause.RESISTANCE, HighCause.OLD_CANNULA)
        assertThat(old.second).isNotNull()
    }

    @Test
    fun `a jump of the sensor is seen`() {
        val bg = List(36) { 120.0 } + listOf(190.0, 195.0, 200.0, 198.0) + List(6) { 120.0 }
        val e = HighCauseEngine.events(steps(bg, startHour = 0)).single()
        assertThat(e.cause).isEqualTo(HighCause.SENSOR)
    }
}
