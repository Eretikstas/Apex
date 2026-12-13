package app.aaps.plugins.learner.ai.utils

import android.content.Context
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import java.io.File

/**
 * Where the AIMI files of our port live (the auditor journal). AIMI picked a folder in Documents with several fallbacks;
 * here it is the app's own external folder `AIMI`, or the internal one when there is no external storage. Both are
 * private to the app and are removed with it.
 */
@SingleIn(AppScope::class)
class AimiStorageHelper @Inject constructor(private val context: Context) {

    fun appScopedExternalDir(): File? = context.getExternalFilesDir(null)

    fun getAimiDirectory(): File =
        (context.getExternalFilesDir(DIR) ?: File(context.filesDir, DIR)).also { if (!it.exists()) it.mkdirs() }

    fun getAimiFile(filename: String): File = File(getAimiDirectory(), filename)

    fun getAimiFile(subdirectory: String, filename: String): File =
        File(getAimiDirectory(), subdirectory).also { if (!it.exists()) it.mkdirs() }.let { File(it, filename) }

    fun getHealthReport(): String {
        val dir = getAimiDirectory()
        return "AIMI dir: ${dir.absolutePath} exists=${dir.exists()} writable=${dir.canWrite()}"
    }

    private companion object {

        const val DIR = "AIMI"
    }
}
