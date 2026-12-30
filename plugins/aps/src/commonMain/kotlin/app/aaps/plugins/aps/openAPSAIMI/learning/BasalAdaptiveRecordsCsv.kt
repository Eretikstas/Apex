package app.aaps.plugins.aps.openAPSAIMI.learning

import app.aaps.plugins.aps.openAPSAIMI.ml.SmbRefinementFeatureSchema
import app.aaps.plugins.aps.openAPSAIMI.utils.AimiPath
import app.aaps.plugins.aps.openAPSAIMI.utils.AimiStorage

/** The file with the training rows of the basal learner: its header, and how a row gets in. */
internal class BasalAdaptiveRecordsCsv(private val storage: AimiStorage) {

    /**
     * CSV header: legacy columns, then the physio-context columns (mirror of the SMB schema), then the
     * causal columns of [BasalCsvSchema]. New columns are always appended at the end so an old row
     * stays readable: the parser matches by name, and a name it cannot find is "unknown", not zero.
     */
    private val header: String =
        "timestamp,bg,eventualBg,basal,target,accel,duraMin,duraAvg,iob,t3cAgg,basalScale," +
            (SmbRefinementFeatureSchema.latentFeatureNames +
                SmbRefinementFeatureSchema.modeFeatureNames +
                SmbRefinementFeatureSchema.causalFeatureNames +
                BasalCsvSchema.causalColumns).joinToString(",") +
            // The scaling decision of the tick. Appended last, after every existing block, so a row
            // written before this change keeps parsing: the parser reads by name and guards on the
            // required block only. `basalScale` is NOT replaced; it still holds the heuristic
            // fallback the trainer anchors on today. See BasalNeuralLearner.recordRow.
            ",appliedBasalMultiplier,hMult,nMult,nSource"

    /**
     * Adds one row, which ends with a line break. The row goes in even when the header could not be
     * brought up to date: an old header only hides the newest columns, a dropped row is lost for good.
     * The next tick tries the header again.
     */
    fun append(row: String): Boolean {
        val file = storage.file(FILE_NAME)
        ensureCsvSchema(file)
        return storage.appendText(file, row)
    }

    /**
     * Makes the first line the current header. Old rows keep their width; the parser reads by column
     * name, so a column they do not have is read as absent.
     *
     * A read that fails must never look like an empty file. The storage answers an empty list, a null
     * first line and a size of 0 when it cannot read, and the header used to be written alone then: one
     * failed read replaced the whole training history. So nothing here truncates the file. With no first
     * line the header is appended, which is right for an empty file and loses nothing in any other. The
     * replaced header goes through [AimiStorage.rewriteLines], which swaps in a finished copy.
     */
    private fun ensureCsvSchema(file: AimiPath) {
        if (!storage.exists(file)) {
            storage.appendText(file, header + "\n")
            return
        }
        val firstLine = storage.readFirstLine(file)
        if (firstLine == header) return
        if (firstLine == null) {
            if (storage.sizeBytes(file) == 0L) storage.appendText(file, header + "\n")
            return
        }
        val lines = storage.readLines(file).toMutableList()
        // There is a first line, so an empty list is a failed read. The rows are still on disk.
        if (lines.isEmpty()) return
        lines[0] = header
        storage.rewriteLines(file, storage.file(TMP_FILE_NAME), lines.asSequence())
    }

    internal companion object {

        const val FILE_NAME = "basal_adaptive_records.csv"

        /** The copy the header rewrite is built in. The backup manager picks files by name, so it says tmp. */
        const val TMP_FILE_NAME = "basal_adaptive_records_tmp.csv"
    }
}
