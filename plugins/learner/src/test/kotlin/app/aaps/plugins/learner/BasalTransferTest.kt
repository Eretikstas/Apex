package app.aaps.plugins.learner

import com.google.common.truth.Truth.assertThat
import org.junit.jupiter.api.Test

/** "Перенести в профиль" of the hour table (user 12.12). */
class BasalTransferTest {

    private fun hour(h: Int, profile: Double, need: Double?, source: HourSource = HourSource.MEASURED) = HourResult(h, profile, need, source, 3)

    @Test
    fun `each hour goes to the need, at most 20 percent at a time`() {
        val changes = BasalCardEngine.transfer(
            listOf(hour(0, 0.30, 0.33), hour(1, 0.30, 0.50), hour(2, 0.30, 0.10), hour(3, 0.30, 0.303), hour(4, 0.30, 0.40, HourSource.ESTIMATE))
        ) { false }
        assertThat(changes).containsExactly(
            BasalChange(0, 0.30, 0.33),
            BasalChange(1, 0.30, 0.36),
            BasalChange(2, 0.30, 0.24),
            BasalChange(4, 0.30, 0.36),
        ).inOrder()
    }

    @Test
    fun `no data, no change, and no raise where lows were near`() {
        val changes = BasalCardEngine.transfer(listOf(hour(5, 0.30, null, HourSource.NONE), hour(6, 0.30, 0.40), hour(7, 0.30, 0.20))) { it == 6 || it == 7 }
        // The lowering of hour 7 stays: less insulin is always allowed.
        assertThat(changes).containsExactly(BasalChange(7, 0.30, 0.24))
    }
}
