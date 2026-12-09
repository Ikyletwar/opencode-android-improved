package dev.ikyletwar.opencode.device

import dev.ikyletwar.opencode.mcp.HostResult
import dev.ikyletwar.opencode.mcp.HostTool
import dev.ikyletwar.opencode.mcp.HostToolSource
import org.json.JSONArray
import org.json.JSONObject

/** Schema catalogue for the `android_ui_*` MCP server. */
class UiToolRegistry(private val actions: DeviceUiActions) : HostToolSource {

    data class Tool(
        val name: String,
        val description: String,
        val input: JSONObject,
        val required: List<String> = emptyList(),
    )

    override suspend fun call(name: String, args: JSONObject): HostResult {
        val tool = TOOLS.firstOrNull { it.name == name }
            ?: return HostResult("Unknown UI tool: $name", isError = true)
        return try {
            HostResult(actions.execute(tool.name, args))
        } catch (e: Exception) {
            HostResult(e.message ?: "UI action failed: ${e.javaClass.simpleName}", isError = true)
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

        private val SNAPSHOT = string("snapshot_id from the most recent android_ui_tree or android_ui_find.")
        private val INDEX = integer("Node index from the most recent snapshot.")

        val TOOLS: List<Tool> = listOf(
            Tool(
                "status",
                "Report whether the OpenCode accessibility service is active and which package/window is focused.",
                JSONObject(),
            ),
            Tool(
                "tree",
                "Read the current UI hierarchy as a snapshot with stable node indexes. Take a fresh snapshot before an indexed tap; a stale index is refused.",
                JSONObject()
                    .put("max_depth", integer("Maximum tree depth, default 24."))
                    .put("max_nodes", integer("Maximum nodes, default 500, capped at 2000."))
                    .put("interactive_only", bool("Only clickable/editable/scrollable nodes.")),
            ),
            Tool(
                "find",
                "Find nodes by text, substring, view id, role or index and return a snapshot_id for subsequent actions.",
                JSONObject()
                    .put("text", string("Exact text match."))
                    .put("text_contains", string("Case-insensitive substring match."))
                    .put("view_id", string("View id substring match."))
                    .put("role", string("Class name substring match."))
                    .put("index", integer("Specific node index.")),
            ),
            Tool(
                "tap",
                "Click a node from a fresh snapshot via ACTION_CLICK, with a gesture fallback to its bounds.",
                JSONObject().put("snapshot_id", SNAPSHOT).put("index", INDEX),
                listOf("snapshot_id", "index"),
            ),
            Tool(
                "long_press",
                "Long-press a node index or absolute coordinates.",
                JSONObject()
                    .put("snapshot_id", SNAPSHOT)
                    .put("index", INDEX)
                    .put("x", integer("Absolute X coordinate when index is absent."))
                    .put("y", integer("Absolute Y coordinate when index is absent."))
                    .put("ms", integer("Hold duration, default 800 ms.")),
            ),
            Tool(
                "swipe",
                "Swipe between two absolute coordinates with a gesture.",
                JSONObject()
                    .put("x1", integer("Start X.")).put("y1", integer("Start Y."))
                    .put("x2", integer("End X.")).put("y2", integer("End Y."))
                    .put("ms", integer("Duration, default 400 ms.")),
                listOf("x1", "y1", "x2", "y2"),
            ),
            Tool(
                "scroll",
                "Scroll a node with ACTION_SCROLL_* first and a gesture fallback.",
                JSONObject()
                    .put("direction", string("up, down, forward or backward."))
                    .put("snapshot_id", SNAPSHOT)
                    .put("index", INDEX),
                listOf("direction"),
            ),
            Tool(
                "set_text",
                "Set the text of an editable node from a fresh snapshot.",
                JSONObject()
                    .put("snapshot_id", SNAPSHOT)
                    .put("index", INDEX)
                    .put("text", string("Text to set on the editable node.")),
                listOf("snapshot_id", "index", "text"),
            ),
            Tool(
                "press",
                "Perform a global action: back, home, recents, notifications or quick_settings.",
                JSONObject().put("key", string("back, home, recents, notifications or quick_settings.")),
                listOf("key"),
            ),
            Tool(
                "wait_for",
                "Poll the UI tree for text or a view id, up to 15 seconds, and return a snapshot when found.",
                JSONObject()
                    .put("text", string("Text substring to wait for."))
                    .put("view_id", string("View id substring to wait for."))
                    .put("timeout_ms", integer("Timeout, default 5000, capped at 15000.")),
            ),
            Tool(
                "screenshot",
                "Capture the screen as a PNG on API 30+ and return the saved path and dimensions, not base64.",
                JSONObject()
                    .put("path", string("Absolute PNG destination path."))
                    .put("max_width", integer("Maximum width, default 1080.")),
            ),
        )
    }
}
