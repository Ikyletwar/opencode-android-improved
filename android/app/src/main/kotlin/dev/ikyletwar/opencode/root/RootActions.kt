package dev.ikyletwar.opencode.root

import dev.ikyletwar.opencode.device.DeviceActionException
import dev.ikyletwar.opencode.device.HostFiles
import java.util.concurrent.TimeUnit

/** Passthrough for a device that already has `su`. Never enabled automatically. */
class RootActions(private val probe: () -> String? = { "su passthrough is not configured" }) {

    suspend fun execute(tool: String, args: org.json.JSONObject): String {
        val failure = probe()
        if (failure != null) {
            throw DeviceActionException("root server unavailable: $failure")
        }
        return when (tool) {
            "root_shell" -> {
                val command = args.optString("command")
                if (command.isBlank()) throw DeviceActionException("Missing required argument: command")
                val timeout = args.optInt("timeout_ms", 30_000).coerceIn(500, 120_000)
                val process = try {
                    ProcessBuilder("su", "-c", command)
                        .redirectErrorStream(true)
                        .start()
                } catch (e: Exception) {
                    throw DeviceActionException("Could not start su: ${e.message}")
                }
                val finished = process.waitFor(timeout.toLong(), TimeUnit.MILLISECONDS)
                if (!finished) {
                    process.destroyForcibly()
                    throw DeviceActionException("su command timed out after ${timeout}ms")
                }
                val text = process.inputStream.bufferedReader().readText().take(256 * 1024)
                "exit=${process.exitValue()}\n" + text.ifBlank { "(no output)" }
            }
            "root_read" -> HostFiles.read(
                args.optString("path"),
                args.optInt("offset", 0),
                args.optInt("max_bytes", HostFiles.MAX_READ),
                args.optString("encoding").ifBlank { "utf8" },
            )
            "root_write" -> HostFiles.write(
                args.optString("path"),
                args.optString("content"),
                args.optString("mode").ifBlank { "overwrite" },
                args.optBoolean("create_dirs", false),
                args.optBoolean("backup", false),
            )
            else -> throw DeviceActionException("Unknown root tool: $tool")
        }
    }
}
