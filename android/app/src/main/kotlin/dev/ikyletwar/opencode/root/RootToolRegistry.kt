package dev.ikyletwar.opencode.root

import dev.ikyletwar.opencode.mcp.HostResult
import dev.ikyletwar.opencode.mcp.HostTool
import dev.ikyletwar.opencode.mcp.HostToolSource
import org.json.JSONArray
import org.json.JSONObject

/** Schema catalogue for the optional `root_*` server. Default off, never auto-allowed. */
class RootToolRegistry(private val actions: RootActions) : HostToolSource {

    data class Tool(
        val name: String,
        val description: String,
        val input: JSONObject,
        val required: List<String>,
    )

    override suspend fun call(name: String, args: JSONObject): HostResult {
        if (TOOLS.none { it.name == name }) return HostResult("Unknown root tool: $name", isError = true)
        return try {
            HostResult(actions.execute(name, args))
        } catch (e: Exception) {
            HostResult(e.message ?: "Root action failed", isError = true)
        }
    }

    override fun list(): List<HostTool> = TOOLS.map { tool ->
        HostTool(
            tool.name,
            tool.description,
            JSONObject()
                .put("type", "object")
                .put("properties", tool.input)
                .put("required", JSONArray(tool.required))
                .put("additionalProperties", false),
            tool.required,
        )
    }

    companion object {
        private fun string(description: String): JSONObject =
            JSONObject().put("type", "string").put("description", description)

        private val PATH = string("Absolute path, canonicalized before use.")
        private const val DENIED = "Requires a rooted device. If su is missing, every call returns isError. Never auto-allowed."

        val TOOLS: List<Tool> = listOf(
            Tool(
                "root_shell",
                "Run a command through su -c as root. $DENIED",
                JSONObject()
                    .put("command", string("Command line passed to su -c."))
                    .put("timeout_ms", JSONObject().put("type", "integer").put("description", "Timeout in ms, max 120000.")),
                listOf("command"),
            ),
            Tool(
                "root_read",
                "Read an absolute path as root. $DENIED",
                JSONObject()
                    .put("path", PATH)
                    .put("offset", JSONObject().put("type", "integer").put("description", "Byte offset."))
                    .put("max_bytes", JSONObject().put("type", "integer").put("description", "Max bytes, capped at 262144."))
                    .put("encoding", string("utf8 or base64.")),
                listOf("path"),
            ),
            Tool(
                "root_write",
                "Write an absolute path as root. $DENIED",
                JSONObject()
                    .put("path", PATH)
                    .put("content", string("Content to write."))
                    .put("mode", string("overwrite or append."))
                    .put("create_dirs", JSONObject().put("type", "boolean").put("description", "Create parents."))
                    .put("backup", JSONObject().put("type", "boolean").put("description", "Create a .bak first.")),
                listOf("path", "content"),
            ),
        )
    }
}
