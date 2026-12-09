package dev.ikyletwar.opencode.device

import dev.ikyletwar.opencode.mcp.ClientMcpBridge
import kotlinx.coroutines.CoroutineScope

/**
 * Hosts the `android_*` MCP server inside the app. All transport, reconnect and
 * status handling lives in [ClientMcpBridge]; this class only fixes the server
 * name and delegates tool dispatch to the device registry.
 */
class DeviceBridge(
    registry: DeviceToolRegistry,
    scope: CoroutineScope,
) : ClientMcpBridge("android", "Android device", registry, scope)
