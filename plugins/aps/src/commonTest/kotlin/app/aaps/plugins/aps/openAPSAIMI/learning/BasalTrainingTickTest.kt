package app.aaps.plugins.aps.openAPSAIMI.learning

import app.aaps.plugins.aps.openAPSAIMI.BasalTrainingTick
import app.aaps.plugins.aps.openAPSAIMI.NoOpAapsLogger
import app.aaps.plugins.aps.openAPSAIMI.tpo.InMemoryAimiStorage
import kotlin.test.Test
import kotlin.test.assertEquals

class BasalTrainingTickTest {
    @Test
    fun lockoutExcludesAllWindowsAndNormalSamplingResumes() {
        val learner = BasalLearner(NoOpAapsLogger, InMemoryAimiStorage())
        fun sample(blocked: Boolean) = learner.process(185.0, 3.0, 25.0, 25.0, true, blocked)
        sample(false)
        val before = learner.statusSnapshot()
        repeat(42) { sample(true) }
        val during = learner.statusSnapshot()
        assertEquals(before.shortBufferCount, during.shortBufferCount)
        assertEquals(before.mediumBufferCount, during.mediumBufferCount)
        assertEquals(before.fastingSampleCount, during.fastingSampleCount)
        sample(false)
        val after = learner.statusSnapshot()
        assertEquals(before.shortBufferCount + 1, after.shortBufferCount)
        assertEquals(before.mediumBufferCount + 1, after.mediumBufferCount)
        assertEquals(before.fastingSampleCount + 1, after.fastingSampleCount)
    }

    @Test
    fun lastRowWinsAndTrainingFollowsExactlyOnce() {
        val events = mutableListOf<String>()
        val tick = BasalTrainingTick()
        fun flush(blocked: Boolean) = tick.flush(blocked, { events.add(it) }, { events.add("train") })
        flush(false)
        tick.stage("MAIN")
        tick.stage("FINAL")
        tick.stage("T3C")
        flush(false)
        flush(false)
        assertEquals(listOf("T3C", "train"), events)
    }

    @Test
    fun lockedRowIsDiscarded() {
        val tick = BasalTrainingTick()
        tick.stage("blocked")
        for (blocked in listOf(true, false)) {
            tick.flush(blocked, { error("unexpected write") }, { error("unexpected training") })
        }
    }
}
