package app.aaps.plugins.aps.openAPSAIMI

/** MAIN, FINAL and T3C can all report a rate. Only the last row belongs in the training set. */
internal class BasalTrainingTick {
    private var pending: String? = null

    fun stage(row: String) {
        pending = row
    }

    fun flush(blocked: Boolean, write: (String) -> Unit, train: () -> Unit) {
        val row = pending ?: return
        pending = null
        if (blocked) return
        write(row)
        train()
    }
}
