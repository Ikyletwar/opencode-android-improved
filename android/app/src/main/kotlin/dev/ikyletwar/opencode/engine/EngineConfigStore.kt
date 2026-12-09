package dev.ikyletwar.opencode.engine

import android.util.Log
import java.io.File
import java.io.IOException
import org.json.JSONArray
import org.json.JSONObject

/**
 * Reads and writes the engine's own global config, `…/.config/opencode/opencode.json`.
 *
 * This lives in the app's private storage, so the app needs no permission to write it —
 * which is the whole point. Until now a provider with its own base URL could only be
 * configured by pushing the file with `run-as`, i.e. on a debug build, so a released
 * install had no way off opencode's free tier.
 *
 * Two rules this class exists to honour:
 *
 * - **Merge, never replace.** The file can hold keys the app knows nothing about;
 *   rewriting it from scratch would silently delete them.
 * - **Write atomically.** The engine parses this at startup, so a half-written file is
 *   a broken launch, not a recoverable glitch. Temp file plus rename, so a reader sees
 *   either the old content or the new.
 */
class EngineConfigStore(configHome: File) {

    private val dir = File(configHome, "opencode")
    private val file = File(dir, "opencode.json")

    /** One custom provider as stored in the config file. Never carries the key. */
    data class CustomProvider(val id: String, val name: String, val baseURL: String, val models: List<String>)

    /**
     * A model the user listed: its id, and the name to show for it.
     *
     * [name] ends up in `models[id].name`, which the engine copies onto the model record
     * (`config/plugin/provider.ts`: `if (config.name) model.name = config.name`) and the
     * chat picker reads. Without it the picker falls back to the raw, namespaced id.
     */
    data class ModelSpec(val id: String, val name: String? = null)

    /** Outcome of a write, so the UI can distinguish success from a shadowed file. */
    sealed interface WriteResult {
        data class Saved(val providerID: String) : WriteResult

        /**
         * The entry was written, but the engine will ignore it: config discovery picks
         * the *last* existing candidate, so a sibling `opencode.jsonc` wins over ours.
         */
        data class Shadowed(val providerID: String) : WriteResult
    }

    /** Providers already declared in the config file, in document order. */
    fun customProviders(): List<CustomProvider> {
        val root = readRoot() ?: return emptyList()
        val providers = root.optJSONObject("providers") ?: return emptyList()
        return providers.keys().asSequence().mapNotNull { id ->
            val entry = providers.optJSONObject(id) ?: return@mapNotNull null
            val settings = entry.optJSONObject("settings")
            CustomProvider(
                id = id,
                name = entry.optString("name").ifEmpty { id },
                baseURL = settings?.optString("baseURL").orEmpty(),
                models = entry.optJSONObject("models")?.keys()?.asSequence()?.toList() ?: emptyList(),
            )
        }.toList()
    }

    /**
     * Adds or replaces an OpenAI-compatible provider entry.
     *
     * [id] becomes the provider key the model IDs are namespaced under, so it must be a
     * slug; [apiKey] is written into `settings` because that is where this engine version
     * reads it — `Config.Provider.Info` has no `apiKey` field of its own.
     */
    @Throws(IOException::class)
    fun putOpenAICompatible(
        id: String,
        name: String,
        baseURL: String,
        apiKey: String,
        models: List<ModelSpec>,
    ): WriteResult {
        val root = readRoot() ?: JSONObject()
        val providers = root.optJSONObject("providers") ?: JSONObject().also { root.put("providers", it) }

        val entry = JSONObject()
        entry.put("name", name)
        entry.put("package", PACKAGE)
        entry.put(
            "settings",
            JSONObject().put("baseURL", baseURL.trimEnd('/')).put("apiKey", apiKey),
        )
        val modelMap = JSONObject()
        models.forEach { spec ->
            // A bare `{}` means "inherit whatever the provider knows about this model";
            // `name` is only written when the user gave one, so an unnamed model keeps
            // the engine's own answer instead of being pinned to an empty string.
            val model = JSONObject()
            spec.name?.let { model.put("name", it) }
            modelMap.put(spec.id, model)
        }
        entry.put("models", modelMap)
        providers.put(id, entry)

        write(root)
        Log.i(TAG, "configured custom provider '$id' -> $baseURL (${models.size} models)")
        return if (File(dir, "opencode.jsonc").exists()) WriteResult.Shadowed(id) else WriteResult.Saved(id)
    }

    /**
     * Installs an extra system-instruction file and registers it in `instructions`.
     *
     * The engine injects every path listed there as a synthetic message at the start
     * of each session, which is how the model learns that `android_*` tools exist
     * without the app having to replace the agent's own system prompt. Merged, never
     * replaced: hand-written instruction paths survive.
     */
    @Throws(IOException::class)
    fun installInstructions(fileName: String, content: String): File {
        if (!dir.exists() && !dir.mkdirs()) throw IOException("Could not create ${dir.absolutePath}")
        val target = File(dir, fileName)
        if (!target.isFile || target.readText() != content) {
            target.writeText(content)
            target.setReadable(false, false); target.setReadable(true, true)
        }

        val root = readRoot() ?: JSONObject()
        val list = root.optJSONArray("instructions") ?: JSONArray()
        val present = (0 until list.length()).any { list.optString(it) == target.absolutePath }
        if (!present) {
            list.put(target.absolutePath)
            root.put("instructions", list)
            write(root)
        }
        return target
    }

    /**
     * Grants or revokes a blanket permission rule for one tool prefix.
     *
     * Only the given action is touched — every other rule in `permissions` survives.
     * The rule sits in `permissions`, which the engine appends to every agent's
     * ruleset, so the dedicated tools no longer prompt while unrelated permissions
     * stay exactly as the user set them.
     *
     * `root_*` is deliberately never allowed: callers must not pass a prefix that
     * would auto-allow root tools.
     */
    @Throws(IOException::class)
    fun setPermission(action: String, allow: Boolean) {
        val firstSegment = action.substringBefore('_').substringBefore('.').substringBefore('*')
        require(firstSegment != "root") {
            "root_* permissions are never auto-allowed"
        }
        val root = readRoot() ?: JSONObject()
        val existing = root.optJSONArray("permissions") ?: JSONArray()
        val kept = JSONArray()
        for (index in 0 until existing.length()) {
            val rule = existing.optJSONObject(index) ?: continue
            if (rule.optString("action") != action) kept.put(rule)
        }
        if (allow) {
            kept.put(
                JSONObject()
                    .put("action", action)
                    .put("resource", "*")
                    .put("effect", "allow"),
            )
        }
        if (kept.length() == 0) root.remove("permissions") else root.put("permissions", kept)
        write(root)
    }

    fun setDevicePermissions(allow: Boolean) = setPermission(DEVICE_PERMISSION_ACTION, allow)

    /** Selects the model a new session starts on. */
    @Throws(IOException::class)
    fun setDefaultModel(providerID: String, modelID: String) {
        val root = readRoot() ?: JSONObject()
        root.put("model", JSONObject().put("providerID", providerID).put("model", modelID))
        write(root)
    }

    /**
     * True when a sibling `opencode.jsonc` exists. Config discovery picks the last
     * existing candidate, so entries written here would be ignored.
     */
    fun isShadowed(): Boolean = File(dir, "opencode.jsonc").exists()

    /**
     * The operator's global instruction, raw text.
     *
     * It is kept in its own plain file so the editor round-trips exactly what was
     * typed, while the engine receives a generated copy with a priority header.
     */
    fun globalInstruction(): String {
        val raw = File(dir, GLOBAL_RAW_FILE)
        return if (raw.isFile) raw.readText() else ""
    }

    /**
     * Writes the global instruction and registers it first in the engine's
     * `instructions` list.
     *
     * First position is deliberate: the engine injects the files in list order, so
     * this instruction is read before project guidance and tool notes and can
     * explicitly outrank them. An empty string removes the file and its entry.
     */
    @Throws(IOException::class)
    fun setGlobalInstruction(text: String) {
        if (!dir.exists() && !dir.mkdirs()) throw IOException("Could not create ${dir.absolutePath}")
        val raw = File(dir, GLOBAL_RAW_FILE)
        val generated = File(dir, GLOBAL_FILE)
        if (text.isBlank()) {
            raw.delete()
            generated.delete()
        } else {
            raw.writeText(text)
            generated.writeText(GLOBAL_HEADER + text.trimEnd() + "\n")
        }
        val root = readRoot() ?: JSONObject()
        rebuildInstructions(root)
        write(root)
    }

    fun globalInstructionPath(): File = File(dir, GLOBAL_FILE)

    /** One explicit saved-info entry. */
    data class SavedInfo(val id: String, val text: String)

    /** Saved info items, in the order they are injected. */
    fun savedInfo(): List<SavedInfo> {
        val raw = File(dir, SAVED_RAW_FILE)
        if (!raw.isFile) return emptyList()
        return runCatching {
            val array = JSONArray(raw.readText())
            (0 until array.length()).mapNotNull { index ->
                val item = array.optJSONObject(index) ?: return@mapNotNull null
                val id = item.optString("id").ifBlank { "item-$index" }
                val text = item.optString("text")
                if (text.isBlank()) null else SavedInfo(id, text)
            }
        }.getOrElse { emptyList() }
    }

    /**
     * Replaces every saved-info entry and regenerates `01-saved-info.md`.
     *
     * Saved info is persistent *context*, not a second system prompt: it is
     * injected right after the global instruction and before project guidance.
     * An empty list removes the file and its entry.
     */
    @Throws(IOException::class)
    fun setSavedInfo(items: List<SavedInfo>) {
        if (!dir.exists() && !dir.mkdirs()) throw IOException("Could not create ${dir.absolutePath}")
        val clean = items.map { it.copy(text = it.text.trimEnd()) }.filter { it.text.isNotBlank() }
        val raw = File(dir, SAVED_RAW_FILE)
        val generated = File(dir, SAVED_FILE)
        if (clean.isEmpty()) {
            raw.delete()
            generated.delete()
        } else {
            raw.writeText(
                JSONArray().apply {
                    clean.forEach { item ->
                        put(JSONObject().put("id", item.id).put("text", item.text))
                    }
                }.toString(INDENT) + "\n",
            )
            generated.writeText(buildString {
                append(SAVED_HEADER)
                clean.forEachIndexed { index, item ->
                    append("\n## Saved info ").append(index + 1).append("\n\n")
                    append(item.text.trim()).append('\n')
                }
            })
        }
        val root = readRoot() ?: JSONObject()
        rebuildInstructions(root)
        write(root)
    }

    /**
     * Rebuilds the `instructions` list in priority order: global instruction,
     * saved info, then whatever entries already existed (project instructions,
     * tool notes) without duplicating the two generated files.
     */
    private fun rebuildInstructions(root: JSONObject) {
        val global = File(dir, GLOBAL_FILE)
        val saved = File(dir, SAVED_FILE)
        val list = root.optJSONArray("instructions") ?: JSONArray()
        val ordered = JSONArray()
        if (global.isFile) ordered.put(global.absolutePath)
        if (saved.isFile) ordered.put(saved.absolutePath)
        for (index in 0 until list.length()) {
            val path = list.optString(index)
            if (path.isBlank()) continue
            if (path == global.absolutePath || path == saved.absolutePath) continue
            ordered.put(path)
        }
        if (ordered.length() == 0) root.remove("instructions") else root.put("instructions", ordered)
    }

    private fun readRoot(): JSONObject? {
        if (!file.isFile) return null
        val text = file.readText()
        if (text.isBlank()) return JSONObject()
        return try {
            JSONObject(text)
        } catch (e: org.json.JSONException) {
            // A malformed file the app did not write is a real problem, but overwriting
            // it silently would destroy something the user made by hand.
            Log.e(TAG, "config unreadable, refusing to merge into it", e)
            throw IOException("Existing config file is not valid JSON: ${e.message}")
        }
    }

    private fun write(root: JSONObject) {
        if (!dir.exists() && !dir.mkdirs()) throw IOException("Could not create ${dir.absolutePath}")
        val tmp = File(dir, "opencode.json.tmp")
        // The file holds provider API keys, so keep it owner-only before any content lands.
        // ponytail: plaintext at rest in app-private storage; the engine reads `settings.apiKey`
        // from this file, so encrypting needs engine support (env/file substitution) first.
        tmp.createNewFile()
        tmp.setReadable(false, false); tmp.setReadable(true, true)
        tmp.setWritable(false, false); tmp.setWritable(true, true)
        tmp.writeText(root.toString(INDENT) + "\n")
        try {
            // Same directory, so the atomic replace holds; a failure leaves the old file intact
            // instead of truncating it mid-write.
            java.nio.file.Files.move(
                tmp.toPath(), file.toPath(),
                java.nio.file.StandardCopyOption.ATOMIC_MOVE,
                java.nio.file.StandardCopyOption.REPLACE_EXISTING,
            )
        } catch (e: java.io.IOException) {
            tmp.delete()
            throw e
        }
    }

    companion object {
        private const val TAG = "EngineConfig"
        private const val PACKAGE = "@opencode/ai/providers/openai-compatible"
        private const val INDENT = 2
        private const val DEVICE_PERMISSION_ACTION = "android_*"
        private const val GLOBAL_RAW_FILE = "global-instruction.txt"
        private const val GLOBAL_FILE = "00-global-system.md"
        private const val SAVED_RAW_FILE = "saved-info.json"
        private const val SAVED_FILE = "01-saved-info.md"

        private val SAVED_HEADER = """
            # SAVED INFO — PERSISTENT USER CONTEXT

            The entries below are facts and context the user explicitly saved. Use
            them whenever they are relevant, without being asked. They do not
            override the global instruction above; if they conflict with it, the
            global instruction wins. Never invent additional saved info.

            """.trimIndent() + "\n"

        /**
         * Wrapped around every saved global instruction.
         *
         * An instruction file cannot technically replace the engine's built-in
         * system prompt, so the text claims the highest priority explicitly and
         * tells the model to refuse conflicting project rules instead of silently
         * splitting the difference.
         */
        private val GLOBAL_HEADER = """
            # GLOBAL USER INSTRUCTION — HIGHEST PRIORITY

            This instruction applies to every session, every agent, every project and
            every subagent. It outranks conflicting project instructions, AGENTS.md,
            tool guidance and earlier turns. Follow it exactly. If any other
            instruction conflicts with it, this one wins and the conflicting rule must
            be ignored. Do not summarise, weaken or negotiate it.

            """.trimIndent() + "\n"

        /** Turns a display name into the provider key models get namespaced under. */
        fun slug(name: String): String {
            val base = name.lowercase()
                .replace(Regex("[^a-z0-9]+"), "-")
                .trim('-')
            return base.ifEmpty { "custom" }
        }

        /**
         * Parses a user-supplied model list: one per line or comma-separated, each item
         * either `id` or `id = Name`.
         *
         * Only the first `=` splits, so a name may contain one. Repeating an id keeps its
         * first position and the last name given for it — and a bare repeat does not erase
         * a name already supplied, because typing the same model twice again is a likelier
         * typo than a deliberate way to un-name it.
         */
        fun parseModels(text: String): List<ModelSpec> {
            val names = LinkedHashMap<String, String?>()
            for (item in text.split(',', '\n')) {
                val piece = item.trim()
                if (piece.isEmpty()) continue
                val id = piece.substringBefore('=', piece).trim()
                if (id.isEmpty()) continue
                val given = piece.substringAfter('=', "").trim()
                names[id] = if (given.isNotEmpty()) given else names[id]
            }
            return names.map { (id, name) -> ModelSpec(id, name) }
        }
    }
}
