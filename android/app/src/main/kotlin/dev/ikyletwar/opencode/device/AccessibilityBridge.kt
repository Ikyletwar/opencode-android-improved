package dev.ikyletwar.opencode.device

import android.accessibilityservice.AccessibilityService
import android.view.accessibility.AccessibilityNodeInfo
import java.util.concurrent.atomic.AtomicLong

/**
 * Process-wide handle to the accessibility service and the node snapshot cache.
 *
 * A `snapshot_id` is issued for every `tree`/`find` call and every node index is
 * bound to that snapshot. Indexed actions must present the same id; if the UI
 * changed in between the call is refused instead of touching the wrong node.
 */
object AccessibilityBridge {
    private val lock = Any()
    private var service: DeviceAccessibilityService? = null
    private val snapshots = mutableMapOf<String, List<AccessibilityNodeInfo>>()
    private val sequence = AtomicLong(0)

    fun attach(instance: AccessibilityService) {
        synchronized(lock) { service = instance as? DeviceAccessibilityService }
    }

    fun detach(instance: AccessibilityService) {
        synchronized(lock) {
            if (service === instance) {
                service = null
                snapshots.clear()
            }
        }
    }

    fun current(): DeviceAccessibilityService? = synchronized(lock) { service }

    fun require(): DeviceAccessibilityService = current()
        ?: throw UiActionException(
            "android_ui requires the OpenCode accessibility service to be enabled in " +
                "Android Settings → Accessibility → OpenCode",
        )

    fun requireDeviceService(): DeviceAccessibilityService = require()

    fun isConnected(): Boolean = current() != null

    /** Drops cached nodes; called on every UI event so a stale index can never be reused. */
    fun invalidate() {
        synchronized(lock) { snapshots.clear() }
    }

    fun publish(nodes: List<AccessibilityNodeInfo>): String {
        val id = "snap-${sequence.incrementAndGet()}"
        synchronized(lock) { snapshots[id] = nodes }
        return id
    }

    fun nodesFor(snapshotId: String): List<AccessibilityNodeInfo> = synchronized(lock) {
        snapshots[snapshotId] ?: throw UiActionException(
            "Stale or unknown snapshot '$snapshotId'; take a fresh android_ui_tree or android_ui_find first",
        )
    }

    fun nodeAt(index: Int): AccessibilityNodeInfo = synchronized(lock) {
        val snapshot = snapshots.values.lastOrNull()
            ?: throw UiActionException("No UI snapshot; take android_ui_tree first")
        snapshot.getOrNull(index)
            ?: throw UiActionException("Node index $index is out of range for the current snapshot")
    }
}
