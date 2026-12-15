package app.aaps.plugins.aps.openAPSAIMI.context

import app.aaps.plugins.aps.openAPSAIMI.NoOpAapsLogger
import app.aaps.plugins.aps.openAPSAIMI.context.ContextIntent.Intensity
import app.aaps.plugins.aps.openAPSAIMI.model.LoopProfile
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * Bench for the AIMI Context situations. Runs the real [ContextInfluenceEngine] (SMB, interval,
 * suppress) together with the new [ContextSituationPolicy] (ISF, target, CR, basal, weight-tied
 * SMB ceiling) over every intent and intensity, and checks the design invariants:
 *  - movement / hypo recovery give less insulin and a higher (or equal) target,
 *  - illness at low BG is protective, not more insulin,
 *  - a basal cut always wins over an illness raise,
 *  - every lever stays inside its hard child-safe clamp,
 *  - the SMB ceiling grows with weight,
 *  - the interval adds to the configured value and respects the cap and the low-BG floor.
 *
 * Virtual child: target 108 mg/dL (6.0 mmol/L), ISF 216 mg/dL/U (12 mmol/U), basal 0.20 U/h.
 */
class ContextSituationBenchTest {

    private val now = 1_800_000_000_000L
    private val minute = 60_000L
    private val hour = 60 * minute

    private val engine = ContextInfluenceEngine(NoOpAapsLogger)

    private val childProfile = LoopProfile(
        targetMgdl = 108.0,
        isfMgdlPerU = 216.0,
        basalProfileUph = 0.20,
        lgsThreshold = 72.0,
    )

    private fun snap(vararg intents: ContextIntent) = ContextSnapshot.from(now, intents.toList())
    private fun activity(i: Intensity) = ContextIntent.Activity(startTimeMs = now - 10 * minute, durationMs = hour, intensity = i)
    private fun hypo() = ContextIntent.HypoRecovery(startTimeMs = now - 5 * minute, intensity = Intensity.HIGH)
    private fun illness(i: Intensity) = ContextIntent.Illness(startTimeMs = now - hour, durationMs = 24 * hour, intensity = i)
    private fun stress(i: Intensity) = ContextIntent.Stress(startTimeMs = now - hour, durationMs = 2 * hour, intensity = i)

    @Test
    fun no_context_is_neutral() {
        val s = snap()
        val levers = ContextSituationPolicy.leversFor(s, 108.0)
        assertEquals(SituationLevers.NEUTRAL, levers)
        assertEquals(childProfile, ContextSituationPolicy.adjustProfile(childProfile, levers))
        val influence = engine.computeInfluence(s, 108.0, 0.0, 0.0)
        assertEquals(1.0f, influence.smbFactorClamp)
        assertFalse(influence.suppressSmb)
    }

    @Test
    fun cancelling_a_situation_resets_everything_to_neutral() {
        // Situation active: levers and engine both move away from neutral.
        val active = snap(activity(Intensity.HIGH))
        assertTrue(ContextSituationPolicy.leversFor(active, 108.0) != SituationLevers.NEUTRAL)
        assertTrue(engine.computeInfluence(active, 108.0, 0.0, 0.0).smbFactorClamp < 1.0f)

        // Cancelled / cleared: the snapshot has no active intents again (same as removeIntent / clearAll
        // in the AIMI Context screen). Everything must snap straight back to neutral, no lingering effect.
        val cancelled = snap()
        val levers = ContextSituationPolicy.leversFor(cancelled, 108.0)
        assertEquals(SituationLevers.NEUTRAL, levers)
        assertEquals(childProfile, ContextSituationPolicy.adjustProfile(childProfile, levers))
        val influence = engine.computeInfluence(cancelled, 108.0, 0.0, 0.0)
        assertEquals(1.0f, influence.smbFactorClamp)
        assertFalse(influence.suppressSmb)
        assertEquals(0, influence.extraIntervalMin)
    }

    @Test
    fun activity_gives_less_insulin_and_higher_target() {
        val s = snap(activity(Intensity.MEDIUM))
        val levers = ContextSituationPolicy.leversFor(s, 108.0)
        assertTrue(levers.isfFactor > 1.0, "activity should raise ISF (less insulin)")
        assertTrue(levers.targetDeltaMgdl > 0.0, "activity should raise target")
        assertTrue(levers.basalFactor < 1.0, "activity should cut basal")
        assertTrue(levers.crFactor < 1.0, "activity needs less insulin for the same food")

        val influence = engine.computeInfluence(s, 108.0, 0.0, 0.0)
        assertTrue(influence.smbFactorClamp < 1.0f, "activity should shrink SMB")

        val adjusted = ContextSituationPolicy.adjustProfile(childProfile, levers)
        assertTrue(adjusted.isfMgdlPerU > childProfile.isfMgdlPerU)
        assertTrue(adjusted.targetMgdl > childProfile.targetMgdl)
        assertTrue(adjusted.basalProfileUph < childProfile.basalProfileUph)
    }

    @Test
    fun stronger_activity_cuts_more_basal() {
        val low = ContextSituationPolicy.leversFor(snap(activity(Intensity.LOW)), 108.0).basalFactor
        val medium = ContextSituationPolicy.leversFor(snap(activity(Intensity.MEDIUM)), 108.0).basalFactor
        val high = ContextSituationPolicy.leversFor(snap(activity(Intensity.HIGH)), 108.0).basalFactor
        assertTrue(high < medium, "high activity cuts more basal than medium")
        assertTrue(medium < low, "medium activity cuts more basal than low")
    }

    @Test
    fun hypo_recovery_suppresses_smb_and_protects() {
        val s = snap(hypo())
        val influence = engine.computeInfluence(s, 108.0, 0.0, 0.0)
        assertTrue(influence.suppressSmb, "hypo recovery must turn SMB off")
        val levers = ContextSituationPolicy.leversFor(s, 108.0)
        assertTrue(levers.basalFactor <= 0.40, "hypo recovery must cut basal hard")
        assertTrue(levers.targetDeltaMgdl > 0.0, "hypo recovery must raise target")
    }

    @Test
    fun illness_at_low_bg_is_protective_not_more_insulin() {
        val lowBg = ContextSituationPolicy.leversFor(snap(illness(Intensity.MEDIUM)), 90.0)
        assertTrue(lowBg.isfFactor >= 1.0, "illness at low BG must not give more insulin")
        assertTrue(lowBg.basalFactor <= 1.0, "illness at low BG must not raise basal")

        val highBg = ContextSituationPolicy.leversFor(snap(illness(Intensity.MEDIUM)), 200.0)
        assertTrue(highBg.isfFactor < 1.0, "illness at high BG may add insulin (resistance)")
        assertTrue(highBg.basalFactor >= 1.0, "illness at high BG may raise basal")
    }

    @Test
    fun basal_cut_always_wins_over_illness_raise() {
        // Activity cuts basal, illness at high BG would raise it: the cut must win.
        val levers = ContextSituationPolicy.leversFor(snap(activity(Intensity.HIGH), illness(Intensity.MEDIUM)), 200.0)
        assertTrue(levers.basalFactor < 1.0, "a basal cut must override an illness raise")
    }

    @Test
    fun smb_ceiling_grows_with_weight() {
        assertEquals(0.50, ContextSituationPolicy.smbCeilingU(25.0), 0.001)
        assertEquals(0.80, ContextSituationPolicy.smbCeilingU(40.0), 0.001)
        assertTrue(ContextSituationPolicy.smbCeilingU(40.0) > ContextSituationPolicy.smbCeilingU(25.0))
        assertTrue(ContextSituationPolicy.smbCeilingU(300.0) <= ContextSituationPolicy.SMB_CEIL_MAX_U)
        assertTrue(ContextSituationPolicy.smbCeilingU(1.0) >= ContextSituationPolicy.SMB_CEIL_MIN_U)
    }

    @Test
    fun interval_adds_to_configured_and_respects_caps() {
        assertEquals(8, ContextSituationPolicy.effectiveIntervalMin(configuredMin = 3, extraMin = 5, bgMgdl = 150.0))
        assertEquals(10, ContextSituationPolicy.effectiveIntervalMin(configuredMin = 8, extraMin = 5, bgMgdl = 150.0))
        assertEquals(5, ContextSituationPolicy.effectiveIntervalMin(configuredMin = 3, extraMin = 5, bgMgdl = 100.0))
    }

    @Test
    fun every_intent_and_intensity_stays_within_clamps() {
        for (i in Intensity.entries) {
            for (bg in listOf(72.0, 108.0, 200.0)) {
                val snapshots = listOf(snap(activity(i)), snap(illness(i)), snap(stress(i)), snap(hypo()))
                for (s in snapshots) {
                    val l = ContextSituationPolicy.leversFor(s, bg)
                    assertTrue(l.isfFactor in SituationLevers.ISF_MIN..SituationLevers.ISF_MAX)
                    assertTrue(l.targetDeltaMgdl in SituationLevers.TARGET_DELTA_MIN..SituationLevers.TARGET_DELTA_MAX)
                    assertTrue(l.crFactor in SituationLevers.CR_MIN..SituationLevers.CR_MAX)
                    assertTrue(l.basalFactor in SituationLevers.BASAL_MIN..SituationLevers.BASAL_MAX)
                    // the adjusted target never drops below the absolute floor
                    val adj = ContextSituationPolicy.adjustProfile(childProfile, l)
                    assertTrue(adj.targetMgdl >= ContextSituationPolicy.TARGET_ABS_FLOOR_MGDL)
                    // the real engine keeps SMB inside its own clamp
                    val inf = engine.computeInfluence(s, bg, 1.0, 20.0)
                    assertTrue(inf.smbFactorClamp in 0.50f..1.10f)
                    assertTrue(inf.extraIntervalMin in 0..10)
                }
            }
        }
    }

    @Test
    fun bench_table_prints() {
        data class Row(val name: String, val bg: Double, val s: ContextSnapshot)
        val rows = listOf(
            Row("no context", 108.0, snap()),
            Row("activity LOW", 108.0, snap(activity(Intensity.LOW))),
            Row("activity MEDIUM", 108.0, snap(activity(Intensity.MEDIUM))),
            Row("activity HIGH", 108.0, snap(activity(Intensity.HIGH))),
            Row("activity EXTREME", 108.0, snap(activity(Intensity.EXTREME))),
            Row("hypo recovery", 108.0, snap(hypo())),
            Row("illness low BG", 90.0, snap(illness(Intensity.MEDIUM))),
            Row("illness high BG", 200.0, snap(illness(Intensity.MEDIUM))),
            Row("stress high BG", 200.0, snap(stress(Intensity.HIGH))),
        )
        println("=== AIMI context situation bench (child: target 6.0, ISF 12 mmol/U, basal 0.20) ===")
        println("situation        | smb x | supp | isf x | d target mg/dL | basal x | interval(cfg 3)")
        for (r in rows) {
            val inf = engine.computeInfluence(r.s, r.bg, 0.0, 0.0)
            val l = ContextSituationPolicy.leversFor(r.s, r.bg)
            val interval = ContextSituationPolicy.effectiveIntervalMin(3, inf.extraIntervalMin, r.bg)
            fun f2(v: Double) = ((v * 100).toInt() / 100.0).toString()
            fun f2f(v: Float) = ((v * 100).toInt() / 100.0).toString()
            println(
                r.name.padEnd(16) + " | " +
                    f2f(inf.smbFactorClamp).padEnd(5) + " | " +
                    (if (inf.suppressSmb) "yes" else "no").padEnd(4) + " | " +
                    f2(l.isfFactor).padEnd(5) + " | " +
                    f2(l.targetDeltaMgdl).padEnd(14) + " | " +
                    f2(l.basalFactor).padEnd(7) + " | " +
                    "${interval}m"
            )
        }
    }
}
