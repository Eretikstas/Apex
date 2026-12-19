package app.aaps.plugins.aps.openAPSAIMI.effects

import app.aaps.core.interfaces.aps.AutosensResult
import app.aaps.core.interfaces.aps.CurrentTemp
import app.aaps.core.interfaces.aps.GlucoseStatusAIMI
import app.aaps.core.interfaces.aps.IobTotal
import app.aaps.core.interfaces.aps.MealData
import app.aaps.core.interfaces.aps.OapsProfileAimi
import app.aaps.plugins.aps.openAPSAIMI.model.PumpCaps
import app.aaps.core.interfaces.aps.RT
import app.aaps.core.keys.interfaces.TextRef
import app.aaps.core.interfaces.resources.TextResolver
import app.aaps.core.interfaces.ui.UiInteraction
import app.aaps.plugins.aps.openAPSAIMI.orchestration.AimiTickContext
import app.aaps.plugins.aps.openAPSAIMI.pkpd.zeroedAimiProfile
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import org.mockito.kotlin.mock

/**
 * The autosens target adjustment must reach the whole loop, not only the returned schedule.
 *
 * The block scales `min_bg`, `max_bg` and the target by the sensitivity ratio. It used to update
 * only the local values, so the dose arithmetic saw the new target while the plugin's own
 * `targetBg` field, read by the correction aggression gate, the hyper bands and the PK/PD targets,
 * kept the target from the branch above. These tests pin that the field is written too.
 *
 * The ratio the block scales by is `profile.measured_sensitivity_ratio`, the sensitivity the core
 * autosens measured from glucose deviations. It is not the AIMI tick's `autosensData.ratio`, which
 * is built from the insulin that was delivered, so `ctx` here carries a neutral 1.0 there and one
 * test pins that a delivery ratio of 2.0 moves nothing.
 */
class DecideBasalScheduleTargetWriteBackTest {

    private object StubText : TextResolver {
        override fun gs(ref: TextRef): String = "text"
        override fun gs(ref: TextRef, vararg args: Any?): String = "text"
        override fun gsNotLocalised(ref: TextRef): String = "text"
    }

    /** Records what the function writes back, and answers the rest with quiet values. */
    private class RecordingCalls(private var target: Float = 0f) : AimiBasalScheduleCalls {

        var writes = 0
            private set

        override fun maxSmb(): Double = 0.0
        override fun hourOfDay(): Int = 10
        override fun pumpSteps(): Pair<Double, Double> = 0.05 to 0.05
        override fun validateBasal(rate: Double, caps: PumpCaps): Double = rate
        override fun maxIob(): Double = 3.0
        override fun recentSteps5(): Int = 0
        override fun recentSteps10(): Int = 0
        override fun recentSteps30(): Int = 0
        override fun recentSteps180(): Int = 0
        override fun setTargetBg(value: Float) {
            target = value
            writes++
        }

        override fun targetBg(): Float = target
    }

    private fun profile(ratioAtMost: Double, measuredRatio: Double) = zeroedAimiProfile().copy(
        measured_sensitivity_ratio = measuredRatio,
        min_bg = 100.0,
        max_bg = 116.0,
        target_bg = 108.0,
        current_basal = 0.25,
        max_basal = 1.0,
        max_iob = 3.0,
        autosens_max = ratioAtMost,
        sensitivity_raises_target = true,
        temptargetSet = false,
    )

    private fun ctx(ratio: Double, profile: OapsProfileAimi) = AimiTickContext(
        glucoseStatus = GlucoseStatusAIMI(glucose = 200.0, delta = 0.0, shortAvgDelta = 0.0, longAvgDelta = 0.0, date = 1L),
        currentTemp = CurrentTemp(duration = 0, rate = 0.25, minutesrunning = 0),
        iobDataArray = arrayOf(IobTotal(time = 1L, iob = 0.0)),
        profile = profile,
        autosensData = AutosensResult(ratio = ratio),
        mealData = MealData(),
        microBolusAllowed = true,
        currentTime = 1_700_000_000_000L,
        flatBGsDetected = false,
        dynIsfMode = true,
        uiInteraction = mock<UiInteraction>(),
        extraDebug = "",
    )

    /**
     * No step data, no rise and a prediction above 120 send the tick to the plain branch, so the
     * target starts at the profile target and only the autosens block can move it.
     */
    private fun run(ratio: Double): Pair<Double, RecordingCalls> {
        val p = profile(ratioAtMost = 4.0, measuredRatio = ratio)
        val calls = RecordingCalls()
        val schedule = decideBasalSchedule(
            // Neutral on purpose: the delivery ratio must not reach the target.
            ctx = ctx(ratio = 1.0, profile = p),
            profile = p,
            rT = RT(runningDynamicIsf = true),
            glucoseStatus = GlucoseStatusAIMI(glucose = 200.0, delta = 0.0, shortAvgDelta = 0.0, longAvgDelta = 0.0, date = 1L),
            contextTargetOverride = null,
            bg = 200.0,
            predictedBg = 130.0f,
            combinedDelta = 0.0f,
            minAgo = 1.0,
            systemTime = 1_700_000_000_000L,
            bgTime = 1_700_000_000_000L,
            flatBGsDetected = false,
            honeymoon = false,
            circadianMinute = 0,
            circadianSecond = 0,
            texts = StubText,
            consoleLog = mutableListOf(),
            calls = calls,
            manualBoostActive = false,
        )
        return schedule.targetBg to calls
    }

    @Test
    fun `a sensitive ratio raises the target and writes it back`() {
        // (108 - 60) * 2.0 + 60 = 156
        val (scheduleTarget, calls) = run(ratio = 2.0)
        assertEquals(156.0, scheduleTarget, 0.001)
        assertEquals(156.0f, calls.targetBg(), 0.001f)
    }

    @Test
    fun `a neutral ratio leaves the profile target in both places`() {
        val (scheduleTarget, calls) = run(ratio = 1.0)
        assertEquals(108.0, scheduleTarget, 0.001)
        assertEquals(108.0f, calls.targetBg(), 0.001f)
    }

    @Test
    fun `the delivered insulin ratio does not move the target`() {
        // The tick's own ratio says "very sensitive" while nothing was measured. The block must not
        // read it: a ratio built from the insulin the loop gave would feed on its own output.
        val p = profile(ratioAtMost = 4.0, measuredRatio = 1.0)
        val calls = RecordingCalls()
        val schedule = decideBasalSchedule(
            ctx = ctx(ratio = 2.0, profile = p),
            profile = p,
            rT = RT(runningDynamicIsf = true),
            glucoseStatus = GlucoseStatusAIMI(glucose = 200.0, delta = 0.0, shortAvgDelta = 0.0, longAvgDelta = 0.0, date = 1L),
            contextTargetOverride = null,
            bg = 200.0,
            predictedBg = 130.0f,
            combinedDelta = 0.0f,
            minAgo = 0.0,
            systemTime = 1_700_000_000_000L,
            bgTime = 1_700_000_000_000L,
            flatBGsDetected = false,
            honeymoon = false,
            circadianMinute = 0,
            circadianSecond = 0,
            texts = StubText,
            consoleLog = mutableListOf(),
            calls = calls,
            manualBoostActive = false,
        )
        assertEquals(108.0, schedule.targetBg, 0.001)
        assertEquals(108.0f, calls.targetBg(), 0.001f)
    }

    @Test
    fun `a missing measurement leaves the profile basal alone`() {
        // Core has no reading yet. The basal must stay at the profile rate, not be divided by the
        // tick's delivery ratio, which here claims the person is twice as sensitive.
        val p = profile(ratioAtMost = 4.0, measuredRatio = 1.0).copy(measured_sensitivity_ratio = null)
        val calls = RecordingCalls()
        val schedule = decideBasalSchedule(
            ctx = ctx(ratio = 2.0, profile = p),
            profile = p,
            rT = RT(runningDynamicIsf = true),
            glucoseStatus = GlucoseStatusAIMI(glucose = 200.0, delta = 0.0, shortAvgDelta = 0.0, longAvgDelta = 0.0, date = 1L),
            contextTargetOverride = null,
            bg = 200.0,
            predictedBg = 130.0f,
            combinedDelta = 0.0f,
            minAgo = 0.0,
            systemTime = 1_700_000_000_000L,
            bgTime = 1_700_000_000_000L,
            flatBGsDetected = false,
            honeymoon = false,
            circadianMinute = 0,
            circadianSecond = 0,
            texts = StubText,
            consoleLog = mutableListOf(),
            calls = calls,
            manualBoostActive = false,
        )
        assertEquals(0.25, schedule.basal, 0.001)
    }

    /** Runs the plain branch with a context override and no autosens move. */
    private fun runWithOverride(override: Double?, tempTargetSet: Boolean): AimiBasalSchedule {
        val p = profile(ratioAtMost = 4.0, measuredRatio = 1.0).copy(temptargetSet = tempTargetSet)
        return decideBasalSchedule(
            ctx = ctx(ratio = 1.0, profile = p),
            profile = p,
            rT = RT(runningDynamicIsf = true),
            glucoseStatus = GlucoseStatusAIMI(glucose = 200.0, delta = 0.0, shortAvgDelta = 0.0, longAvgDelta = 0.0, date = 1L),
            contextTargetOverride = override,
            bg = 200.0,
            predictedBg = 130.0f,
            combinedDelta = 0.0f,
            minAgo = 0.0,
            systemTime = 1_700_000_000_000L,
            bgTime = 1_700_000_000_000L,
            flatBGsDetected = false,
            honeymoon = false,
            circadianMinute = 0,
            circadianSecond = 0,
            texts = StubText,
            consoleLog = mutableListOf(),
            calls = RecordingCalls(),
            manualBoostActive = false,
        )
    }

    @Test
    fun `a context raise moves the target as well as the band`() {
        // The sport override is a protective raise. It used to reach min_bg and max_bg only, which
        // left the working target below its own lower bound.
        val schedule = runWithOverride(override = 150.0, tempTargetSet = false)
        assertEquals(150.0, schedule.targetBg, 0.001)
        assertEquals(150.0, schedule.minBg, 0.001)
        assertEquals(150.0, schedule.maxBg, 0.001)
    }

    @Test
    fun `a context raise leaves a temp target alone`() {
        // A temp target is the explicit ask and wins, as it does in core AAPS. The band must not
        // drift away from it either.
        val schedule = runWithOverride(override = 150.0, tempTargetSet = true)
        assertEquals(108.0, schedule.targetBg, 0.001)
        assertEquals(100.0, schedule.minBg, 0.001)
        assertEquals(116.0, schedule.maxBg, 0.001)
    }

    @Test
    fun `the high end of the band follows a raised target`() {
        // The override raises the target past the profile high bound of 116, so max_bg has to
        // follow it. min_bg stays where the profile put it: it is the low side.
        val schedule = runWithOverride(override = 150.0, tempTargetSet = false)
        assertEquals(150.0, schedule.maxBg, 0.001)
        assertEquals(150.0, schedule.minBg, 0.001)
    }

    @Test
    fun `a band that is already in order is left alone`() {
        val schedule = runWithOverride(override = null, tempTargetSet = false)
        assertEquals(100.0, schedule.minBg, 0.001)
        assertEquals(116.0, schedule.maxBg, 0.001)
        assertEquals(108.0, schedule.targetBg, 0.001)
    }

    @Test
    fun `the schedule target and the written target never disagree`() {
        for (ratio in listOf(1.0, 1.27, 2.0, 2.71)) {
            val (scheduleTarget, calls) = run(ratio)
            assertEquals(scheduleTarget, calls.targetBg().toDouble(), 0.001, "ratio $ratio")
        }
    }

    @Test
    fun `a ratio that would overshoot stops at the ceiling`() {
        // (108 - 60) * 2.71 + 60 = 190, above the 166 ceiling.
        val (scheduleTarget, calls) = run(ratio = 2.71)
        assertEquals(PROTECTIVE_TARGET_CEILING_MGDL, scheduleTarget, 0.001)
        assertEquals(PROTECTIVE_TARGET_CEILING_MGDL.toFloat(), calls.targetBg(), 0.001f)
    }

    @Test
    fun `a huge ratio cannot push the target past the ceiling`() {
        for (ratio in listOf(3.0, 5.0, 20.0)) {
            val (scheduleTarget, _) = run(ratio)
            assertEquals(PROTECTIVE_TARGET_CEILING_MGDL, scheduleTarget, 0.001, "ratio $ratio")
        }
    }

    @Test
    fun `a raise below the ceiling is left alone`() {
        // (108 - 60) * 1.27 + 60 = 121, well under the ceiling.
        val (scheduleTarget, _) = run(ratio = 1.27)
        assertEquals(121.0, scheduleTarget, 0.001)
    }
}
