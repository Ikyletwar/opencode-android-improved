package dev.ikyletwar.opencode.web

import android.content.Context

/**
 * Local switches for the `web` server.
 *
 * Both default to on: research is the one capability the engine has no free native
 * provider for, and it only reads public pages. They can still be turned off or
 * made prompt-backed per install.
 */
object WebSettings {
    private const val PREFS = "web_research"
    private const val ENABLED = "enabled"
    private const val TRUSTED = "trusted"

    fun enabled(context: Context): Boolean = prefs(context).getBoolean(ENABLED, true)

    fun setEnabled(context: Context, value: Boolean) {
        prefs(context).edit().putBoolean(ENABLED, value).apply()
    }

    fun trusted(context: Context): Boolean = prefs(context).getBoolean(TRUSTED, true)

    fun setTrusted(context: Context, value: Boolean) {
        prefs(context).edit().putBoolean(TRUSTED, value).apply()
    }

    private fun prefs(context: Context) =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
}
