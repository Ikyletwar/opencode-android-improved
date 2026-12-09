package dev.ikyletwar.opencode.code

import java.io.File
import java.util.concurrent.Semaphore
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** Raised for a bad argument or a process the Android runtime refuses to run. */
class CodeRuntimeException(message: String) : Exception(message)

data class ProcessResult(
    val stdout: String,
    val stderr: String,
    val exitCode: Int,
    val timedOut: Boolean,
    val command: String,
) {
    fun summary(): String = buildString {
        append("exit=").append(exitCode)
        if (timedOut) append(" (timed out, killed)")
        append("\n--- stdout ---\n").append(stdout.ifBlank { "(empty)" })
        append("\n--- stderr ---\n").append(stderr.ifBlank { "(empty)" })
    }
}

/**
 * Out-of-process runner for QuickJS and the shell.
 *
 * At most two external processes run at once ([PERMITS]); every process has a
 * hard timeout and is destroyed forcibly when it expires. Paths are passed as
 * argv entries — never interpolated into a shell string.
 */
class CodeRuntime(
    private val toolBin: File,
    private val filesDir: File,
) {
    private val permits = Semaphore(PERMITS)

    fun qjs(): File? = resolveTool("qjs")

    fun shell(): File = File("/system/bin/sh")

    fun su(): File? = resolveTool("su")

    fun resolveTool(name: String): File? {
        val linked = File(toolBin, name)
        if (linked.exists() && linked.canExecute()) return linked
        return listOf("/system/bin/$name", "/system/xbin/$name", "/vendor/bin/$name")
            .map(::File)
            .firstOrNull { it.exists() && it.canExecute() }
    }

    fun probeSu(): String? {
        val binary = su() ?: return "su was not found in PATH or the bundled tool bin"
        val process = try {
            ProcessBuilder(binary.absolutePath, "-c", "id")
                .redirectErrorStream(true)
                .start()
        } catch (e: Exception) {
            return "su probe could not start: ${e.message}"
        }
        val finished = process.waitFor(5, TimeUnit.SECONDS)
        if (!finished) {
            process.destroyForcibly()
            return "su probe timed out"
        }
        val output = process.inputStream.bufferedReader().readText().trim()
        return if (process.exitValue() == 0) null else "su probe failed (exit ${process.exitValue()}): $output"
    }

    suspend fun runJs(
        code: String,
        args: String,
        cwd: String?,
        env: Map<String, String>,
        timeoutMs: Int,
    ): ProcessResult = withContext(Dispatchers.IO) {
        val interpreter = qjs()
            ?: throw CodeRuntimeException(
                "QuickJS is not available: expected libqjs.so staged as ${File(toolBin, "qjs").absolutePath}",
            )
        val bootstrap = prepareBootstrap()
        val script = writeTempScript(code)
        val command = mutableListOf(
            interpreter.absolutePath,
            "--std",
            "-m",
            bootstrap.absolutePath,
            script.absolutePath,
        )
        val extraEnv = buildMap {
            putAll(env)
            put("CODE_ARGS", args.ifBlank { "{}" })
            put("PATH", pathWithTools(env["PATH"]))
        }
        execute(command, cwd, extraEnv, timeoutMs)
    }

    suspend fun runShell(
        command: String,
        cwd: String?,
        env: Map<String, String>,
        timeoutMs: Int,
    ): ProcessResult = withContext(Dispatchers.IO) {
        val extraEnv = buildMap {
            putAll(env)
            put("PATH", pathWithTools(env["PATH"]))
        }
        execute(listOf(shell().absolutePath, "-c", command), cwd, extraEnv, timeoutMs)
    }

    suspend fun runScript(
        path: String,
        interpreter: String,
        args: List<String>,
        cwd: String?,
        env: Map<String, String>,
        timeoutMs: Int,
    ): ProcessResult = withContext(Dispatchers.IO) {
        val script = File(path)
        if (!script.isFile) throw CodeRuntimeException("Script not found: ${script.absolutePath}")
        val kind = when (interpreter.lowercase()) {
            "auto" -> when {
                script.name.endsWith(".js", ignoreCase = true) ||
                    script.name.endsWith(".mjs", ignoreCase = true) ||
                    script.name.endsWith(".cjs", ignoreCase = true) -> "qjs"
                script.name.endsWith(".sh", ignoreCase = true) -> "sh"
                script.readFirstLine().contains("node") -> "node"
                script.readFirstLine().contains("python") -> "python"
                else -> "sh"
            }
            "qjs", "sh", "node", "python" -> interpreter.lowercase()
            else -> throw CodeRuntimeException("Unknown interpreter: $interpreter")
        }
        if (kind == "qjs") {
            val binary = qjs() ?: throw CodeRuntimeException("QuickJS is not available: cannot run ${script.absolutePath}")
            val bootstrap = prepareBootstrap()
            val command = mutableListOf(binary.absolutePath, "--std", "-m", bootstrap.absolutePath, script.absolutePath)
            command.addAll(args)
            return@withContext execute(
                command,
                cwd ?: script.parentFile?.absolutePath,
                buildMap { putAll(env); put("PATH", pathWithTools(env["PATH"])) },
                timeoutMs,
            )
        }
        val binary = resolveTool(kind)
            ?: throw CodeRuntimeException(
                when (kind) {
                    "sh" -> "Shell is unavailable at ${shell().absolutePath}"
                    else -> "$kind is not installed; cannot run ${script.absolutePath}"
                },
            )
        val command = mutableListOf(binary.absolutePath, script.absolutePath)
        command.addAll(args)
        execute(
            command,
            cwd ?: script.parentFile?.absolutePath,
            buildMap { putAll(env); put("PATH", pathWithTools(env["PATH"])) },
            timeoutMs,
        )
    }

    private fun execute(
        command: List<String>,
        cwd: String?,
        env: Map<String, String>,
        timeoutMs: Int,
    ): ProcessResult {
        if (!permits.tryAcquire(1, PERMITS_WAIT_MS.toLong(), TimeUnit.MILLISECONDS)) {
            throw CodeRuntimeException("Too many external processes running (limit $PERMITS)")
        }
        val timeout = timeoutMs.coerceIn(500, MAX_TIMEOUT_MS)
        val process = try {
            val builder = ProcessBuilder(command)
                .redirectErrorStream(false)
            env.forEach { (key, value) -> builder.environment()[key] = value }
            cwd?.takeIf { it.isNotBlank() }?.let { dir ->
                builder.directory(File(dir).takeIf { it.isDirectory } ?: throw CodeRuntimeException("cwd is not a directory: $dir"))
            }
            builder.start()
        } catch (e: CodeRuntimeException) {
            permits.release()
            throw e
        } catch (e: Exception) {
            permits.release()
            throw CodeRuntimeException("Could not start ${command.firstOrNull()}: ${e.message}")
        }
        val out = StringBuilder()
        val err = StringBuilder()
        val stdoutThread = drain(process.inputStream, out)
        val stderrThread = drain(process.errorStream, err)
        val finished = try {
            process.waitFor(timeout.toLong(), TimeUnit.MILLISECONDS)
        } catch (e: InterruptedException) {
            process.destroyForcibly()
            Thread.currentThread().interrupt()
            false
        }
        if (!finished) process.destroyForcibly()
        try {
            stdoutThread.join(1000)
            stderrThread.join(1000)
        } catch (_: InterruptedException) {
            Thread.currentThread().interrupt()
        }
        permits.release()
        val exit = if (finished) runCatching { process.exitValue() }.getOrDefault(-1) else -1
        return ProcessResult(
            stdout = trimOutput(out.toString()),
            stderr = trimOutput(err.toString()),
            exitCode = exit,
            timedOut = !finished,
            command = command.joinToString(" "),
        )
    }

    private fun drain(stream: java.io.InputStream, sink: StringBuilder): Thread = Thread {
        try {
            stream.bufferedReader().forEachLine { line ->
                if (sink.length < MAX_OUTPUT_CHARS) sink.append(line).append('\n')
            }
        } catch (_: java.io.IOException) {
        }
    }.apply { isDaemon = true; start() }

    private fun trimOutput(text: String): String {
        val bounded = if (text.length > MAX_OUTPUT_CHARS) {
            text.take(MAX_OUTPUT_CHARS) + "\n[output truncated at $MAX_OUTPUT_CHARS chars]"
        } else text
        return bounded.trimEnd()
    }

    private fun pathWithTools(extra: String?): String = buildString {
        append(toolBin.absolutePath)
        append(':')
        append("/system/bin:/system/xbin:/vendor/bin:/product/bin")
        if (!extra.isNullOrBlank()) append(':').append(extra)
    }

    private fun prepareBootstrap(): File {
        val dir = File(filesDir, "code")
        if (!dir.exists() && !dir.mkdirs()) throw CodeRuntimeException("Cannot create ${dir.absolutePath}")
        val file = File(dir, "host.js")
        if (!file.exists() || file.readText() != BOOTSTRAP) file.writeText(BOOTSTRAP)
        return file
    }

    private fun writeTempScript(code: String): File {
        val dir = File(filesDir, "code/tmp")
        if (!dir.exists() && !dir.mkdirs()) throw CodeRuntimeException("Cannot create ${dir.absolutePath}")
        val file = File.createTempFile("run-", ".js", dir)
        file.writeText(code)
        file.deleteOnExit()
        return file
    }

    private fun File.readFirstLine(): String = runCatching { useLines { it.firstOrNull().orEmpty() } }.getOrDefault("")

    companion object {
        const val DEFAULT_TIMEOUT_MS = 30_000
        const val MAX_TIMEOUT_MS = 120_000
        private const val PERMITS = 2
        private const val PERMITS_WAIT_MS = 5_000
        private const val MAX_OUTPUT_CHARS = 256 * 1024

        /** Bootstrap injected into QuickJS; mirrors the PRD's host.js contract. */
        val BOOTSTRAP = """
            import * as os from "os";
            import * as std from "std";

            globalThis.console = {
              log: (...a) => std.out.puts(a.map(String).join(" ") + "\n"),
              error: (...a) => std.err.puts(a.map(String).join(" ") + "\n"),
            };

            globalThis.host = {
              read:  (p) => std.loadFile(p),
              write: (p, s) => { const f = std.open(p, "w"); f.puts(s); f.close(); return s.length; },
              list:  (p) => os.readdir(p),
              stat:  (p) => os.stat(p),
              mkdir: (p) => os.mkdir(p, 0o755),
              remove:(p) => os.remove(p),
              rename:(a, b) => os.rename(a, b),
              exec:  (cmd) => os.exec(["/system/bin/sh", "-c", cmd]),
              env:   (k) => std.getenv(k),
              args:  () => JSON.parse(std.getenv("CODE_ARGS") || "{}"),
            };
        """.trimIndent() + "\n"
    }
}
