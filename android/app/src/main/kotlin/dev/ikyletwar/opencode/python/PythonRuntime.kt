package dev.ikyletwar.opencode.python

import android.content.Context
import com.chaquo.python.Python
import com.chaquo.python.android.AndroidPlatform
import java.io.File
import java.util.concurrent.Semaphore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * Owns the embedded CPython interpreter.
 *
 * Python is started lazily on the first tool call, so an app that never uses the
 * interpreter does not pay its startup cost. Calls are serialized: one CPython
 * interpreter per process, and concurrent `exec` has no benefit here.
 */
class PythonRuntime(
    private val context: Context,
    private val defaultOutputDir: File,
) {
    private val lock = Semaphore(1)

    suspend fun run(code: String, outputDir: String? = null): String = withContext(Dispatchers.IO) {
        val dir = outputDir?.takeIf { it.isNotBlank() }?.let(::File) ?: defaultOutputDir
        dir.mkdirs()
        lock.acquire()
        try {
            if (!Python.isStarted()) {
                Python.start(AndroidPlatform(context.applicationContext))
            }
            val module = Python.getInstance().getModule("executor")
            module.callAttr("run", code, dir.absolutePath).toString()
        } catch (e: Throwable) {
            buildString {
                append("Python could not start or failed to run the code: ")
                append(e.message ?: e.javaClass.simpleName)
            }
        } finally {
            lock.release()
        }
    }
}
