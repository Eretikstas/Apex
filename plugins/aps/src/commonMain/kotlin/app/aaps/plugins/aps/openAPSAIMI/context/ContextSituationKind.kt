package app.aaps.plugins.aps.openAPSAIMI.context

import app.aaps.plugins.aps.openAPSAIMI.context.ContextIntent.Intensity
import kotlin.time.Duration
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.minutes

/**
 * Everyday situations of a young child, each with its own fixed lever table.
 *
 * Every situation here only LOWERS insulin:
 *  - [targetDeltaMgdl] is >= 0 (the target goes up or stays),
 *  - [isfFactor] is >= 1 (higher ISF = less insulin),
 *  - [crFactor] is <= 1 (less insulin for the same carbs),
 *  - [smbFactor] is <= 1, [extraIntervalMin] is >= 0, [suppressSmb] turns SMB off.
 *
 * There is NO basal field on purpose: a situation from this list can not change basal at all.
 * The policy always returns basalFactor = 1.00 for them (see `ContextSituationPolicy`).
 *
 * [intensity] is only a label for the screen and the logs. The levers come from the table.
 */
enum class SituationKind(
    val intensity: Intensity,
    val defaultDuration: Duration,
    val targetDeltaMgdl: Double,
    val isfFactor: Double,
    val crFactor: Double,
    val smbFactor: Float,
    val extraIntervalMin: Int,
    val suppressSmb: Boolean = false,
) {
    // Light movement: target +0.3 mmol/L
    SCOOTER(Intensity.LOW, 60.minutes, 5.4, 1.15, 0.90, 0.90f, 1),

    // Medium movement: target +0.5 mmol/L
    DANCE(Intensity.MEDIUM, 60.minutes, 9.0, 1.20, 0.85, 0.85f, 3),
    SKATING(Intensity.MEDIUM, 60.minutes, 9.0, 1.20, 0.85, 0.85f, 3),
    PLAYGROUND(Intensity.MEDIUM, 60.minutes, 9.0, 1.20, 0.85, 0.85f, 3),
    PE_CLASS(Intensity.MEDIUM, 45.minutes, 9.0, 1.20, 0.85, 0.85f, 3),

    // Strong movement: target +0.5 mmol/L
    POOL(Intensity.HIGH, 60.minutes, 9.0, 1.30, 0.80, 0.70f, 5),
    TRAMPOLINE(Intensity.HIGH, 45.minutes, 9.0, 1.30, 0.80, 0.70f, 5),
    BICYCLE(Intensity.HIGH, 60.minutes, 9.0, 1.30, 0.80, 0.70f, 5),

    // Own tables
    HEAT(Intensity.LOW, 4.hours, 5.4, 1.15, 0.95, 0.85f, 3),
    HOT_BATH(Intensity.LOW, 60.minutes, 5.4, 1.15, 0.95, 0.85f, 3),
    WINTER_PLAY(Intensity.LOW, 2.hours, 3.6, 1.05, 1.00, 0.92f, 1),

    // Not eating / vomiting: SMB off, target +0.5 mmol/L, ISF x1.15, food insulin unchanged.
    NOT_EATING(Intensity.MEDIUM, 6.hours, 9.0, 1.15, 1.00, 0.50f, 0, suppressSmb = true);

    init {
        require(targetDeltaMgdl >= 0.0) { "$name: a situation may not lower the target" }
        require(isfFactor >= 1.0) { "$name: a situation may not lower ISF" }
        require(crFactor <= 1.0) { "$name: a situation may not add food insulin" }
        require(smbFactor <= 1.0f) { "$name: a situation may not raise SMB" }
        require(extraIntervalMin >= 0) { "$name: a situation may not shorten the SMB interval" }
    }
}

/**
 * Labels for the journal and Nightscout. A label never changes the dose: it is kept out of the
 * context snapshot that the loop reads (see `ContextSnapshot.from`).
 */
enum class NoteKind(val defaultDuration: Duration) {
    CARTOONS(60.minutes),
    SLEEP(10.hours),
    KINDERGARTEN(8.hours),
    PARTY(3.hours),
    HYPO_TREATED(15.minutes),
}
