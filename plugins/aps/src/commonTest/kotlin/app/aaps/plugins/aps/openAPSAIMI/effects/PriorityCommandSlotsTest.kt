package app.aaps.plugins.aps.openAPSAIMI.effects

import app.aaps.core.interfaces.aps.APSResult
import app.aaps.core.interfaces.aps.RT
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

/**
 * The dose slots must survive the blanking of the result before the final engine path. `insulinReq` used to
 * be lost there, so a run that delivered an SMB reported "insulin required 0".
 */
class PriorityCommandSlotsTest {

    private fun newRt(
        units: Double? = null,
        rate: Double? = null,
        duration: Int? = null,
        insulinReq: Double? = null,
    ) = RT(
        algorithm = APSResult.Algorithm.AIMI,
        runningDynamicIsf = false,
        units = units,
        rate = rate,
        duration = duration,
        insulinReq = insulinReq,
    )

    private fun blank(rT: RT) {
        rT.units = null
        rT.rate = null
        rT.duration = null
        rT.insulinReq = 0.0
    }

    @Test
    fun theInsulinRequestSurvivesTheBlanking() {
        val rT = newRt(units = 0.2, rate = 0.5, duration = 30, insulinReq = 0.2)
        val saved = PriorityCommandSlots.save(rT)
        blank(rT)
        assertEquals(0.0, rT.insulinReq)
        saved.restoreInto(rT)
        assertEquals(0.2, rT.insulinReq)
        assertEquals(0.2, rT.units)
        assertEquals(0.5, rT.rate)
        assertEquals(30, rT.duration)
    }

    @Test
    fun anEmptySlotStaysEmpty() {
        val rT = newRt()
        val saved = PriorityCommandSlots.save(rT)
        rT.units = 0.3
        rT.insulinReq = 0.3
        saved.restoreInto(rT)
        assertNull(rT.units)
        assertNull(rT.rate)
        assertNull(rT.duration)
        assertNull(rT.insulinReq)
    }
}
