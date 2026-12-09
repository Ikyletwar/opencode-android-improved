package dev.ikyletwar.opencode.mcp

import dev.ikyletwar.opencode.core.engine.EngineCredentials
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import org.json.JSONObject

/** Server names are also the prefixes the engine puts on tool and permission names. */
object McpServers {
    const val ANDROID = "android"
    const val ANDROID_UI = "android_ui"
    const val CODE = "code"
    const val WEB = "web"
    const val PYTHON = "python"
    const val ROOT = "root"

    val ORDER = listOf(ANDROID, ANDROID_UI, CODE, WEB, PYTHON, ROOT)
}

/**
 * Owns one bridge per host server and publishes an aggregate status map.
 *
 * Credentials change on every engine restart and the workspace can change too;
 * a single [update] call re-applies both to every bridge. A per-server toggle only
 * touches that bridge, so the other three sockets stay attached.
 */
class McpHost(
    val bridges: List<ClientMcpBridge>,
    private val scope: CoroutineScope,
) {
    private val _statuses = MutableStateFlow<Map<String, ClientMcpBridge.Status>>(
        bridges.associate { it.serverName to it.status.value },
    )
    val statuses: StateFlow<Map<String, ClientMcpBridge.Status>> = _statuses.asStateFlow()

    private var credentials: EngineCredentials? = null
    private var workspace: String = ""

    init {
        require(bridges.map { it.serverName }.toSet().size == bridges.size) { "Duplicate MCP server name" }
        scope.launch {
            bridges.forEach { bridge ->
                launch {
                    bridge.status.collect { status ->
                        _statuses.update { current -> current + (bridge.serverName to status) }
                    }
                }
            }
        }
    }

    fun update(credentials: EngineCredentials?, workspace: String, enabled: Map<String, Boolean>) {
        this.credentials = credentials
        this.workspace = workspace
        bridges.forEach { bridge ->
            bridge.update(credentials, workspace, enabled[bridge.serverName] ?: false)
        }
    }

    fun setEnabled(name: String, enabled: Boolean) {
        update(credentials, workspace, mapOf(name to enabled))
    }

    fun status(name: String): ClientMcpBridge.Status? = _statuses.value[name]
}

/**
 * Phase 1 placeholder for servers whose tool catalogues land in later phases.
 * It advertises no tools and refuses every call, so capability is never faked.
 */
internal class PlaceholderToolSource(private val serverName: String) : HostToolSource {
    override suspend fun call(name: String, args: JSONObject): HostResult =
        HostResult("$serverName tool '$name' is not available in this build phase", isError = true)

    override fun list(): List<HostTool> = emptyList()
}
