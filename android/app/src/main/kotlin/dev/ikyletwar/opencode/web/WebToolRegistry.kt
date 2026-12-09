package dev.ikyletwar.opencode.web

import dev.ikyletwar.opencode.mcp.HostResult
import dev.ikyletwar.opencode.mcp.HostTool
import dev.ikyletwar.opencode.mcp.HostToolSource
import org.json.JSONArray
import org.json.JSONObject

/**
 * The `web_*` catalogue.
 *
 * Names are the tool names without the server prefix: the engine turns `search`
 * on the `web` server into `web_search`, which is also the permission action.
 * Descriptions are written for tool selection, not for humans reading the UI.
 */
class WebToolRegistry(private val fetch: WebFetch) : HostToolSource {

    data class Tool(
        val name: String,
        val description: String,
        val input: JSONObject,
        val required: List<String> = emptyList(),
    )

    override suspend fun call(name: String, args: JSONObject): HostResult {
        val tool = TOOLS.firstOrNull { it.name == name }
            ?: return HostResult("Unknown web tool: $name", isError = true)
        return try {
            val text = when (tool.name) {
                "search" -> fetch.search(
                    query = args.optString("query").trim(),
                    maxResults = args.optInt("max_results", 4),
                    timelimit = args.optString("timelimit").ifBlank { null },
                )
                "read_url" -> fetch.readUrl(
                    url = args.optString("url").trim(),
                    maxChars = args.optInt("max_chars", 12_000),
                    offset = args.optInt("offset", 0),
                )
                "news_search" -> fetch.news(
                    query = args.optString("query").trim(),
                    maxResults = args.optInt("max_results", 5),
                    timelimit = args.optString("timelimit").ifBlank { null },
                )
                else -> return HostResult("Web tool '$name' is not implemented", isError = true)
            }
            HostResult(text)
        } catch (e: Exception) {
            HostResult("Web tool $name failed: ${e.message ?: e.javaClass.simpleName}", isError = true)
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

        val TOOLS: List<Tool> = listOf(
            Tool(
                name = "search",
                description = "Search the live internet and read the top results. Returns unique sources " +
                    "with an opening snippet and the extracted page text in Markdown. Use for current " +
                    "facts, docs, releases, APIs, prices, or anything that may have changed. Free and " +
                    "keyless, so prefer it over guessing.",
                input = JSONObject()
                    .put("query", string("What to search for, in natural language or keywords."))
                    .put("max_results", integer("Distinct sources to read, 1–10. Default 4."))
                    .put(
                        "timelimit",
                        string("Optional recency: d (24h), w (week), m (month), y (year), empty for all time."),
                    ),
                required = listOf("query"),
            ),
            Tool(
                name = "read_url",
                description = "Read one URL as clean Markdown: articles, documentation, GitHub files or " +
                    "repositories, forums. Use when the user gives a link, or when a search result needs " +
                    "more depth. Supports paging for long pages.",
                input = JSONObject()
                    .put("url", string("Absolute URL, e.g. https://example.com/docs."))
                    .put("max_chars", integer("Characters to return, 500–60000. Default 12000."))
                    .put("offset", integer("Character offset to continue from. Default 0.")),
                required = listOf("url"),
            ),
            Tool(
                name = "news_search",
                description = "Find recent news, releases or real-time events with date and outlet. " +
                    "Use for \"latest news about X\" or \"what happened today\". " +
                    "For general facts prefer web_search.",
                input = JSONObject()
                    .put("query", string("What to look for in the news."))
                    .put("max_results", integer("Headlines to return, 1–10. Default 5."))
                    .put("timelimit", string("d (today), w (this week) or m (this month). Default w.")),
                required = listOf("query"),
            ),
        )
    }
}
