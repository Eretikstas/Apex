package app.aaps.pump.apex.pulse

import app.aaps.pump.apex.link.ApexConnection
import app.aaps.pump.apex.manager.ApexManager
import app.aaps.pump.apex.pulse.HeartbeatOverdue.Companion.isOverdue
import app.aaps.pump.apex.state.ApexPumpState
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.mockito.kotlin.doReturn
import org.mockito.kotlin.mock

/** When the watch asks the pump: two periods and a little more with nothing read, then once a period. */
class HeartbeatOverdueTest {

    private val minute = 60_000L
    private val start = 1_000_000_000L

    @Test
    fun `a status read within two periods and the slack is not overdue`() {
        val last = start + 10 * minute
        assertFalse(isOverdue(last + 10 * minute + HeartbeatOverdue.SLACK_MS - 1, last, start, 0L, 5 * minute))
        assertTrue(isOverdue(last + 10 * minute + HeartbeatOverdue.SLACK_MS, last, start, 0L, 5 * minute))
    }

    @Test
    fun `the period the user chose sets the wait - two minutes are overdue after four and the slack`() {
        val last = start + 10 * minute
        assertFalse(isOverdue(last + 4 * minute, last, start, 0L, 2 * minute))
        assertTrue(isOverdue(last + 4 * minute + HeartbeatOverdue.SLACK_MS, last, start, 0L, 2 * minute))
    }

    @Test
    fun `with nothing read yet the wait counts from when the watch began`() {
        assertFalse(isOverdue(start + 5 * minute, 0L, start, 0L, 5 * minute))
        assertTrue(isOverdue(start + 11 * minute, 0L, start, 0L, 5 * minute))
    }

    @Test
    fun `once asked, the pump is asked again no sooner than one period later`() {
        val asked = start + 11 * minute
        assertFalse(isOverdue(asked + 4 * minute, 0L, start, asked, 5 * minute))
        assertTrue(isOverdue(asked + 5 * minute, 0L, start, asked, 5 * minute))
    }

    @Test
    fun `a status read after the ask ends the watch until the next overdue`() {
        val asked = start + 11 * minute
        val read = asked + minute
        assertFalse(isOverdue(read + 5 * minute, read, start, asked, 5 * minute))
    }

    /** Heartbeat frames kept coming while nothing was read for 34 minutes: the watch must not take the frames for reads. */
    @Test
    fun `frames that read nothing do not hold the watch off`() {
        val now = System.currentTimeMillis()
        val state = mock<ApexPumpState> {
            on { lastHeartbeatAtMs } doReturn now
            on { lastConnection } doReturn now - 34 * minute
        }
        val manager = mock<ApexManager> { on { heartbeatPeriodMinutes() } doReturn 5 }
        val connection = mock<ApexConnection> {
            on { isConfigured } doReturn true
            on { isPasswordEntered } doReturn true
        }
        val watch = HeartbeatOverdue(mock(), state, manager, connection, mock(), mock())
        watch.start(now - 60 * minute)
        assertTrue(watch.check(now))
        assertFalse(watch.check(now + minute))
    }
}
