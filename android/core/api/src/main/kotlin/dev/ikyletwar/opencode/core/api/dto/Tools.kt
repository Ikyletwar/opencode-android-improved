package dev.ikyletwar.opencode.core.api.dto

import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull

/**
 * A tool call as the UI shows it, built from either a history block or live events.
 *
 * [status] is `streaming`, `running`, `completed` or `error`.
 */
data class ToolCall(
    val id: String,
    val name: String,
    val status: String,
    /** Raw input: a JSON object once running, a partial JSON string while streaming. */
    val input: JsonElement? = null,
    val output: String? = null,
    val error: String? = null,
    /** Engine-specific result metadata; a subagent carries the child session here. */
    val metadata: JsonElement? = null,
) {
    val isDone: Boolean get() = status == "completed" || status == "error"

    /**
     * The session a subagent ran in, when this call is one.
     *
     * Pinned v2.2.2 names the tool `subagent` (the old `task` was renamed) and puts
     * the child session id in the result metadata. Opening that session is the only
     * way to see the subagent's own reasoning: the event stream is session-scoped,
     * so its thinking never reaches the parent transcript.
     */
    val subagentSessionID: String?
        get() {
            if (name.lowercase() !in SUBAGENT_TOOLS) return null
            val obj = metadata as? JsonObject ?: return null
            return SUBAGENT_SESSION_KEYS.firstNotNullOfOrNull { key ->
                (obj[key] as? JsonPrimitive)?.contentOrNull?.takeIf { it.isNotBlank() }
            }
        }

    /** Which agent the subagent call delegated to, when it named one. */
    val subagentAgent: String?
        get() {
            if (name.lowercase() !in SUBAGENT_TOOLS) return null
            val obj = input as? JsonObject ?: return null
            return SUBAGENT_AGENT_KEYS.firstNotNullOfOrNull { key ->
                (obj[key] as? JsonPrimitive)?.contentOrNull?.takeIf { it.isNotBlank() }
            }
        }

    /** Input as text, so UI modules need not depend on kotlinx.serialization. */
    val inputText: String? get() = input?.toString()

    /** One-line gist of the input, e.g. the shell command or the file path. */
    val summary: String
        get() {
            val obj = input as? JsonObject ?: return ""
            val key = SUMMARY_KEYS.firstOrNull { obj[it] is JsonPrimitive }
            val value = if (key != null) obj[key] else obj.values.firstOrNull { it is JsonPrimitive }
            return (value as? JsonPrimitive)?.contentOrNull?.lineSequence()?.firstOrNull().orEmpty()
        }

    companion object {
        private val SUMMARY_KEYS = listOf(
            "command", "filePath", "path", "pattern", "url", "query",
            "agent", "subagent_type", "description",
        )
        val SUBAGENT_TOOLS = setOf("subagent", "task")
        private val SUBAGENT_SESSION_KEYS = listOf("sessionID", "sessionId")
        private val SUBAGENT_AGENT_KEYS = listOf("agent", "subagent_type")
    }
}

/** Text of a tool result; file blocks are shown by name since bytes are not inlined. */
fun List<MessageContent>.toolOutput(): String? =
    mapNotNull { if (it.type == "text") it.text else it.name?.let { n -> "[file: $n]" } }
        .joinToString("\n")
        .ifEmpty { null }

/** The shell command behind a bash tool call; null for anything else or a partial input. */
fun ToolCall.inputCommand(): String? =
    (input as? JsonObject)?.get("command")?.let { (it as? JsonPrimitive)?.contentOrNull }

/** Converts a history `tool` block; null for any other block type. */
fun MessageContent.toToolCall(): ToolCall? {
    if (type != "tool") return null
    val id = id ?: return null
    val st = state
    return ToolCall(
        id = id,
        name = name.orEmpty(),
        status = st?.status ?: "running",
        input = st?.input,
        output = st?.content?.toolOutput(),
        error = st?.error?.let { it.message ?: it.type },
        metadata = st?.metadata,
    )
}
