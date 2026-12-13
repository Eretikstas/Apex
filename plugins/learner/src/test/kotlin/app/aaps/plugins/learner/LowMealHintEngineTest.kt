package app.aaps.plugins.learner

import com.google.common.truth.Truth.assertThat
import org.junit.jupiter.api.Test

class LowMealHintEngineTest {

    private val min = 60_000L
    private val now = 1_000_000 * min

    @Test
    fun `a meal at 4_2 gives the hint`() {
        assertThat(LowMealHintEngine.check(now, listOf(MealEntry(now - 5 * min, 20.0, 76.0)))?.time).isEqualTo(now - 5 * min)
    }

    @Test
    fun `a meal at 4_8 gives the hint too, from 5_0 on it does not`() {
        assertThat(LowMealHintEngine.check(now, listOf(MealEntry(now - 5 * min, 20.0, 86.0)))?.bgMgdl).isEqualTo(86.0)
        assertThat(LowMealHintEngine.lowNow(86.0)).isTrue()
        assertThat(LowMealHintEngine.lowNow(90.0)).isFalse()
        assertThat(LowMealHintEngine.lowNow(null)).isFalse()
    }

    @Test
    fun `a meal at 5_0 or a small hypo treatment does not`() {
        assertThat(LowMealHintEngine.check(now, listOf(MealEntry(now - 5 * min, 20.0, 90.0)))).isNull()
        assertThat(LowMealHintEngine.check(now, listOf(MealEntry(now - 5 * min, 5.0, 60.0)))).isNull()
    }

    @Test
    fun `an older meal or an unknown glucose does not`() {
        assertThat(LowMealHintEngine.check(now, listOf(MealEntry(now - 40 * min, 20.0, 70.0)))).isNull()
        assertThat(LowMealHintEngine.check(now, listOf(MealEntry(now - 5 * min, 20.0, null)))).isNull()
    }
}
