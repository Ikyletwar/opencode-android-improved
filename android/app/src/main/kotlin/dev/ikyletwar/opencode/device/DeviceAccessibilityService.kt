package dev.ikyletwar.opencode.device

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.graphics.Bitmap
import android.graphics.PixelFormat
import android.graphics.Path
import android.media.Image
import android.media.ImageReader
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityWindowInfo
import java.lang.reflect.InvocationHandler
import java.lang.reflect.Method
import java.lang.reflect.Proxy
import java.util.concurrent.Executor

/**
 * Cross-app UI automation service. Only the flags declared in
 * `res/xml/device_accessibility_service.xml` are enabled: gestures, window
 * content and screenshots (API 30+). Key-event filtering is deliberately not
 * requested. The service owns the platform handle; [AccessibilityBridge] owns
 * the snapshot cache used by `DeviceUiActions`.
 */
class DeviceAccessibilityService : AccessibilityService() {

    override fun onServiceConnected() {
        super.onServiceConnected()
        AccessibilityBridge.attach(this)
        Log.i(TAG, "accessibility service connected")
    }

    override fun onAccessibilityEvent(event: android.view.accessibility.AccessibilityEvent?) {
        AccessibilityBridge.invalidate()
    }

    override fun onInterrupt() {
        Log.w(TAG, "accessibility service interrupted")
    }

    override fun onDestroy() {
        AccessibilityBridge.detach(this)
        super.onDestroy()
    }

    fun windowRoots(): List<AccessibilityNodeInfo> {
        val applicationRoots = windows
            .filter { it.type == AccessibilityWindowInfo.TYPE_APPLICATION }
            .mapNotNull { it.root }
        return applicationRoots.ifEmpty { listOfNotNull(rootInActiveWindow) }
    }

    fun focusedPackage(): String? = rootInActiveWindow?.packageName?.toString()

    fun focusedWindowTitle(): String? = windows.firstOrNull { it.isFocused }?.title?.toString()

    fun global(action: Int): Boolean = performGlobalAction(action)

    fun tap(x: Float, y: Float, durationMs: Long = 60L): Boolean = stroke(x, y, x, y, durationMs)

    fun longPress(x: Float, y: Float, durationMs: Long): Boolean = stroke(x, y, x, y, durationMs)

    fun swipe(x1: Float, y1: Float, x2: Float, y2: Float, durationMs: Long): Boolean =
        stroke(x1, y1, x2, y2, durationMs)

    fun scrollGesture(forward: Boolean): Boolean {
        val metrics = resources.displayMetrics
        val cx = metrics.widthPixels / 2f
        val cy = metrics.heightPixels / 2f
        val distance = metrics.heightPixels * 0.33f
        return if (forward) swipe(cx, cy + distance, cx, cy - distance, 400L)
        else swipe(cx, cy - distance, cx, cy + distance, 400L)
    }

    private fun stroke(x1: Float, y1: Float, x2: Float, y2: Float, durationMs: Long): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.N) return false
        val path = Path().apply {
            moveTo(x1, y1)
            lineTo(x2, y2)
        }
        val gesture = GestureDescription.Builder()
            .addStroke(GestureDescription.StrokeDescription(path, 0, durationMs.coerceIn(20L, 10_000L)))
            .build()
        return dispatchGesture(gesture, null, null)
    }

    /**
     * API 30+ screenshot through reflection: the compile-time SDK exposes no
     * `ScreenshotResult`/`ScreenshotCallback` types here, so the real framework
     * classes are resolved at runtime. The callback is a dynamic proxy.
     */
    fun capture(callback: (Bitmap?) -> Unit) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) {
            callback(null)
            return
        }
        try {
            val callbackClass = Class.forName("android.accessibilityservice.AccessibilityService\$ScreenshotCallback")
            val resultClass = Class.forName("android.accessibilityservice.ScreenshotResult")
            val widthMethod = resultClass.getMethod("getWidth")
            val heightMethod = resultClass.getMethod("getHeight")
            val copyMethod = resultClass.getMethod("copyToBitmap", android.view.Surface::class.java)
            val handler = Handler(Looper.getMainLooper())
            val executor = Executor { command -> handler.post(command) }
            val proxy = Proxy.newProxyInstance(
                callbackClass.classLoader,
                arrayOf(callbackClass),
                InvocationHandler { _, method: Method, args ->
                    when (method.name) {
                        "onSuccess" -> {
                            val result = args?.get(0)
                            if (result != null) deliverScreenshot(
                                result, widthMethod, heightMethod, copyMethod, handler, callback,
                            ) else callback(null)
                        }
                        "onFailure" -> callback(null)
                    }
                    null
                },
            )
            val take = AccessibilityService::class.java.getMethod(
                "takeScreenshot", Executor::class.java, callbackClass,
            )
            take.invoke(this, executor, proxy)
        } catch (t: Throwable) {
            Log.w(TAG, "screenshot unavailable: ${t.javaClass.simpleName}: ${t.message}")
            callback(null)
        }
    }

    private fun deliverScreenshot(
        result: Any,
        widthMethod: Method,
        heightMethod: Method,
        copyMethod: Method,
        handler: Handler,
        callback: (Bitmap?) -> Unit,
    ) {
        val width = widthMethod.invoke(result) as Int
        val height = heightMethod.invoke(result) as Int
        val reader = ImageReader.newInstance(width, height, PixelFormat.RGBA_8888, 2)
        var delivered = false
        reader.setOnImageAvailableListener({ source ->
            if (delivered) return@setOnImageAvailableListener
            val image = source.acquireLatestImage() ?: return@setOnImageAvailableListener
            delivered = true
            val bitmap = toBitmap(image, width, height)
            image.close()
            reader.close()
            callback(bitmap)
        }, handler)
        copyMethod.invoke(result, reader.surface)
    }

    private fun toBitmap(image: Image, width: Int, height: Int): Bitmap {
        val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        val plane = image.planes[0]
        val buffer = plane.buffer
        buffer.rewind()
        if (plane.pixelStride == 4 && plane.rowStride == width * 4) {
            bitmap.copyPixelsFromBuffer(buffer)
            return bitmap
        }
        val pixels = IntArray(width * height)
        for (y in 0 until height) {
            for (x in 0 until width) {
                pixels[y * width + x] = buffer.getInt(y * plane.rowStride + x * plane.pixelStride)
            }
        }
        bitmap.setPixels(pixels, 0, width, 0, 0, width, height)
        return bitmap
    }

    companion object {
        private const val TAG = "DeviceAccessibilityService"
        const val MAX_NODES = 2000
    }
}
