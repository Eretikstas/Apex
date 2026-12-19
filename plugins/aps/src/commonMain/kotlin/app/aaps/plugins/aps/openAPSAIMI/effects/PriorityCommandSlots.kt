package app.aaps.plugins.aps.openAPSAIMI.effects

import app.aaps.core.interfaces.aps.RT

/**
 * The dose slots of a loop result, kept across the blanking of `rT` before the final engine path.
 *
 * An early block of the loop can already have put a dose in the result. The run then blanks `rT` to build a
 * clean enactment slice, so those slots have to be saved first and written back afterwards.
 *
 * `insulinReq` belongs to this set. It used to be zeroed by the blanking and never put back, so a run that
 * delivered an SMB still reported "insulin required 0". Measured on the 2026-12-19 logs: of 35 loops with
 * glucose at or above 10 mmol/L and the guard prediction above target, 33 reported zero, and 20 loops
 * delivered an SMB while the field said zero. The field is not only a report: `SmbRunReader` in
 * `:plugins:aimi-learning` rebuilds the SMB baseline for the learners from the stored value, so a zero there
 * teaches the learners a dose that was never asked for.
 */
data class PriorityCommandSlots(
    val units: Double?,
    val rate: Double?,
    val durationMin: Int?,
    val insulinReq: Double?,
) {

    companion object {

        /** Reads the slots of [rT] as they stand. */
        fun save(rT: RT) = PriorityCommandSlots(
            units = rT.units,
            rate = rT.rate,
            durationMin = rT.duration,
            insulinReq = rT.insulinReq,
        )
    }

    /** Writes the saved slots back into [rT], over whatever the blanking left there. */
    fun restoreInto(rT: RT) {
        rT.units = units
        rT.rate = rate
        rT.duration = durationMin
        rT.insulinReq = insulinReq
    }
}
