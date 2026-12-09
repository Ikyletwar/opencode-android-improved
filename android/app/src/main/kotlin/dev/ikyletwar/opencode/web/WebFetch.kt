package dev.ikyletwar.opencode.web

import java.net.URLDecoder
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext
import okhttp3.FormBody
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import org.jsoup.Jsoup
import org.jsoup.nodes.Element

/**
 * Free web research without an API key.
 *
 * This is the on-device equivalent of the `ultra-search` MCP server: DuckDuckGo for
 * discovery, real page extraction for depth, Jina Reader as the last resort. It runs
 * in the app process and never shells out, so there is no Python, no bundled binary
 * and no extra port.
 *
 * The three entry points mirror that server's three tools one for one, including
 * their Markdown output, so the model sees the same shape of answer.
 */
class WebFetch(
    private val client: OkHttpClient = defaultClient(),
) {
    data class SearchHit(val title: String, val url: String, val snippet: String)

    data class NewsHit(
        val title: String,
        val url: String,
        val body: String,
        val date: String,
        val source: String,
    )

    /** `web_search`: domain-diverse results with the page text inlined. */
    suspend fun search(query: String, maxResults: Int, timelimit: String?): String =
        withContext(Dispatchers.IO) {
            val limit = maxResults.coerceIn(1, 10)
            val hits = runCatching { duckduckgoText(query, limit + 2, timelimit) }
                .getOrElse { return@withContext "Pencarian gagal: ${it.message ?: "unknown error"}" }

            if (hits.isEmpty()) {
                return@withContext "Tidak ditemukan hasil pencarian di internet untuk kueri tersebut."
            }

            // One result per domain keeps the sources varied, exactly like the server.
            val picked = mutableListOf<SearchHit>()
            val seen = HashSet<String>()
            for (hit in hits) {
                val domain = runCatching { java.net.URI(hit.url).host }.getOrNull() ?: continue
                if (!seen.add(domain)) continue
                picked += hit
                if (picked.size >= limit) break
            }

            val pages = coroutineScope {
                picked.map { hit ->
                    async { fetchSingle(hit.url, maxChars = 4000, useFallback = false) }
                }.awaitAll()
            }

            buildString {
                appendLine("### Hasil Riset Web untuk: '$query'")
                appendLine()
                picked.forEachIndexed { index, hit ->
                    appendLine("#### [${index + 1}] ${hit.title}")
                    appendLine("- **Sumber:** ${hit.url}")
                    appendLine("- **Ringkasan Awal:** ${hit.snippet}")
                    val text = pages.getOrNull(index).orEmpty()
                    if (text.isNotBlank()) {
                        appendLine("- **Isi Halaman:**")
                        appendLine(text)
                    } else {
                        appendLine("- **Isi Halaman:** *(Gunakan ringkasan di atas atau panggil `web_read_url` untuk membaca paksa URL ini)*")
                    }
                    appendLine("---")
                    appendLine()
                }
            }.trimEnd()
        }

    /** `web_read_url`: clean Markdown for one URL, with paging. */
    suspend fun readUrl(url: String, maxChars: Int, offset: Int): String = withContext(Dispatchers.IO) {
        val size = maxChars.coerceIn(500, 60_000)
        val start = offset.coerceAtLeast(0)
        val content = fetchSingle(url, maxChars = start + size, useFallback = true)
        if (content.isBlank()) {
            return@withContext "Gagal membaca konten dari URL: $url. Halaman mungkin memerlukan login atau memblokir akses otomatis."
        }
        val sliced = content.drop(start).take(size)
        val footer = "\n\n---\n*[Menampilkan karakter $start–${start + sliced.length} dari total ${content.length} karakter yang berhasil diekstrak]*"
        "### Konten dari: $url\n\n$sliced$footer"
    }

    /** `web_news_search`: recent headlines with date and outlet, no page fetching. */
    suspend fun news(query: String, maxResults: Int, timelimit: String?): String =
        withContext(Dispatchers.IO) {
            val limit = maxResults.coerceIn(1, 10)
            val hits = runCatching { duckduckgoNews(query, limit, timelimit) }
                .getOrElse { return@withContext "Pencarian berita gagal: ${it.message ?: "unknown error"}" }

            if (hits.isEmpty()) {
                return@withContext "Tidak ditemukan berita terkini untuk kueri tersebut."
            }

            buildString {
                appendLine("### Berita Terkini untuk: '$query'")
                appendLine()
                hits.forEachIndexed { index, hit ->
                    appendLine("#### [${index + 1}] ${hit.title}")
                    appendLine("- **Tanggal:** ${hit.date} | **Media:** ${hit.source}")
                    appendLine("- **URL:** ${hit.url}")
                    appendLine("- **Ringkasan:** ${hit.body}")
                    appendLine()
                }
            }.trimEnd()
        }

    /**
     * One URL of displaced content.
     *
     * Order matters: raw text first (cheap and exact for GitHub files), then real
     * article extraction, then Jina Reader for pages that are script-rendered or
     * lightly protected. A blank return means all three gave up.
     */
    internal fun fetchSingle(url: String, maxChars: Int, useFallback: Boolean): String {
        val target = normalizeGithubUrl(url)

        if (isRawText(target)) {
            val raw = runCatching { get(target, timeoutSeconds = 8) }.getOrNull()
            if (raw != null && raw.isNotBlank()) return raw.take(maxChars)
        }

        val page = runCatching { get(url, timeoutSeconds = 8) }.getOrNull()
        if (page != null && page.isNotBlank()) {
            val extracted = extractMarkdown(page, url, maxChars)
            if (extracted.length > 150) return extracted
        }

        if (useFallback) {
            val jina = runCatching { get("https://r.jina.ai/$url", timeoutSeconds = 12) }.getOrNull()
            if (!jina.isNullOrBlank() && jina.trim().length > 150) return jina.take(maxChars)
        }

        return ""
    }

    /**
     * Reads DuckDuckGo's HTML endpoint, then its lite endpoint.
     *
     * Both are the same backend the Python server uses, so no ranking or region
     * behaviour is invented here. A lite fallback matters because the endpoints
     * are occasionally rate-limited independently.
     */
    internal fun duckduckgoText(query: String, maxResults: Int, timelimit: String?): List<SearchHit> {
        val body = FormBody.Builder()
            .add("q", query)
            .add("b", "")
            .add("l", "us-en")
            .apply { timelimit?.let { add("df", it) } }
            .build()
        val html = runCatching {
            post("https://html.duckduckgo.com/html/", body, timeoutSeconds = 8)
        }.getOrNull()

        val parsed = html?.let { parseTextResults(it, maxResults) }.orEmpty()
        if (parsed.isNotEmpty()) return parsed

        val lite = runCatching {
            get("https://lite.duckduckgo.com/lite/?q=${encode(query)}", timeoutSeconds = 8)
        }.getOrNull()
        return lite?.let { parseLiteResults(it, maxResults) }.orEmpty()
    }

    internal fun duckduckgoNews(query: String, maxResults: Int, timelimit: String?): List<NewsHit> {
        val home = runCatching { get("https://duckduckgo.com/?q=${encode(query)}", timeoutSeconds = 8) }
            .getOrNull() ?: return emptyList()
        val vqd = Regex("vqd=\"([^\"]+)\"|vqd=([^&\"']+)").find(home)
            ?.groupValues?.drop(1)?.firstOrNull { it.isNotEmpty() }
            ?: return emptyList()
        val window = timelimit ?: "w"
        val url = "https://duckduckgo.com/news.js?l=us-en&o=json&noamp=1&q=${encode(query)}" +
            "&vqd=${encode(vqd)}&p=-1&df=$window"
        val payload = runCatching { get(url, timeoutSeconds = 8) }.getOrNull() ?: return emptyList()
        val root = runCatching { JSONObject(payload) }.getOrNull() ?: return emptyList()
        val items = root.optJSONArray("results") ?: return emptyList()

        return (0 until items.length()).mapNotNull { index ->
            val item = items.optJSONObject(index) ?: return@mapNotNull null
            val title = item.optString("title").ifBlank { return@mapNotNull null }
            NewsHit(
                title = title,
                url = item.optString("url"),
                body = item.optString("body"),
                date = item.optString("date").ifBlank { "Tidak diketahui" },
                source = item.optString("source").ifBlank { "Umum" },
            )
        }.take(maxResults)
    }

    private fun parseTextResults(html: String, maxResults: Int): List<SearchHit> {
        val doc = Jsoup.parse(html, "https://html.duckduckgo.com")
        val hits = mutableListOf<SearchHit>()
        for (block in doc.select("div.result")) {
            val anchor = block.selectFirst("a.result__a") ?: block.selectFirst("h2 a") ?: continue
            val title = anchor.text().trim()
            val href = resolveHref(anchor.attr("href"))
            if (title.isEmpty() || href.isEmpty()) continue
            if (href.startsWith("https://duckduckgo.com/y.js")) continue
            val snippet = block.selectFirst(".result__snippet")?.text()?.trim().orEmpty()
            hits += SearchHit(title, href, snippet)
            if (hits.size >= maxResults) break
        }
        return hits
    }

    private fun parseLiteResults(html: String, maxResults: Int): List<SearchHit> {
        val doc = Jsoup.parse(html, "https://lite.duckduckgo.com")
        val hits = mutableListOf<SearchHit>()
        for (anchor in doc.select("a.result-link")) {
            val title = anchor.text().trim()
            val href = resolveHref(anchor.attr("href"))
            if (title.isEmpty() || href.isEmpty()) continue
            val row = anchor.parents().firstOrNull { it.tagName() == "tr" }
            val snippet = row?.nextElementSibling()?.selectFirst("td.result-snippet")?.text()?.trim().orEmpty()
            hits += SearchHit(title, href, snippet)
            if (hits.size >= maxResults) break
        }
        return hits
    }

    /**
     * Turns a page into Markdown-ish text.
     *
     * Jsoup removes the chrome; scoring then picks the densest container, favouring
     * `<article>`/`<main>` the way Trafilatura does. Rendering is block-level so
     * headings, lists, quotes and tables survive instead of collapsing into one
     * paragraph.
     */
    internal fun extractMarkdown(html: String, url: String, maxChars: Int): String {
        val doc = Jsoup.parse(html, url)
        doc.select(
            "script,style,noscript,nav,header,footer,aside,form,iframe,svg,canvas," +
                "button,select,option,template,figure figcaption",
        ).remove()

        val body = doc.body() ?: return ""
        val candidates = body.select("article,main,[role=main],div,section").ifEmpty { listOf(body) }
        val best = candidates.maxByOrNull { score(it) } ?: body
        val rendered = render(best)
        val text = if (rendered.length > 150) rendered else best.text()
        return text.take(maxChars).trim()
    }

    private fun score(element: Element): Int {
        val text = element.text().length
        if (text == 0) return 0
        val linkText = element.select("a").sumOf { it.text().length }
        val paragraphs = element.select("p").size
        val structural = when (element.tagName()) {
            "article", "main" -> 200
            "section" -> 60
            else -> 0
        }
        return text - linkText * 2 + paragraphs * 50 + structural
    }

    private fun render(root: Element): String {
        val selector = "h1,h2,h3,h4,h5,h6,p,li,pre,blockquote,tr,dt,dd"
        val blocks = root.select(selector)
        val sb = StringBuilder()
        for (element in blocks) {
            // Skip a block nested inside another emitted block: its text is already
            // included, and repeating it is what makes naive extractors unreadable.
            if (element.parents().any { parent -> parent !== root && parent.`is`(selector) }) continue
            when (element.tagName()) {
                "h1", "h2", "h3", "h4", "h5", "h6" -> {
                    val level = element.tagName().substring(1).toIntOrNull() ?: 1
                    sb.append("#".repeat(level)).append(' ').append(element.text().trim()).append("\n\n")
                }
                "li" -> sb.append("- ").append(element.text().trim()).append('\n')
                "pre" -> sb.append("```\n").append(element.wholeText().trim()).append("\n```\n\n")
                "blockquote" -> sb.append("> ").append(element.text().trim()).append("\n\n")
                "tr" -> {
                    val cells = element.select("th,td").map { it.text().trim() }
                    if (cells.isNotEmpty()) sb.append("| ").append(cells.joinToString(" | ")).append(" |\n")
                }
                "dt" -> sb.append("**").append(element.text().trim()).append("**\n")
                "dd" -> sb.append(element.text().trim()).append("\n\n")
                else -> sb.append(element.text().trim()).append("\n\n")
            }
        }
        return sb.toString().replace(Regex("\n{3,}"), "\n\n").trim()
    }

    /**
     * Expands DuckDuckGo's redirect wrapper (and protocol-relative links) back to
     * the real target before its domain is used for deduplication.
     */
    internal fun resolveHref(href: String): String {
        val absolute = when {
            href.startsWith("//") -> "https:$href"
            href.startsWith("/") -> "https://duckduckgo.com$href"
            else -> href
        }
        val marker = absolute.indexOf("uddg=")
        if (marker < 0) return absolute
        val value = absolute.substring(marker + 5).substringBefore('&')
        return runCatching { URLDecoder.decode(value, "UTF-8") }.getOrDefault(absolute)
    }

    private fun normalizeGithubUrl(url: String): String {
        if ("github.com" in url && "/blob/" in url) {
            return url.replace("github.com", "raw.githubusercontent.com").replace("/blob/", "/")
        }
        val match = Regex("^https?://github\\.com/([^/]+)/([^/]+?)(?:/tree/([^/]+))?/?$").find(url)
        if (match != null) {
            val user = match.groupValues[1]
            val repo = match.groupValues[2]
            val branch = match.groupValues[3].ifBlank { "main" }
            return "https://raw.githubusercontent.com/$user/$repo/$branch/README.md"
        }
        return url
    }

    private fun isRawText(url: String): Boolean {
        if ("raw.githubusercontent.com" in url) return true
        val path = url.substringBefore('?')
        return listOf(".md", ".txt", ".json", ".py", ".ts", ".rs", ".go").any(path::endsWith)
    }

    private fun get(url: String, timeoutSeconds: Long): String? {
        val request = Request.Builder()
            .url(url)
            .header("User-Agent", USER_AGENT)
            .header("Accept-Language", ACCEPT_LANGUAGE)
            .build()
        val scoped = client.newBuilder().readTimeout(timeoutSeconds, TimeUnit.SECONDS).build()
        return scoped.newCall(request).execute().use { response ->
            if (!response.isSuccessful) return null
            response.body?.string()
        }
    }

    private fun post(url: String, body: FormBody, timeoutSeconds: Long): String? {
        val request = Request.Builder()
            .url(url)
            .header("User-Agent", USER_AGENT)
            .header("Accept-Language", ACCEPT_LANGUAGE)
            .post(body)
            .build()
        val scoped = client.newBuilder().readTimeout(timeoutSeconds, TimeUnit.SECONDS).build()
        return scoped.newCall(request).execute().use { response ->
            if (!response.isSuccessful) return null
            response.body?.string()
        }
    }

    private fun encode(value: String): String =
        java.net.URLEncoder.encode(value, "UTF-8")

    companion object {
        private const val USER_AGENT =
            "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 " +
                "(KHTML, like Gecko) Chrome/126.0.0.0 Safari/537.36"
        private const val ACCEPT_LANGUAGE = "en-US,en;q=0.9,id;q=0.8"

        private fun defaultClient(): OkHttpClient = OkHttpClient.Builder()
            .connectTimeout(8, TimeUnit.SECONDS)
            .readTimeout(12, TimeUnit.SECONDS)
            .followRedirects(true)
            .followSslRedirects(true)
            .build()
    }
}
