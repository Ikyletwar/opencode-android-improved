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
import org.json.JSONObject

/**
 * Kenari's public model catalogue and key check.
 *
 * `GET /v1/models` needs no key, which is what makes the picker useful before the
 * user has an account: it can show the free models and their reasoning support
 * without spending a request. A key is still required to chat; the free tier is a
 * quota, not an anonymous mode.
 */
object KenariCatalog {
    const val BASE_URL = "https://kenari.id/v1"
    private const val MODELS_URL = "$BASE_URL/models"
    private const val CHAT_URL = "$BASE_URL/chat/completions"
    private const val MODELS_DEV_PROVIDER = "kenari"

    data class Model(
        val id: String,
        val name: String,
        val free: Boolean,
        val reasoning: Boolean,
        val tools: Boolean,
        val context: Long,
        val output: Long,
    ) {
        val label: String get() = if (free) "$name · FREE" else name
    }

    data class Catalog(val models: List<Model>) {
        val freeModels: List<Model> get() = models.filter { it.free }
        val defaultModel: Model?
            get() = models.firstOrNull { it.id == "deepseek-v4-1-flash" }
                ?: freeModels.firstOrNull { it.reasoning && it.tools }
                ?: freeModels.firstOrNull()
                ?: models.firstOrNull()
    }

    sealed interface SaveResult {
        data class Saved(val viaCatalog: Boolean) : SaveResult
        data class InvalidKey(val message: String) : SaveResult
        data class Failed(val message: String) : SaveResult
    }

    private val client = OkHttpClient.Builder()
        .connectTimeout(10, TimeUnit.SECONDS)
        .readTimeout(20, TimeUnit.SECONDS)
        .callTimeout(25, TimeUnit.SECONDS)
        .build()

    private val JSON = "application/json; charset=utf-8".toMediaType()

    suspend fun fetch(): Result<Catalog> = withContext(Dispatchers.IO) {
        runCatching {
            val request = Request.Builder().url(MODELS_URL).get().build()
            client.newCall(request).execute().use { response ->
                val body = response.body?.string().orEmpty()
                if (!response.isSuccessful) throw IOException("Kenari models HTTP ${response.code}")
                parse(body)
            }
        }
    }

    /** A one-token completion on a free model: the cheapest way to prove the key works. */
    suspend fun validate(key: String, model: String): SaveResult = withContext(Dispatchers.IO) {
        val body = JSONObject()
            .put("model", model)
            .put("messages", org.json.JSONArray().put(JSONObject().put("role", "user").put("content", "ping")))
            .put("max_tokens", 1)
            .put("stream", false)
            .toString()
        val request = Request.Builder()
            .url(CHAT_URL)
            .header("Authorization", "Bearer ${key.trim()}")
            .post(body.toRequestBody(JSON))
            .build()
        try {
            client.newCall(request).execute().use { response ->
                val text = response.body?.string().orEmpty()
                when {
                    response.isSuccessful -> SaveResult.Saved(viaCatalog = true)
                    response.code == 401 || response.code == 403 ->
                        SaveResult.InvalidKey("Kenari rejected the key (HTTP ${response.code}). Check that it starts with kn- and was copied in full.")
                    response.code == 402 || response.code == 429 ->
                        SaveResult.Saved(viaCatalog = true) // key accepted, wallet/quota is a runtime concern
                    else -> SaveResult.Failed("Kenari returned HTTP ${response.code}: ${text.take(200)}")
                }
            }
        } catch (e: Exception) {
            SaveResult.Failed(e.message ?: "Network error talking to Kenari")
        }
    }

    fun parse(raw: String): Catalog {
        val data = JSONObject(raw).optJSONArray("data") ?: org.json.JSONArray()
        val models = ArrayList<Model>(data.length())
        for (index in 0 until data.length()) {
            val item = data.optJSONObject(index) ?: continue
            val id = item.optString("id")
            if (id.isBlank()) continue
            if (!isChatModel(item)) continue
            val pricing = item.optJSONObject("pricing")
            val free = pricing?.optBoolean("free") == true || id.endsWith(":free")
            models += Model(
                id = id,
                name = item.optString("name").ifBlank { id },
                free = free,
                reasoning = item.optBoolean("reasoning", false),
                tools = item.optBoolean("tool_call", false),
                context = item.optLong("context_length", 0),
                output = item.optLong("max_output_tokens", 0),
            )
        }
        return Catalog(
            models.sortedWith(
                compareBy<Model> { !it.free }
                    .thenBy { !it.reasoning }
                    .thenBy { it.name.lowercase(Locale.ROOT) },
            ),
        )
    }

    private fun isChatModel(item: JSONObject): Boolean {
        val endpoints = item.optJSONArray("endpoints")
        if (endpoints != null) {
            for (index in 0 until endpoints.length()) {
                if (endpoints.optString(index) == "chat") return true
            }
        }
        val protocols = item.optJSONArray("protocols")
        if (protocols != null) {
            for (index in 0 until protocols.length()) {
                if (protocols.optString(index) == "openai-chat") return true
            }
        }
        return endpoints == null && protocols == null
    }

    fun modelsDevProviderID(): String = MODELS_DEV_PROVIDER
}
