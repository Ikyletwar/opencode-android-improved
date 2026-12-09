package dev.ikyletwar.opencode.code

import dev.ikyletwar.opencode.mcp.HostResult
import dev.ikyletwar.opencode.mcp.HostTool
import dev.ikyletwar.opencode.mcp.HostToolSource
import org.json.JSONArray
import org.json.JSONObject

/** Schema catalogue for the `code_*` MCP server. */
class CodeToolRegistry(private val actions: CodeActions) : HostToolSource {

    data class Tool(
        val name: String,
        val description: String,
        val input: JSONObject,
        val required: List<String> = emptyList(),
    )

    override suspend fun call(name: String, args: JSONObject): HostResult {
        val tool = TOOLS.firstOrNull { it.name == name }
            ?: return HostResult("Unknown code tool: $name", isError = true)
        return try {
            HostResult(actions.execute(tool.name, args))
        } catch (e: Exception) {
            HostResult(e.message ?: "Code action failed", isError = true)
        }
    }

    override fun list(): List<HostTool> = TOOLS.map { tool ->
        HostTool(tool.name, tool.description, schema(tool), tool.required)
    }

    private fun schema(tool: Tool): JSONObject = JSONObject()
        .put("type", "object")
        .put("properties", tool.input)
        .put("required", JSONArray(tool.required))
        .put("additionalProperties", false)

    companion object {
        private fun string(description: String): JSONObject =
            JSONObject().put("type", "string").put("description", description)

        private fun integer(description: String): JSONObject =
            JSONObject().put("type", "integer").put("description", description)

        private fun bool(description: String): JSONObject =
            JSONObject().put("type", "boolean").put("description", description)

        private val PATH = string("Absolute path. Canonicalized; no workspace restriction.")
        private val ENV = JSONObject().put("type", "object").put("additionalProperties", string("Environment value."))
        private val TIMEOUT = integer("Timeout in ms, default 30000, capped at 120000.")

        val TOOLS: List<Tool> = listOf(
            Tool(
                "run_js",
                "Run JavaScript in QuickJS out of process with the app UID and full filesystem access. " +
                    "Returns stdout, stderr and exit code. Nothing is sandboxed.",
                JSONObject()
                    .put("code", string("JavaScript source to execute."))
                    .put("args", string("JSON string passed to host.args() (default {})."))
                    .put("cwd", string("Absolute working directory."))
                    .put("timeout_ms", TIMEOUT)
                    .put("env", ENV),
                listOf("code"),
            ),
            Tool(
                "run_shell",
                "Run a command with /system/bin/sh -c as the app UID. " +
                    "PATH includes the bundled tool binaries; cwd is absolute and unrestricted.",
                JSONObject()
                    .put("command", string("Shell command line."))
                    .put("cwd", string("Absolute working directory."))
                    .put("timeout_ms", TIMEOUT)
                    .put("env", ENV),
                listOf("command"),
            ),
            Tool(
                "run_script",
                "Execute a script file. interpreter auto/qjs/sh/node/python; missing runtimes return a clear error.",
                JSONObject()
                    .put("path", PATH)
                    .put("interpreter", string("auto, qjs, sh, node or python."))
                    .put("args", JSONObject().put("type", "array").put("items", string("Argument.")))
                    .put("cwd", string("Absolute working directory."))
                    .put("env", ENV)
                    .put("timeout_ms", TIMEOUT),
                listOf("path"),
            ),
            Tool(
                "fs_read",
                "Read up to 256 KB from an absolute path as UTF-8 text or base64. Reports truncation honestly.",
                JSONObject()
                    .put("path", PATH)
                    .put("offset", integer("Byte offset, default 0."))
                    .put("max_bytes", integer("Max bytes to read, capped at 262144."))
                    .put("encoding", string("utf8 or base64.")),
                listOf("path"),
            ),
            Tool(
                "fs_write",
                "Write up to 2 MB to an absolute path, with the app UID. Fails with isError when Android denies the path.",
                JSONObject()
                    .put("path", PATH)
                    .put("content", string("Content to write."))
                    .put("mode", string("overwrite or append."))
                    .put("create_dirs", bool("Create missing parent directories.")),
                listOf("path", "content"),
            ),
            Tool(
                "fs_edit",
                "Exact string replacement in a file with an automatic .bak backup. Returns a summary, not the file.",
                JSONObject()
                    .put("path", PATH)
                    .put("old", string("Exact text to replace."))
                    .put("new", string("Replacement text."))
                    .put("count", integer("Max replacements; -1 means all.")),
                listOf("path", "old", "new"),
            ),
            Tool(
                "fs_list",
                "List an absolute directory with metadata. Bounded to 2000 entries / 20000 examined.",
                JSONObject()
                    .put("path", PATH)
                    .put("recursive", bool("Walk subdirectories."))
                    .put("depth", integer("Max recursion depth."))
                    .put("limit", integer("Max entries, capped at 2000."))
                    .put("hidden", bool("Include dotfiles.")),
                listOf("path"),
            ),
            Tool("fs_stat", "Report size, mode, uid/gid, mtime and symlink target for an absolute path.",
                JSONObject().put("path", PATH), listOf("path")),
            Tool("fs_mkdir", "Create a directory. Idempotent.",
                JSONObject().put("path", PATH).put("parents", bool("Create parent directories.")), listOf("path")),
            Tool("fs_move", "Move a file/directory canonically; cross-device moves are rejected without fallback.",
                JSONObject().put("from", PATH).put("to", PATH).put("overwrite", bool("Replace an existing target.")),
                listOf("from", "to")),
            Tool("fs_copy", "Copy a file (max 2 MB) to an absolute path.",
                JSONObject().put("from", PATH).put("to", PATH).put("overwrite", bool("Replace an existing target.")),
                listOf("from", "to")),
            Tool("fs_delete", "Delete a file or directory; directories require recursive=true.",
                JSONObject().put("path", PATH).put("recursive", bool("Required for directories.")), listOf("path")),
            Tool("fs_search", "Bounded BFS search by name glob and/or content regex (max 200 results).",
                JSONObject()
                    .put("root", string("Absolute search root."))
                    .put("name_glob", string("Glob such as *.kt."))
                    .put("content_regex", string("Regex matched against files up to 5 MB."))
                    .put("limit", integer("Max results, capped at 200.")),
                listOf("root")),
            Tool("fs_hash", "Hash a file with md5, sha1 or sha256.",
                JSONObject().put("path", PATH).put("algo", string("md5, sha1 or sha256.")), listOf("path")),
            Tool("template_list", "List built-in codegen templates. No network access.",
                JSONObject(), emptyList()),
            Tool(
                "scaffold",
                "Write a multi-file project from a built-in template. force=false refuses to overwrite an existing target.",
                JSONObject()
                    .put("template", string("Template name from template_list."))
                    .put("target_dir", string("Absolute parent directory."))
                    .put("name", string("Plain project directory name."))
                    .put("params", JSONObject().put("type", "object").put("additionalProperties", string("Value.")))
                    .put("force", bool("Overwrite an existing target.")),
                listOf("template", "target_dir", "name"),
            ),
            Tool("audit_tail", "Read the last N lines of the host audit log (no file contents are logged).",
                JSONObject().put("limit", integer("Number of lines, max 500.")), emptyList()),
        )
    }
}
