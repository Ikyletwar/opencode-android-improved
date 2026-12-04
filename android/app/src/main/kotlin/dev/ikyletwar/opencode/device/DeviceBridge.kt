package dev.ikyletwar.opencode.device

import android.util.Log
import dev.ikyletwar.opencode.core.engine.EngineCredentials
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import org.json.JSONArray
import org.json.JSONObject

/**
 * Hosts the `android_*` MCP server inside the app and attaches it to the engine.
 *
 * The engine is the MCP client here: it opens a WebSocket to
 * `/api/experimental/client-mcp` and asks for tools over JSON-RPC. Keeping the
 * bridge on the app side means every device action runs with the app's own UID,
 * so `startActivity`, `AlarmManager` and `/sdcard` behave exactly as they do for
 * the UI — no shell shim, no root, no second process.
 */
class DeviceBridge(
    private val registry: DeviceToolRegistry,
    private val scope: CoroutineScope,
) {
    data class Status(
        val enabled: Boolean = true,
        val connected: Boolean = false,
        val connecting: Boolean = false,
        val toolCount: Int = 0,
        val lastError: String? = null,
    )

    private val _status = MutableStateFlow(Status())
    val status: StateFlow<Status> = _status.asStateFlow()

    private val client = OkHttpClient.Builder()
        .connectTimeout(5, TimeUnit.SECONDS)
        .readTimeout(0, TimeUnit.MILLISECONDS)
        .pingInterval(20, TimeUnit.SECONDS)
        .retryOnConnectionFailure(false)
        .build()

    private var socket: WebSocket? = null
    private var target: EngineCredentials? = null
    private var workspace: String? = null
    private var reconnect: Job? = null
    private var attempt = 0
    private var enabled = true

    /** Called whenever the engine state changes. Idempotent for the same target. */
    fun update(credentials: EngineCredentials?, workspace: String, enabled: Boolean) {
        if (!enabled || credentials == null) {
            this.enabled = enabled
            stop(keepEnabled = true)
            return
        }
        this.enabled = true
        if (target?.baseUrl == credentials.baseUrl &&
            this.workspace == workspace &&
            (socket != null || reconnect?.isActive == true)
        ) return
        stop(keepEnabled = true)
        target = credentials
        this.workspace = workspace
        connect()
    }

    suspend fun execute(name: String, args: JSONObject): DeviceToolRegistry.Result =
        registry.call(name, args)

    private fun connect() {
        val credentials = target ?: return
        val directory = workspace ?: return
        reconnect?.cancel()
        reconnect = null
        _status.value = _status.value.copy(connecting = true, connected = false)
        val url = runCatching {
            credentials.baseUrl.toHttpUrl().newBuilder()
                .addPathSegments("api/experimental/client-mcp")
                .addQueryParameter("name", SERVER_NAME)
                .addQueryParameter("location[directory]", directory)
                .build()
                .toString()
                .replaceFirst("http://", "ws://")
                .replaceFirst("https://", "wss://")
        }.getOrElse {
            _status.value = _status.value.copy(connecting = false, lastError = "Bad engine URL: ${it.message}")
            return
        }

        val request = Request.Builder()
            .url(url)
            .header("Authorization", credentials.basicAuthHeader)
            .build()
        socket = client.newWebSocket(request, listener(url))
        Log.i(TAG, "attaching client MCP as $SERVER_NAME to $url")
    }

    private fun listener(url: String) = object : WebSocketListener() {
        override fun onOpen(webSocket: WebSocket, response: Response) {
            attempt = 0
            _status.value = _status.value.copy(connected = true, connecting = false, lastError = null)
            Log.i(TAG, "client MCP attached ($url)")
        }

        override fun onMessage(webSocket: WebSocket, text: String) {
            handle(webSocket, text)
        }

        override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
            webSocket.close(1000, null)
        }

        override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
            if (socket === webSocket) socket = null
            _status.value = _status.value.copy(connected = false, connecting = false)
            if (enabled) scheduleReconnect("closed ($code ${reason.take(80)})")
        }

        override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
            if (socket === webSocket) socket = null
            val message = response?.let { "HTTP ${it.code}" } ?: t.message ?: t.javaClass.simpleName
            _status.value = _status.value.copy(connected = false, connecting = false, lastError = message)
            Log.w(TAG, "client MCP failed: $message")
            if (enabled) scheduleReconnect(message)
        }
    }

    private fun scheduleReconnect(reason: String) {
        reconnect?.cancel()
        val delayMs = (500L shl attempt.coerceAtMost(5)).coerceAtMost(10_000L)
        attempt++
        _status.value = _status.value.copy(lastError = reason)
        reconnect = scope.launch {
            delay(delayMs)
            if (enabled && target != null) connect()
        }
    }

    private fun handle(webSocket: WebSocket, text: String) {
        val message = runCatching { JSONObject(text) }.getOrNull() ?: return
        val method = message.optString("method")
        if (method.isEmpty()) return
        val id = message.opt("id") ?: return // notification
        when (method) {
            "initialize" -> {
                val params = message.optJSONObject("params")
                val protocol = params?.optString("protocolVersion")?.takeIf { it.isNotBlank() } ?: PROTOCOL_VERSION
                reply(
                    webSocket,
                    id,
                    JSONObject()
                        .put("protocolVersion", protocol)
                        .put("capabilities", JSONObject().put("tools", JSONObject()))
                        .put("serverInfo", JSONObject().put("name", SERVER_NAME).put("title", "Android device").put("version", VERSION)),
                )
            }
            "ping" -> reply(webSocket, id, JSONObject())
            "tools/list" -> {
                val tools = registry.listJson()
                _status.value = _status.value.copy(toolCount = tools.length(), connected = true, lastError = null)
                reply(webSocket, id, JSONObject().put("tools", tools))
            }
            "tools/call" -> {
                val params = message.optJSONObject("params")
                val name = params?.optString("name").orEmpty()
                val arguments = params?.optJSONObject("arguments") ?: JSONObject()
                scope.launch {
                    val result = registry.call(name, arguments)
                    reply(
                        webSocket,
                        id,
                        JSONObject()
                            .put(
                                "content",
                                JSONArray().put(JSONObject().put("type", "text").put("text", result.text)),
                            )
                            .put("isError", result.isError),
                    )
                }
            }
            else -> error(webSocket, id, -32601, "Method not found: $method")
        }
    }

    private fun reply(webSocket: WebSocket, id: Any, result: JSONObject) {
        val payload = JSONObject().put("jsonrpc", "2.0").put("id", id).put("result", result)
        webSocket.send(payload.toString())
    }

    private fun error(webSocket: WebSocket, id: Any, code: Int, message: String) {
        val payload = JSONObject()
            .put("jsonrpc", "2.0")
            .put("id", id)
            .put(
                "error",
                JSONObject().put("code", code).put("message", message),
            )
        webSocket.send(payload.toString())
    }

    private fun stop(keepEnabled: Boolean) {
        enabled = keepEnabled && enabled
        reconnect?.cancel()
        reconnect = null
        socket?.close(1000, null)
        socket = null
        target = null
        workspace = null
        attempt = 0
        _status.value = Status(enabled = enabled)
    }

    companion object {
        private const val TAG = "DeviceBridge"
        private const val SERVER_NAME = "android"
        private const val VERSION = "1.0.0"
        private const val PROTOCOL_VERSION = "2025-11-25"
    }
}
