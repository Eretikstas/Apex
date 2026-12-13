package app.aaps.plugins.learner

import app.aaps.core.interfaces.logging.AAPSLogger
import app.aaps.core.interfaces.logging.LTag
import app.aaps.core.interfaces.utils.DateUtil

/**
 * Copies the learner's important hints to Nightscout (user 13.12): written as an announcement, which AAPS uploads like
 * any other therapy event, so the family sees it on the iPhone. Only text: no insulin, no carbs, no profile change, and
 * it has no effect on IOB, COB or the loop. The same kind of hint ([key]) is not sent again within [GAP_MS] (a restart of
 * the app, a hint put on every tick), unless [always] is set (each split bolus step is its own event).
 */
class NsHints(
    private val store: LearnerStore,
    private val history: LearnerHistory,
    private val dateUtil: DateUtil,
    private val aapsLogger: AAPSLogger,
) {

    suspend fun send(key: String, text: String, always: Boolean = false) {
        if (!store.nsHintsOn) return
        val now = dateUtil.now()
        val sent = store.nsHintsSent
        if (!always && sent[key]?.let { now - it < GAP_MS } == true) return
        store.nsHintsSent = sent.filterValues { now - it < GAP_MS } + (key to now)
        runCatching { history.announce(text, now) }.onFailure { aapsLogger.error(LTag.APS, "Learner: hint to Nightscout failed", it) }
    }

    companion object {

        const val GAP_MS = 6 * 3_600_000L
    }
}
