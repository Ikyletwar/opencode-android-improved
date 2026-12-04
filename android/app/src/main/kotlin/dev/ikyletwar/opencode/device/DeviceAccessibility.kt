package dev.ikyletwar.opencode.device

import android.content.Context
import android.provider.Settings

/**
 * Whether the optional screen-automation service is enabled.
 *
 * Phase 1 exposes no accessibility tools, so this only feeds the Device screen's
 * status row. The service itself is added in phase 3.
 */
object DeviceAccessibility {
    fun isEnabled(context: Context): Boolean {
        val enabled = Settings.Secure.getString(
            context.contentResolver,
            Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES,
        ).orEmpty()
        return enabled.contains(context.packageName + "/" + SERVICE_CLASS, ignoreCase = true)
    }

    private const val SERVICE_CLASS = "dev.ikyletwar.opencode.device.DeviceAccessibilityService"
}
