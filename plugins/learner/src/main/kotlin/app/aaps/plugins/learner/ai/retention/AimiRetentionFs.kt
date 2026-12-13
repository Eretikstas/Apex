package app.aaps.plugins.learner.ai.retention

import app.aaps.plugins.learner.ai.utils.AimiPath
import java.io.File
import java.nio.file.Files
import java.nio.file.StandardCopyOption

/**
 * Renames [source] to [to], replacing [to] if it exists. Returns false when the move fails.
 * The Android side of AIMI's `aimiFsRename`; only the call the append guard needs is ported.
 */
internal fun aimiFsRename(source: AimiPath, to: AimiPath): Boolean =
    runCatching {
        Files.move(File(source.value).toPath(), File(to.value).toPath(), StandardCopyOption.REPLACE_EXISTING)
    }.isSuccess
