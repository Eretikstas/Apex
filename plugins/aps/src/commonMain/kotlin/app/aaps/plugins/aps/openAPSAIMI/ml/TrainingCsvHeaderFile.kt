package app.aaps.plugins.aps.openAPSAIMI.ml

import app.aaps.plugins.aps.openAPSAIMI.utils.AimiPath
import app.aaps.plugins.aps.openAPSAIMI.utils.AimiStorage

/**
 * Storage-port half of [TrainingCsvHeader]: rewrite the first line of a CSV on disk.
 *
 * Lives next to [TrainingCsvHeader.apply] in commonMain: it names no platform type, it only drives the
 * [AimiStorage] port. Its caller is `AimiTrainingCsvWriter`, which is shared code as well.
 *
 * Any I/O problem is thrown to the caller, which is expected to log it and carry on: a header that
 * could not be fixed must never stop a row from being written.
 *
 * A read that fails must never look like an empty file: the storage answers an empty list and a size of
 * 0 for both, and writing the header alone then would erase every training row. So nothing here
 * truncates the file, and a failed read is thrown like any other I/O problem.
 */
internal fun TrainingCsvHeader.ensureCurrent(storage: AimiStorage, path: AimiPath, headerLine: String): TrainingCsvHeader.Outcome {
    val exists = storage.exists(path)
    if (!exists) storage.createParentDirectories(path)
    val stored = if (exists) storage.readLines(path) else null
    if (exists && stored.isNullOrEmpty()) {
        check(storage.sizeBytes(path) == 0L && storage.readFirstLine(path) == null) { "The training file could not be read" }
    }
    val applied = TrainingCsvHeader.apply(stored, headerLine)
    val done = when (applied.outcome) {
        TrainingCsvHeader.Outcome.ALREADY_CURRENT -> true
        TrainingCsvHeader.Outcome.CREATED         -> storage.appendText(path, applied.lines.first() + "\n")
        TrainingCsvHeader.Outcome.REPLACED        -> storage.rewriteLines(path, storage.sibling(path, ".tmp"), applied.lines.asSequence())
    }
    check(done) { "The training file header could not be written" }
    return applied.outcome
}
