package dev.ikyletwar.opencode.device

import org.json.JSONArray
import org.json.JSONObject

/**
 * The tool catalogue exposed to the engine over client-MCP.
 *
 * Names are deliberately verb-first and stable: the engine prefixes them with the
 * server name, so `open_app` reaches the model as `android_open_app`, which is also
 * the permission action the user sees.
 */
class DeviceToolRegistry(private val actions: DeviceActions) {

    data class Tool(
        val name: String,
        val description: String,
        val input: JSONObject,
        val required: List<String> = emptyList(),
    )

    data class Result(val text: String, val isError: Boolean = false)

    suspend fun call(name: String, args: JSONObject): Result {
        val tool = TOOLS.firstOrNull { it.name == name }
            ?: return Result("Unknown device tool: $name", isError = true)
        return try {
            Result(actions.execute(tool.name, args))
        } catch (e: DeviceActionException) {
            Result(e.message ?: "Device action failed", isError = true)
        } catch (e: SecurityException) {
            Result("Android denied the action: ${e.message}", isError = true)
        } catch (e: Exception) {
            Result("Device action failed: ${e.message ?: e.javaClass.simpleName}", isError = true)
        }
    }

    fun listJson(): JSONArray = JSONArray().apply {
        TOOLS.forEach { tool ->
            put(
                JSONObject()
                    .put("name", tool.name)
                    .put("description", tool.description)
                    .put("inputSchema", schema(tool)),
            )
        }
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

        private fun bool(description: String): JSONObject =
            JSONObject().put("type", "boolean").put("description", description)

        val TOOLS: List<Tool> = listOf(
            Tool(
                name = "open_app",
                description = "Launch an installed Android app by package name or common name " +
                    "(chrome, whatsapp, youtube, maps, camera, settings, …). " +
                    "Use this for requests like \"buka chrome\" / \"open chrome\". " +
                    "If `url` is given and the app is a browser, it opens that URL in the app.",
                input = JSONObject()
                    .put("app", string("Package name (com.android.chrome) or common name (chrome)."))
                    .put("url", string("Optional URL to open in a browser app.")),
                required = listOf("app"),
            ),
            Tool(
                name = "open_url",
                description = "Open a web URL in the default browser, or in Chrome when browser=\"chrome\". " +
                    "Use for a direct link. For a search, prefer android_web_search.",
                input = JSONObject()
                    .put("url", string("Absolute URL including scheme, e.g. https://example.com."))
                    .put("browser", string("Optional: \"chrome\" to force Chrome.")),
                required = listOf("url"),
            ),
            Tool(
                name = "web_search",
                description = "Search Google by opening Chrome (fallback: the default browser). " +
                    "Use for \"buka google dan cari wikipedia\", \"cari resep rendang\", \"search the web for X\". " +
                    "This navigates straight to the results page; it does not type key by key.",
                input = JSONObject().put("query", string("What to search for.")),
                required = listOf("query"),
            ),
            Tool(
                name = "list_apps",
                description = "List launchable apps with their human label and package name. " +
                    "Use when the user names an app you do not know the package for.",
                input = JSONObject().put("query", string("Optional substring to filter labels/packages.")),
            ),
            Tool(
                name = "list_packages",
                description = "List installed packages, optionally filtered. Includes system apps unless system=false.",
                input = JSONObject()
                    .put("filter", string("Optional substring to filter package names or labels."))
                    .put("system", bool("Include system packages (default true).")),
            ),
            Tool(
                name = "app_info",
                description = "Show version, label, target SDK, install/update time and source path for one package.",
                input = JSONObject().put("package", string("Exact package name, e.g. com.android.chrome.")),
                required = listOf("package"),
            ),
            Tool(
                name = "set_alarm",
                description = "Actually schedule an alarm for the next occurrence of hour:minute, or open the " +
                    "Clock app prefilled when exact alarms are not permitted. " +
                    "Use for \"set alarm jam 6 pagi\". 24-hour hour.",
                input = JSONObject()
                    .put("hour", integer("Hour 0–23."))
                    .put("minute", integer("Minute 0–59."))
                    .put("label", string("Optional alarm label.")),
                required = listOf("hour", "minute"),
            ),
            Tool(
                name = "set_timer",
                description = "Set a countdown timer. Use for \"set timer 10 menit\" (600 seconds).",
                input = JSONObject()
                    .put("seconds", integer("Duration in seconds, 1–86400."))
                    .put("label", string("Optional timer label.")),
                required = listOf("seconds"),
            ),
            Tool(
                name = "device_info",
                description = "Report phone model, Android version, ABI, battery, storage, network, locale, " +
                    "app version and permission status. Use before device-dependent work.",
                input = JSONObject(),
            ),
            Tool(
                name = "storage_list",
                description = "List a directory on the device, normally /sdcard. Returns name, type, size and " +
                    "read/write flags. Use for \"cek isi /sdcard\".",
                input = JSONObject()
                    .put("path", string("Absolute directory path. Default /sdcard."))
                    .put("limit", integer("Max entries, default 200.")),
            ),
            Tool(
                name = "storage_search",
                description = "Find files or folders by name under a root directory. Bounded and time-safe.",
                input = JSONObject()
                    .put("query", string("Substring to match in file/folder names."))
                    .put("path", string("Root directory. Default /sdcard."))
                    .put("limit", integer("Max matches, default 50.")),
                required = listOf("query"),
            ),
            Tool(
                name = "notify",
                description = "Post a notification on the device. Useful to report completion when the app is in the background.",
                input = JSONObject()
                    .put("title", string("Notification title."))
                    .put("text", string("Notification body.")),
                required = listOf("title"),
            ),
            Tool(
                name = "open_settings",
                description = "Open a system settings page: wifi, bluetooth, battery, storage, apps, display, sound, " +
                    "location, accessibility, developer, all_files, overlay, exact_alarms, app_info.",
                input = JSONObject().put("section", string("Settings section identifier.")),
                required = listOf("section"),
            ),
            Tool(
                name = "shell",
                description = "Run a command with /system/bin/sh as the app's UID (not root). Use only when no " +
                    "dedicated android_* tool fits. The working directory is the engine workspace. " +
                    "`am`, `pm`, `ls`, `cat`, `dumpsys` work; `input`, `settings put` and `su` are normally denied.",
                input = JSONObject()
                    .put("command", string("Shell command line."))
                    .put("timeout_ms", integer("Timeout in milliseconds, max 30000; default 10000.")),
                required = listOf("command"),
            ),
        )
    }
}
