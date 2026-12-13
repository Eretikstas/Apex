package app.aaps.plugins.learner

import app.aaps.core.objects.wizard.DynamicCr
import com.google.common.truth.Truth.assertThat
import org.junit.jupiter.api.Test

/** Dynamic CR (user 12.12): the learner's multipliers by part of the day and the rule the loop reads them with. */
class DynamicCrEngineTest {

    private val day = 24 * 3_600_000L
    private val base = DoubleArray(24) { 10.0 }

    private fun group(slot: CrSlot, ratio: Double?, meals: Int = 10, lows: Int = 0, confirmed: Boolean = true, drift: Boolean = false, confidence: Confidence = Confidence.HIGH) =
        CrGroup(slot, meals, lows, ratio?.let { 10.0 * it }, 10.0, 1.0, LearnCheck(confidence, 10.0, confirmed, 1.0, 0.5, drift, false), ratio)

    private fun hourly(m: Double, cr: Double = 10.0) = DynamicCr.Hourly(DoubleArray(24) { m }, DoubleArray(24) { cr })

    @Test
    fun `the aim needs the learner's own check`() {
        assertThat(DynamicCrEngine.aim(group(CrSlot.DAY, 1.1), allowStronger = false)).isWithin(1e-9).of(1.1)
        assertThat(DynamicCrEngine.aim(group(CrSlot.DAY, 1.1, confirmed = false), false)).isNull()
        assertThat(DynamicCrEngine.aim(group(CrSlot.DAY, 1.1, drift = true), false)).isNull()
        assertThat(DynamicCrEngine.aim(group(CrSlot.DAY, 1.1, confidence = Confidence.LOW), false)).isNull()
        assertThat(DynamicCrEngine.aim(group(CrSlot.DAY, 1.1, meals = 3), false)).isNull()
        assertThat(DynamicCrEngine.aim(group(CrSlot.DAY, null), false)).isNull()
        // Never past the limits.
        assertThat(DynamicCrEngine.aim(group(CrSlot.DAY, 1.5), false)).isWithin(1e-9).of(DynamicCr.MAX)
    }

    @Test
    fun `a stronger CR only with the switch and not where meals often end in a low`() {
        assertThat(DynamicCrEngine.aim(group(CrSlot.DAY, 0.9), allowStronger = false)).isWithin(1e-9).of(1.0)
        assertThat(DynamicCrEngine.aim(group(CrSlot.DAY, 0.9), allowStronger = true)).isWithin(1e-9).of(0.9)
        assertThat(DynamicCrEngine.aim(group(CrSlot.DAY, 0.9, lows = 2), allowStronger = true)).isWithin(1e-9).of(1.0)
        assertThat(DynamicCrEngine.aim(group(CrSlot.DAY, 0.7), allowStronger = true)).isWithin(1e-9).of(DynamicCr.MIN)
    }

    @Test
    fun `the multiplier moves 5 percent at a time and only every 3 days`() {
        val groups = listOf(group(CrSlot.EVENING, 1.15))
        val first = DynamicCrEngine.update(null, groups, base, changedAt = 0L, now = 10 * day, allowStronger = false)
        assertThat(first.moved).isTrue()
        assertThat(first.hourly.multipliers[18]).isWithin(1e-9).of(1.05)
        assertThat(first.hourly.multipliers[12]).isWithin(1e-9).of(1.0)
        // One day later: no move.
        val held = DynamicCrEngine.update(first.hourly, groups, base, changedAt = 10 * day, now = 11 * day, allowStronger = false)
        assertThat(held.moved).isFalse()
        assertThat(held.hourly.multipliers[18]).isWithin(1e-9).of(1.05)
        // Three days later: the next step.
        val next = DynamicCrEngine.update(held.hourly, groups, base, changedAt = 10 * day, now = 13 * day, allowStronger = false)
        assertThat(next.hourly.multipliers[18]).isWithin(1e-9).of(1.10)
    }

    @Test
    fun `without an aim the multiplier stays, a changed profile CR starts again from 1`() {
        val learned = hourly(1.1)
        val stays = DynamicCrEngine.update(learned, emptyList(), base, changedAt = 0L, now = 10 * day, allowStronger = false)
        assertThat(stays.hourly.multipliers.all { it == 1.1 }).isTrue()
        assertThat(stays.moved).isFalse()
        // The CR was put into the profile (10 -> 11): the old multiplier would count it twice.
        val changed = DynamicCrEngine.update(learned, emptyList(), DoubleArray(24) { 11.0 }, changedAt = 0L, now = 10 * day, allowStronger = false)
        assertThat(changed.hourly.multipliers.all { it == 1.0 }).isTrue()
    }

    @Test
    fun `a stronger multiplier learned before goes back to 1 when the switch is turned off`() {
        val update = DynamicCrEngine.update(hourly(0.9), emptyList(), base, changedAt = 9 * day, now = 10 * day, allowStronger = false)
        assertThat(update.hourly.multipliers.all { it == 1.0 }).isTrue()
    }

    @Test
    fun `the night covers 22 to 6`() {
        assertThat(CrSlot.NIGHT.hours).containsExactly(22, 23, 0, 1, 2, 3, 4, 5).inOrder()
        assertThat(CrSlot.of(3)).isEqualTo(CrSlot.NIGHT)
        assertThat(CrSlot.of(6)).isEqualTo(CrSlot.MORNING)
        assertThat(CrSlot.entries.flatMap { it.hours }.toSet()).hasSize(24)
    }

    // The rule the loop and the wizard read the multipliers with.

    @Test
    fun `the text form keeps the values`() {
        val h = DynamicCr.Hourly(DoubleArray(24) { 1.0 + it / 1000.0 }, DoubleArray(24) { 8.0 + it })
        val back = DynamicCr.decode(DynamicCr.encode(h))!!
        assertThat(back.multipliers[23]).isWithin(1e-9).of(1.023)
        assertThat(back.baseCr[5]).isWithin(1e-9).of(13.0)
        assertThat(DynamicCr.decode("")).isNull()
        assertThat(DynamicCr.decode("1:2")).isNull()
    }

    @Test
    fun `the loop gets 1_0 when anything does not fit`() {
        val now = 100 * day
        fun m(h: DynamicCr.Hourly?, cr: Double = 10.0, at: Long = now - day, stronger: Boolean = true, low: Long? = null) =
            DynamicCr.forHour(h, 18, cr, at, now, stronger, low)
        assertThat(m(hourly(1.1)).multiplier).isWithin(1e-9).of(1.1)
        assertThat(m(null).multiplier).isEqualTo(1.0)
        assertThat(m(hourly(1.1), at = now - 15 * day).reason).isEqualTo("learned values too old")
        assertThat(m(hourly(1.1), cr = 11.0).reason).isEqualTo("profile CR changed since learned")
        assertThat(m(hourly(0.9), stronger = false).reason).isEqualTo("stronger CR not allowed")
        assertThat(m(hourly(0.9), low = 20L).reason).isEqualTo("low in the last 45 min")
        assertThat(m(hourly(0.9), low = 50L).multiplier).isWithin(1e-9).of(0.9)
        // A weaker CR also right after a low (less insulin).
        assertThat(m(hourly(1.1), low = 10L).multiplier).isWithin(1e-9).of(1.1)
        assertThat(m(hourly(2.0)).multiplier).isWithin(1e-9).of(DynamicCr.MAX)
    }

    // User 13.12.

    @Test
    fun `the learned value is kept for the overview when it is not used`() {
        val now = 100 * day
        val r = DynamicCr.forHour(hourly(0.9), 18, 10.0, now - day, now, allowStronger = false, minutesSinceLow = null)
        assertThat(r.multiplier).isEqualTo(1.0)
        assertThat(r.learned).isWithin(1e-9).of(0.9)
        val low = DynamicCr.forHour(hourly(0.9), 18, 10.0, now - day, now, allowStronger = true, minutesSinceLow = 10L)
        assertThat(low.learned).isWithin(1e-9).of(0.9)
        assertThat(DynamicCr.forHour(hourly(1.1), 18, 10.0, now - day, now, false, null).learned).isWithin(1e-9).of(1.1)
        assertThat(DynamicCr.forHour(null, 18, 10.0, now - day, now, false, null).learned).isEqualTo(1.0)
    }

    @Test
    fun `a switch percentage does not reset, a profile CR change does`() {
        // Learned against the profile CR 10 at 100 %. The loop passes CR in use x percentage / 100.
        val now = 100 * day
        val h = hourly(1.1)
        // 80 % switch: CR in use 12.5, at 100 % again 10.
        assertThat(DynamicCr.forHour(h, 18, 12.5 * 80 / 100.0, now - day, now, false, null).multiplier).isWithin(1e-9).of(1.1)
        // The profile CR itself is now 11: reset.
        assertThat(DynamicCr.forHour(h, 18, 11.0, now - day, now, false, null).multiplier).isEqualTo(1.0)
    }

    @Test
    fun `why the multiplier stands where it is`() {
        val now = 100 * day
        fun w(g: CrGroup?, stronger: Boolean = false, current: Double = 1.0, changedAt: Long = 0L) = DynamicCrEngine.why(g, stronger, current, changedAt, now)
        assertThat(w(null)).isEqualTo(CrLiveWhy.FEW_MEALS)
        assertThat(w(group(CrSlot.DAY, 1.1, meals = 3))).isEqualTo(CrLiveWhy.FEW_MEALS)
        assertThat(w(group(CrSlot.DAY, 1.1, confirmed = false))).isEqualTo(CrLiveWhy.NOT_CONFIRMED)
        assertThat(w(group(CrSlot.DAY, 1.1, drift = true))).isEqualTo(CrLiveWhy.DRIFT)
        assertThat(w(group(CrSlot.DAY, 1.1, confidence = Confidence.LOW))).isEqualTo(CrLiveWhy.LOW_CONFIDENCE)
        assertThat(w(group(CrSlot.DAY, 0.9))).isEqualTo(CrLiveWhy.STRONGER_OFF)
        assertThat(w(group(CrSlot.DAY, 0.9, lows = 3), stronger = true)).isEqualTo(CrLiveWhy.MANY_LOWS)
        assertThat(w(group(CrSlot.DAY, 1.1), current = 1.1)).isEqualTo(CrLiveWhy.AT_AIM)
        assertThat(w(group(CrSlot.DAY, 1.1), current = 1.05, changedAt = now - day)).isEqualTo(CrLiveWhy.WAITING)
        assertThat(w(group(CrSlot.DAY, 1.1), current = 1.05, changedAt = now - 4 * day)).isEqualTo(CrLiveWhy.MOVING)
    }
}
