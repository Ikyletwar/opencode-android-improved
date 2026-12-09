package dev.ikyletwar.opencode.ui.providers

import java.io.IOException
import java.util.Locale
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject

/**
 * Fixed catalogues for the two OpenAI-compatible gateways in Provider Connect.
 *
 * AppVerse serves whatever `/v1/models` returns for the caller's key. TokenPortal
 * exposes every model publicly, but only the ids in [UNLIMITED_MODEL_IDS] belong to
 * the monthly Unlimited plan, so that whitelist is applied before anything is
 * written to the engine config.
 */
object GatewayCatalog {

    data class Provider(
        val id: String,
        val name: String,
        val baseURL: String,
        val modelsURL: String,
        val chatURL: String,
        val defaultModelID: String,
        val keyHint: String,
        val keyPageURL: String,
        val unlimitedOnly: Boolean,
    )

    data class Model(
        val id: String,
        val name: String,
        val context: Long,
        val reasoning: Boolean,
        val tools: Boolean,
    )

    data class Connected(val models: List<Model>, val defaultModelID: String)

    sealed interface ConnectOutcome {
        data class Success(val value: Connected) : ConnectOutcome
        data class Failure(val message: String) : ConnectOutcome
    }

    val APPVERSE = Provider(
        id = "appverse",
        name = "AppVerse",
        baseURL = "https://ai.appverse.id/v1",
        modelsURL = "https://ai.appverse.id/v1/models",
        chatURL = "https://ai.appverse.id/v1/chat/completions",
        defaultModelID = "appverse3/DeepSeek-V4.1-Flash",
        keyHint = "gateway key",
        keyPageURL = "https://appverse.id/ai-gateway",
        unlimitedOnly = false,
    )

    val TOKENPORTAL = Provider(
        id = "tokenportal",
        name = "TokenPortal",
        baseURL = "https://tokenportal.id/v1",
        modelsURL = "https://tokenportal.id/v1/models",
        chatURL = "https://tokenportal.id/v1/chat/completions",
        defaultModelID = "deepseek-v4.1-flash-unli",
        keyHint = "tp-…",
        keyPageURL = "https://tokenportal.id/pricing",
        unlimitedOnly = true,
    )

    val providers: List<Provider> = listOf(APPVERSE, TOKENPORTAL)

    /** Exact ids of the 19 models in TokenPortal's monthly (and every other) Unlimited plan. */
    val UNLIMITED_MODEL_IDS: List<String> = listOf(
        "grok-47-unli",
        "deepseek-unrestricted",
        "deepseek-v4-flash-unli",
        "deepseek-v4.1-flash-unli",
        "qwen3.8-27b-unli",
        "glm-53-flash-unli",
        "mimo-v2.6-flash-uncensored",
        "mimo-v26-flash-unli",
        "nemotron-3-super-unli",
        "nemotron-lightning-unli",
        "nemotron-ultra-unli",
        "combo-jailbreak",
        "auto-unli",
        "beam-1.0-unli",
        "lfm-2.5-2.6b-unli",
        "mercury-3",
        "minimax-m2.7-unli",
        "minimax-m3.1-flash-unli",
        "north-mini-code-unli",
    )

    private val unlimited: Set<String> = UNLIMITED_MODEL_IDS.toSet()
    private val JSON = "application/json; charset=utf-8".toMediaType()

    private val client = OkHttpClient.Builder()
        .connectTimeout(10, TimeUnit.SECONDS)
        .readTimeout(20, TimeUnit.SECONDS)
        .callTimeout(25, TimeUnit.SECONDS)
        .build()

    suspend fun connect(provider: Provider, key: String): ConnectOutcome = withContext(Dispatchers.IO) {
        try {
            val models = fetchModels(provider, key)
            if (models.isEmpty()) {
                return@withContext ConnectOutcome.Failure(
                    "${provider.name} returned no usable models for this key",
                )
            }
            val default = models.firstOrNull { it.id == provider.defaultModelID }?.id
                ?: models.firstOrNull { it.reasoning && it.tools }?.id
                ?: models.first().id
            val problem = validate(provider, key, default)
            if (problem != null) {
                ConnectOutcome.Failure(problem)
            } else {
                ConnectOutcome.Success(Connected(models, default))
            }
        } catch (e: Exception) {
            ConnectOutcome.Failure(e.message ?: "Network error talking to ${provider.name}")
        }
    }

    private fun fetchModels(provider: Provider, key: String): List<Model> {
        val request = Request.Builder()
            .url(provider.modelsURL)
            .header("Authorization", "Bearer ${key.trim()}")
            .get()
            .build()
        client.newCall(request).execute().use { response ->
            val body = response.body?.string().orEmpty()
            if (!response.isSuccessful) throw IOException("${provider.name} models HTTP ${response.code}")
            return parse(provider, body)
        }
    }

    /** A one-token completion: the cheapest proof that the key is accepted. */
    private fun validate(provider: Provider, key: String, model: String): String? {
        val body = JSONObject()
            .put("model", model)
            .put("messages", JSONArray().put(JSONObject().put("role", "user").put("content", "ping")))
            .put("max_tokens", 1)
            .put("stream", false)
            .toString()
        val request = Request.Builder()
            .url(provider.chatURL)
            .header("Authorization", "Bearer ${key.trim()}")
            .post(body.toRequestBody(JSON))
            .build()
        return try {
            client.newCall(request).execute().use { response ->
                val text = response.body?.string().orEmpty()
                when {
                    response.isSuccessful -> null
                    response.code == 401 || response.code == 403 ->
                        "${provider.name} rejected the key (HTTP ${response.code})."
                    response.code == 402 || response.code == 429 -> null
                    else -> "${provider.name} returned HTTP ${response.code}: ${text.take(200)}"
                }
            }
        } catch (e: Exception) {
            e.message ?: "Network error talking to ${provider.name}"
        }
    }

    fun parse(provider: Provider, raw: String): List<Model> {
        val data = JSONObject(raw).optJSONArray("data") ?: JSONArray()
        val models = ArrayList<Model>(data.length())
        for (index in 0 until data.length()) {
            val item = data.optJSONObject(index) ?: continue
            val id = item.optString("id")
            if (id.isBlank()) continue
            if (provider.unlimitedOnly && id !in unlimited) continue
            val capabilities = item.optJSONArray("capabilities")
            models += Model(
                id = id,
                name = item.optString("name").ifBlank { id },
                context = when {
                    item.has("context_length") -> item.optLong("context_length")
                    item.has("context_window") -> item.optLong("context_window")
                    else -> 0L
                },
                reasoning = item.optBoolean("reasoning", false) ||
                    item.optBoolean("supports_reasoning", false) ||
                    hasCapability(capabilities, "reasoning"),
                tools = item.optBoolean("tool_call", false) ||
                    hasCapability(capabilities, "tools"),
            )
        }
        return models.sortedWith(compareBy<Model> { it.name.lowercase(Locale.ROOT) })
    }

    private fun hasCapability(capabilities: JSONArray?, value: String): Boolean {
        if (capabilities == null) return false
        for (index in 0 until capabilities.length()) {
            if (capabilities.optString(index) == value) return true
        }
        return false
    }
}
