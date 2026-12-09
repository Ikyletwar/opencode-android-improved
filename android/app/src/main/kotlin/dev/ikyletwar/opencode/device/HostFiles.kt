package dev.ikyletwar.opencode.device

import android.system.Os
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import java.security.MessageDigest
import java.util.ArrayDeque
import java.util.Base64
import java.util.Locale
import org.json.JSONArray
import org.json.JSONObject

/**
 * Bounded, canonicalized filesystem primitives shared by the `android` and `code`
 * servers. Nothing here writes to the audit log: callers record the tool name,
 * path and outcome themselves, never file contents.
 */
object HostFiles {
    const val MAX_READ = 256 * 1024
    const val MAX_WRITE = 2 * 1024 * 1024
    const val MAX_LIST = 2000
    const val MAX_SEARCH_RESULTS = 200
    const val MAX_SEARCH_ENTRIES = 20_000
    const val MAX_SEARCH_FILE = 5 * 1024 * 1024

    fun canonical(path: String): File {
        if (path.isBlank()) throw DeviceActionException("Path must not be empty")
        if (path.indexOf('\u0000') >= 0) throw DeviceActionException("Path contains a NUL byte")
        val file = try {
            File(path).canonicalFile
        } catch (e: IOException) {
            throw DeviceActionException("Cannot resolve path $path: ${e.message}")
        }
        if (!file.isAbsolute) throw DeviceActionException("Path must be absolute: $path")
        return file
    }

    fun read(path: String, offset: Int, maxBytes: Int, encoding: String): String {
        val file = canonical(path)
        if (!file.exists()) throw DeviceActionException("Path does not exist: ${file.absolutePath}")
        if (!file.isFile) throw DeviceActionException("Not a regular file: ${file.absolutePath}")
        val start = offset.coerceAtLeast(0).toLong()
        val cap = maxBytes.coerceIn(1, MAX_READ)
        val bytes = ByteArrayOutputStream()
        try {
            FileInputStream(file).use { input ->
                var left = start
                while (left > 0) {
                    val skipped = input.skip(left)
                    if (skipped <= 0) break
                    left -= skipped
                }
                val chunk = ByteArray(8192)
                while (bytes.size() < cap) {
                    val count = input.read(chunk, 0, minOf(chunk.size, cap - bytes.size()))
                    if (count < 0) break
                    bytes.write(chunk, 0, count)
                }
            }
        } catch (e: SecurityException) {
            throw DeviceActionException("Android denied reading ${file.absolutePath}: ${e.message}")
        } catch (e: IOException) {
            throw DeviceActionException("Cannot read ${file.absolutePath}: ${e.message}")
        }
        val data = bytes.toByteArray()
        val content = if (encoding.equals("base64", ignoreCase = true)) {
            Base64.getEncoder().encodeToString(data)
        } else {
            String(data, Charsets.UTF_8)
        }
        return JSONObject()
            .put("path", file.absolutePath)
            .put("size", file.length())
            .put("offset", start)
            .put("bytes", data.size)
            .put("truncated", start + data.size < file.length())
            .put("encoding", if (encoding.equals("base64", ignoreCase = true)) "base64" else "utf8")
            .put("content", content)
            .toString(2)
    }

    fun write(
        path: String,
        content: String,
        mode: String,
        createDirs: Boolean,
        backup: Boolean,
    ): String {
        val file = canonical(path)
        if (file.exists() && file.isDirectory) throw DeviceActionException("Path is a directory: ${file.absolutePath}")
        val data = content.toByteArray(Charsets.UTF_8)
        if (data.size > MAX_WRITE) {
            throw DeviceActionException("Write of ${data.size} bytes exceeds the 2 MB limit: ${file.absolutePath}")
        }
        val append = mode.equals("append", ignoreCase = true)
        if (createDirs) {
            file.parentFile?.let { parent ->
                if (!parent.exists() && !parent.mkdirs()) {
                    throw DeviceActionException("Cannot create parent directory: ${parent.absolutePath}")
                }
            }
        }
        var backupPath: String? = null
        if (backup && file.exists() && !append) {
            val bak = File(file.absolutePath + ".bak")
            try {
                java.nio.file.Files.copy(
                    file.toPath(), bak.toPath(),
                    java.nio.file.StandardCopyOption.REPLACE_EXISTING,
                )
                backupPath = bak.absolutePath
            } catch (e: IOException) {
                throw DeviceActionException("Cannot back up ${file.absolutePath}: ${e.message}")
            }
        }
        try {
            FileOutputStream(file, append).use { it.write(data) }
        } catch (e: SecurityException) {
            throw DeviceActionException("Android denied writing ${file.absolutePath}: ${e.message}")
        } catch (e: IOException) {
            throw DeviceActionException("Cannot write ${file.absolutePath}: ${e.message}")
        }
        return JSONObject()
            .put("path", file.absolutePath)
            .put("bytes", data.size)
            .put("mode", if (append) "append" else "overwrite")
            .put("backup", backupPath)
            .toString(2)
    }

    fun edit(path: String, old: String, new: String, count: Int): String {
        if (old.isEmpty()) throw DeviceActionException("old must not be empty")
        val file = canonical(path)
        val original = readTextBounded(file, MAX_WRITE)
        val occurrences = occurrences(original, old)
        if (occurrences == 0) throw DeviceActionException("Text not found in ${file.absolutePath}: $old")
        val limit = if (count > 0) minOf(count, occurrences) else occurrences
        val updated = original.replace(old, new, ignoreCase = false)
        if (updated.toByteArray(Charsets.UTF_8).size > MAX_WRITE) {
            throw DeviceActionException("Edited content exceeds the 2 MB limit: ${file.absolutePath}")
        }
        write(file.absolutePath, updated, "overwrite", createDirs = false, backup = true)
        return JSONObject()
            .put("path", file.absolutePath)
            .put("matches", occurrences)
            .put("replaced", limit)
            .put("old_length", old.length)
            .put("new_length", new.length)
            .toString(2)
    }

    fun list(path: String, recursive: Boolean, depth: Int, limit: Int, hidden: Boolean): String {
        val dir = canonical(path)
        if (!dir.exists()) throw DeviceActionException("Path does not exist: ${dir.absolutePath}")
        if (!dir.isDirectory) throw DeviceActionException("Not a directory: ${dir.absolutePath}")
        val maxDepth = depth.coerceIn(0, 16)
        val maxEntries = limit.coerceIn(1, MAX_LIST)
        val queue = ArrayDeque<Pair<File, Int>>()
        queue.add(dir to 0)
        val entries = JSONArray()
        var examined = 0
        while (queue.isNotEmpty() && entries.length() < maxEntries && examined < MAX_SEARCH_ENTRIES) {
            val (current, level) = queue.removeFirst()
            val children = runCatching { current.listFiles() }.getOrNull() ?: continue
            val sorted = children.sortedWith(compareBy<File> { !it.isDirectory }.thenBy { it.name.lowercase(Locale.ROOT) })
            for (child in sorted) {
                if (!hidden && child.name.startsWith(".")) continue
                examined++
                entries.put(
                    JSONObject()
                        .put("name", child.name)
                        .put("path", child.absolutePath)
                        .put("type", when {
                            child.isDirectory -> "dir"
                            java.nio.file.Files.isSymbolicLink(child.toPath()) -> "link"
                            else -> "file"
                        })
                        .put("size", if (child.isFile) child.length() else 0)
                        .put("modified", child.lastModified())
                        .put("readable", child.canRead())
                        .put("writable", child.canWrite()),
                )
                if (recursive && child.isDirectory && level < maxDepth) queue.add(child to level + 1)
                if (entries.length() >= maxEntries || examined >= MAX_SEARCH_ENTRIES) break
            }
        }
        return JSONObject()
            .put("path", dir.absolutePath)
            .put("count", entries.length())
            .put("examined", examined)
            .put("truncated", examined >= MAX_SEARCH_ENTRIES || entries.length() >= maxEntries)
            .put("entries", entries)
            .toString(2)
    }

    fun stat(path: String): String {
        val file = canonical(path)
        if (!file.exists()) throw DeviceActionException("Path does not exist: ${file.absolutePath}")
        val attrs = runCatching {
            java.nio.file.Files.readAttributes(file.toPath(), java.nio.file.attribute.BasicFileAttributes::class.java)
        }.getOrNull()
        val native = runCatching { Os.stat(file.absolutePath) }.getOrNull()
        val link = try {
            if (java.nio.file.Files.isSymbolicLink(file.toPath())) {
                java.nio.file.Files.readSymbolicLink(file.toPath()).toString()
            } else null
        } catch (_: Throwable) {
            null
        }
        return JSONObject()
            .put("path", file.absolutePath)
            .put("canonical", file.absolutePath)
            .put("type", if (file.isDirectory) "dir" else if (file.isFile) "file" else "other")
            .put("size", if (file.isFile) file.length() else 0)
            .put("created", attrs?.creationTime()?.toMillis() ?: 0L)
            .put("modified", attrs?.lastModifiedTime()?.toMillis() ?: file.lastModified())
            .put("mode", native?.let { (it.st_mode.toLong() and 0xFFF).toString(8) } ?: "unknown")
            .put("uid", native?.st_uid ?: -1L)
            .put("gid", native?.st_gid ?: -1L)
            .put("device", native?.st_dev ?: -1L)
            .put("symlink", link)
            .put("readable", file.canRead())
            .put("writable", file.canWrite())
            .put("executable", file.canExecute())
            .toString(2)
    }

    fun mkdir(path: String, parents: Boolean): String {
        val dir = canonical(path)
        if (dir.exists()) {
            if (!dir.isDirectory) throw DeviceActionException("Path exists but is not a directory: ${dir.absolutePath}")
            return JSONObject().put("path", dir.absolutePath).put("created", false).toString(2)
        }
        val created = try {
            if (parents) dir.mkdirs() else dir.mkdir()
        } catch (e: SecurityException) {
            throw DeviceActionException("Android denied creating ${dir.absolutePath}: ${e.message}")
        }
        if (!created && !dir.isDirectory) throw DeviceActionException("Cannot create directory: ${dir.absolutePath}")
        return JSONObject().put("path", dir.absolutePath).put("created", created).toString(2)
    }

    fun move(from: String, to: String, overwrite: Boolean): String {
        val source = canonical(from)
        val target = canonical(to)
        if (!source.exists()) throw DeviceActionException("Path does not exist: ${source.absolutePath}")
        if (target.exists() && !overwrite) throw DeviceActionException("Target exists: ${target.absolutePath}")
        if (source.absolutePath == target.absolutePath) throw DeviceActionException("Source and target are the same path")
        val srcDev = runCatching { Os.stat(source.absolutePath).st_dev }.getOrNull()
        val dstDev = runCatching { Os.stat(target.parentFile?.absolutePath ?: "/").st_dev }.getOrNull()
        if (srcDev != null && dstDev != null && srcDev != dstDev) {
            throw DeviceActionException(
                "Cross-device move rejected without fallback: ${source.absolutePath} -> ${target.absolutePath}",
            )
        }
        try {
            if (overwrite) {
                java.nio.file.Files.move(
                    source.toPath(), target.toPath(),
                    java.nio.file.StandardCopyOption.REPLACE_EXISTING,
                )
            } else {
                java.nio.file.Files.move(source.toPath(), target.toPath())
            }
        } catch (e: IOException) {
            throw DeviceActionException("Cannot move ${source.absolutePath} to ${target.absolutePath}: ${e.message}")
        }
        return JSONObject().put("from", source.absolutePath).put("to", target.absolutePath).toString(2)
    }

    fun copy(from: String, to: String, overwrite: Boolean): String {
        val source = canonical(from)
        val target = canonical(to)
        if (!source.exists()) throw DeviceActionException("Path does not exist: ${source.absolutePath}")
        if (!source.isFile) throw DeviceActionException("Not a regular file: ${source.absolutePath}")
        if (source.length() > MAX_WRITE) {
            throw DeviceActionException("Copy of ${source.length()} bytes exceeds the 2 MB limit: ${source.absolutePath}")
        }
        if (target.exists() && !overwrite) throw DeviceActionException("Target exists: ${target.absolutePath}")
        try {
            java.nio.file.Files.copy(
                source.toPath(), target.toPath(),
                java.nio.file.StandardCopyOption.REPLACE_EXISTING,
            )
        } catch (e: IOException) {
            throw DeviceActionException("Cannot copy ${source.absolutePath} to ${target.absolutePath}: ${e.message}")
        }
        return JSONObject()
            .put("from", source.absolutePath)
            .put("to", target.absolutePath)
            .put("bytes", target.length())
            .toString(2)
    }

    fun delete(path: String, recursive: Boolean): String {
        val file = canonical(path)
        if (file.absolutePath == File.separator) throw DeviceActionException("Refusing to delete /")
        if (!file.exists()) throw DeviceActionException("Path does not exist: ${file.absolutePath}")
        if (file.isDirectory && !recursive) {
            throw DeviceActionException("Directory requires recursive=true: ${file.absolutePath}")
        }
        val ok = if (file.isDirectory) {
            runCatching { file.deleteRecursively() }.getOrDefault(false)
        } else {
            file.delete()
        }
        if (!ok) throw DeviceActionException("Android denied deleting ${file.absolutePath}")
        return JSONObject().put("path", file.absolutePath).put("deleted", true).toString(2)
    }

    fun search(
        root: String,
        nameGlob: String?,
        contentRegex: String?,
        limit: Int,
    ): String {
        val start = canonical(root)
        if (!start.isDirectory) throw DeviceActionException("Not a directory: ${start.absolutePath}")
        val namePattern = nameGlob?.takeIf { it.isNotBlank() }?.let { globToRegex(it) }
        val contentPattern = contentRegex?.takeIf { it.isNotBlank() }?.let {
            runCatching { Regex(it) }.getOrElse { e -> throw DeviceActionException("Invalid content_regex: ${e.message}") }
        }
        val maxResults = limit.coerceIn(1, MAX_SEARCH_RESULTS)
        val queue = ArrayDeque<File>()
        queue.add(start)
        val matches = JSONArray()
        var examined = 0
        while (queue.isNotEmpty() && matches.length() < maxResults && examined < MAX_SEARCH_ENTRIES) {
            val dir = queue.removeFirst()
            val children = runCatching { dir.listFiles() }.getOrNull() ?: continue
            for (child in children) {
                examined++
                if (examined >= MAX_SEARCH_ENTRIES) break
                var matched = namePattern == null || namePattern.matches(child.name)
                if (matched && contentPattern != null && child.isFile) {
                    if (child.length() <= MAX_SEARCH_FILE) {
                        val text = runCatching { readTextBounded(child, MAX_SEARCH_FILE) }.getOrNull().orEmpty()
                        matched = contentPattern.containsMatchIn(text)
                    } else {
                        matched = false
                    }
                } else if (matched && contentPattern != null) {
                    matched = false
                }
                if (matched) {
                    matches.put(
                        JSONObject()
                            .put("name", child.name)
                            .put("path", child.absolutePath)
                            .put("type", if (child.isDirectory) "dir" else "file")
                            .put("size", if (child.isFile) child.length() else 0),
                    )
                    if (matches.length() >= maxResults) break
                }
                if (child.isDirectory) queue.add(child)
            }
        }
        return JSONObject()
            .put("root", start.absolutePath)
            .put("examined", examined)
            .put("count", matches.length())
            .put("truncated", examined >= MAX_SEARCH_ENTRIES || matches.length() >= maxResults)
            .put("matches", matches)
            .toString(2)
    }

    fun hash(path: String, algo: String): String {
        val file = canonical(path)
        if (!file.isFile) throw DeviceActionException("Not a regular file: ${file.absolutePath}")
        val algorithm = when (algo.lowercase(Locale.ROOT)) {
            "md5" -> "MD5"
            "sha1" -> "SHA-1"
            "sha256", "" -> "SHA-256"
            else -> throw DeviceActionException("Unsupported hash algorithm: $algo")
        }
        val digest = MessageDigest.getInstance(algorithm)
        try {
            FileInputStream(file).use { input ->
                val buffer = ByteArray(8192)
                while (true) {
                    val count = input.read(buffer)
                    if (count < 0) break
                    digest.update(buffer, 0, count)
                }
            }
        } catch (e: IOException) {
            throw DeviceActionException("Cannot hash ${file.absolutePath}: ${e.message}")
        }
        return JSONObject()
            .put("path", file.absolutePath)
            .put("algo", algorithm)
            .put("hash", digest.digest().joinToString("") { "%02x".format(it) })
            .toString(2)
    }

    private fun readTextBounded(file: File, cap: Int): String {
        val out = ByteArrayOutputStream()
        try {
            FileInputStream(file).use { input ->
                val chunk = ByteArray(8192)
                while (out.size() < cap) {
                    val count = input.read(chunk, 0, minOf(chunk.size, cap - out.size()))
                    if (count < 0) break
                    out.write(chunk, 0, count)
                }
            }
        } catch (e: IOException) {
            throw DeviceActionException("Cannot read ${file.absolutePath}: ${e.message}")
        }
        return String(out.toByteArray(), Charsets.UTF_8)
    }

    private fun occurrences(text: String, needle: String): Int {
        var count = 0
        var index = 0
        while (true) {
            val found = text.indexOf(needle, index)
            if (found < 0) break
            count++
            index = found + needle.length
        }
        return count
    }

    private fun globToRegex(glob: String): Regex {
        val out = StringBuilder("^")
        for (char in glob) {
            when (char) {
                '*' -> out.append(".*")
                '?' -> out.append('.')
                else -> out.append(Regex.escape(char.toString()))
            }
        }
        return Regex(out.append('$').toString(), RegexOption.IGNORE_CASE)
    }
}
