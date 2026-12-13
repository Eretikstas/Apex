package app.aaps.plugins.learner.ai

import java.util.Locale

/** The device language, in its own name. AIMI asks the AI to answer in it. */
fun aimiDeviceLanguageName(): String = Locale.getDefault().displayLanguage

/** Sleeps [millis]; false when the thread was interrupted. */
fun aimiWaitMs(millis: Long): Boolean =
    try {
        Thread.sleep(millis)
        true
    } catch (interrupted: InterruptedException) {
        Thread.currentThread().interrupt()
        false
    }

/** The first [n] chars, without cutting a surrogate pair in half (as AIMI's `takeWholeChars`). */
fun String.takeWholeChars(n: Int): String {
    val cut = take(n)
    return if (cut.length < length && cut.lastOrNull()?.isHighSurrogate() == true) cut.dropLast(1) else cut
}
