package app.aaps.plugins.learner.ai.retention

import app.aaps.plugins.learner.ai.utils.AimiPath
import java.io.File
import java.io.RandomAccessFile

/** Random access reads of a file (the Android side of AIMI's `AimiByteReader`). */
internal class AimiByteReader(path: AimiPath) {

    private val raf = RandomAccessFile(File(path.value), "r")

    /** Reads up to [length] bytes at [position]; -1 at or past the end. */
    fun readAt(position: Long, buffer: ByteArray, offset: Int, length: Int): Int {
        raf.seek(position)
        return raf.read(buffer, offset, length)
    }

    fun length(): Long = raf.length()

    fun close() = raf.close()
}
