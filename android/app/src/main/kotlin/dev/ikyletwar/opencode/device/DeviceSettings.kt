package dev.ikyletwar.opencode.device

import android.content.Context

/**
 * Small, local switches for device control.
 *
 * Kept out of the engine config on purpose: the config is the model's world, while
 * these decide whether the model gets a device at all. [TRUSTED] only mirrors the
 * permission rule written to that config, so the UI can show the real state.
 */
object DeviceSettings {
    private const val PREFS = "device_control"
    private const val ENABLED = "enabled"
    private const val TRUSTED = "trusted"

    fun enabled(context: Context): Boolean = prefs(context).getBoolean(ENABLED, true)

    fun setEnabled(context: Context, value: Boolean) {
        prefs(context).edit().putBoolean(ENABLED, value).apply()
    }

    fun trusted(context: Context): Boolean = prefs(context).getBoolean(TRUSTED, false)

    fun setTrusted(context: Context, value: Boolean) {
        prefs(context).edit().putBoolean(TRUSTED, value).apply()
    }

    private fun prefs(context: Context) =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
}
