package app.aaps.core.interfaces.aps

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * PAI (peak activity insulin) is reported in typed fields so it can be measured in Nightscout.
 *
 * The console log of the loop never reaches the device status document, so a free text line there
 * can not be counted or charted after the fact. These fields do reach it, through [RT.serialize],
 * and this test holds that: a rename or a dropped field breaks here instead of quietly leaving
 * Nightscout with no PAI record again.
 */
class RtPaiExportTest {

    private fun rtWithPai(): RT = RT(runningDynamicIsf = false).apply {
        paiState = "SOFT"
        paiFactor = 0.85
        paiIsfBefore = 216.0
        paiIsfAfter = 183.6
        paiIobPeakMinutes = 62.0
    }

    @Test
    fun `the written JSON carries every PAI field`() {
        val json = rtWithPai().serialize()

        assertTrue(json.contains("\"paiState\":\"SOFT\""), json)
        assertTrue(json.contains("\"paiFactor\":0.85"), json)
        assertTrue(json.contains("\"paiIsfBefore\":216.0"), json)
        assertTrue(json.contains("\"paiIsfAfter\":183.6"), json)
        assertTrue(json.contains("\"paiIobPeakMinutes\":62.0"), json)
    }

    @Test
    fun `a written PAI record reads back the same`() {
        val back = RT.deserialize(rtWithPai().serialize())

        assertEquals("SOFT", back.paiState)
        assertEquals(0.85, back.paiFactor)
        assertEquals(216.0, back.paiIsfBefore)
        assertEquals(183.6, back.paiIsfAfter)
        assertEquals(62.0, back.paiIobPeakMinutes)
    }

    @Test
    fun `a tick without PAI writes no PAI value`() {
        // A loop build that never ran PAI must not look like PAI held ISF at 1.0: the reader has to
        // be able to tell "PAI did nothing" from "this record has no PAI at all".
        val back = RT.deserialize(RT(runningDynamicIsf = false).serialize())

        assertNull(back.paiState)
        assertNull(back.paiFactor)
        assertNull(back.paiIsfBefore)
        assertNull(back.paiIsfAfter)
        assertNull(back.paiIobPeakMinutes)
    }

    @Test
    fun `an unknown PAI state still reads back`() {
        // Nightscout holds records written by older and newer builds at the same time. A state name
        // this build does not know must not fail the whole document.
        val json = RT(runningDynamicIsf = false).apply { paiState = "SOME_FUTURE_STATE" }.serialize()

        assertEquals("SOME_FUTURE_STATE", RT.deserialize(json).paiState)
    }
}
