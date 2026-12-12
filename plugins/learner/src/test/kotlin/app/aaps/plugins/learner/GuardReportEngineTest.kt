package app.aaps.plugins.learner

import com.google.common.truth.Truth.assertThat
import org.junit.jupiter.api.Test

class GuardReportEngineTest {

    private val min = 60_000L

    private fun steps(lowAtMin: List<Int>): List<LearnerStep> =
        List(200) { k -> LearnerStep(k * 5 * min, 0, 0, if (k * 5 in lowAtMin) 60.0 else 120.0, 0.025, 0.0, 0.0, 30.0) }

    @Test
    fun `loop runs close together are one episode`() {
        assertThat(GuardReportEngine.episodes(listOf(0L, 5 * min, 10 * min, 60 * min))).containsExactly(0L to 10 * min, 60 * min to 60 * min).inOrder()
    }

    @Test
    fun `counts episodes and lows within 3 hours after`() {
        val reasons = listOf(
            0L to "COB: 0; Calm after low: no SMB; insulinReq 0.4",
            5 * min to "Calm after low: no SMB;",
            300 * min to "Stacking brake: SMB 0.1;",
            600 * min to "Calm after low: no SMB;",
            700 * min to "no protection here",
        )
        // A low 2 h after the first episode, none within 3 h after the others.
        val stats = GuardReportEngine.stats(reasons, steps(lowAtMin = listOf(125)))
        val calm = stats.single { it.kind == GuardKind.CALM_AFTER_LOW }
        assertThat(calm.episodes).isEqualTo(2)
        assertThat(calm.lowsAfter).isEqualTo(1)
        val brake = stats.single { it.kind == GuardKind.STACKING_BRAKE }
        assertThat(brake.episodes).isEqualTo(1)
        assertThat(brake.lowsAfter).isEqualTo(0)
        assertThat(stats.single { it.kind == GuardKind.BASAL_STOP }.episodes).isEqualTo(0)
    }

    @Test
    fun `the interaction controller counts runs where a protection and a boost both acted`() {
        val reasons = listOf(
            0L to "Calm after low: no SMB; NGR basal 0.6;",
            5 * min to "NGR SMB 0.2;",
            10 * min to "Boosts off: calm; Calm after low: no SMB;",
            15 * min to "Stacking brake: SMB 0.1; NGR max IOB 3.0;",
        )
        assertThat(GuardReportEngine.conflicts(reasons)).isEqualTo(2)
        val stats = GuardReportEngine.stats(reasons, steps(lowAtMin = emptyList()))
        assertThat(stats.single { it.kind == GuardKind.NGR_BOOST }.episodes).isEqualTo(1)
        assertThat(stats.single { it.kind == GuardKind.BOOSTS_OFF }.episodes).isEqualTo(1)
    }
}
