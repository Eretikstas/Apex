package app.aaps.plugins.learner

import com.google.common.truth.Truth.assertThat
import org.junit.jupiter.api.Test

class SelfCheckEnginesTest {

    private val min = 60_000L
    private val day = 86_400_000L

    /** [days] days of 5 min steps from time 0; [bg] gives the glucose of each step time. */
    private fun steps(days: Int, bg: (Long) -> Double?): List<LearnerStep> =
        List(days * 288) { k -> LearnerStep(k * 5 * min, 0, 0, bg(k * 5 * min), 0.025, 0.0, 0.0, 30.0) }

    // Change audit -------------------------------------------------------------------------------------------------

    private val change = JournalEntry(10 * day, JournalKind.CR, "20", "18", "TestProfile")

    @Test
    fun `more time low after a change is worse`() {
        // Before: always 120. After: 1 step in 20 under 70 (5 %).
        val s = steps(16) { t -> if (t >= 10 * day && (t / (5 * min)) % 20 == 0L) 60.0 else 120.0 }
        val audit = ChangeAuditEngine.audit(change, s, now = 16 * day)
        assertThat(audit.verdict).isEqualTo(AuditVerdict.WORSE)
        assertThat(audit.daysAfter).isWithin(1e-9).of(5.0)
    }

    @Test
    fun `more time in range and no more lows is better`() {
        val s = steps(16) { t -> if (t < 10 * day && (t / (5 * min)) % 5 == 0L) 220.0 else 120.0 }
        assertThat(ChangeAuditEngine.audit(change, s, now = 16 * day).verdict).isEqualTo(AuditVerdict.BETTER)
    }

    @Test
    fun `the verdict waits for 3 days after the change`() {
        val s = steps(12) { 120.0 }
        assertThat(ChangeAuditEngine.audit(change, s, now = 12 * day).verdict).isEqualTo(AuditVerdict.WAIT)
        assertThat(ChangeAuditEngine.audit(change, steps(14) { 120.0 }, now = 14 * day).verdict).isEqualTo(AuditVerdict.SAME)
    }

    @Test
    fun `the last change that was not undone is audited, a switch is not`() {
        val journal = listOf(
            JournalEntry(1 * day, JournalKind.BASAL, "a", "b"),
            JournalEntry(2 * day, JournalKind.CR, "a", "b", undone = true),
            JournalEntry(3 * day, JournalKind.AIMI_BASAL_SWITCH, "off", "on"),
        )
        assertThat(ChangeAuditEngine.lastChange(journal, now = 5 * day)?.kind).isEqualTo(JournalKind.BASAL)
        assertThat(ChangeAuditEngine.lastChange(journal, now = 40 * day)).isNull()
    }

    // Prediction error -----------------------------------------------------------------------------------------------

    @Test
    fun `a loop that predicts 20 mg_dL too high shows a bias of 20`() {
        val s = steps(2) { 120.0 }
        val runs = List(100) { ApsRun(time = it * 5 * min, reason = "", predicted30Mgdl = 140.0) }
        val check = PredictionErrorEngine.check(runs, s)!!
        assertThat(check.biasMgdl).isWithin(1e-9).of(20.0)
        assertThat(check.maeMgdl).isWithin(1e-9).of(20.0)
        assertThat(check.n).isEqualTo(100)
    }

    @Test
    fun `too few runs give no prediction check`() {
        assertThat(PredictionErrorEngine.check(List(10) { ApsRun(it * 5 * min, "", predicted30Mgdl = 120.0) }, steps(1) { 120.0 })).isNull()
    }

    @Test
    fun `the prediction 30 minutes ahead is the lowest of the curves at that time`() {
        val t = 1000 * min
        val points = listOf(t + 30 * min to 100.0, t + 30 * min to 140.0, t + 30 * min to 120.0, t + 60 * min to 300.0)
        assertThat(PredictionErrorEngine.predicted30(t, points)).isEqualTo(100.0)
        assertThat(PredictionErrorEngine.predicted30(t, listOf(t to 100.0))).isNull()
    }

    // Delivery observer ----------------------------------------------------------------------------------------------

    @Test
    fun `an SMB asked and given, one asked and not given, one given without a request`() {
        val runs = listOf(
            ApsRun(0L, "", smbU = 0.3),
            ApsRun(60 * min, "", smbU = 0.2),
        )
        val boluses = listOf(BolusRecord(1 * min, 0.3, smb = true), BolusRecord(200 * min, 0.4, smb = true), BolusRecord(300 * min, 2.0, smb = false))
        val check = DeliveryCheckEngine.check(runs, boluses, emptyList())
        assertThat(check.smbAsked).isEqualTo(2)
        assertThat(check.smbMissed).isEqualTo(1)
        assertThat(check.smbExtra).isEqualTo(1)
        assertThat(check.problem).isTrue()
    }

    @Test
    fun `a temp basal asked counts as set when it started or was already running at that rate`() {
        val runs = listOf(
            ApsRun(0L, "", tempRequested = true, rate = 0.5, durationMin = 30),
            ApsRun(20 * min, "", tempRequested = true, rate = 0.5, durationMin = 30),
            ApsRun(100 * min, "", tempRequested = true, rate = 1.2, durationMin = 30),
        )
        val tbrs = listOf(TbrRecord(2 * min, 30 * min, 0.5, absolute = true), TbrRecord(101 * min, 30 * min, 0.3, absolute = true))
        val check = DeliveryCheckEngine.check(runs, emptyList(), tbrs)
        assertThat(check.tbrAsked).isEqualTo(3)
        assertThat(check.tbrMissed).isEqualTo(1)
    }

    @Test
    fun `everything found is no problem`() {
        val check = DeliveryCheckEngine.check(listOf(ApsRun(0L, "", smbU = 0.3)), listOf(BolusRecord(2 * min, 0.3, smb = true)), emptyList())
        assertThat(check.problem).isFalse()
    }

    @Test
    fun `one SMB is matched to one request only`() {
        // Two requests 3 min apart, one SMB between them: one request is missed, not both found.
        val runs = listOf(ApsRun(0L, "", smbU = 0.3), ApsRun(3 * min, "", smbU = 0.3))
        val check = DeliveryCheckEngine.check(runs, listOf(BolusRecord(2 * min, 0.3, smb = true)), emptyList())
        assertThat(check.smbMissed).isEqualTo(1)
        assertThat(check.smbExtra).isEqualTo(0)
    }

    @Test
    fun `a found SMB with another dose is counted`() {
        val runs = listOf(ApsRun(0L, "", smbU = 0.5), ApsRun(60 * min, "", smbU = 0.5))
        val boluses = listOf(BolusRecord(1 * min, 0.2, smb = true), BolusRecord(61 * min, 0.55, smb = true))
        val check = DeliveryCheckEngine.check(runs, boluses, emptyList())
        assertThat(check.smbMissed).isEqualTo(0)
        assertThat(check.smbDoseDiffers).isEqualTo(1)
        assertThat(check.problem).isTrue()
    }

    @Test
    fun `the pump and Nightscout stages are counted from the record ids`() {
        val runs = listOf(ApsRun(0L, "", smbU = 0.3), ApsRun(60 * min, "", smbU = 0.3), ApsRun(120 * min, "", smbU = 0.3))
        val boluses = listOf(
            BolusRecord(1 * min, 0.3, smb = true, pumpConfirmed = true, nsSynced = true),
            BolusRecord(61 * min, 0.3, smb = true, pumpConfirmed = false, nsSynced = false),
            BolusRecord(121 * min, 0.3, smb = true, pumpConfirmed = true, nsSynced = false),
        )
        val check = DeliveryCheckEngine.check(runs, boluses, emptyList())
        assertThat(check.notPumpConfirmed).isEqualTo(1)
        assertThat(check.notNsSynced).isEqualTo(2)
        // Not in Nightscout alone is no problem (Nightscout can be off); no pump confirmation is.
        assertThat(check.problem).isTrue()
        assertThat(DeliveryCheckEngine.check(runs.take(1) + runs.last(), listOf(boluses[0], boluses[2]), emptyList()).problem).isFalse()
    }

    @Test
    fun `an SMB at the edge of the checked time is not counted as without a request`() {
        // The request of this SMB was before the checked time.
        val check = DeliveryCheckEngine.check(listOf(ApsRun(60 * min, "", smbU = 0.3)), listOf(BolusRecord(2 * min, 0.3, smb = true), BolusRecord(61 * min, 0.3, smb = true)), emptyList(), since = 0L, until = 100 * min)
        assertThat(check.smbExtra).isEqualTo(0)
    }
}
