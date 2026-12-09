package dev.ikyletwar.opencode.mcp

import org.json.JSONObject

/** One tool advertised by a host MCP server, including its already-built schema. */
data class HostTool(
    val name: String,
    val description: String,
    val schema: JSONObject,
    val required: List<String> = emptyList(),
)

/** Text result returned to the engine over JSON-RPC. */
data class HostResult(val text: String, val isError: Boolean = false)

/**
 * A host-side tool catalogue. Each server has its own source; the engine prefixes
 * the server name onto every tool name, which is also the permission action.
 */
interface HostToolSource {
    suspend fun call(name: String, args: JSONObject): HostResult
    fun list(): List<HostTool>
}
