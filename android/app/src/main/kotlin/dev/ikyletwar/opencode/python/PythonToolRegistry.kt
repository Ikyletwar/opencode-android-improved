package dev.ikyletwar.opencode.python

import dev.ikyletwar.opencode.mcp.HostResult
import dev.ikyletwar.opencode.mcp.HostTool
import dev.ikyletwar.opencode.mcp.HostToolSource
import org.json.JSONArray
import org.json.JSONObject

/** Schema catalogue for the `python_*` MCP server. */
class PythonToolRegistry(private val actions: PythonActions) : HostToolSource {

    override suspend fun call(name: String, args: JSONObject): HostResult {
        return try {
            HostResult(actions.execute(name, args))
        } catch (e: Exception) {
            HostResult("Python execution failed: ${e.message ?: e.javaClass.simpleName}", isError = true)
        }
    }

    override fun list(): List<HostTool> = TOOLS.map { tool ->
        HostTool(
            name = tool.name,
            description = tool.description,
            schema = JSONObject()
                .put("type", "object")
                .put("properties", tool.input)
                .put("required", JSONArray(tool.required))
                .put("additionalProperties", false),
            required = tool.required,
        )
    }

    private data class Tool(
        val name: String,
        val description: String,
        val input: JSONObject,
        val required: List<String>,
    )

    private companion object {
        fun string(description: String): JSONObject =
            JSONObject().put("type", "string").put("description", description)

        val TOOLS = listOf(
            Tool(
                name = "run_python",
                description = "Run Python 3.11 on the phone with numpy, matplotlib, sympy, openpyxl, " +
                    "python-docx, python-pptx, fpdf2, pypdf, pillow, qrcode, requests, " +
                    "beautifulsoup4, markdown, tabulate and python-dateutil. " +
                    "OUTPUT_DIR is defined in the script; write generated files with " +
                    "os.path.join(OUTPUT_DIR, 'name.ext') and print their paths. " +
                    "Returns stdout, traceback on error, and files created.",
                input = JSONObject()
                    .put("code", string("Python source. OUTPUT_DIR is a predefined string."))
                    .put(
                        "output_dir",
                        string("Absolute output folder. Default /sdcard/Download/OpenCode."),
                    ),
                required = listOf("code"),
            ),
        )
    }
}
