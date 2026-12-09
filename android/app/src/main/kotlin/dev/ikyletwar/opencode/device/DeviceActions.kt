package dev.ikyletwar.opencode.device

import android.Manifest
import android.app.AlarmManager
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.SearchManager
import android.content.Context
import android.content.ActivityNotFoundException
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.content.ClipData
import android.content.ClipboardManager
import android.media.AudioAttributes
import android.media.AudioManager
import android.media.session.MediaController
import android.media.session.MediaSessionManager
import android.media.session.PlaybackState
import android.hardware.camera2.CameraAccessException
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraManager
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import android.widget.Toast
import android.media.RingtoneManager
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.Uri
import android.os.BatteryManager
import android.os.Build
import android.os.Environment
import android.os.StatFs
import android.provider.AlarmClock
import android.provider.Settings
import android.util.Log
import androidx.annotation.RequiresApi
import java.io.File
import java.util.ArrayDeque
import java.util.Calendar
import java.util.Locale
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import org.json.JSONArray
import org.json.JSONObject

/** Raised for a bad argument or an action the device refuses; the bridge turns it into an MCP error. */
class DeviceActionException(message: String) : Exception(message)

/**
 * The Android half of the device tools.
 *
 * Everything here runs with the app's own UID. That is the whole constraint:
 * launching activities, reading packages, scheduling alarms and touching
 * `/sdcard` are allowed; injecting input into another app is not, which is why
 * that needs the optional accessibility service.
 */
class DeviceActions(private val context: Context) {

    private val packageManager: PackageManager get() = context.packageManager
    private val files = DeviceFileActions()
    private val system = DeviceSystemActions(context)

    suspend fun execute(tool: String, args: JSONObject): String = when (tool) {
        "open_app" -> openApp(args.requireString("app"), args.optString("url").ifBlank { null })
        "open_url" -> openUrl(args.requireString("url"), args.optString("browser").ifBlank { null })
        "web_search" -> webSearch(args.requireString("query"))
        "list_apps" -> listApps(args.optString("query").ifBlank { null })
        "list_packages" -> listPackages(args.optString("filter").ifBlank { null }, args.optBoolean("system", true))
        "app_info" -> appInfo(args.requireString("package"))
        "set_alarm" -> setAlarm(
            hour = args.requireInt("hour"),
            minute = args.requireInt("minute"),
            label = args.optString("label").ifBlank { "Alarm" },
        )
        "set_timer" -> setTimer(args.requireInt("seconds"), args.optString("label").ifBlank { "Timer" })
        "device_info" -> deviceInfo()
        "storage_list" -> storageList(args.optString("path").ifBlank { "/sdcard" }, args.optInt("limit", 200))
        "storage_search" -> storageSearch(
            query = args.requireString("query"),
            root = args.optString("path").ifBlank { "/sdcard" },
            limit = args.optInt("limit", 50),
        )
        "notify" -> notify(args.requireString("title"), args.optString("text"))
        "open_settings" -> openSettings(args.requireString("section"))
        "shell" -> shell(args.requireString("command"), args.optInt("timeout_ms", 10_000))
        "capabilities" -> capabilities()
        "file_list" -> files.list(args)
        "file_stat" -> files.stat(args.requireString("path"))
        "file_read" -> files.read(args)
        "file_write" -> files.write(args)
        "file_edit" -> files.edit(args)
        "file_mkdir" -> files.mkdir(args)
        "file_move" -> files.move(args)
        "file_copy" -> files.copy(args)
        "file_delete" -> files.delete(args)
        "file_search" -> files.search(args)
        "file_hash" -> files.hash(args)
        "volume" -> system.volume(args)
        "torch" -> system.torch(args)
        "clipboard" -> system.clipboard(args)
        "media_key" -> system.mediaKey(args)
        "toast" -> system.toast(args.requireString("text"))
        "vibrate" -> system.vibrate(args.optInt("ms", 200))
        "send_intent" -> system.sendIntent(args)
        "app_uninstall" -> system.uninstall(args.requireString("package"))
        "app_details" -> system.appDetails(args.requireString("package"))
        else -> throw DeviceActionException("Unknown device tool: $tool")
    }

    // ---------------------------------------------------------------- apps

    private fun openApp(app: String, url: String?): String {
        val resolved = resolveApp(app)
            ?: throw DeviceActionException(
                "No installed app matches \"$app\". Call android_list_apps to see what is installed.",
            )
        val uri = url?.takeIf { it.isNotBlank() }?.let(Uri::parse)
        val intent = if (uri != null && resolved.packageName in BROWSER_PACKAGES) {
            Intent(Intent.ACTION_VIEW, uri).setPackage(resolved.packageName)
        } else {
            val launch = packageManager.getLaunchIntentForPackage(resolved.packageName)
                ?: throw DeviceActionException("${resolved.label} is installed but has no launcher activity.")
            if (uri != null) launch.data = uri
            launch
        }
        launch(intent)
        return "Opened ${resolved.label} (${resolved.packageName})" + (uri?.let { " with $it" } ?: "")
    }

    private fun openUrl(url: String, browser: String?): String {
        val uri = Uri.parse(url)
        if (uri.scheme.isNullOrBlank()) throw DeviceActionException("URL must include a scheme, e.g. https://…")
        val intent = Intent(Intent.ACTION_VIEW, uri)
        if (browser.equals("chrome", ignoreCase = true)) {
            intent.setPackage(CHROME)
        }
        launch(intent)
        return "Opened $url"
    }

    private fun webSearch(query: String): String {
        val encoded = Uri.encode(query)
        val searchUrl = "https://www.google.com/search?q=$encoded"
        val chrome = packageManager.getLaunchIntentForPackage(CHROME)
        if (chrome != null) {
            launch(Intent(Intent.ACTION_VIEW, Uri.parse(searchUrl)).setPackage(CHROME))
            return "Opened Chrome searching for \"$query\" ($searchUrl)"
        }
        launch(Intent(Intent.ACTION_WEB_SEARCH).putExtra(SearchManager.QUERY, query))
        return "Opened the default browser searching for \"$query\""
    }

    private data class AppMatch(val packageName: String, val label: String)

    @Suppress("DEPRECATION")
    private fun resolveApp(query: String): AppMatch? {
        val wanted = query.trim()
        if (wanted.isEmpty()) return null

        // A package id, exact.
        if (wanted.contains('.')) {
            runCatching { packageManager.getPackageInfo(wanted, 0) }.getOrNull()?.let {
                return AppMatch(wanted, labelOf(wanted))
            }
        }

        ALIASES[wanted.lowercase(Locale.ROOT)]?.let { id ->
            if (isInstalled(id)) return AppMatch(id, labelOf(id))
        }

        val launcher = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        val activities = packageManager.queryIntentActivities(launcher, 0)
        val seen = HashSet<String>()
        var contains: AppMatch? = null
        for (activity in activities) {
            val pkg = activity.activityInfo.packageName
            if (!seen.add(pkg)) continue
            val label = activity.loadLabel(packageManager).toString()
            if (label.equals(wanted, ignoreCase = true) || pkg.equals(wanted, ignoreCase = true)) {
                return AppMatch(pkg, label)
            }
            if (contains == null && label.contains(wanted, ignoreCase = true)) contains = AppMatch(pkg, label)
        }
        return contains
    }

    private fun isInstalled(pkg: String): Boolean =
        runCatching { packageManager.getPackageInfo(pkg, 0) }.isSuccess

    private fun labelOf(pkg: String): String = runCatching {
        packageManager.getApplicationLabel(packageManager.getApplicationInfo(pkg, 0)).toString()
    }.getOrDefault(pkg)

    private fun listApps(query: String?): String {
        val launcher = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        val rows = JSONArray()
        val seen = HashSet<String>()
        for (activity in packageManager.queryIntentActivities(launcher, 0)) {
            val pkg = activity.activityInfo.packageName
            if (!seen.add(pkg)) continue
            val label = activity.loadLabel(packageManager).toString()
            if (query != null && !label.contains(query, ignoreCase = true) && !pkg.contains(query, ignoreCase = true)) continue
            rows.put(JSONObject().put("label", label).put("package", pkg))
        }
        val sorted = (0 until rows.length())
            .map { rows.getJSONObject(it) }
            .sortedBy { it.getString("label").lowercase(Locale.ROOT) }
        return JSONObject()
            .put("count", sorted.size)
            .put("apps", JSONArray(sorted))
            .toString(2)
    }

    @Suppress("DEPRECATION")
    private fun listPackages(filter: String?, includeSystem: Boolean): String {
        val rows = JSONArray()
        for (info in packageManager.getInstalledPackages(0)) {
            val app = info.applicationInfo ?: continue
            val system = app.flags and ApplicationInfo.FLAG_SYSTEM != 0
            if (!includeSystem && system) continue
            if (!filter.isNullOrBlank() &&
                !info.packageName.contains(filter, ignoreCase = true) &&
                !runCatching { packageManager.getApplicationLabel(app).toString() }
                    .getOrDefault("").contains(filter, ignoreCase = true)
            ) continue
            rows.put(
                JSONObject()
                    .put("package", info.packageName)
                    .put("version", info.versionName ?: "")
                    .put("system", system),
            )
        }
        return JSONObject().put("count", rows.length()).put("packages", rows).toString(2)
    }

    @Suppress("DEPRECATION")
    private fun appInfo(pkg: String): String {
        val info = runCatching { packageManager.getPackageInfo(pkg, 0) }.getOrNull()
            ?: throw DeviceActionException("Package not installed: $pkg")
        val app = info.applicationInfo ?: throw DeviceActionException("Package has no application info: $pkg")
        return JSONObject()
            .put("package", pkg)
            .put("label", runCatching { packageManager.getApplicationLabel(app).toString() }.getOrDefault(pkg))
            .put("versionName", info.versionName ?: "")
            .put("versionCode", if (Build.VERSION.SDK_INT >= 28) info.longVersionCode else info.versionCode.toLong())
            .put("system", app.flags and ApplicationInfo.FLAG_SYSTEM != 0)
            .put("updated", app.flags and ApplicationInfo.FLAG_UPDATED_SYSTEM_APP != 0)
            .put("enabled", app.enabled)
            .put("targetSdk", app.targetSdkVersion)
            .put("minSdk", if (Build.VERSION.SDK_INT >= 24) app.minSdkVersion else 0)
            .put("sourceDir", app.sourceDir)
            .put("firstInstall", info.firstInstallTime)
            .put("lastUpdate", info.lastUpdateTime)
            .toString(2)
    }

    // ---------------------------------------------------------------- alarms

    private fun setAlarm(hour: Int, minute: Int, label: String): String {
        if (hour !in 0..23) throw DeviceActionException("hour must be 0–23")
        if (minute !in 0..59) throw DeviceActionException("minute must be 0–59")
        val calendar = Calendar.getInstance().apply {
            set(Calendar.HOUR_OF_DAY, hour)
            set(Calendar.MINUTE, minute)
            set(Calendar.SECOND, 0)
            set(Calendar.MILLISECOND, 0)
        }
        if (calendar.timeInMillis <= System.currentTimeMillis()) calendar.add(Calendar.DAY_OF_YEAR, 1)
        val at = calendar.timeInMillis
        if (!canScheduleExact()) {
            // Honest fallback: it is prefilled, not armed. The user still has to confirm.
            val intent = Intent(AlarmClock.ACTION_SET_ALARM)
                .putExtra(AlarmClock.EXTRA_HOUR, hour)
                .putExtra(AlarmClock.EXTRA_MINUTES, minute)
                .putExtra(AlarmClock.EXTRA_MESSAGE, label)
                .putExtra(AlarmClock.EXTRA_SKIP_UI, false)
            launch(intent)
            return "Exact-alarm permission is missing, so the Clock app was opened with $hour:${minute.pad()} prefilled. " +
                "Grant “Alarms & reminders” in the Device screen to arm alarms directly."
        }
        schedule(AlarmReceiver.KIND_ALARM, at, label)
        return "Alarm set for ${format(at)} ($label)"
    }

    private fun setTimer(seconds: Int, label: String): String {
        if (seconds !in 1..86_400) throw DeviceActionException("seconds must be 1–86400")
        val at = System.currentTimeMillis() + seconds * 1000L
        if (!canScheduleExact()) {
            launch(
                Intent(AlarmClock.ACTION_SET_TIMER)
                    .putExtra(AlarmClock.EXTRA_LENGTH, seconds)
                    .putExtra(AlarmClock.EXTRA_MESSAGE, label)
                    .putExtra(AlarmClock.EXTRA_SKIP_UI, false),
            )
            return "Exact-alarm permission is missing, so the Clock app was opened with a $seconds-second timer prefilled."
        }
        schedule(AlarmReceiver.KIND_TIMER, at, label)
        return "Timer set for ${format(at)} ($label)"
    }

    private fun canScheduleExact(): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) return true
        val manager = context.getSystemService(AlarmManager::class.java) ?: return false
        return manager.canScheduleExactAlarms()
    }

    private fun schedule(kind: String, at: Long, label: String) {
        val manager = context.getSystemService(AlarmManager::class.java)
            ?: throw DeviceActionException("AlarmManager is unavailable")
        val id = NEXT_ID.getAndIncrement()
        val fire = PendingIntent.getBroadcast(
            context,
            id,
            AlarmReceiver.intent(context, kind, label),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val show = PendingIntent.getActivity(
            context,
            id,
            Intent(context, dev.ikyletwar.opencode.MainActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        manager.setAlarmClock(AlarmManager.AlarmClockInfo(at, show), fire)
    }

    // ---------------------------------------------------------------- device

    @Suppress("DEPRECATION")
    private fun deviceInfo(): String {
        val battery = context.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
        val level = battery?.getIntExtra(BatteryManager.EXTRA_LEVEL, -1) ?: -1
        val scale = battery?.getIntExtra(BatteryManager.EXTRA_SCALE, 100) ?: 100
        val charging = battery?.getIntExtra(BatteryManager.EXTRA_STATUS, -1)
            ?.let { it == BatteryManager.BATTERY_STATUS_CHARGING || it == BatteryManager.BATTERY_STATUS_FULL }
            ?: false

        val external = StatFs(Environment.getExternalStorageDirectory().absolutePath)
        val internal = StatFs(context.filesDir.absolutePath)
        val network = connectivity()

        return JSONObject()
            .put("manufacturer", Build.MANUFACTURER)
            .put("brand", Build.BRAND)
            .put("model", Build.MODEL)
            .put("device", Build.DEVICE)
            .put("android", Build.VERSION.RELEASE)
            .put("sdk", Build.VERSION.SDK_INT)
            .put("abis", JSONArray(Build.SUPPORTED_ABIS.toList()))
            .put("locale", Locale.getDefault().toLanguageTag())
            .put("timezone", java.util.TimeZone.getDefault().id)
            .put("battery", JSONObject().put("percent", if (scale > 0) level * 100 / scale else -1).put("charging", charging))
            .put(
                "storage",
                JSONObject()
                    .put("sdcard", JSONObject().put("path", "/sdcard").put("total", external.totalBytes).put("free", external.availableBytes))
                    .put("internal", JSONObject().put("total", internal.totalBytes).put("free", internal.availableBytes)),
            )
            .put("network", network)
            .put("app", JSONObject().put("package", context.packageName).put("version", versionName()))
            .put("permissions", permissionStatus())
            .toString(2)
    }

    private fun connectivity(): JSONObject {
        val manager = context.getSystemService(ConnectivityManager::class.java)
        val active = manager?.activeNetwork
        val caps = active?.let(manager::getNetworkCapabilities)
        val type = when {
            caps == null -> "none"
            caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) -> "wifi"
            caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) -> "cellular"
            caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET) -> "ethernet"
            caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN) -> "vpn"
            else -> "other"
        }
        return JSONObject().put("type", type).put("online", caps?.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) == true)
    }

    fun permissionStatus(): JSONObject = JSONObject()
        .put("allFiles", allFiles())
        .put("notifications", granted(Manifest.permission.POST_NOTIFICATIONS))
        .put("exactAlarms", canScheduleExact())
        .put("overlay", Settings.canDrawOverlays(context))
        .put("accessibility", DeviceAccessibility.isEnabled(context))
        .put("root", dev.ikyletwar.opencode.code.CodeRuntime(
            File(File(context.filesDir, "engine"), "tools/bin"), context.filesDir,
        ).su() != null)
        .put("qjs", dev.ikyletwar.opencode.code.CodeRuntime(
            File(engineEnvironmentRoot(), "tools/bin"), context.filesDir,
        ).qjs() != null)
        .put("screenshot", Build.VERSION.SDK_INT >= Build.VERSION_CODES.R && DeviceAccessibility.isEnabled(context))

    private fun engineEnvironmentRoot(): String =
        File(context.filesDir, "engine").absolutePath

    private fun capabilities(): String {
        val perms = permissionStatus()
        val runtime = dev.ikyletwar.opencode.code.CodeRuntime(
            File(engineEnvironmentRoot(), "tools/bin"), context.filesDir,
        )
        return JSONObject()
            .put("android", JSONObject()
                .put("model", Build.MODEL)
                .put("sdk", Build.VERSION.SDK_INT)
                .put("abis", JSONArray(Build.SUPPORTED_ABIS.toList())))
            .put("permissions", perms)
            .put("runtimes", JSONObject()
                .put("qjs", runtime.qjs()?.absolutePath ?: JSONObject.NULL)
                .put("shell", File("/system/bin/sh").absolutePath)
                .put("su", runtime.su()?.absolutePath ?: JSONObject.NULL)
                .put("python", runtime.resolveTool("python")?.absolutePath ?: JSONObject.NULL)
                .put("node", runtime.resolveTool("node")?.absolutePath ?: JSONObject.NULL))
            .put("limits", JSONObject()
                .put("readMaxBytes", dev.ikyletwar.opencode.device.HostFiles.MAX_READ)
                .put("writeMaxBytes", dev.ikyletwar.opencode.device.HostFiles.MAX_WRITE)
                .put("listMax", dev.ikyletwar.opencode.device.HostFiles.MAX_LIST)
                .put("searchMaxResults", dev.ikyletwar.opencode.device.HostFiles.MAX_SEARCH_RESULTS))
            .put("notes", "Android 11+ denies /sdcard/Android/data/<other app> even with all-files; " +
                "/data/data/<other app> needs root. Screenshot needs Android 11+ and the accessibility service.")
            .toString(2)
    }

    private fun allFiles(): Boolean =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) Environment.isExternalStorageManager()
        else granted(Manifest.permission.READ_EXTERNAL_STORAGE)

    private fun granted(permission: String): Boolean =
        context.checkSelfPermission(permission) == PackageManager.PERMISSION_GRANTED

    // ---------------------------------------------------------------- storage

    private fun storageList(path: String, limit: Int): String {
        val dir = File(path)
        if (!dir.exists()) throw DeviceActionException("Path does not exist: $path")
        if (!dir.isDirectory) throw DeviceActionException("Not a directory: $path")
        val entries = runCatching {
            dir.listFiles()?.toList().orEmpty()
        }.getOrElse { throw DeviceActionException("Cannot list $path: ${it.message}") }
        val sorted = entries.sortedWith(compareBy<File> { !it.isDirectory }.thenBy { it.name.lowercase(Locale.ROOT) })
        val rows = JSONArray()
        sorted.take(limit.coerceIn(1, 1000)).forEach { file ->
            rows.put(
                JSONObject()
                    .put("name", file.name)
                    .put("path", file.absolutePath)
                    .put("type", if (file.isDirectory) "dir" else "file")
                    .put("size", if (file.isFile) file.length() else 0)
                    .put("modified", file.lastModified())
                    .put("readable", file.canRead())
                    .put("writable", file.canWrite()),
            )
        }
        return JSONObject()
            .put("path", dir.absolutePath)
            .put("parent", dir.parent)
            .put("count", sorted.size)
            .put("entries", rows)
            .toString(2)
    }

    private fun storageSearch(query: String, root: String, limit: Int): String {
        if (query.isBlank()) throw DeviceActionException("query must not be empty")
        val start = File(root)
        if (!start.isDirectory) throw DeviceActionException("Not a directory: $root")
        val needle = query.lowercase(Locale.ROOT)
        val maxResults = limit.coerceIn(1, 200)
        val queue = ArrayDeque<File>()
        val visited = HashSet<String>()
        val found = JSONArray()
        var examined = 0
        queue.add(start)
        while (queue.isNotEmpty() && found.length() < maxResults && examined < MAX_SEARCH_ENTRIES) {
            val dir = queue.removeFirst()
            if (!visited.add(dir.absolutePath)) continue
            val children = runCatching { dir.listFiles() }.getOrNull() ?: continue
            for (child in children) {
                examined++
                if (examined >= MAX_SEARCH_ENTRIES) break
                if (child.name.lowercase(Locale.ROOT).contains(needle)) {
                    found.put(
                        JSONObject()
                            .put("name", child.name)
                            .put("path", child.absolutePath)
                            .put("type", if (child.isDirectory) "dir" else "file")
                            .put("size", if (child.isFile) child.length() else 0),
                    )
                    if (found.length() >= maxResults) break
                }
                if (child.isDirectory) queue.add(child)
            }
        }
        return JSONObject()
            .put("query", query)
            .put("root", start.absolutePath)
            .put("examined", examined)
            .put("matches", found)
            .toString(2)
    }

    // ---------------------------------------------------------------- misc

    private fun notify(title: String, text: String): String {
        ensureChannel(
            NOTIFY_CHANNEL,
            "Device messages",
            NotificationManager.IMPORTANCE_DEFAULT,
            sound = false,
        )
        val manager = context.getSystemService(NotificationManager::class.java)
        manager.notify(
            NEXT_ID.getAndIncrement(),
            Notification.Builder(context, NOTIFY_CHANNEL)
                .setSmallIcon(android.R.drawable.ic_dialog_info)
                .setContentTitle(title)
                .setContentText(text)
                .setStyle(Notification.BigTextStyle().bigText(text))
                .setAutoCancel(true)
                .build(),
        )
        return if (granted(Manifest.permission.POST_NOTIFICATIONS)) "Notification posted." else
            "Notification channel used, but POST_NOTIFICATIONS is denied so the user may not see it."
    }

    private fun openSettings(section: String): String {
        val action = when (section.lowercase(Locale.ROOT)) {
            "wifi" -> Settings.ACTION_WIFI_SETTINGS
            "bluetooth" -> Settings.ACTION_BLUETOOTH_SETTINGS
            "battery" -> Settings.ACTION_BATTERY_SAVER_SETTINGS
            "storage" -> Settings.ACTION_INTERNAL_STORAGE_SETTINGS
            "apps", "applications" -> Settings.ACTION_APPLICATION_SETTINGS
            "display" -> Settings.ACTION_DISPLAY_SETTINGS
            "sound" -> Settings.ACTION_SOUND_SETTINGS
            "location" -> Settings.ACTION_LOCATION_SOURCE_SETTINGS
            "accessibility" -> Settings.ACTION_ACCESSIBILITY_SETTINGS
            "notifications" -> Settings.ACTION_APP_NOTIFICATION_SETTINGS
            "developer" -> Settings.ACTION_APPLICATION_DEVELOPMENT_SETTINGS
            "all_files" -> if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION
            } else {
                Settings.ACTION_APPLICATION_DETAILS_SETTINGS
            }
            "overlay" -> Settings.ACTION_MANAGE_OVERLAY_PERMISSION
            "exact_alarms" -> if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                Settings.ACTION_REQUEST_SCHEDULE_EXACT_ALARM
            } else {
                Settings.ACTION_SETTINGS
            }
            "app_info" -> Settings.ACTION_APPLICATION_DETAILS_SETTINGS
            else -> Settings.ACTION_SETTINGS
        }
        val intent = Intent(action)
        if (action == Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION ||
            action == Settings.ACTION_MANAGE_OVERLAY_PERMISSION ||
            action == Settings.ACTION_APPLICATION_DETAILS_SETTINGS ||
            (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && action == Settings.ACTION_REQUEST_SCHEDULE_EXACT_ALARM)
        ) {
            intent.data = Uri.parse("package:${context.packageName}")
        }
        if (action == Settings.ACTION_APP_NOTIFICATION_SETTINGS) {
            intent.putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName)
        }
        launch(intent)
        return "Opened settings: $section"
    }

    private suspend fun shell(command: String, timeoutMs: Int): String = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
        val timeout = timeoutMs.coerceIn(500, 30_000)
        val process = try {
            ProcessBuilder("/system/bin/sh", "-c", command)
                .redirectErrorStream(true)
                .apply {
                    environment()["PATH"] = "/system/bin:/system/xbin:/vendor/bin:/product/bin"
                }
                .start()
        } catch (e: Exception) {
            throw DeviceActionException("Could not start shell: ${e.message}")
        }
        val output = StringBuilder()
        val reader = Thread {
            runCatching {
                process.inputStream.bufferedReader().forEachLine { line ->
                    if (output.length < MAX_OUTPUT_CHARS) {
                        output.append(line).append('\n')
                    }
                }
            }
        }.apply { isDaemon = true; start() }
        val finished = runCatching { process.waitFor(timeout.toLong(), TimeUnit.MILLISECONDS) }.getOrDefault(false)
        if (!finished) process.destroyForcibly()
        runCatching { reader.join(1000) }
        if (!finished) {
            throw DeviceActionException("Shell command timed out after ${timeout}ms")
        }
        val exit = runCatching { process.exitValue() }.getOrDefault(-1)
        val text = output.toString().trimEnd()
        return@withContext "exit=$exit\n" + text.ifBlank { "(no output)" }
    }

    // ---------------------------------------------------------------- helpers

    private fun launch(intent: Intent) {
        intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        try {
            context.startActivity(intent)
        } catch (e: ActivityNotFoundException) {
            throw DeviceActionException("No app on this device can handle that action: ${e.message}")
        } catch (e: SecurityException) {
            throw DeviceActionException(
                "Android blocked starting that activity from the background. Open OpenCode and try again, " +
                    "or grant “Display over other apps” in the Device screen. (${e.message})",
            )
        }
    }

    private fun ensureChannel(id: String, name: String, importance: Int, sound: Boolean) {
        val manager = context.getSystemService(NotificationManager::class.java) ?: return
        if (manager.getNotificationChannel(id) != null) return
        val channel = NotificationChannel(id, name, importance)
        if (sound) {
            channel.setSound(
                RingtoneManager.getDefaultUri(RingtoneManager.TYPE_ALARM),
                AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_ALARM)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                    .build(),
            )
            channel.enableVibration(true)
            channel.vibrationPattern = longArrayOf(0, 500, 400, 500)
        }
        manager.createNotificationChannel(channel)
    }

    private fun versionName(): String =
        runCatching { packageManager.getPackageInfo(context.packageName, 0).versionName }.getOrNull().orEmpty()

    private fun format(at: Long): String =
        java.text.SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.getDefault()).format(java.util.Date(at))

    private fun Int.pad(): String = toString().padStart(2, '0')

    companion object {
        private const val TAG = "DeviceActions"
        private const val CHROME = "com.android.chrome"
        private const val NOTIFY_CHANNEL = "device_messages"
        private const val MAX_SEARCH_ENTRIES = 20_000
        private const val MAX_OUTPUT_CHARS = 100_000
        private val NEXT_ID = AtomicInteger(1000)
        private val BROWSER_PACKAGES = setOf(
            CHROME,
            "org.mozilla.firefox",
            "com.brave.browser",
            "com.microsoft.emmx",
            "com.sec.android.app.sbrowser",
        )
        private val ALIASES = mapOf(
            "chrome" to CHROME,
            "google chrome" to CHROME,
            "browser" to CHROME,
            "whatsapp" to "com.whatsapp",
            "wa" to "com.whatsapp",
            "youtube" to "com.google.android.youtube",
            "maps" to "com.google.android.apps.maps",
            "google maps" to "com.google.android.apps.maps",
            "camera" to "com.android.camera",
            "gallery" to "com.google.android.apps.photos",
            "photos" to "com.google.android.apps.photos",
            "settings" to "com.android.settings",
            "phone" to "com.google.android.dialer",
            "dialer" to "com.google.android.dialer",
            "messages" to "com.google.android.apps.messaging",
            "gmail" to "com.google.android.gm",
            "telegram" to "org.telegram.messenger",
            "instagram" to "com.instagram.android",
            "tiktok" to "com.zhiliaoapp.musically",
            "spotify" to "com.spotify.music",
            "calculator" to "com.google.android.calculator",
            "clock" to "com.google.android.deskclock",
            "calendar" to "com.google.android.calendar",
        )
    }
}

private fun JSONObject.requireString(key: String): String =
    optString(key).takeIf { it.isNotBlank() } ?: throw DeviceActionException("Missing required argument: $key")

private fun JSONObject.requireInt(key: String): Int {
    if (!has(key)) throw DeviceActionException("Missing required argument: $key")
    return optInt(key, Int.MIN_VALUE).takeIf { it != Int.MIN_VALUE }
        ?: throw DeviceActionException("Argument $key must be an integer")
}

/** Wakes the app to post the alarm/timer notification. */
class AlarmReceiver : android.content.BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val kind = intent.getStringExtra(EXTRA_KIND) ?: KIND_TIMER
        val label = intent.getStringExtra(EXTRA_LABEL) ?: if (kind == KIND_ALARM) "Alarm" else "Timer"
        val manager = context.getSystemService(NotificationManager::class.java) ?: return
        val channel = if (kind == KIND_ALARM) CHANNEL_ALARM else CHANNEL_TIMER
        if (manager.getNotificationChannel(channel) == null) {
            val importance = NotificationManager.IMPORTANCE_HIGH
            val created = NotificationChannel(
                channel,
                if (kind == KIND_ALARM) "Alarms" else "Timers",
                importance,
            )
            created.setSound(
                RingtoneManager.getDefaultUri(RingtoneManager.TYPE_ALARM),
                AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_ALARM)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                    .build(),
            )
            created.enableVibration(true)
            created.vibrationPattern = longArrayOf(0, 700, 500, 700, 500, 700)
            manager.createNotificationChannel(created)
        }
        val open = PendingIntent.getActivity(
            context,
            0,
            Intent(context, dev.ikyletwar.opencode.MainActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val notification = Notification.Builder(context, channel)
            .setSmallIcon(android.R.drawable.ic_lock_idle_alarm)
            .setContentTitle(if (kind == KIND_ALARM) "Alarm: $label" else "Timer: $label")
            .setContentText("Set by OpenCode Android")
            .setCategory(if (kind == KIND_ALARM) Notification.CATEGORY_ALARM else Notification.CATEGORY_REMINDER)
            .setAutoCancel(true)
            .setContentIntent(open)
            .build()
        manager.notify(NEXT_NOTIFICATION.getAndIncrement(), notification)
    }

    companion object {
        const val KIND_ALARM = "alarm"
        const val KIND_TIMER = "timer"
        private const val CHANNEL_ALARM = "device_alarms_v1"
        private const val CHANNEL_TIMER = "device_timers_v1"
        private const val EXTRA_KIND = "kind"
        private const val EXTRA_LABEL = "label"
        private val NEXT_NOTIFICATION = AtomicInteger(2000)

        fun intent(context: Context, kind: String, label: String): Intent =
            Intent(context, AlarmReceiver::class.java)
                .putExtra(EXTRA_KIND, kind)
                .putExtra(EXTRA_LABEL, label)
    }
}
