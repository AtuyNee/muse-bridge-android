package io.github.atuynee.musebridge.pkg

import android.content.Context
import io.github.atuynee.musebridge.engine.JObj
import io.github.atuynee.musebridge.engine.Json
import io.github.atuynee.musebridge.engine.long
import io.github.atuynee.musebridge.engine.objList
import io.github.atuynee.musebridge.engine.str
import io.github.atuynee.musebridge.engine.strList
import java.io.File

data class InstalledPackage(
    val id: String,
    val name: String,
    val version: String,
    val kind: String,
    val source: String,
    val license: String,
    val author: String,
    val checksum: String,
    val storyboards: List<String>,
    val installedMs: Long
) {
    fun toJson(): Map<String, Any?> = linkedMapOf(
        "id" to id, "name" to name, "version" to version, "kind" to kind, "source" to source,
        "license" to license, "author" to author, "checksum" to checksum,
        "storyboards" to storyboards, "installed_ms" to installedMs
    )

    companion object {
        fun fromJson(o: JObj) = InstalledPackage(
            o.str("id"), o.str("name"), o.str("version"), o.str("kind"), o.str("source"),
            o.str("license"), o.str("author"), o.str("checksum"), o.strList("storyboards"), o.long("installed_ms", 0)
        )
    }
}

/** files/packages/installed.json — what was installed from where (metadata only). */
class PackageRegistry(ctx: Context) {
    private val file = File(File(ctx.applicationContext.filesDir, "packages").apply { mkdirs() }, "installed.json")

    @Synchronized
    fun list(): List<InstalledPackage> = try {
        if (!file.exists()) emptyList()
        else Json.parseObject(file.readText()).objList("packages").map { InstalledPackage.fromJson(it) }
    } catch (e: Exception) {
        emptyList()
    }

    @Synchronized
    fun save(all: List<InstalledPackage>) {
        val tmp = File(file.parentFile, "installed.json.tmp")
        tmp.writeText(Json.stringify(mapOf("format" to 1, "packages" to all.map { it.toJson() })))
        if (!tmp.renameTo(file)) { file.writeText(tmp.readText()); tmp.delete() }
    }

    fun add(p: InstalledPackage) = save(list().filter { it.id != p.id } + p)

    fun remove(id: String) = save(list().filter { it.id != id })

    fun rawJson(): String? = if (file.exists()) file.readText() else null

    fun findByStoryboard(id: String): InstalledPackage? = list().firstOrNull { id in it.storyboards }

    companion object {
        fun parse(json: String): List<InstalledPackage> =
            Json.parseObject(json).objList("packages").map { InstalledPackage.fromJson(it) }
    }
}
