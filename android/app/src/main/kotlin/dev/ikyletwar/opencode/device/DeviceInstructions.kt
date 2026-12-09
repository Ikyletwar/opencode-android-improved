package dev.ikyletwar.opencode.device

import dev.ikyletwar.opencode.engine.EngineConfigStore

/**
 * Ambient instructions injected into every session.
 *
 * The engine appends this as a synthetic system message, so the model knows the
 * device tools exist even in a project whose AGENTS.md says nothing about them.
 * Kept English: the model's tool-routing is more reliable in English, while the
 * examples stay in the user's language.
 */
object DeviceInstructions {
    fun install(configStore: EngineConfigStore) {
        configStore.installInstructions(FILE_NAME, TEXT)
    }

    const val FILE_NAME = "android-device.md"

    val TEXT: String = """
        # Android device control

        You are running inside OpenCode Android, on the user's real Android phone. The MCP
        server named `android` exposes tools whose names start with `android_`. Use them
        for device actions; do not reach for `adb`, `su`, or a second app.

        ## What the tools can do

        - `android_open_app` — launch an app by package or common name (chrome, whatsapp, youtube, maps, …).
        - `android_open_url` — open a URL in the default browser, or Chrome with browser="chrome".
        - `android_web_search` — open Chrome (or the default browser) on a Google results page.
        - `android_list_apps`, `android_list_packages`, `android_app_info` — inspect what is installed.
        - `android_set_alarm`, `android_set_timer` — schedule real alarms/timers; they ring through a notification.
        - `android_device_info` — model, Android version, ABI, battery, storage, network, permissions.
        - `android_storage_list`, `android_storage_search` — inspect `/sdcard` and other absolute paths.
        - `android_notify` — post a notification.
        - `android_open_settings` — open the right system settings page when a toggle cannot be changed by an app.
        - `android_shell` — last resort, runs `/system/bin/sh` as the app UID (not root).

        ## How to route common requests

        - "buka chrome" / "open chrome" → `android_open_app` with app="chrome".
        - "buka google dan cari wikipedia" / "search wikipedia" → `android_web_search` with query="wikipedia".
        - "buka <app>" → `android_open_app`; if the package is unknown, call `android_list_apps` first.
        - "set alarm jam 6 pagi" → `android_set_alarm` hour=6, minute=0.
        - "timer 10 menit" → `android_set_timer` seconds=600.
        - "cek package chrome" → `android_app_info` package="com.android.chrome".
        - "cek isi /sdcard" / "cek lingkungan" → `android_storage_list` path="/sdcard"; then narrow with `android_storage_search`.
        - "matikan wifi" → an app cannot toggle it silently on modern Android: call `android_open_settings` section="wifi" and tell the user what to tap.

        ## Rules

        1. For a multi-step request, state a one- or two-line plan, then execute the tools one by
           one. Do not print a plan and stop.
        2. Report only what a tool actually returned. Never claim an app opened, an alarm was set,
           or a file exists without a successful tool result. If the tool returned isError, say so
           and include the reason.
        3. Prefer a dedicated `android_*` tool over `android_shell`. Use the shell for `pm`, `am`,
           `dumpsys`, `ls`, `cat`, or when no dedicated tool fits. Never use `su`.
        4. Opening an app is not the same as interacting with it. Without the optional
           accessibility service you cannot type into or tap inside another app; say that plainly
           and offer a URL/search shortcut instead.
        5. Reading `/sdcard` may expose private files. Only inspect what the request needs, and do
           not paste file contents the user did not ask for.
        6. If an action needs a permission that is missing (all-files, exact alarms, notifications,
           overlay), say which one and point the user to Settings → Device control.

         ## UI automation (`android_ui_*`)
         Use only when the user asks you to operate another app. Always take a fresh `android_ui_tree`
         or `android_ui_find` snapshot before an indexed tap; a stale index is refused.
         `android_ui_screenshot` needs Android 11+ and saves a PNG; return the path, not base64.

         ## Code and files (`code_*`)
         `code_run_js` runs QuickJS out of process with the app UID and full filesystem access.
         `code_fs_*` accepts absolute paths, not just the workspace. Nothing is sandboxed; a wrong
         path can destroy user data, so state the path before a destructive call.

         ## Limits you must report, not guess
         - `/sdcard/Android/data/<other app>` is denied even with all-files access.
         - `/data/data/<other app>` needs root; the `root` server is off unless the user enabled it.
         - Wi-Fi/Bluetooth cannot be toggled silently; open the settings page.
    """.trimIndent() + "\n"
}
