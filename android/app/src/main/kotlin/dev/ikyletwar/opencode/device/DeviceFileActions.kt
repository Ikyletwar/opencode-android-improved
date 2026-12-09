package dev.ikyletwar.opencode.device

import dev.ikyletwar.opencode.device.HostFiles
import org.json.JSONObject

/** Thin adapter from `android_file_*` arguments to the shared bounded filesystem primitives. */
class DeviceFileActions {

    fun list(args: JSONObject): String = HostFiles.list(
        args.optString("path").ifBlank { "/" },
        args.optBoolean("recursive", false),
        args.optInt("depth", 0),
        args.optInt("limit", 200),
        args.optBoolean("hidden", false),
    )

    fun stat(path: String): String = HostFiles.stat(path)

    fun read(args: JSONObject): String = HostFiles.read(
        args.require("path"),
        args.optInt("offset", 0),
        args.optInt("max_bytes", HostFiles.MAX_READ),
        args.optString("encoding").ifBlank { "utf8" },
    )

    fun write(args: JSONObject): String = HostFiles.write(
        args.require("path"),
        args.require("content"),
        args.optString("mode").ifBlank { "overwrite" },
        args.optBoolean("create_dirs", false),
        args.optBoolean("backup", false),
    )

    fun edit(args: JSONObject): String = HostFiles.edit(
        args.require("path"),
        args.require("old"),
        args.optString("new"),
        args.optInt("count", -1),
    )

    fun mkdir(args: JSONObject): String =
        HostFiles.mkdir(args.require("path"), args.optBoolean("parents", false))

    fun move(args: JSONObject): String =
        HostFiles.move(args.require("from"), args.require("to"), args.optBoolean("overwrite", false))

    fun copy(args: JSONObject): String =
        HostFiles.copy(args.require("from"), args.require("to"), args.optBoolean("overwrite", false))

    fun delete(args: JSONObject): String =
        HostFiles.delete(args.require("path"), args.optBoolean("recursive", false))

    fun search(args: JSONObject): String = HostFiles.search(
        args.require("root"),
        args.optString("name_glob").ifBlank { null },
        args.optString("content_regex").ifBlank { null },
        args.optInt("limit", 200),
    )

    fun hash(args: JSONObject): String =
        HostFiles.hash(args.require("path"), args.optString("algo").ifBlank { "sha256" })

    private fun JSONObject.require(key: String): String =
        optString(key).takeIf { it.isNotBlank() }
            ?: throw DeviceActionException("Missing required argument: $key")
}
