package app.aaps.plugins.aps.openAPSAIMI.effects

import app.aaps.plugins.aps.openAPSAIMI.context.SituationKind
import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * A situation moves TWO levers that meet again in the carb sensitivity factor (CSF).
 *
 * `CSF = ISF / CR`, in mg/dL per gram: how much the loop thinks one gram raises glucose.
 * A situation raises ISF (less insulin) and lowers the food-insulin factor, which RAISES the
 * carb ratio. The two moves nearly cancel in CSF, so the loop keeps reading carbs the same way
 * while it doses less insulin. That near-cancelling is a property of the lever table, not of the
 * code, so nothing warns when a table edit breaks it. This test is that warning.
 *
 * Why the direction matters: CSF is a property of the food and of the child's absorption, not of
 * insulin sensitivity. A CSF that climbs makes the loop expect a bigger rise from the same grams,
 * which asks for MORE insulin. A protective situation must not do that by much, so the climb is
 * bounded here.
 *
 * The bound is on the ratio `CSF_after / CSF_before`, which equals `isfFactor * crFactor` and does
 * not depend on the profile. The profile numbers below only make the table readable.
 */
class ContextCarbRatioCsfTest {

    /** A school-age profile, only so the printed table shows real numbers. */
    private val profileIsfMgdlPerU = 220.0
    private val profileCrGPerU = 15.0

    /**
     * Highest CSF climb any situation may cause. 1.15 is where [SituationKind.NOT_EATING] sits
     * today (ISF x1.15 with the food insulin unchanged), and it is safe only because that
     * situation also turns SMB off. Nothing else comes near it.
     */
    private val maxCsfClimb = 1.15

    private fun csfRatio(kind: SituationKind): Double {
        val isfAfter = profileIsfMgdlPerU * kind.isfFactor
        val crAfter = ContextCarbRatio.newCarbRatio(profileCrGPerU, kind.crFactor) ?: profileCrGPerU
        val before = profileIsfMgdlPerU / profileCrGPerU
        val after = isfAfter / crAfter
        return after / before
    }

    @Test
    fun the_carb_ratio_moves_the_opposite_way_to_the_food_insulin() {
        SituationKind.entries.filter { it.crFactor < 1.0 }.forEach { kind ->
            val updated = ContextCarbRatio.newCarbRatio(profileCrGPerU, kind.crFactor)
            assertNotNull(updated, "${kind.name}: a factor below 1.0 must give a new carb ratio")
            assertTrue(
                updated > profileCrGPerU,
                "${kind.name}: food insulin x${kind.crFactor} must RAISE the carb ratio, was $updated",
            )
        }
    }

    @Test
    fun a_situation_that_leaves_food_insulin_alone_leaves_the_carb_ratio_alone() {
        SituationKind.entries.filter { it.crFactor == 1.0 }.forEach { kind ->
            assertTrue(
                ContextCarbRatio.newCarbRatio(profileCrGPerU, kind.crFactor) == null,
                "${kind.name}: food insulin x1.00 must change nothing",
            )
        }
    }

    @Test
    fun no_situation_lets_the_carb_reading_climb_too_far() {
        SituationKind.entries.forEach { kind ->
            val ratio = csfRatio(kind)
            assertTrue(
                ratio <= maxCsfClimb + 1e-9,
                "${kind.name}: CSF climbs x$ratio, over the $maxCsfClimb bound. " +
                    "Raising ISF without lowering food insulin by as much makes the loop expect a " +
                    "bigger rise from the same grams, which asks for more insulin.",
            )
        }
    }

    @Test
    fun the_only_situation_near_the_bound_also_turns_smb_off() {
        SituationKind.entries
            .filter { csfRatio(it) > 1.10 }
            .forEach { kind ->
                assertTrue(
                    kind.suppressSmb,
                    "${kind.name}: CSF climbs x${csfRatio(kind)}, which is allowed only while the " +
                        "situation turns SMB off. Lower isfFactor, or lower crFactor as well.",
                )
            }
    }

    @Test
    fun the_movement_situations_keep_the_carb_reading_almost_unchanged() {
        val movement = listOf(
            SituationKind.SCOOTER,
            SituationKind.DANCE,
            SituationKind.SKATING,
            SituationKind.PLAYGROUND,
            SituationKind.PE_CLASS,
            SituationKind.POOL,
            SituationKind.TRAMPOLINE,
            SituationKind.BICYCLE,
        )
        movement.forEach { kind ->
            val ratio = csfRatio(kind)
            assertTrue(
                abs(ratio - 1.0) <= 0.05,
                "${kind.name}: CSF moves x$ratio. A movement situation should lower the insulin, " +
                    "not change how the loop reads carbs (expected within 5 %).",
            )
        }
    }

    @Test
    fun csf_table_prints() {
        val before = profileIsfMgdlPerU / profileCrGPerU
        println("Context situation -> carb reading (profile ISF $profileIsfMgdlPerU, CR $profileCrGPerU g/U)")
        println("kind              ISFx   foodInsx  CR g/U   CSF mg/dL/g  CSFx   SMB off")
        SituationKind.entries.forEach { kind ->
            val crAfter = ContextCarbRatio.newCarbRatio(profileCrGPerU, kind.crFactor) ?: profileCrGPerU
            val after = (profileIsfMgdlPerU * kind.isfFactor) / crAfter
            println(
                kind.name.padEnd(17) +
                    kind.isfFactor.toString().padEnd(7) +
                    kind.crFactor.toString().padEnd(10) +
                    fmt(crAfter).padEnd(9) +
                    "${fmt(before)} -> ${fmt(after)}".padEnd(16) +
                    fmt(after / before).padEnd(7) +
                    kind.suppressSmb,
            )
        }
    }

    private fun fmt(value: Double): String {
        val scaled = (value * 100.0).toLong()
        return "${scaled / 100}.${(scaled % 100).toString().padStart(2, '0')}"
    }
}
