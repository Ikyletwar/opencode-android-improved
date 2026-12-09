package dev.ikyletwar.opencode.device

import android.accessibilityservice.AccessibilityService
import android.graphics.Bitmap
import android.graphics.Rect
import android.os.Build
import android.os.Environment
import android.view.accessibility.AccessibilityNodeInfo
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import kotlin.coroutines.resume

/** Raised for a bad argument or a refused UI action; the bridge turns it into an MCP error. */
class UiActionException(message: String) : Exception(message)

/**
 * Android half of the `android_ui_*` tools.
 *
 * Every indexed action validates the snapshot id before touching a node, so a
 * screen change between `tree` and `tap` is reported rather than mis-clicked.
 * Gestures run on the main thread as Android requires; file writes use IO.
 */
class DeviceUiActions {

    suspend fun execute(tool: String, args: JSONObject): String = when (tool) {
        "status" -> status()
        "tree" -> tree(args)
        "find" -> find(args)
        "tap" -> tap(args)
        "long_press" -> longPress(args)
        "swipe" -> swipe(args)
        "scroll" -> scroll(args)
        "set_text" -> setText(args)
        "press" -> press(args)
        "wait_for" -> waitFor(args)
        "screenshot" -> screenshot(args)
        else -> throw UiActionException("Unknown UI tool: $tool")
    }

    private fun status(): String {
        val service = AccessibilityBridge.current()
        val result = JSONObject()
            .put("service_connected", service != null)
            .put("focused_package", service?.focusedPackage())
            .put("focused_window", service?.focusedWindowTitle())
            .put("screenshot_api", Build.VERSION.SDK_INT >= Build.VERSION_CODES.R)
        if (service == null) result.put("note", "Enable OpenCode in Android Settings → Accessibility")
        return result.toString(2)
    }

    private fun tree(args: JSONObject): String {
        val service = AccessibilityBridge.requireDeviceService()
        val maxDepth = args.optInt("max_depth", 24).coerceIn(0, 64)
        val maxNodes = args.optInt("max_nodes", 500).coerceIn(1, DeviceAccessibilityService.MAX_NODES)
        val interactiveOnly = args.optBoolean("interactive_only", false)
        val roots: List<AccessibilityNodeInfo> = service.windowRoots()
        val nodes = mutableListOf<AccessibilityNodeInfo>()
        val seen = mutableSetOf<String>()
        for (root in roots) collect(root, 0, maxDepth, interactiveOnly, maxNodes, nodes, seen)
        val snapshotId = AccessibilityBridge.publish(nodes)
        val array = JSONArray()
        nodes.forEachIndexed { i, n -> array.put(describe(n, i)) }
        return JSONObject()
            .put("snapshot_id", snapshotId)
            .put("focused_package", service.focusedPackage())
            .put("count", nodes.size)
            .put("nodes", array)
            .toString(2)
    }

    private fun find(args: JSONObject): String {
        val service = AccessibilityBridge.requireDeviceService()
        val text: String? = args.optString("text").ifBlank { null }
        val contains: String? = args.optString("text_contains").ifBlank { null }
        val viewId: String? = args.optString("view_id").ifBlank { null }
        val role: String? = args.optString("role").ifBlank { null }
        val index: Int = if (args.has("index")) args.optInt("index", -1) else -1
        if (text == null && contains == null && viewId == null && role == null && index < 0) {
            throw UiActionException("find needs at least one of text, text_contains, view_id, role or index")
        }
        val roots: List<AccessibilityNodeInfo> = service.windowRoots()
        val nodes = mutableListOf<AccessibilityNodeInfo>()
        val seen = mutableSetOf<String>()
        for (root in roots) collect(root, 0, 64, false, DeviceAccessibilityService.MAX_NODES, nodes, seen)
        val snapshotId = AccessibilityBridge.publish(nodes)
        val matches = JSONArray()
        nodes.forEachIndexed { i, n ->
            val label: String = n.text?.toString().orEmpty()
            val id: String = n.viewIdResourceName.orEmpty()
            val className: String = n.className?.toString().orEmpty()
            val hit = (text != null && label == text) ||
                (contains != null && label.contains(contains, ignoreCase = true)) ||
                (viewId != null && id.contains(viewId, ignoreCase = true)) ||
                (role != null && className.contains(role, ignoreCase = true)) || i == index
            if (hit) matches.put(describe(n, i))
        }
        return JSONObject()
            .put("snapshot_id", snapshotId)
            .put("count", matches.length())
            .put("nodes", matches)
            .toString(2)
    }

    private suspend fun tap(args: JSONObject): String {
        val snapshot = args.requireSnapshot()
        val index = args.optInt("index", -1)
        if (index < 0) throw UiActionException("tap requires an index from a fresh snapshot")
        val (service, node) = resolve(snapshot, index)
        val ok = if (node.isClickable && node.performAction(AccessibilityNodeInfo.ACTION_CLICK)) true
        else {
            val rect = nodeBounds(node)
            service.tap(rect.centerX().toFloat(), rect.centerY().toFloat())
        }
        return JSONObject().put("ok", ok).put("snapshot_id", snapshot).put("index", index).toString()
    }

    private suspend fun longPress(args: JSONObject): String {
        val snapshot = args.requireSnapshot()
        val service = AccessibilityBridge.requireDeviceService()
        val ms = args.optInt("ms", 800).coerceIn(100, 10_000)
        val ok = if (args.has("index")) {
            val node = nodeAt(snapshot, args.optInt("index", -1))
            val rect = nodeBounds(node)
            service.longPress(rect.centerX().toFloat(), rect.centerY().toFloat(), ms.toLong())
        } else {
            val x = args.optDouble("x", Double.NaN).toFloat()
            val y = args.optDouble("y", Double.NaN).toFloat()
            if (x.isNaN() || y.isNaN()) throw UiActionException("long_press needs x and y")
            service.longPress(x, y, ms.toLong())
        }
        return JSONObject().put("ok", ok).put("snapshot_id", snapshot).toString()
    }

    private suspend fun swipe(args: JSONObject): String {
        AccessibilityBridge.requireDeviceService()
        val x1 = args.optDouble("x1", Double.NaN).toFloat()
        val y1 = args.optDouble("y1", Double.NaN).toFloat()
        val x2 = args.optDouble("x2", Double.NaN).toFloat()
        val y2 = args.optDouble("y2", Double.NaN).toFloat()
        val ms = args.optInt("ms", 400).coerceIn(50, 10_000)
        if (x1.isNaN() || y1.isNaN() || x2.isNaN() || y2.isNaN()) {
            throw UiActionException("swipe needs x1, y1, x2 and y2")
        }
        val ok = AccessibilityBridge.requireDeviceService().swipe(x1, y1, x2, y2, ms.toLong())
        return JSONObject().put("ok", ok).toString()
    }

    private suspend fun scroll(args: JSONObject): String {
        val direction = args.optString("direction", "down")
        val forward = when (direction.lowercase()) {
            "down", "forward", "next" -> true
            "up", "backward", "previous" -> false
            else -> throw UiActionException("scroll direction must be up, down, forward or backward")
        }
        val service = AccessibilityBridge.requireDeviceService()
        val ok = if (args.has("index")) {
            val snapshot = args.requireSnapshot()
            val node = nodeAt(snapshot, args.optInt("index", -1))
            val action = if (forward) AccessibilityNodeInfo.ACTION_SCROLL_FORWARD
            else AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD
            if (node.performAction(action)) true else service.scrollGesture(forward)
        } else service.scrollGesture(forward)
        return JSONObject().put("ok", ok).toString()
    }

    private suspend fun setText(args: JSONObject): String {
        val snapshot = args.requireSnapshot()
        val index = args.optInt("index", -1)
        val text = args.optString("text")
        AccessibilityBridge.requireDeviceService()
        val node = nodeAt(snapshot, index)
        if (!node.isEditable) throw UiActionException("Node index $index is not editable")
        val ok = withContext(Dispatchers.Main.immediate) {
            node.performAction(
                AccessibilityNodeInfo.ACTION_SET_TEXT,
                android.os.Bundle().apply {
                    putCharSequence(
                        AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE,
                        text,
                    )
                },
            )
        }
        return JSONObject().put("ok", ok).put("snapshot_id", snapshot).toString()
    }

    private suspend fun press(args: JSONObject): String {
        val service = AccessibilityBridge.requireDeviceService()
        val key = args.optString("key").ifBlank {
            args.optString("action").ifBlank { throw UiActionException("press needs a key") }
        }
        val action = when (key.lowercase()) {
            "back" -> AccessibilityService.GLOBAL_ACTION_BACK
            "home" -> AccessibilityService.GLOBAL_ACTION_HOME
            "recents" -> AccessibilityService.GLOBAL_ACTION_RECENTS
            "notifications" -> AccessibilityService.GLOBAL_ACTION_NOTIFICATIONS
            "quick_settings" -> AccessibilityService.GLOBAL_ACTION_QUICK_SETTINGS
            else -> throw UiActionException("Unsupported global action: $key")
        }
        val ok = service.global(action)
        return JSONObject().put("ok", ok).put("action", key).toString()
    }

    private suspend fun waitFor(args: JSONObject): String {
        val text: String? = args.optString("text").ifBlank { null }
        val viewId: String? = args.optString("view_id").ifBlank { null }
        if (text == null && viewId == null) throw UiActionException("wait_for needs text or view_id")
        val timeoutMs = args.optInt("timeout_ms", 5_000).coerceIn(100, 15_000)
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            val service = AccessibilityBridge.requireDeviceService()
            val roots: List<AccessibilityNodeInfo> = service.windowRoots()
            val nodes = mutableListOf<AccessibilityNodeInfo>()
            val seen = mutableSetOf<String>()
            for (root in roots) collect(root, 0, 64, false, 2000, nodes, seen)
            val snapshotId = AccessibilityBridge.publish(nodes)
            val found = nodes.any { n ->
                val label: String = n.text?.toString().orEmpty()
                val id: String = n.viewIdResourceName.orEmpty()
                (text != null && label.contains(text, ignoreCase = true)) ||
                    (viewId != null && id.contains(viewId, ignoreCase = true))
            }
            if (found) {
                return JSONObject()
                    .put("found", true)
                    .put("snapshot_id", snapshotId)
                    .put("count", nodes.size)
                    .toString(2)
            }
            delay(150)
        }
        return JSONObject().put("found", false).put("timeout_ms", timeoutMs).toString()
    }

    private suspend fun screenshot(args: JSONObject): String {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) {
            throw UiActionException("android_ui_screenshot requires API 30+; this device is API ${Build.VERSION.SDK_INT}")
        }
        val service = AccessibilityBridge.requireDeviceService()
        val path = args.optString("path").ifBlank {
            File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_PICTURES), "opencode-ui.png").absolutePath
        }
        val maxWidth = args.optInt("max_width", 1080).coerceIn(64, 4096)
        val bitmap: Bitmap? = suspendCancellableCoroutine { cont ->
            service.capture { bmp: Bitmap? -> cont.resume(bmp) }
        }
        if (bitmap == null) {
            throw UiActionException(
                "Android denied the screenshot: enable the OpenCode accessibility service " +
                    "and grant screenshot capability, or the screen may be secure",
            )
        }
        return withContext(Dispatchers.IO) {
            val scaled = if (bitmap.width > maxWidth) {
                val h = bitmap.height * maxWidth / bitmap.width
                Bitmap.createScaledBitmap(bitmap, maxWidth, h, true)
            } else bitmap
            val target = File(path)
            target.parentFile?.mkdirs()
            target.outputStream().use { scaled.compress(Bitmap.CompressFormat.PNG, 100, it) }
            JSONObject()
                .put("path", target.absolutePath)
                .put("width", scaled.width)
                .put("height", scaled.height)
                .put("bytes", target.length())
                .toString(2)
        }
    }

    private fun resolve(snapshot: String, index: Int): Pair<DeviceAccessibilityService, AccessibilityNodeInfo> {
        val service = AccessibilityBridge.requireDeviceService()
        return service to nodeAt(snapshot, index)
    }

    private fun nodeAt(snapshot: String, index: Int): AccessibilityNodeInfo =
        AccessibilityBridge.nodesFor(snapshot).getOrNull(index)
            ?: throw UiActionException("Node index $index is out of range for snapshot $snapshot")

    private fun JSONObject.requireSnapshot(): String =
        optString("snapshot_id").ifBlank { throw UiActionException("A snapshot_id from android_ui_tree/find is required") }

    private fun collect(
        node: AccessibilityNodeInfo,
        depth: Int,
        maxDepth: Int,
        interactiveOnly: Boolean,
        maxNodes: Int,
        out: MutableList<AccessibilityNodeInfo>,
        seen: MutableSet<String>,
    ) {
        if (depth > maxDepth || out.size >= maxNodes) return
        val identity: String = node.viewIdResourceName ?: "${node.className}@${nodeBounds(node)}"
        if (!seen.add(identity)) return
        val interesting = !interactiveOnly || node.isClickable || node.isLongClickable ||
            node.isScrollable || node.isFocusable || node.isEditable || node.isCheckable
        if (interesting) out.add(node)
        for (i in 0 until node.childCount) {
            val child = node.getChild(i) ?: continue
            collect(child, depth + 1, maxDepth, interactiveOnly, maxNodes, out, seen)
        }
    }

    private fun nodeBounds(node: AccessibilityNodeInfo): Rect {
        val rect = Rect()
        runCatching {
            AccessibilityNodeInfo::class.java.getMethod("getBounds", Rect::class.java).invoke(node, rect)
        }.onFailure { node.getBoundsInScreen(rect) }
        return rect
    }

    private fun describe(node: AccessibilityNodeInfo, index: Int): JSONObject = JSONObject()
        .put("index", index)
        .put("role", node.className?.toString())
        .put("text", node.text?.toString())
        .put("content_description", node.contentDescription?.toString())
        .put("view_id", node.viewIdResourceName)
        .put("bounds", nodeBounds(node).toString())
        .put("clickable", node.isClickable)
        .put("editable", node.isEditable)
        .put("scrollable", node.isScrollable)
        .put("focusable", node.isFocusable)
}
