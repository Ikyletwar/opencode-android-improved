package dev.ikyletwar.opencode.device

import android.content.Context

/**
 * Small, local switches for device control.
 *
 * Kept out of the engine config on purpose: the config is the model's world, while
 * these decide whether the model gets a device at all. The `*Trusted` flags only
 * mirror permission rules written to that config, so the UI can show the real state.
 */
object DeviceSettings {
    private const val PREFS = "device_control"
    private const val ENABLED = "enabled"
    private const val TRUSTED = "trusted"
    private const val UI_ENABLED = "ui_enabled"
    private const val CODE_ENABLED = "code_enabled"
    private const val UI_TRUSTED = "ui_trusted"
    private const val CODE_TRUSTED = "code_trusted"

    fun enabled(context: Context): Boolean = prefs(context).getBoolean(ENABLED, true)

    fun setEnabled(context: Context, value: Boolean) {
        prefs(context).edit().putBoolean(ENABLED, value).apply()
    }

    fun trusted(context: Context): Boolean = prefs(context).getBoolean(TRUSTED, false)

    fun setTrusted(context: Context, value: Boolean) {
        prefs(context).edit().putBoolean(TRUSTED, value).apply()
    }

    fun uiEnabled(context: Context): Boolean = prefs(context).getBoolean(UI_ENABLED, false)

    fun setUiEnabled(context: Context, value: Boolean) {
        prefs(context).edit().putBoolean(UI_ENABLED, value).apply()
    }

    fun codeEnabled(context: Context): Boolean = prefs(context).getBoolean(CODE_ENABLED, false)

    fun setCodeEnabled(context: Context, value: Boolean) {
        prefs(context).edit().putBoolean(CODE_ENABLED, value).apply()
    }

    fun uiTrusted(context: Context): Boolean = prefs(context).getBoolean(UI_TRUSTED, false)

    fun setUiTrusted(context: Context, value: Boolean) {
        prefs(context).edit().putBoolean(UI_TRUSTED, value).apply()
    }

    fun codeTrusted(context: Context): Boolean = prefs(context).getBoolean(CODE_TRUSTED, false)

    fun setCodeTrusted(context: Context, value: Boolean) {
        prefs(context).edit().putBoolean(CODE_TRUSTED, value).apply()
    }

    private fun prefs(context: Context) =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
}
