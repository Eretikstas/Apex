package app.aaps.plugins.learner

import com.google.common.truth.Truth.assertThat
import org.junit.jupiter.api.Test

class ReboundGuardEngineTest {

    private val min = 60_000L
    private val now = 1_000_000 * min

    @Test
    fun `5 g at 3_5 holds the loop for 3 hours`() {
        val c = listOf(CarbEntry(now - 20 * min, 5.0, 63.0))
        val s = ReboundGuardEngine.state(now, c, 110.0, 1.0)
        assertThat(s.active).isTrue()
        assertThat(s.until).isEqualTo(now - 20 * min + 180 * min)
        assertThat(ReboundGuardEngine.state(now + 161 * min, c, 110.0, 0.0).active).isFalse()
    }

    @Test
    fun `a second treatment moves the end`() {
        val c = listOf(CarbEntry(now - 50 * min, 5.0, 63.0), CarbEntry(now - 20 * min, 4.0, 68.0))
        val s = ReboundGuardEngine.state(now, c, 90.0, 0.5)
        assertThat(s.active).isTrue()
        assertThat(s.startedAt).isEqualTo(now - 50 * min)
        assertThat(s.until).isEqualTo(now - 20 * min + 180 * min)
    }

    @Test
    fun `carbs at a normal glucose are not a hypo treatment`() {
        assertThat(ReboundGuardEngine.state(now, listOf(CarbEntry(now - 20 * min, 5.0, 110.0)), 120.0).active).isFalse()
    }

    @Test
    fun `more than 12 g is a meal, not a hypo treatment`() {
        val s = ReboundGuardEngine.state(now, listOf(CarbEntry(now - 20 * min, 20.0, 70.0)), 120.0)
        assertThat(s.active).isFalse()
        assertThat(s.offReason).isEqualTo(GuardOff.NO_HYPO_TREATMENT)
    }

    @Test
    fun `a meal after the treatment lets go`() {
        val c = listOf(CarbEntry(now - 40 * min, 5.0, 63.0), CarbEntry(now - 10 * min, 25.0, 100.0))
        val s = ReboundGuardEngine.state(now, c, 130.0, 2.0)
        assertThat(s.active).isFalse()
        assertThat(s.offReason).isEqualTo(GuardOff.MEAL)
    }

    @Test
    fun `a meal just before the treatment lets go too`() {
        val c = listOf(CarbEntry(now - 45 * min, 30.0, 80.0), CarbEntry(now - 20 * min, 5.0, 70.0))
        assertThat(ReboundGuardEngine.state(now, c, 130.0, 2.0).offReason).isEqualTo(GuardOff.MEAL)
    }

    @Test
    fun `an old meal does not let go`() {
        val c = listOf(CarbEntry(now - 140 * min, 30.0, 110.0), CarbEntry(now - 20 * min, 5.0, 65.0))
        assertThat(ReboundGuardEngine.state(now, c, 130.0, 2.0).active).isTrue()
    }

    @Test
    fun `glucose of 13_9 or more lets go`() {
        val c = listOf(CarbEntry(now - 60 * min, 6.0, 60.0))
        val s = ReboundGuardEngine.state(now, c, 252.0, 0.0)
        assertThat(s.active).isFalse()
        assertThat(s.offReason).isEqualTo(GuardOff.HIGH)
    }

    @Test
    fun `unknown glucose at the entry is not a hypo treatment`() {
        assertThat(ReboundGuardEngine.state(now, listOf(CarbEntry(now - 20 * min, 5.0, null)), 120.0).active).isFalse()
    }

    @Test
    fun `the usual rebound keeps holding`() {
        // 3.5 -> 7.5 with a rise of 3 mg/dL per 5 min: the treatment explains it, the guard holds.
        assertThat(ReboundGuardEngine.state(now, listOf(CarbEntry(now - 30 * min, 5.0, 63.0)), 135.0, 3.0).active).isTrue()
    }

    @Test
    fun `a strong rise over 9 lets go early`() {
        val s = ReboundGuardEngine.state(now, listOf(CarbEntry(now - 30 * min, 5.0, 63.0)), 165.0, 4.0)
        assertThat(s.active).isFalse()
        assertThat(s.offReason).isEqualTo(GuardOff.RISE)
    }

    @Test
    fun `a rise the treatment does not explain lets go early`() {
        // 3.5 at the treatment, 8.1 now (80 mg/dL more) and still rising.
        val s = ReboundGuardEngine.state(now, listOf(CarbEntry(now - 40 * min, 5.0, 63.0)), 145.0, 1.5)
        assertThat(s.offReason).isEqualTo(GuardOff.RISE)
    }

    @Test
    fun `a flat high after 45 minutes lets go, not before`() {
        val early = ReboundGuardEngine.state(now, listOf(CarbEntry(now - 30 * min, 5.0, 68.0)), 185.0, 0.2)
        // 185 is also 117 over 68: the unexplained rule needs a rise over 1, so only the flat rule could let go here.
        assertThat(early.active).isTrue()
        val late = ReboundGuardEngine.state(now, listOf(CarbEntry(now - 50 * min, 5.0, 68.0)), 185.0, 0.2)
        assertThat(late.offReason).isEqualTo(GuardOff.RISE)
    }

    @Test
    fun `no delta means no early release`() {
        assertThat(ReboundGuardEngine.state(now, listOf(CarbEntry(now - 30 * min, 5.0, 63.0)), 165.0, null).active).isTrue()
    }

    // Characterization of current behavior, not a safety endorsement or a new treatment policy.
    @Test
    fun `unknown glucose on another carb entry is currently classified as meal`() {
        val c = listOf(CarbEntry(now - 40 * min, 5.0, 63.0), CarbEntry(now - 10 * min, 5.0, null))
        assertThat(ReboundGuardEngine.state(now, c, 108.0, 0.0).offReason).isEqualTo(GuardOff.MEAL)
    }

    @Test
    fun `meal reason currently takes precedence over unavailable current glucose`() {
        val c = listOf(CarbEntry(now - 40 * min, 5.0, 63.0), CarbEntry(now - 10 * min, 25.0, 100.0))
        assertThat(ReboundGuardEngine.state(now, c, null, null).offReason).isEqualTo(GuardOff.MEAL)
    }

    @Test
    fun `zero and future carb entries do not count as meal context`() {
        val c = listOf(CarbEntry(now - 40 * min, 5.0, 63.0), CarbEntry(now - 10 * min, 0.0, null), CarbEntry(now + min, 25.0, 100.0))
        assertThat(ReboundGuardEngine.state(now, c, 108.0, 0.0).active).isTrue()
    }

    @Test
    fun `existing earlier meal remains meal context after second treatment`() {
        val c = listOf(CarbEntry(now - 60 * min, 5.0, 63.0), CarbEntry(now - 40 * min, 25.0, 100.0), CarbEntry(now - 10 * min, 5.0, 65.0))
        assertThat(ReboundGuardEngine.state(now, c, 108.0, 0.0).offReason).isEqualTo(GuardOff.MEAL)
    }

    // Synthetic input characterization for app/replay equivalence audit.
    // CI verification: these fixtures characterize engine inputs, not emulator or replay equivalence.
    // These assertions document current behavior only, not a proposed dosing policy.
    @Test
    fun `same timestamp treatment and meal remain distinct entries`() {
        val t = now - 20 * min
        val entries = listOf(CarbEntry(t, 5.0, 63.0), CarbEntry(t, 25.0, 63.0))
        assertThat(ReboundGuardEngine.state(now, entries, 108.0, 0.0).offReason).isEqualTo(GuardOff.MEAL)
    }

    @Test
    fun `reconstructing state from identical history is deterministic`() {
        val entries = listOf(CarbEntry(now - 20 * min, 5.0, 63.0))
        val before = ReboundGuardEngine.state(now, entries, 108.0, 0.0)
        val after = ReboundGuardEngine.state(now, entries.toList(), 108.0, 0.0)
        assertThat(after).isEqualTo(before)
    }

    @Test
    fun `exact expiry is outside treatment window`() {
        val entries = listOf(CarbEntry(now - ReboundGuardEngine.WINDOW_MS, 5.0, 63.0))
        assertThat(ReboundGuardEngine.state(now, entries, 108.0, 0.0).offReason).isEqualTo(GuardOff.NO_HYPO_TREATMENT)
    }

    @Test
    fun `missing current glucose with known treatment remains distinguishable from missing history`() {
        val entries = listOf(CarbEntry(now - 20 * min, 5.0, 63.0))
        assertThat(ReboundGuardEngine.state(now, entries, null, null).active).isTrue()
        assertThat(ReboundGuardEngine.state(now, emptyList(), null, null).offReason).isEqualTo(GuardOff.NO_HYPO_TREATMENT)
    }

    @Test
    fun `the cap is the profile basal`() {
        assertThat(ReboundGuardEngine.basalCap(0.4)).isWithin(1e-9).of(0.4)
    }
}
