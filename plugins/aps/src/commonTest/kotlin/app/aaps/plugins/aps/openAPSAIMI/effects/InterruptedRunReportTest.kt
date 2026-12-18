package app.aaps.plugins.aps.openAPSAIMI.effects

import app.aaps.core.interfaces.aps.RT
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

/** The fields a loop run that a safety rule stopped early still reports. */
class InterruptedRunReportTest {

    private fun rt() = RT(runningDynamicIsf = true)

    @Test
    fun fillsTheEmptyFieldsOfAnInterruptedRun() {
        val rT = rt()
        InterruptedRunReport.fill(rT, targetBgMgdl = 99.0, cobGrams = 12.0, iobUnits = 0.48)
        assertEquals(99.0, rT.targetBG)
        assertEquals(12.0, rT.COB)
        assertEquals(0.48, rT.IOB)
    }

    /** A run that got far enough to write its own values keeps them. */
    @Test
    fun keepsValuesThatAreAlreadyThere() {
        val rT = rt()
        rT.targetBG = 110.0
        rT.COB = 0.0
        rT.IOB = 1.5
        InterruptedRunReport.fill(rT, targetBgMgdl = 99.0, cobGrams = 12.0, iobUnits = 0.48)
        assertEquals(110.0, rT.targetBG)
        assertEquals(0.0, rT.COB)
        assertEquals(1.5, rT.IOB)
    }

    @Test
    fun noCarbsOnBoardIsAValueAndIsWritten() {
        val rT = rt()
        InterruptedRunReport.fill(rT, targetBgMgdl = 99.0, cobGrams = 0.0, iobUnits = 0.0)
        assertEquals(0.0, rT.COB)
        assertEquals(0.0, rT.IOB)
    }

    @Test
    fun aMissingInsulinOnBoardIsLeftEmpty() {
        val rT = rt()
        InterruptedRunReport.fill(rT, targetBgMgdl = 99.0, cobGrams = 12.0, iobUnits = null)
        assertNull(rT.IOB)
    }

    /** Better no number than a broken one: the readers all check for a real number. */
    @Test
    fun valuesThatAreNotRealNumbersAreLeftEmpty() {
        val rT = rt()
        InterruptedRunReport.fill(rT, targetBgMgdl = Double.NaN, cobGrams = Double.NaN, iobUnits = Double.NaN)
        assertNull(rT.targetBG)
        assertNull(rT.COB)
        assertNull(rT.IOB)
    }

    @Test
    fun aTargetOfZeroIsLeftEmpty() {
        val rT = rt()
        InterruptedRunReport.fill(rT, targetBgMgdl = 0.0, cobGrams = 12.0, iobUnits = 0.48)
        assertNull(rT.targetBG)
    }
}
