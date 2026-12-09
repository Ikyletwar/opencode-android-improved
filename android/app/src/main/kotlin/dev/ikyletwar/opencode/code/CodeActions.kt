package dev.ikyletwar.opencode.code

import dev.ikyletwar.opencode.device.DeviceActionException
import dev.ikyletwar.opencode.device.HostFiles
import java.io.File
import org.json.JSONArray
import org.json.JSONObject

/** Dispatcher for the `code_*` MCP server. All paths are absolute and canonicalized. */
class CodeActions(
    private val runtime: CodeRuntime,
    workspace: () -> File,
) {
    private val workspace: () -> File = workspace

    suspend fun execute(tool: String, args: JSONObject): String {
        val start = System.currentTimeMillis()
        var path: String? = null
        var outcome = "ok"
        try {
            val result = when (tool) {
                "run_js" -> {
                    val code = args.requireString("code")
                    path = args.optString("cwd").ifBlank { null }
                    runtime.runJs(
                        code = code,
                        args = args.optString("args").ifBlank { "{}" },
                        cwd = path,
                        env = stringMap(args.optJSONObject("env")),
                        timeoutMs = args.optInt("timeout_ms", CodeRuntime.DEFAULT_TIMEOUT_MS),
                    ).summary()
                }
                "run_shell" -> {
                    val command = args.requireString("command")
                    path = args.optString("cwd").ifBlank { null }
                    runtime.runShell(
                        command = command,
                        cwd = path,
                        env = stringMap(args.optJSONObject("env")),
                        timeoutMs = args.optInt("timeout_ms", CodeRuntime.DEFAULT_TIMEOUT_MS),
                    ).summary()
                }
                "run_script" -> {
                    val script = args.requireString("path")
                    path = script
                    runtime.runScript(
                        path = HostFiles.canonical(script).absolutePath,
                        interpreter = args.optString("interpreter").ifBlank { "auto" },
                        args = stringList(args.optJSONArray("args")),
                        cwd = args.optString("cwd").ifBlank { null },
                        env = stringMap(args.optJSONObject("env")),
                        timeoutMs = args.optInt("timeout_ms", CodeRuntime.DEFAULT_TIMEOUT_MS),
                    ).summary()
                }
                "fs_read" -> {
                    path = args.requireString("path")
                    HostFiles.read(
                        path,
                        args.optInt("offset", 0),
                        args.optInt("max_bytes", HostFiles.MAX_READ),
                        args.optString("encoding").ifBlank { "utf8" },
                    )
                }
                "fs_write" -> {
                    path = args.requireString("path")
                    HostFiles.write(
                        path,
                        args.requireString("content"),
                        args.optString("mode").ifBlank { "overwrite" },
                        args.optBoolean("create_dirs", false),
                        backup = false,
                    )
                }
                "fs_edit" -> {
                    path = args.requireString("path")
                    HostFiles.edit(
                        path,
                        args.requireString("old"),
                        args.optString("new"),
                        args.optInt("count", -1),
                    )
                }
                "fs_list" -> {
                    path = args.requireString("path")
                    HostFiles.list(
                        path,
                        args.optBoolean("recursive", false),
                        args.optInt("depth", 0),
                        args.optInt("limit", 200),
                        args.optBoolean("hidden", false),
                    )
                }
                "fs_stat" -> {
                    path = args.requireString("path")
                    HostFiles.stat(path)
                }
                "fs_mkdir" -> {
                    path = args.requireString("path")
                    HostFiles.mkdir(path, args.optBoolean("parents", false))
                }
                "fs_move" -> {
                    path = args.requireString("from")
                    HostFiles.move(path, args.requireString("to"), args.optBoolean("overwrite", false))
                }
                "fs_copy" -> {
                    path = args.requireString("from")
                    HostFiles.copy(path, args.requireString("to"), args.optBoolean("overwrite", false))
                }
                "fs_delete" -> {
                    path = args.requireString("path")
                    HostFiles.delete(path, args.optBoolean("recursive", false))
                }
                "fs_search" -> {
                    path = args.requireString("root")
                    HostFiles.search(
                        path,
                        args.optString("name_glob").ifBlank { null },
                        args.optString("content_regex").ifBlank { null },
                        args.optInt("limit", 200),
                    )
                }
                "fs_hash" -> {
                    path = args.requireString("path")
                    HostFiles.hash(path, args.optString("algo").ifBlank { "sha256" })
                }
                "template_list" -> CodeTemplates.list()
                "scaffold" -> {
                    val target = args.requireString("target_dir")
                    path = target
                    CodeTemplates.scaffold(
                        template = args.requireString("template"),
                        targetDir = target,
                        name = args.optString("name").ifBlank { "project" },
                        params = stringMap(args.optJSONObject("params")),
                        force = args.optBoolean("force", false),
                    )
                }
                "audit_tail" -> CodeAudit.tail(args.optInt("limit", 100))
                else -> throw DeviceActionException("Unknown code tool: $tool")
            }
            return result
        } catch (e: DeviceActionException) {
            outcome = e.message ?: "failed"
            throw e
        } catch (e: CodeRuntimeException) {
            outcome = e.message ?: "failed"
            throw DeviceActionException(e.message ?: "Code runtime failed")
        } catch (e: SecurityException) {
            outcome = "Android denied access"
            throw DeviceActionException("Android denied $tool on ${path ?: "target"}: ${e.message}")
        } catch (e: Exception) {
            outcome = e.message ?: e.javaClass.simpleName
            throw DeviceActionException("$tool failed on ${path ?: "target"}: ${e.message}")
        } finally {
            CodeAudit.record(tool, path, System.currentTimeMillis() - start, outcome)
        }
    }

    private fun stringMap(json: JSONObject?): Map<String, String> = buildMap {
        if (json == null) return@buildMap
        json.keys().forEach { key -> put(key, json.optString(key)) }
    }

    private fun stringList(json: JSONArray?): List<String> = buildList {
        if (json == null) return@buildList
        for (index in 0 until json.length()) add(json.optString(index))
    }
}

private fun JSONObject.requireString(key: String): String =
    optString(key).takeIf { it.isNotBlank() }
        ?: throw DeviceActionException("Missing required argument: $key")
