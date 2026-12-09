package dev.ikyletwar.opencode.device

import android.Manifest
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.hardware.camera2.CameraAccessException
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraManager
import android.media.AudioManager
import android.media.session.MediaController
import android.media.session.MediaSessionManager
import android.media.session.PlaybackState
import android.os.Build
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import android.provider.Settings
import android.widget.Toast
import androidx.annotation.RequiresApi
import java.util.Locale
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject

/** Volume, torch, clipboard, media keys, toast, vibrate, explicit intents. */
class DeviceSystemActions(private val context: Context) {

    suspend fun volume(args: JSONObject): String = withContext(Dispatchers.Main) {
        val manager = context.getSystemService(AudioManager::class.java)
            ?: throw DeviceActionException("AudioManager unavailable")
        val streamName = args.optString("stream").ifBlank { "music" }
        val stream = when (streamName.lowercase(Locale.ROOT)) {
            "music", "media" -> AudioManager.STREAM_MUSIC
            "ring", "ringtone" -> AudioManager.STREAM_RING
            "alarm" -> AudioManager.STREAM_ALARM
            "notification", "notif" -> AudioManager.STREAM_NOTIFICATION
            "call", "voice" -> AudioManager.STREAM_VOICE_CALL
            "system" -> AudioManager.STREAM_SYSTEM
            else -> throw DeviceActionException("Unknown stream: $streamName")
        }
        val before = manager.getStreamVolume(stream)
        val max = manager.getStreamMaxVolume(stream)
        args.optInt("level", -1).takeIf { it >= 0 }?.let { level ->
            manager.setStreamVolume(stream, level.coerceIn(0, max), AudioManager.FLAG_SHOW_UI)
        }
        args.opt("mute")?.let { value ->
            val muted = when (value) {
                is Boolean -> value
                else -> value.toString().equals("true", ignoreCase = true)
            }
            manager.setStreamMute(stream, muted)
        }
        val after = manager.getStreamVolume(stream)
        "stream=$streamName level=$after/$max previous=$before" +
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                val nm = context.getSystemService(android.app.NotificationManager::class.java)
                if (nm?.isNotificationPolicyAccessGranted != true) " (DND policy access is not granted; set DND in Settings.)" else ""
            } else ""
    }

    suspend fun torch(args: JSONObject): String = withContext(Dispatchers.Main) {
        val manager = context.getSystemService(CameraManager::class.java)
            ?: throw DeviceActionException("CameraManager unavailable")
        val id = manager.cameraIdList.firstOrNull { cameraId ->
            runCatching {
                manager.getCameraCharacteristics(cameraId)[CameraCharacteristics.FLASH_INFO_AVAILABLE] == true
            }.getOrDefault(false)
        } ?: throw DeviceActionException("No camera with a flash is available on this device")
        val on = when (val value = args.opt("on")) {
            null -> true
            is Boolean -> value
            else -> value.toString().equals("true", ignoreCase = true)
        }
        try {
            manager.setTorchMode(id, on)
        } catch (e: CameraAccessException) {
            throw DeviceActionException("Android denied torch on camera $id: ${e.message}")
        }
        "Torch ${if (on) "on" else "off"} on camera $id"
    }

    suspend fun clipboard(args: JSONObject): String = withContext(Dispatchers.Main) {
        val manager = context.getSystemService(ClipboardManager::class.java)
            ?: throw DeviceActionException("ClipboardManager unavailable")
        when (args.optString("action").lowercase(Locale.ROOT)) {
            "set" -> {
                val text = args.require("text")
                manager.setPrimaryClip(ClipData.newPlainText("OpenCode", text))
                "Clipboard set (${text.length} chars)"
            }
            "get" -> {
                val clip = manager.primaryClip
                if (clip == null || clip.itemCount == 0) {
                    "Clipboard is empty or inaccessible. Android only exposes it while the app is foregrounded."
                } else {
                    clip.getItemAt(0).text?.toString()
                        ?: "Clipboard holds non-text data; no text to report."
                }
            }
            else -> throw DeviceActionException("clipboard action must be 'get' or 'set'")
        }
    }

    suspend fun mediaKey(args: JSONObject): String = withContext(Dispatchers.Main) {
        val audio = context.getSystemService(AudioManager::class.java)
            ?: throw DeviceActionException("AudioManager unavailable")
        val key = args.require("key")
        val code = when (key.lowercase(Locale.ROOT)) {
            "play_pause" -> android.view.KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE
            "next" -> android.view.KeyEvent.KEYCODE_MEDIA_NEXT
            "prev", "previous" -> android.view.KeyEvent.KEYCODE_MEDIA_PREVIOUS
            "stop" -> android.view.KeyEvent.KEYCODE_MEDIA_STOP
            else -> throw DeviceActionException("Unknown media key: $key")
        }
        val event = android.view.KeyEvent(code, android.view.KeyEvent.ACTION_DOWN)
        audio.dispatchMediaKeyEvent(event)
        audio.dispatchMediaKeyEvent(android.view.KeyEvent(code, android.view.KeyEvent.ACTION_UP))
        val sessions = context.getSystemService(MediaSessionManager::class.java)
            ?.getActiveSessions(null).orEmpty()
        "Dispatched $key to ${sessions.size} active media session(s)"
    }

    suspend fun toast(text: String): String = withContext(Dispatchers.Main) {
        Toast.makeText(context, text, Toast.LENGTH_SHORT).show()
        "Toast shown"
    }

    suspend fun vibrate(ms: Int): String = withContext(Dispatchers.Main) {
        if (context.checkSelfPermission(Manifest.permission.VIBRATE) != PackageManager.PERMISSION_GRANTED) {
            throw DeviceActionException("VIBRATE permission is denied")
        }
        val duration = ms.coerceIn(50, 10_000).toLong()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            context.getSystemService(VibratorManager::class.java)?.defaultVibrator
        } else {
            @Suppress("DEPRECATION")
            context.getSystemService(Vibrator::class.java)
        }?.vibrate(VibrationEffect.createOneShot(duration, VibrationEffect.DEFAULT_AMPLITUDE))
            ?: throw DeviceActionException("Vibrator unavailable")
        "Vibrated for ${duration}ms"
    }

    suspend fun sendIntent(args: JSONObject): String = withContext(Dispatchers.Main) {
        val action = args.optString("action")
        val packageName = args.optString("package")
        val component = args.optString("component")
        if (packageName.isBlank() && component.isBlank()) {
            throw DeviceActionException("send_intent requires an explicit 'package' or 'component'")
        }
        if (action.startsWith("PACKAGE_", ignoreCase = true)) {
            throw DeviceActionException("Protected PACKAGE_* actions are not allowed")
        }
        if (action.equals(Intent.ACTION_BOOT_COMPLETED, ignoreCase = true) ||
            action.equals("android.intent.action.BROADCAST_PACKAGE_REMOVED", ignoreCase = true)
        ) {
            throw DeviceActionException("Protected broadcast actions are not allowed")
        }
        val intent = if (action.isNotBlank()) Intent(action) else Intent()
        if (packageName.isNotBlank()) intent.setPackage(packageName)
        if (component.isNotBlank()) intent.setComponent(android.content.ComponentName.unflattenFromString(component)
            ?: throw DeviceActionException("Malformed component: $component"))
        args.optString("data").takeIf { it.isNotBlank() }?.let { intent.data = android.net.Uri.parse(it) }
        args.opt("extras")?.let { extras ->
            val objectExtras = extras as? JSONObject
                ?: throw DeviceActionException("extras must be a JSON object")
            objectExtras.keys().forEach { key ->
                when (val value = objectExtras.opt(key)) {
                    is Boolean -> intent.putExtra(key, value)
                    is Int -> intent.putExtra(key, value)
                    is Long -> intent.putExtra(key, value)
                    is Double -> intent.putExtra(key, value)
                    is String -> intent.putExtra(key, value)
                    else -> intent.putExtra(key, value.toString())
                }
            }
        }
        val flags = args.optInt("flags", 0)
        if (flags != 0) intent.flags = flags
        intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        try {
            context.startActivity(intent)
        } catch (e: Exception) {
            throw DeviceActionException("Android refused the intent: ${e.message}")
        }
        "Sent intent action=${action.ifBlank { "(none)" }} package=${packageName.ifBlank { component }}"
    }

    suspend fun uninstall(packageName: String): String = withContext(Dispatchers.Main) {
        val uri = android.net.Uri.parse("package:$packageName")
        val intent = Intent(Intent.ACTION_UNINSTALL_PACKAGE, uri)
            .putExtra(Intent.EXTRA_RETURN_RESULT, false)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        try {
            context.startActivity(intent)
        } catch (e: Exception) {
            throw DeviceActionException("Cannot open the uninstall dialog for $packageName: ${e.message}")
        }
        "Opened the system uninstall dialog for $packageName (no silent removal)"
    }

    suspend fun appDetails(packageName: String): String = withContext(Dispatchers.Main) {
        val intent = Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
            android.net.Uri.parse("package:$packageName"))
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        try {
            context.startActivity(intent)
        } catch (e: Exception) {
            throw DeviceActionException("Cannot open app info for $packageName: ${e.message}")
        }
        "Opened app info for $packageName"
    }

    private fun JSONObject.require(key: String): String =
        optString(key).takeIf { it.isNotBlank() }
            ?: throw DeviceActionException("Missing required argument: $key")
}
