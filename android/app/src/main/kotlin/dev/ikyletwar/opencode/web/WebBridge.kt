package dev.ikyletwar.opencode.web

import dev.ikyletwar.opencode.mcp.ClientMcpBridge
import kotlinx.coroutines.CoroutineScope

/**
 * Hosts the `web_*` MCP server inside the app.
 *
 * Transport, reconnect and status come from [ClientMcpBridge]; this class only
 * fixes the server name and the tool catalogue. No subprocess is involved.
 */
class WebBridge(
    registry: WebToolRegistry,
    scope: CoroutineScope,
) : ClientMcpBridge("web", "Web research", registry, scope)
