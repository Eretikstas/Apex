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
    private fun situation(k: SituationKind) =
        ContextIntent.Situation(startTimeMs = now - 5 * minute, durationMs = hour, intensity = k.intensity, kind = k)
    private fun note(k: NoteKind) = ContextIntent.Note(startTimeMs = now - 5 * minute, durationMs = hour, kind = k)

    private val parser = ContextParser(NoOpAapsLogger)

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
        ) + SituationKind.entries.map { Row(it.name, 108.0, snap(situation(it))) } +
            NoteKind.entries.map { Row("note " + it.name, 108.0, snap(note(it))) }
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

    // ---------------------------------------------------------------------------------------------
    // v11: 12 child situations + 5 labels
    // ---------------------------------------------------------------------------------------------

    @Test
    fun there_are_12_situations_and_5_labels_with_buttons() {
        assertEquals(12, SituationKind.entries.size)
        assertEquals(5, NoteKind.entries.size)
        // every kind has exactly one button
        for (k in SituationKind.entries) assertEquals(1, ContextPreset.ALL_PRESETS.count { it.type.situation == k }, k.name)
        for (k in NoteKind.entries) assertEquals(1, ContextPreset.ALL_PRESETS.count { it.type.note == k }, k.name)
    }

    @Test
    fun basal_factor_of_every_situation_is_exactly_one() {
        // Each situation alone, at low, normal and high BG.
        for (k in SituationKind.entries) {
            for (bg in listOf(65.0, 108.0, 250.0)) {
                val l = ContextSituationPolicy.leversFor(snap(situation(k)), bg)
                assertEquals(1.0, l.basalFactor, 0.0, "basal must stay x1.00 for ${k.name} at bg $bg")
                val adj = ContextSituationPolicy.adjustProfile(childProfile, l)
                assertEquals(childProfile.basalProfileUph, adj.basalProfileUph, 0.0, "basal rate changed by ${k.name}")
            }
        }
        // All 12 together.
        val all = snap(*SituationKind.entries.map { situation(it) }.toTypedArray())
        assertEquals(1.0, ContextSituationPolicy.leversFor(all, 108.0).basalFactor, 0.0)
        assertEquals(1.0, ContextSituationPolicy.SITUATION_BASAL_FACTOR, 0.0)
    }

    @Test
    fun every_situation_only_lowers_insulin() {
        for (k in SituationKind.entries) {
            for (bg in listOf(65.0, 108.0, 250.0)) {
                val s = snap(situation(k))
                val l = ContextSituationPolicy.leversFor(s, bg)
                assertTrue(l.isfFactor >= 1.0, "${k.name}: ISF may not go down")
                assertTrue(l.targetDeltaMgdl > 0.0, "${k.name}: target must go up")
                assertTrue(l.crFactor <= 1.0, "${k.name}: food insulin may not go up")
                val inf = engine.computeInfluence(s, bg, 1.0, 0.0)
                assertTrue(inf.smbFactorClamp < 1.0f, "${k.name}: SMB must go down")
                assertTrue(inf.extraIntervalMin >= 0, "${k.name}: interval may not get shorter")
                assertFalse(inf.preferBasal, "${k.name}: no preferBasal, so no 150 mg/dL sport target")
            }
        }
    }

    @Test
    fun situations_match_the_v11_table() {
        fun check(k: SituationKind, target: Double, isf: Double, cr: Double, smb: Float, interval: Int) {
            val s = snap(situation(k))
            val l = ContextSituationPolicy.leversFor(s, 150.0)
            assertEquals(target, l.targetDeltaMgdl, 0.001, "${k.name} target")
            assertEquals(isf, l.isfFactor, 0.001, "${k.name} ISF")
            assertEquals(cr, l.crFactor, 0.001, "${k.name} CR")
            val inf = engine.computeInfluence(s, 150.0, 0.0, 0.0)
            assertEquals(smb, inf.smbFactorClamp, 0.001f, "${k.name} SMB")
            assertEquals(interval, inf.extraIntervalMin, "${k.name} interval")
        }
        check(SituationKind.SCOOTER, 5.4, 1.15, 0.90, 0.90f, 1)
        for (k in listOf(SituationKind.DANCE, SituationKind.SKATING, SituationKind.PLAYGROUND, SituationKind.PE_CLASS))
            check(k, 9.0, 1.20, 0.85, 0.85f, 3)
        for (k in listOf(SituationKind.POOL, SituationKind.TRAMPOLINE, SituationKind.BICYCLE))
            check(k, 9.0, 1.30, 0.80, 0.70f, 5)
        check(SituationKind.HEAT, 5.4, 1.15, 0.95, 0.85f, 3)
        check(SituationKind.HOT_BATH, 5.4, 1.15, 0.95, 0.85f, 3)
        check(SituationKind.WINTER_PLAY, 3.6, 1.05, 1.00, 0.92f, 1)
    }

    @Test
    fun not_eating_turns_smb_off() {
        val s = snap(situation(SituationKind.NOT_EATING))
        val inf = engine.computeInfluence(s, 150.0, 0.0, 0.0)
        assertTrue(inf.suppressSmb, "not eating must turn SMB off")
        val l = ContextSituationPolicy.leversFor(s, 150.0)
        assertEquals(9.0, l.targetDeltaMgdl, 0.001)
        assertEquals(1.15, l.isfFactor, 0.001)
        assertEquals(1.0, l.crFactor, 0.001)
        assertEquals(1.0, l.basalFactor, 0.0)
    }

    @Test
    fun labels_change_nothing() {
        for (k in NoteKind.entries) {
            val s = snap(note(k))
            // A label is not an active intent, so the loop sees "no context": no SMB ceiling, no target,
            // no ISF, no SMB or interval change (DecideContextModule only acts when intentCount > 0).
            assertEquals(0, s.intentCount, k.name)
            assertEquals(SituationLevers.NEUTRAL, ContextSituationPolicy.leversFor(s, 108.0), k.name)
            val inf = engine.computeInfluence(s, 108.0, 0.0, 0.0)
            assertEquals(1.0f, inf.smbFactorClamp, k.name)
            assertEquals(0, inf.extraIntervalMin, k.name)
            assertFalse(inf.suppressSmb, k.name)
            assertEquals(null, inf.smbCeilingU, k.name)
        }
        // A label next to a situation does not change what the situation does.
        val alone = snap(situation(SituationKind.POOL))
        val withLabels = snap(situation(SituationKind.POOL), *NoteKind.entries.map { note(it) }.toTypedArray())
        assertEquals(ContextSituationPolicy.leversFor(alone, 108.0), ContextSituationPolicy.leversFor(withLabels, 108.0))
        assertEquals(engine.computeInfluence(alone, 108.0, 0.0, 0.0), engine.computeInfluence(withLabels, 108.0, 0.0, 0.0))
    }

    @Test
    fun hypo_protection_wins_over_any_situation() {
        val hypoAlone = snap(hypo())
        val hypoLevers = ContextSituationPolicy.leversFor(hypoAlone, 80.0)
        val hypoInf = engine.computeInfluence(hypoAlone, 80.0, 0.0, 0.0)
        for (k in SituationKind.entries) {
            val s = snap(hypo(), situation(k))
            val l = ContextSituationPolicy.leversFor(s, 80.0)
            val inf = engine.computeInfluence(s, 80.0, 0.0, 0.0)
            assertTrue(inf.suppressSmb, "${k.name}: hypo SMB-off must stay")
            assertTrue(inf.preferBasal, "${k.name}: hypo preferBasal must stay")
            assertTrue(inf.smbFactorClamp <= hypoInf.smbFactorClamp, "${k.name}: SMB may not grow")
            assertTrue(inf.extraIntervalMin >= hypoInf.extraIntervalMin, "${k.name}: interval may not shrink")
            assertTrue(l.basalFactor <= hypoLevers.basalFactor, "${k.name}: the hypo basal cut must stay")
            assertTrue(l.isfFactor >= hypoLevers.isfFactor, "${k.name}: ISF may not go down")
            assertTrue(l.targetDeltaMgdl >= hypoLevers.targetDeltaMgdl, "${k.name}: target may not go down")
            assertTrue(l.crFactor <= hypoLevers.crFactor, "${k.name}: food insulin may not go up")
        }
    }

    @Test
    fun old_presets_keep_their_basal_cut() {
        // v11 does not weaken any protection that was there before.
        assertTrue(ContextSituationPolicy.leversFor(snap(hypo()), 108.0).basalFactor <= 0.40)
        assertTrue(ContextSituationPolicy.leversFor(snap(activity(Intensity.HIGH)), 108.0).basalFactor <= 0.50)
    }

    @Test
    fun buttons_build_the_right_intent() {
        for (preset in ContextPreset.ALL_PRESETS) {
            val intent = parser.parsePreset(preset)
            val sit = preset.type.situation
            val nt = preset.type.note
            when {
                sit != null -> assertEquals(sit, (intent as ContextIntent.Situation).kind)
                nt != null  -> assertEquals(nt, (intent as ContextIntent.Note).kind)
                else        -> assertFalse(intent is ContextIntent.Situation || intent is ContextIntent.Note)
            }
        }
    }

    @Test
    fun russian_text_finds_the_situations_and_labels() {
        fun kinds(text: String) = parser.parse(text).filterIsInstance<ContextIntent.Situation>().map { it.kind }.toSet()
        fun notes(text: String) = parser.parse(text).filterIsInstance<ContextIntent.Note>().map { it.kind }.toSet()
        assertEquals(setOf(SituationKind.SCOOTER), kinds("Катается на самокате"))
        assertEquals(setOf(SituationKind.POOL), kinds("Бассейн 45 мин"))
        assertEquals(45L * minute, parser.parse("Бассейн 45 мин").first().durationMs)
        assertEquals(setOf(SituationKind.BICYCLE), kinds("едем на велике"))
        assertEquals(emptySet(), kinds("великолепный день"))
        assertEquals(setOf(SituationKind.NOT_EATING), kinds("Рвота с утра, не ест"))
        assertEquals(setOf(SituationKind.HEAT), kinds("сегодня жара"))
        assertEquals(emptySet(), kinds("пожарная машина"))
        assertEquals(setOf(SituationKind.WINTER_PLAY), kinds("катаемся на санках"))
        assertEquals(setOf(SituationKind.TRAMPOLINE, SituationKind.DANCE), kinds("батут и танцы"))
        assertEquals(setOf(NoteKind.CARTOONS), notes("смотрит мультики"))
        assertEquals(setOf(NoteKind.KINDERGARTEN), notes("ушла в садик"))
        assertEquals(setOf(NoteKind.SLEEP), notes("дневной сон"))
        assertEquals(emptySet(), notes("персона"))
    }

    @Test
    fun situations_and_labels_come_back_from_nightscout() {
        val s = ContextIntentDeserializer.deserialize(
            """{"type":"Situation","kind":"POOL","int":"HIGH","dur":3600000,"start":$now,"conf":1.0}""", NoOpAapsLogger
        )
        assertEquals(SituationKind.POOL, (s as ContextIntent.Situation).kind)
        val n = ContextIntentDeserializer.deserialize(
            """{"type":"Note","kind":"SLEEP","dur":3600000,"start":$now,"conf":1.0}""", NoOpAapsLogger
        )
        assertEquals(NoteKind.SLEEP, (n as ContextIntent.Note).kind)
    }
}
