package dev.ikyletwar.opencode.code

import java.io.File
import java.io.IOException
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Rotating audit log at `filesDir/logs/host-tools.log`.
 *
 * Records only the tool name, target path, duration and outcome. Never file
 * contents, clipboard text, arguments or credentials. Rotation at 512 KB keeps
 * the log bounded; a failed write is deliberately silent rather than breaking
 * the user's action.
 */
object CodeAudit {
    private const val MAX_BYTES = 512 * 1024
    private const val KEEP = 1
    private val stamp = SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss.SSS", Locale.US)

    @Volatile
    private var directory: File? = null

    fun configure(filesDir: File) {
        directory = File(filesDir, "logs")
    }

    @Synchronized
    fun record(tool: String, path: String?, durationMs: Long, outcome: String) {
        val dir = directory ?: return
        try {
            if (!dir.exists() && !dir.mkdirs()) return
            val file = File(dir, "host-tools.log")
            if (file.exists() && file.length() + 256 > MAX_BYTES) rotate(file)
            val safePath = path?.replace('\n', ' ')?.replace('\r', ' ')?.take(512) ?: "-"
            val line = "${stamp.format(Date())} tool=$tool path=$safePath ms=$durationMs outcome=${outcome.replace('\n', ' ')}\n"
            file.appendText(line)
        } catch (_: IOException) {
            // Auditing must never turn a successful host action into a failure.
        } catch (_: SecurityException) {
        }
    }

    @Synchronized
    fun tail(limit: Int): String {
        val dir = directory ?: return "(audit log not configured)"
        val file = File(dir, "host-tools.log")
        if (!file.isFile) return "(no audit entries yet)"
        val lines = try {
            file.readLines()
        } catch (e: IOException) {
            return "Cannot read audit log: ${e.message}"
        }
        return lines.takeLast(limit.coerceIn(1, 500)).joinToString("\n")
    }

    private fun rotate(file: File) {
        val backup = File(file.absolutePath + ".1")
        backup.delete()
        if (!file.renameTo(backup)) {
            // If rename fails, truncating is preferable to an unbounded log.
            file.writeText("")
        }
        repeat(KEEP - 1) { File(file.absolutePath + ".${it + 2}").delete() }
    }
}
