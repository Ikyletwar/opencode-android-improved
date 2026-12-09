package dev.ikyletwar.opencode.device

import dev.ikyletwar.opencode.mcp.HostResult
import dev.ikyletwar.opencode.mcp.HostTool
import dev.ikyletwar.opencode.mcp.HostToolSource
import org.json.JSONArray
import org.json.JSONObject

/**
 * The tool catalogue exposed to the engine over client-MCP.
 *
 * Names are deliberately verb-first and stable: the engine prefixes them with the
 * server name, so `open_app` reaches the model as `android_open_app`, which is also
 * the permission action the user sees.
 */
class DeviceToolRegistry(private val actions: DeviceActions) : HostToolSource {

    data class Tool(
        val name: String,
        val description: String,
        val input: JSONObject,
        val required: List<String> = emptyList(),
    )

    @Deprecated("Use HostResult from mcp package", ReplaceWith("HostResult(text, isError)"))
    data class Result(val text: String, val isError: Boolean = false)

    override suspend fun call(name: String, args: JSONObject): HostResult {
        val tool = TOOLS.firstOrNull { it.name == name }
            ?: return HostResult("Unknown device tool: $name", isError = true)
        return try {
            HostResult(actions.execute(tool.name, args))
        } catch (e: DeviceActionException) {
            HostResult(e.message ?: "Device action failed", isError = true)
        } catch (e: SecurityException) {
            HostResult("Android denied the action: ${e.message}", isError = true)
        } catch (e: Exception) {
            HostResult("Device action failed: ${e.message ?: e.javaClass.simpleName}", isError = true)
        }
    }

    @Deprecated("Generic bridge builds schemas from list()", ReplaceWith("list()"))
    fun listJson(): JSONArray = JSONArray().apply {
        list().forEach { tool ->
            put(
                JSONObject()
                    .put("name", tool.name)
                    .put("description", tool.description)
                    .put("inputSchema", tool.schema),
            )
        }
    }

    override fun list(): List<HostTool> = TOOLS.map { tool ->
        HostTool(tool.name, tool.description, schema(tool), tool.required)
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
            Tool(name = "capabilities",
                description = "Report real device capabilities: all-files, accessibility, exact alarm, overlay, " +
                    "screenshot API, su, qjs, python and node. Never guesses a missing runtime.",
                input = JSONObject()),
            Tool(name = "file_list", description = "List an absolute directory with metadata; bounded to 2000 entries.",
                input = JSONObject()
                    .put("path", string("Absolute directory path."))
                    .put("recursive", bool("Walk subdirectories."))
                    .put("depth", integer("Max recursion depth."))
                    .put("limit", integer("Max entries."))
                    .put("hidden", bool("Include dotfiles.")),
                required = listOf("path")),
            Tool(name = "file_stat", description = "Report canonical path, mode, uid/gid, mtime and symlink target.",
                input = JSONObject().put("path", string("Absolute path.")), required = listOf("path")),
            Tool(name = "file_read", description = "Read up to 256 KB as UTF-8 or base64 from an absolute path.",
                input = JSONObject()
                    .put("path", string("Absolute path."))
                    .put("offset", integer("Byte offset."))
                    .put("max_bytes", integer("Max bytes, capped at 262144."))
                    .put("encoding", string("utf8 or base64.")),
                required = listOf("path")),
            Tool(name = "file_write", description = "Write up to 2 MB to an absolute path. Creates parents when create_dirs=true.",
                input = JSONObject()
                    .put("path", string("Absolute path."))
                    .put("content", string("Content to write."))
                    .put("mode", string("overwrite or append."))
                    .put("create_dirs", bool("Create missing parent directories."))
                    .put("backup", bool("Create a .bak before overwriting.")),
                required = listOf("path", "content")),
            Tool(name = "file_edit", description = "Exact string replacement in a file, with an automatic .bak backup.",
                input = JSONObject()
                    .put("path", string("Absolute path."))
                    .put("old", string("Exact text to replace."))
                    .put("new", string("Replacement text."))
                    .put("count", integer("Max replacements; -1 means all.")),
                required = listOf("path", "old", "new")),
            Tool(name = "file_mkdir", description = "Create a directory; idempotent.",
                input = JSONObject().put("path", string("Absolute path.")).put("parents", bool("Create parents.")),
                required = listOf("path")),
            Tool(name = "file_move", description = "Move a file canonically; cross-device moves are rejected without fallback.",
                input = JSONObject().put("from", string("Source path.")).put("to", string("Target path."))
                    .put("overwrite", bool("Replace existing target.")),
                required = listOf("from", "to")),
            Tool(name = "file_copy", description = "Copy a file (max 2 MB) to an absolute path.",
                input = JSONObject().put("from", string("Source path.")).put("to", string("Target path."))
                    .put("overwrite", bool("Replace existing target.")),
                required = listOf("from", "to")),
            Tool(name = "file_delete", description = "Delete a file or directory; directories require recursive=true.",
                input = JSONObject().put("path", string("Absolute path.")).put("recursive", bool("Required for directories.")),
                required = listOf("path")),
            Tool(name = "file_search", description = "Bounded BFS search by name glob and/or content regex.",
                input = JSONObject().put("root", string("Absolute root."))
                    .put("name_glob", string("Glob such as *.kt."))
                    .put("content_regex", string("Regex over files up to 5 MB."))
                    .put("limit", integer("Max results, capped at 200.")),
                required = listOf("root")),
            Tool(name = "file_hash", description = "Hash a file with md5, sha1 or sha256.",
                input = JSONObject().put("path", string("Absolute path.")).put("algo", string("md5, sha1 or sha256.")),
                required = listOf("path")),
            Tool(name = "volume", description = "Read or change an audio stream volume, or mute it. DND needs policy access.",
                input = JSONObject().put("stream", string("music, ring, alarm, notification, call or system."))
                    .put("level", integer("New level.")).put("mute", bool("Mute or unmute."))),
            Tool(name = "torch", description = "Toggle the camera flash when FLASH_INFO_AVAILABLE is true.",
                input = JSONObject().put("on", bool("Turn the torch on (default true)."))),
            Tool(name = "clipboard", description = "Get or set the clipboard. Reading only works while the app is foregrounded.",
                input = JSONObject().put("action", string("get or set.")).put("text", string("Text for set.")),
                required = listOf("action")),
            Tool(name = "media_key", description = "Dispatch a media key to active sessions: play_pause, next, prev.",
                input = JSONObject().put("key", string("play_pause, next or prev.")), required = listOf("key")),
            Tool(name = "toast", description = "Show a short toast on the device.",
                input = JSONObject().put("text", string("Message to display.")), required = listOf("text")),
            Tool(name = "vibrate", description = "Vibrate the device for a bounded duration.",
                input = JSONObject().put("ms", integer("Duration 50–10000 ms."))),
            Tool(name = "send_intent", description = "Start an activity with an explicit package or component. Protected actions are rejected.",
                input = JSONObject().put("action", string("Intent action."))
                    .put("package", string("Explicit target package."))
                    .put("component", string("Explicit component name."))
                    .put("data", string("Data URI."))
                    .put("extras", JSONObject().put("type", "object").put("description", "Extra key/value pairs."))
                    .put("flags", integer("Intent flags."))),
            Tool(name = "app_uninstall", description = "Open the system uninstall dialog; never removes a package silently.",
                input = JSONObject().put("package", string("Package to uninstall.")), required = listOf("package")),
            Tool(name = "app_details", description = "Open the system App info page for a package.",
                input = JSONObject().put("package", string("Package name.")), required = listOf("package")),
        )
    }
}
