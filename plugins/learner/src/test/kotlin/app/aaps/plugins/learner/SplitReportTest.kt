package app.aaps.plugins.learner

import com.google.common.truth.Truth.assertThat
import org.junit.jupiter.api.Test

class SplitReportTest {

    private val min = 60_000L
    private val hour = 60 * min
    private val t0 = 1_000_000 * min

    private fun meal(at: Long, type: MealType = MealType.NORMAL) = SplitMeal(at, type, 30.0, 2.0, 1.2)

    /** A meal at [at] whose 4 hours had [low] and [high] as lowest and highest sensor value. */
    private fun outcome(at: Long, low: Double, high: Double, type: MealType = MealType.NORMAL) =
        SplitOutcome(meal(at, type), 120.0, 110.0, low, high)

    @Test
    fun `the outcome reads 2 and 4 hours, lowest and highest`() {
        val glucose = (0..48).map { t0 + it * 5 * min to (100.0 + it) } // rises 1 mg/dL every 5 min
        val o = SplitReport.outcome(meal(t0), glucose, t0 + 5 * hour)
        assertThat(o.bg2hMgdl).isWithin(1e-9).of(124.0)
        assertThat(o.bg4hMgdl).isWithin(1e-9).of(148.0)
        assertThat(o.minMgdl).isWithin(1e-9).of(100.0)
        assertThat(o.maxMgdl).isWithin(1e-9).of(148.0)
        // not 4 hours yet: no lowest/highest, no 4 h value
        val early = SplitReport.outcome(meal(t0), glucose, t0 + 3 * hour)
        assertThat(early.bg4hMgdl).isNull()
        assertThat(early.minMgdl).isNull()
        assertThat(early.bg2hMgdl).isNotNull()
    }

    @Test
    fun `no proposal under 5 meals`() {
        val list = (0 until 4).map { outcome(t0 + it * 24 * hour, 60.0, 150.0) }
        assertThat(SplitReport.proposals(list) { 12 }).isEmpty()
    }

    @Test
    fun `lows after a quarter of the meals propose a smaller first part`() {
        val list = (0 until 8).map { outcome(t0 + it * 24 * hour, if (it < 2) 65.0 else 90.0, 150.0) }
        val p = SplitReport.proposals(list) { 12 }
        // all day and the day part (all at noon)
        assertThat(p.map { it.part }).containsExactly(null, DayPart.DAY)
        assertThat(p[0].from).isWithin(1e-9).of(0.6)
        assertThat(p[0].to).isWithin(1e-9).of(0.5)
        assertThat(p[0].lowPct).isEqualTo(25)
    }

    @Test
    fun `highs without lows propose a bigger first part, mixed results propose nothing`() {
        val highs = (0 until 6).map { outcome(t0 + it * 24 * hour, 90.0, 220.0, MealType.SLOW) }
        val p = SplitReport.proposals(highs) { 8 }
        assertThat(p.map { it.part }).containsExactly(null, DayPart.MORNING)
        assertThat(p[0].to).isWithin(1e-9).of(0.6)
        val mixed = (0 until 10).map { outcome(t0 + it * 24 * hour, if (it == 0) 65.0 else 90.0, 220.0) }
        assertThat(SplitReport.proposals(mixed) { 8 }).isEmpty()
    }

    @Test
    fun `fast meals get no proposal, the log keeps 60 days`() {
        val fast = (0 until 6).map { outcome(t0 + it * 24 * hour, 60.0, 220.0, MealType.FAST) }
        assertThat(SplitReport.proposals(fast) { 12 }).isEmpty()
        val log = listOf(meal(t0), meal(t0 + 70 * 24 * hour))
        val now = t0 + 71 * 24 * hour
        val out = SplitReport.upsert(log, meal(t0 + 70 * 24 * hour).copy(end = SplitEnd.GIVEN), now)
        assertThat(out).hasSize(1)
        assertThat(out[0].end).isEqualTo(SplitEnd.GIVEN)
    }

    @Test
    fun `day parts by hour`() {
        assertThat(SplitReport.partOf(5)).isEqualTo(DayPart.MORNING)
        assertThat(SplitReport.partOf(11)).isEqualTo(DayPart.DAY)
        assertThat(SplitReport.partOf(22)).isEqualTo(DayPart.EVENING)
        assertThat(SplitReport.partOf(23)).isEqualTo(DayPart.NIGHT)
        assertThat(SplitReport.partOf(3)).isEqualTo(DayPart.NIGHT)
    }
}
