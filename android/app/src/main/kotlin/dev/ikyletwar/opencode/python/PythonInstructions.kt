package dev.ikyletwar.opencode.python

import dev.ikyletwar.opencode.engine.EngineConfigStore

/**
 * Ambient guidance for the `python_*` server.
 *
 * The model has a real Python interpreter in the app process, so it should not
 * approximate maths, tables, charts or Office files with prose.
 */
object PythonInstructions {
    fun install(configStore: EngineConfigStore) {
        configStore.installInstructions(FILE_NAME, TEXT)
    }

    const val FILE_NAME = "python-interpreter.md"

    val TEXT: String = """
        # Python interpreter

        The MCP server named `python` exposes `python_run_python` (tool name
        `run_python`). It runs Python 3.11 inside the phone app and returns stdout,
        a full traceback on failure, and any files it created. Use it instead of
        guessing.

        ## When to use it

        - Any non-trivial calculation, algebra, statistics, unit conversion or date maths.
        - Reading or creating data files, tables, charts and images.
        - Generating Office and PDF documents: .docx, .xlsx, .pptx, .pdf.
        - Light web scraping (`requests`, `beautifulsoup4`) and Markdown conversion.
        - QR codes (`qrcode`) and images (`pillow`, `matplotlib`).

        ## Rules

        1. `OUTPUT_DIR` is predefined in the script. Save every generated file as
           `os.path.join(OUTPUT_DIR, "name.ext")`. Do not invent another path unless
           the user explicitly asks for one (e.g. `/sdcard/...`).
        2. After saving a file, always `print()` its absolute path. The Android chat
           scans printed paths to show preview and open/share buttons.
        3. For PDF with fpdf2 use the built-in font (`pdf.add_page()`,
           `pdf.set_font("helvetica", size=12)`); never reference a desktop font file.
        4. matplotlib is already configured with the Agg backend. Save with
           `plt.savefig(os.path.join(OUTPUT_DIR, "chart.png"), dpi=150)` and close it.
        5. Do not start a server, open a GUI, or wait for input. The interpreter is
           headless and non-interactive.
        6. If the code fails, read the traceback, fix the code, and run it again.
           Report the real error rather than silently changing the task.
        7. Never print the entire generated file; print its path and a one-line summary.
    """.trimIndent() + "\n"
}
