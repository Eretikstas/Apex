package app.aaps.plugins.learner

/**
 * Our addition (docs/OUR_CHANGES.md): puts the learner on the quick launch toolbar of the main screen once, so it opens
 * with one tap (user 11.12). It is done once per phone: a user who takes it off the toolbar later keeps it off.
 *
 * Works on the stored toolbar text (`StringNonKey.QuickLaunchActions`, a compact JSON array written by
 * `QuickLaunchSerializer`) without a JSON library: the learner entry goes just before the toolbar config button.
 */
object LearnerQuickLaunch {

    /** The toolbar entry of this plugin: the toolbar finds a plugin by its class name. */
    const val ENTRY = "{\"type\":\"plugin\",\"id\":\"LearnerPlugin\"}"

    private const val CONFIG = "{\"type\":\"quick_launch_config\"}"

    /** The toolbar text with the learner added, or null when it is there already or the text is not a JSON array. */
    fun withLearner(json: String): String? {
        val text = json.trim()
        if (text.contains("\"LearnerPlugin\"")) return null
        if (!text.startsWith("[") || !text.endsWith("]")) return null
        val configAt = text.indexOf(CONFIG)
        if (configAt >= 0) return text.substring(0, configAt) + ENTRY + "," + text.substring(configAt)
        val body = text.substring(1, text.length - 1).trim()
        return if (body.isEmpty()) "[$ENTRY]" else "[$body,$ENTRY]"
    }
}
