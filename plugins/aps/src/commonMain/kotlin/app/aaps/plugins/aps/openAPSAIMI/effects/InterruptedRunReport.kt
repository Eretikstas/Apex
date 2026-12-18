package app.aaps.plugins.aps.openAPSAIMI.effects

import app.aaps.core.interfaces.aps.RT

/**
 * The report-only fields of a loop run that a safety rule stopped early.
 *
 * `targetBG`, `IOB` and `COB` are written near the end of the loop. A low glucose suspend, a hard brake or
 * the meal advisor can stop the run long before that, and the result then goes to Nightscout and to the
 * clients without them, so the overview, the widget and the watch show no target and no insulin on board
 * for that run. This writes the tick's own inputs into the empty fields.
 *
 * IOB and COB are the same values the normal path writes. The target is not: the normal path writes the one
 * the basal schedule worked out, and a run that stops early never reaches that schedule, so the target in
 * force is written instead. On such a run the overview and the widget therefore show no "target adjusted"
 * mark, which is right - nothing adjusted it.
 *
 * A field that already holds a value is kept, and a value that is not a real number is left out. Nothing
 * here reaches a dose: `deliverAt` is not written on purpose, because the SMB pump command reads that one.
 */
object InterruptedRunReport {

    /**
     * @param targetBgMgdl the target in force: the profile target with a temp target applied. A run that
     *   stops early never reaches the basal schedule that would adjust it.
     * @param cobGrams the carbs on board of this tick.
     * @param iobUnits the insulin on board of this tick, null when the tick has none.
     */
    fun fill(rT: RT, targetBgMgdl: Double, cobGrams: Double, iobUnits: Double?) {
        if (rT.targetBG == null) rT.targetBG = targetBgMgdl.takeIf { it.isFinite() && it > 0.0 }
        if (rT.COB == null) rT.COB = cobGrams.takeIf { it.isFinite() && it >= 0.0 }
        if (rT.IOB == null) rT.IOB = iobUnits?.takeIf { it.isFinite() }
    }
}
