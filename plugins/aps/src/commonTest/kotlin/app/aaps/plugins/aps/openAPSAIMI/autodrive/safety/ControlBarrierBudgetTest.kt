package app.aaps.plugins.aps.openAPSAIMI.autodrive.safety

import app.aaps.core.interfaces.logging.AAPSLogger
import app.aaps.core.interfaces.logging.LTag
import app.aaps.plugins.aps.openAPSAIMI.NoOpAapsLogger
import app.aaps.plugins.aps.openAPSAIMI.autodrive.models.AutoDriveCommand
import app.aaps.plugins.aps.openAPSAIMI.autodrive.models.AutoDriveState
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class ControlBarrierBudgetTest {

    private class Log : AAPSLogger by NoOpAapsLogger {
        val lines = mutableListOf<String>()
        override fun debug(tag: LTag, message: String) { lines += message }
    }

    private fun state(maxIob: Double = 60.0) = AutoDriveState(
        bg = 150.0,
        bgVelocity = -1.0,
        iob = 2.0,
        estimatedSI = 45.0 / 10000.0,
        estimatedRa = 1.0,
        physiologicalStressMask = DoubleArray(0),
        maxIOB = maxIob,
    )

    private fun request(smb: Double = 6.0, tbr: Double = 1.2) = AutoDriveCommand(
        scheduledMicroBolus = smb, temporaryBasalRate = tbr, isSafe = true, reason = "test",
    )

    @Test
    fun theFiveMinuteBasalShareIsSubtractedOnce() {
        for (rate in listOf(0.0, 0.6, 1.2)) {
            val log = Log()
            val shield = ControlBarrierShield(log)
            val out = shield.enforce(request(tbr = rate), state(), profileBasal = 1.0, observationId = 12345L)
            val diag = assertNotNull(shield.lastDiagnostics)
            val budget = assertNotNull(diag.budget)
            val safe = assertNotNull(diag.safeU)
            assertTrue(safe > 0.2)
            assertEquals(rate / 12.0, budget.requestedTbrU5m, 1e-10)
            assertEquals(minOf(rate, 1.0) / 12.0, budget.barrierTbrU5m, 1e-10)
            assertEquals(safe - budget.barrierTbrU5m, budget.remainingSmbBudgetU!!, 1e-10)
            assertEquals(budget.remainingSmbBudgetU!!, out.scheduledMicroBolus, 1e-10)
            assertEquals(safe, out.scheduledMicroBolus + out.temporaryBasalRate / 12.0, 1e-10)
            val line = log.lines.single { it.startsWith("CBF_BUDGET ") }
            assertTrue("tick=12345 mode=production" in line)
            assertTrue("requestedSmbU=" in line && "requestedTbrU5m=" in line && "remainingSmbBudgetU=" in line)
        }
    }

    @Test
    fun anUnrestrictedRequestKeepsBothParts() {
        val shield = ControlBarrierShield(NoOpAapsLogger)
        val request = request(smb = 0.01, tbr = 0.12)
        val out = shield.enforce(request, state(), profileBasal = 1.0)
        val diag = assertNotNull(shield.lastDiagnostics)
        val budget = assertNotNull(diag.budget)
        assertNull(diag.safeU)
        assertNull(budget.remainingSmbBudgetU)
        assertEquals(request.scheduledMicroBolus, out.scheduledMicroBolus)
        assertEquals(request.temporaryBasalRate, out.temporaryBasalRate)
    }

    @Test
    fun maxIobIsReportedAsASeparateCap() {
        val shield = ControlBarrierShield(NoOpAapsLogger)
        val out = shield.enforce(request(), state(maxIob = 2.1), profileBasal = 1.0)
        val budget = assertNotNull(assertNotNull(shield.lastDiagnostics).budget)
        assertTrue(budget.barrierSmbU > budget.finalSmbU)
        assertEquals(0.1, budget.maxIobRoomU, 1e-10)
        assertEquals(0.1, budget.finalSmbU + budget.finalTbrU5m, 1e-10)
        assertEquals(out.scheduledMicroBolus, budget.finalSmbU)
        assertEquals(out.temporaryBasalRate / 12.0, budget.finalTbrU5m)
    }

    @Test
    fun aShadowCallIsMarkedInTheLog() {
        val log = Log()
        ControlBarrierShield(log).enforce(request(), state(), profileBasal = 1.0, siMetabolicOverride = 0.005)
        assertTrue("mode=shadow" in log.lines.single { it.startsWith("CBF_BUDGET ") })
    }
}
