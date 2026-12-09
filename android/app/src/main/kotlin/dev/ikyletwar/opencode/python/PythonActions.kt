package dev.ikyletwar.opencode.python

import android.content.Context
import java.io.File
import org.json.JSONObject

/** Dispatcher for the `python_*` MCP server. */
class PythonActions(
    private val runtime: PythonRuntime,
    private val defaultOutputDir: File,
) {
    suspend fun execute(tool: String, args: JSONObject): String {
        if (tool != "run_python") return "Unknown python tool: $tool"
        val code = args.optString("code")
            .ifBlank { return "run_python requires `code`." }
        val requested = args.optString("output_dir").ifBlank { defaultOutputDir.absolutePath }
        val dir = File(requested).let {
            runCatching { it.canonicalFile }.getOrDefault(it)
        }
        val before = snapshot(dir)
        val output = runtime.run(code, dir.absolutePath)
        val created = (snapshot(dir) - before).sorted()

        return buildString {
            append(output.take(MAX_OUTPUT))
            if (created.isNotEmpty()) {
                append("\n--- files created ---\n")
                created.forEach { append(it).append('\n') }
            }
        }
    }

    /** Existing files below [dir], bounded so a huge tree cannot stall a tool call. */
    private fun snapshot(dir: File): Set<String> {
        if (!dir.isDirectory) return emptySet()
        val result = LinkedHashSet<String>()
        dir.walkTopDown()
            .maxDepth(4)
            .onEnter { current -> current == dir || !current.name.startsWith(".") }
            .forEach { file ->
                if (file.isFile && result.size < MAX_FILES) result += file.absolutePath
            }
        return result
    }

    private companion object {
        const val MAX_OUTPUT = 64_000
        const val MAX_FILES = 500
    }
}

/** Default output folder: a user-visible Download subfolder when storage allows. */
object PythonOutput {
    fun directory(context: Context): File {
        val external = File("/sdcard/Download/OpenCode")
        return if (external.exists() || external.mkdirs()) external
        else File(context.filesDir, "python-output").apply { mkdirs() }
    }
}
