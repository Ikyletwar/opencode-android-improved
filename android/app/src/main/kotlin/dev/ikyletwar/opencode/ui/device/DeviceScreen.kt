package dev.ikyletwar.opencode.ui.device

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.ikyletwar.opencode.OpenCodeApplication
import dev.ikyletwar.opencode.R
import dev.ikyletwar.opencode.core.design.OpenCodeColors
import dev.ikyletwar.opencode.core.design.OpenCodeTheme
import dev.ikyletwar.opencode.core.design.OpenCodeTypography
import dev.ikyletwar.opencode.device.DeviceSettings
import dev.ikyletwar.opencode.mcp.ClientMcpBridge.Status
import dev.ikyletwar.opencode.mcp.McpServers
import dev.ikyletwar.opencode.ui.CardGroup
import dev.ikyletwar.opencode.ui.Glyph
import dev.ikyletwar.opencode.ui.IconBadge
import dev.ikyletwar.opencode.ui.RowDivider
import dev.ikyletwar.opencode.ui.ScreenScaffold
import dev.ikyletwar.opencode.ui.TextAction
import dev.ikyletwar.opencode.web.WebSettings
import kotlinx.coroutines.launch
import org.json.JSONObject

/**
 * Device-control switchboard.
 *
 * Two jobs: show whether the model actually has a device bridge, and give the
 * operator a way to prove a tool works without waiting for a model turn. The test
 * buttons call the same registry the engine calls, so a green result here is the
 * same code path the agent will take.
 */
@Composable
fun DeviceScreen(app: OpenCodeApplication, onBack: () -> Unit) {
    val colors = OpenCodeTheme.colors
    val spacing = OpenCodeTheme.tokens.spacing
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val status by app.deviceBridge.status.collectAsState()
    val hostStatus by app.mcpHost.statuses.collectAsState()

    var enabled by remember { mutableStateOf(DeviceSettings.enabled(context)) }
    var uiEnabled by remember { mutableStateOf(DeviceSettings.uiEnabled(context)) }
    var codeEnabled by remember { mutableStateOf(DeviceSettings.codeEnabled(context)) }
    var webEnabled by remember { mutableStateOf(WebSettings.enabled(context)) }
    var trusted by remember { mutableStateOf(DeviceSettings.trusted(context)) }
    var uiTrusted by remember { mutableStateOf(DeviceSettings.uiTrusted(context)) }
    var codeTrusted by remember { mutableStateOf(DeviceSettings.codeTrusted(context)) }
    var webTrusted by remember { mutableStateOf(WebSettings.trusted(context)) }
    var output by remember { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }
    var refresh by remember { mutableStateOf(0) }

    val permissions = remember(refresh, enabled) { app.deviceActions.permissionStatus() }

    fun runTool(name: String, args: JSONObject = JSONObject()) {
        if (busy) return
        busy = true
        scope.launch {
            val result = app.deviceBridge.execute(name, args)
            output = (if (result.isError) "ERROR: " else "") + result.text
            busy = false
        }
    }

    fun runHostTool(server: String, name: String, args: JSONObject = JSONObject()) {
        if (busy) return
        busy = true
        scope.launch {
            val bridge = app.mcpHost.bridges.firstOrNull { it.serverName == server }
            val result = bridge?.execute(name, args)
            output = if (result == null) "ERROR: server $server is not available" else
                (if (result.isError) "ERROR: " else "") + result.text
            busy = false
        }
    }

    ScreenScaffold(
        title = stringResource(R.string.device_title),
        onBack = onBack,
        actions = {
            TextAction(
                label = stringResource(R.string.common_refresh),
                onClick = {
                    refresh++
                    app.syncDeviceBridge()
                },
            )
        },
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = spacing.lg, vertical = spacing.sm),
        ) {
            Text(
                text = stringResource(R.string.device_intro),
                style = OpenCodeTypography.bodySmall,
                color = colors.onSurfaceMuted,
                modifier = Modifier.padding(bottom = spacing.sm),
            )

            CardGroup {
                ToggleRow(
                    glyph = Glyph.Bot,
                    title = stringResource(R.string.device_enabled_title),
                    subtitle = stringResource(R.string.device_enabled_body),
                    checked = enabled,
                ) { value ->
                    enabled = value
                    app.setDeviceEnabled(value)
                }
                RowDivider(inset = spacing.md + 36.dp + spacing.md)
                ToggleRow(
                    glyph = Glyph.Check,
                    title = stringResource(R.string.device_trusted_title),
                    subtitle = stringResource(R.string.device_trusted_body),
                    checked = trusted,
                ) { value ->
                    trusted = value
                    app.setDeviceTrusted(value)
                }
                RowDivider(inset = spacing.md + 36.dp + spacing.md)
                ToggleRow(
                    glyph = Glyph.Bot,
                    title = stringResource(R.string.device_ui_enabled_title),
                    subtitle = stringResource(R.string.device_ui_enabled_body),
                    checked = uiEnabled,
                ) { value ->
                    uiEnabled = value
                    app.setUiEnabled(value)
                }
                RowDivider(inset = spacing.md + 36.dp + spacing.md)
                ToggleRow(
                    glyph = Glyph.Bot,
                    title = stringResource(R.string.device_code_enabled_title),
                    subtitle = stringResource(R.string.device_code_enabled_body),
                    checked = codeEnabled,
                ) { value ->
                    codeEnabled = value
                    app.setCodeEnabled(value)
                }
                RowDivider(inset = spacing.md + 36.dp + spacing.md)
                ToggleRow(
                    glyph = Glyph.Globe,
                    title = stringResource(R.string.device_web_enabled_title),
                    subtitle = stringResource(R.string.device_web_enabled_body),
                    checked = webEnabled,
                ) { value ->
                    webEnabled = value
                    app.setWebEnabled(value)
                }
            }

            Section(stringResource(R.string.device_section_status))
            CardGroup {
                InfoRow(
                    label = stringResource(R.string.device_bridge),
                    value = when {
                        !enabled -> stringResource(R.string.device_off)
                        status.connected -> stringResource(R.string.device_connected_tools, status.toolCount)
                        status.connecting -> stringResource(R.string.device_connecting)
                        else -> stringResource(R.string.device_disconnected)
                    },
                    color = when {
                        !enabled -> colors.onSurfaceFaint
                        status.connected -> colors.success
                        status.lastError != null -> colors.danger
                        else -> colors.warning
                    },
                )
                status.lastError?.takeIf { it.isNotBlank() }?.let {
                    RowDivider(inset = spacing.md)
                    InfoRow(label = stringResource(R.string.device_last_error), value = it, color = colors.danger)
                }
            }

            Section(stringResource(R.string.device_section_servers))
            CardGroup {
                ServerRow(
                    name = stringResource(R.string.device_server_android),
                    status = hostStatus[McpServers.ANDROID],
                    colors = colors,
                )
                RowDivider(inset = spacing.md)
                ServerRow(
                    name = stringResource(R.string.device_server_ui),
                    status = hostStatus[McpServers.ANDROID_UI],
                    colors = colors,
                )
                RowDivider(inset = spacing.md)
                ServerRow(
                    name = stringResource(R.string.device_server_code),
                    status = hostStatus[McpServers.CODE],
                    colors = colors,
                )
                RowDivider(inset = spacing.md)
                ServerRow(
                    name = stringResource(R.string.device_server_web),
                    status = hostStatus[McpServers.WEB],
                    colors = colors,
                )
                RowDivider(inset = spacing.md)
                ServerRow(
                    name = stringResource(R.string.device_server_python),
                    status = hostStatus[McpServers.PYTHON],
                    colors = colors,
                )
                RowDivider(inset = spacing.md)
                ServerRow(
                    name = stringResource(R.string.device_server_root),
                    status = hostStatus[McpServers.ROOT],
                    colors = colors,
                )
                RowDivider(inset = spacing.md + 36.dp + spacing.md)
                ToggleRow(
                    glyph = Glyph.Check,
                    title = stringResource(R.string.device_ui_trusted_title),
                    subtitle = stringResource(R.string.device_ui_trusted_body),
                    checked = uiTrusted,
                ) { value ->
                    uiTrusted = value
                    app.setUiTrusted(value)
                }
                RowDivider(inset = spacing.md + 36.dp + spacing.md)
                ToggleRow(
                    glyph = Glyph.Check,
                    title = stringResource(R.string.device_code_trusted_title),
                    subtitle = stringResource(R.string.device_code_trusted_body),
                    checked = codeTrusted,
                ) { value ->
                    codeTrusted = value
                    app.setCodeTrusted(value)
                }
                RowDivider(inset = spacing.md + 36.dp + spacing.md)
                ToggleRow(
                    glyph = Glyph.Check,
                    title = stringResource(R.string.device_web_trusted_title),
                    subtitle = stringResource(R.string.device_web_trusted_body),
                    checked = webTrusted,
                ) { value ->
                    webTrusted = value
                    app.setWebTrusted(value)
                }
            }

            Section(stringResource(R.string.device_section_permissions))
            CardGroup {
                PermissionRow(
                    label = stringResource(R.string.device_perm_files),
                    granted = permissions.optBoolean("allFiles"),
                    onClick = { runTool("open_settings", JSONObject().put("section", "all_files")) },
                )
                RowDivider(inset = spacing.md)
                PermissionRow(
                    label = stringResource(R.string.device_perm_notifications),
                    granted = permissions.optBoolean("notifications"),
                    onClick = { runTool("open_settings", JSONObject().put("section", "notifications")) },
                )
                RowDivider(inset = spacing.md)
                PermissionRow(
                    label = stringResource(R.string.device_perm_alarms),
                    granted = permissions.optBoolean("exactAlarms"),
                    onClick = { runTool("open_settings", JSONObject().put("section", "exact_alarms")) },
                )
                RowDivider(inset = spacing.md)
                PermissionRow(
                    label = stringResource(R.string.device_perm_overlay),
                    granted = permissions.optBoolean("overlay"),
                    onClick = { runTool("open_settings", JSONObject().put("section", "overlay")) },
                )
                RowDivider(inset = spacing.md)
                PermissionRow(
                    label = stringResource(R.string.device_perm_accessibility),
                    granted = permissions.optBoolean("accessibility"),
                    onClick = { runTool("open_settings", JSONObject().put("section", "accessibility")) },
                )
            }
            Text(
                text = stringResource(R.string.device_permission_note),
                style = OpenCodeTypography.label,
                color = colors.onSurfaceFaint,
                modifier = Modifier.padding(start = spacing.xs, top = spacing.sm),
            )

            Section(stringResource(R.string.device_section_tests))
            CardGroup {
                ActionRow(stringResource(R.string.device_test_chrome), enabled && !busy) {
                    runTool("open_app", JSONObject().put("app", "chrome"))
                }
                RowDivider(inset = spacing.md)
                ActionRow(stringResource(R.string.device_test_search), enabled && !busy) {
                    runTool("web_search", JSONObject().put("query", "wikipedia"))
                }
                RowDivider(inset = spacing.md)
                ActionRow(stringResource(R.string.device_test_web_search), webEnabled && !busy) {
                    runHostTool(McpServers.WEB, "search", JSONObject().put("query", "OpenCode AI coding agent"))
                }
                RowDivider(inset = spacing.md)
                ActionRow(stringResource(R.string.device_test_web_read), webEnabled && !busy) {
                    runHostTool(
                        McpServers.WEB,
                        "read_url",
                        JSONObject().put("url", "https://example.com").put("max_chars", 2000),
                    )
                }
                RowDivider(inset = spacing.md)
                ActionRow(stringResource(R.string.device_test_web_news), webEnabled && !busy) {
                    runHostTool(
                        McpServers.WEB,
                        "news_search",
                        JSONObject().put("query", "Android").put("max_results", 3),
                    )
                }
                RowDivider(inset = spacing.md)
                ActionRow(stringResource(R.string.device_test_timer), enabled && !busy) {
                    runTool("set_timer", JSONObject().put("seconds", 60).put("label", "OpenCode test"))
                }
                RowDivider(inset = spacing.md)
                ActionRow(stringResource(R.string.device_test_info), enabled && !busy) {
                    runTool("device_info")
                }
                RowDivider(inset = spacing.md)
                ActionRow(stringResource(R.string.device_test_storage), enabled && !busy) {
                    runTool("storage_list", JSONObject().put("path", "/sdcard").put("limit", 30))
                }
                RowDivider(inset = spacing.md)
                ActionRow(stringResource(R.string.device_test_ui_tree), uiEnabled && !busy) {
                    runHostTool(McpServers.ANDROID_UI, "tree")
                }
                RowDivider(inset = spacing.md)
                ActionRow(stringResource(R.string.device_test_run_js), codeEnabled && !busy) {
                    runHostTool(McpServers.CODE, "run_js", JSONObject().put("code", "console.log(1+1)"))
                }
                RowDivider(inset = spacing.md)
                ActionRow(stringResource(R.string.device_test_fs_list), codeEnabled && !busy) {
                    runHostTool(McpServers.CODE, "fs_list", JSONObject().put("path", "/sdcard").put("limit", 30))
                }
            }

            output?.let { text ->
                Section(stringResource(R.string.device_section_output))
                Text(
                    text = text,
                    style = OpenCodeTypography.bodySmall,
                    color = if (text.startsWith("ERROR:")) colors.danger else colors.onSurfaceMuted,
                    fontFamily = FontFamily.Monospace,
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(OpenCodeTheme.tokens.radius.md))
                        .background(colors.surface)
                        .padding(spacing.md),
                )
            }

            Text(
                text = stringResource(R.string.device_limits),
                style = OpenCodeTypography.label,
                color = colors.onSurfaceFaint,
                modifier = Modifier.padding(start = spacing.xs, top = spacing.lg, bottom = spacing.xl),
            )
        }
    }
}

@Composable
private fun Section(title: String) {
    Text(
        text = title.uppercase(),
        style = OpenCodeTypography.label,
        color = OpenCodeTheme.colors.onSurfaceFaint,
        modifier = Modifier.padding(
            start = OpenCodeTheme.tokens.spacing.xs,
            top = OpenCodeTheme.tokens.spacing.xl,
            bottom = OpenCodeTheme.tokens.spacing.sm,
        ),
    )
}

@Composable
private fun ServerRow(
    name: String,
    status: Status?,
    colors: OpenCodeColors,
) {
    val spacing = OpenCodeTheme.tokens.spacing
    val value = when {
        status == null -> stringResource(R.string.device_server_not_available)
        !status.enabled -> stringResource(R.string.device_off)
        status.connected -> stringResource(R.string.device_connected_tools, status.toolCount)
        status.connecting -> stringResource(R.string.device_connecting)
        else -> status.lastError?.takeIf { it.isNotBlank() } ?: stringResource(R.string.device_disconnected)
    }
    val color = when {
        status == null || !status.enabled -> colors.onSurfaceFaint
        status.connected -> colors.success
        status.lastError != null -> colors.danger
        else -> colors.warning
    }
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 48.dp)
            .padding(horizontal = spacing.md, vertical = spacing.sm),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(name, style = OpenCodeTypography.bodySmall, color = colors.onSurfaceMuted)
        Text(
            text = value,
            style = OpenCodeTypography.bodySmall,
            color = color,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier
                .weight(1f)
                .padding(start = spacing.md),
        )
    }
}

@Composable
private fun ToggleRow(
    glyph: Glyph,
    title: String,
    subtitle: String,
    checked: Boolean,
    onChange: (Boolean) -> Unit,
) {
    val colors = OpenCodeTheme.colors
    val spacing = OpenCodeTheme.tokens.spacing
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 64.dp)
            .padding(start = spacing.md, end = spacing.xs, top = spacing.sm, bottom = spacing.sm),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        IconBadge(glyph, tint = if (checked) colors.accent else colors.onSurfaceMuted)
        Column(
            modifier = Modifier
                .weight(1f)
                .padding(start = spacing.md),
        ) {
            Text(title, style = OpenCodeTypography.body, color = colors.onSurface)
            Text(
                subtitle,
                style = OpenCodeTypography.bodySmall,
                color = colors.onSurfaceMuted,
                maxLines = 3,
                overflow = TextOverflow.Ellipsis,
            )
        }
        Switch(checked = checked, onCheckedChange = onChange)
    }
}

@Composable
private fun InfoRow(label: String, value: String, color: androidx.compose.ui.graphics.Color) {
    val spacing = OpenCodeTheme.tokens.spacing
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 48.dp)
            .padding(horizontal = spacing.md, vertical = spacing.sm),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(label, style = OpenCodeTypography.bodySmall, color = OpenCodeTheme.colors.onSurfaceMuted)
        Text(
            text = value,
            style = OpenCodeTypography.bodySmall,
            color = color,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier
                .weight(1f)
                .padding(start = spacing.md),
        )
    }
}

@Composable
private fun PermissionRow(label: String, granted: Boolean, onClick: () -> Unit) {
    val colors = OpenCodeTheme.colors
    val spacing = OpenCodeTheme.tokens.spacing
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 48.dp)
            .clickable(onClick = onClick)
            .padding(horizontal = spacing.md, vertical = spacing.sm),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        Text(label, style = OpenCodeTypography.body, color = colors.onSurface)
        Text(
            text = stringResource(if (granted) R.string.device_perm_granted else R.string.device_perm_missing),
            style = OpenCodeTypography.bodySmall,
            color = if (granted) colors.success else colors.warning,
        )
    }
}

@Composable
private fun ActionRow(label: String, enabled: Boolean, onClick: () -> Unit) {
    val colors = OpenCodeTheme.colors
    val spacing = OpenCodeTheme.tokens.spacing
    Text(
        text = label,
        style = OpenCodeTypography.body,
        color = if (enabled) colors.accent else colors.onSurfaceFaint,
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 48.dp)
            .clickable(enabled = enabled, onClick = onClick)
            .padding(horizontal = spacing.md, vertical = spacing.md),
    )
}
