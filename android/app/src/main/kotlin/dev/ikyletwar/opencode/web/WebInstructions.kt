package dev.ikyletwar.opencode.web

import dev.ikyletwar.opencode.engine.EngineConfigStore

/**
 * Ambient guidance for the `web_*` server.
 *
 * The engine already ships a native `websearch` tool, but every built-in provider
 * needs an API key; this server is the free path. The text exists so the model
 * chooses research over guessing, and against opening a browser instead.
 */
object WebInstructions {
    fun install(configStore: EngineConfigStore) {
        configStore.installInstructions(FILE_NAME, TEXT)
    }

    const val FILE_NAME = "web-research.md"

    val TEXT: String = """
        # Web research

        The MCP server named `web` exposes three tools whose names start with `web_`.
        They search and read the live internet from the phone itself: free, no API key,
        no browser window. Use them whenever an answer depends on current information.

        ## Tools

        - `web_search` — query, `max_results` (default 4), optional `timelimit` (`d`, `w`, `m`, `y`).
          Returns unique domains with snippets and the extracted page text in Markdown.
        - `web_read_url` — one URL as clean Markdown. GitHub files and repositories are
          normalized automatically. `max_chars` (default 12000) and `offset` page long pages.
        - `web_news_search` — recent headlines with date and outlet. `timelimit` is
          `d`, `w` (default) or `m`.

        ## Routing

        - "What is the latest version of X?", "cek harga", "cari dokumentasi", "latest news" → `web_search`.
        - The user pastes a link, or a search result needs more detail → `web_read_url`.
        - "Berita terbaru", "what happened today", release announcements → `web_news_search`.
        - Opening a visible browser tab is a different action: that is `android_web_search`.

        ## Rules

        1. Search before answering anything time-sensitive. Do not guess a version, price,
           API signature, or release date.
        2. Cite the URL you used. If two sources disagree, say so instead of picking one.
        3. Quote at most a short passage; summarize the rest in your own words.
        4. If `web_search` returns nothing, try a shorter or differently-worded query, then
           say plainly that nothing was found. Never invent sources.
        5. `web_read_url` can read a private link the user supplied. Do not post the extracted
           content anywhere, and do not fetch URLs the user did not ask for.
    """.trimIndent() + "\n"
}
