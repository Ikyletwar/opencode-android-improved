package dev.ikyletwar.opencode.python

import android.content.Context

/** Enable/trust switches for the Python interpreter, mirroring the other MCP servers. */
object PythonSettings {
    private const val PREFS = "python_interpreter"
    private const val ENABLED = "enabled"
    private const val TRUSTED = "trusted"

    private fun prefs(context: Context) =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    /** On by default: the interpreter is a headline feature, not an optional experiment. */
    fun enabled(context: Context): Boolean = prefs(context).getBoolean(ENABLED, true)
    fun trusted(context: Context): Boolean = prefs(context).getBoolean(TRUSTED, true)

    fun setEnabled(context: Context, value: Boolean) =
        prefs(context).edit().putBoolean(ENABLED, value).apply()

    fun setTrusted(context: Context, value: Boolean) =
        prefs(context).edit().putBoolean(TRUSTED, value).apply()
}
