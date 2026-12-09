"""Chaquopy entry point for the python_run_python MCP tool.

Runs model-written code with OUTPUT_DIR injected into its globals, captures
everything it prints, and returns stdout plus a full traceback on failure.
"""

import contextlib
import io
import os
import traceback


def run(code_str, output_dir):
    output_dir = os.path.abspath(output_dir)
    try:
        os.makedirs(output_dir, exist_ok=True)
    except Exception:
        output_dir = os.environ.get("HOME", ".")
        os.makedirs(output_dir, exist_ok=True)

    # Keep relative writes inside the session output folder instead of the
    # read-only APK directory.
    try:
        os.chdir(output_dir)
    except Exception:
        pass

    os.environ.setdefault("MPLCONFIGDIR", os.path.join(output_dir, ".mpl"))
    try:
        import matplotlib

        matplotlib.use("Agg")
    except Exception:
        pass

    buffer = io.StringIO()
    scope = {
        "__name__": "__main__",
        "__builtins__": __builtins__,
        "OUTPUT_DIR": output_dir,
    }

    failed = False
    try:
        with contextlib.redirect_stdout(buffer), contextlib.redirect_stderr(buffer):
            exec(compile(code_str, "<python>", "exec"), scope)
    except Exception:
        failed = True
        buffer.write("\n" + traceback.format_exc())

    text = buffer.getvalue()
    if not text.strip():
        text = "(no output)"
    if failed:
        text += "\n--- status: error ---"
    else:
        text += "\n--- status: ok ---"
    return text
