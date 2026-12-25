package io.github.atuynee.musebridge.pkg

import android.content.Context
import android.graphics.BitmapFactory
import android.net.Uri
import android.provider.DocumentsContract
import io.github.atuynee.musebridge.bridge.BridgeHub
import io.github.atuynee.musebridge.bridge.BridgeSettings
import io.github.atuynee.musebridge.engine.AltSource
import io.github.atuynee.musebridge.engine.AltTemplate
import io.github.atuynee.musebridge.engine.ImportNote
import io.github.atuynee.musebridge.engine.ImportedMode
import io.github.atuynee.musebridge.engine.Json
import io.github.atuynee.musebridge.engine.MaaImporter
import io.github.atuynee.musebridge.engine.PackageArchive
import io.github.atuynee.musebridge.engine.PackageManifest
import io.github.atuynee.musebridge.engine.PackageSafety
import io.github.atuynee.musebridge.engine.PackageUrls
import io.github.atuynee.musebridge.engine.PackageVerifier
import io.github.atuynee.musebridge.engine.Polygon
import io.github.atuynee.musebridge.engine.ReportLevel
import io.github.atuynee.musebridge.engine.StoryboardGraph
import io.github.atuynee.musebridge.engine.VerifyResult
import io.github.atuynee.musebridge.engine.tr
import io.github.atuynee.musebridge.storyboard.StoryboardStore
import java.io.ByteArrayOutputStream
import java.net.HttpURLConnection
import java.net.URL

/** A package read into memory and analysed, waiting for the user's approval. Nothing is written yet. */
class ParsedPackage(
    val files: Map<String, ByteArray>,
    val manifest: PackageManifest,
    val declared: Boolean,
    val verify: VerifyResult,
    val modes: List<ImportedMode>,
    val notes: List<ImportNote>,
    val sourceLabel: String,
    val insecureSource: Boolean,
    val expectedShaOk: Boolean?,
    val archiveSha: String
) {
    val blocking: List<String>
        get() = buildList {
            if (!verify.ok) add("checksum verification failed")
            if (expectedShaOk == false) add("download does not match the expected SHA-256")
            if (modes.isEmpty()) add("no installable mode found")
        }
}

/**
 * Reads packages (zip file, folder, URL, inline bytes), validates them and installs them as
 * storyboards after approval. Strictly declarative: only JSON and images are read; any code-like
 * file is listed in the preview and ignored. Never executes anything from a package.
 */
object PackageInstaller {
    const val MAX_DOWNLOAD = 64L * 1024 * 1024

    fun readUri(ctx: Context, uri: Uri): ByteArray {
        val input = ctx.contentResolver.openInputStream(uri) ?: throw IllegalArgumentException("cannot open file")
        return input.use { limitedBytes(it, MAX_DOWNLOAD) }
    }

    /** Reads every file below a SAF folder (OpenDocumentTree) into memory. */
    fun readTree(ctx: Context, tree: Uri): Map<String, ByteArray> {
        val out = LinkedHashMap<String, ByteArray>()
        var total = 0L
        fun walk(docId: String, prefix: String, depth: Int) {
            if (depth > 12) return
            val children = DocumentsContract.buildChildDocumentsUriUsingTree(tree, docId)
            ctx.contentResolver.query(children, arrayOf(
                DocumentsContract.Document.COLUMN_DOCUMENT_ID,
                DocumentsContract.Document.COLUMN_DISPLAY_NAME,
                DocumentsContract.Document.COLUMN_MIME_TYPE
            ), null, null, null)?.use { c ->
                while (c.moveToNext()) {
                    val id = c.getString(0)
                    val name = c.getString(1)
                    val mime = c.getString(2)
                    val path = prefix + name
                    if (mime == DocumentsContract.Document.MIME_TYPE_DIR) {
                        walk(id, "$path/", depth + 1)
                    } else {
                        if (out.size >= 4000) throw IllegalArgumentException("too many files")
                        val bytes = ctx.contentResolver.openInputStream(DocumentsContract.buildDocumentUriUsingTree(tree, id))
                            ?.use { limitedBytes(it, 16L * 1024 * 1024) } ?: continue
                        total += bytes.size
                        if (total > 96L * 1024 * 1024) throw IllegalArgumentException("folder too large")
                        PackageArchive.safePath(path)?.let { out[it] = bytes }
                    }
                }
            }
        }
        walk(DocumentsContract.getTreeDocumentId(tree), "", 0)
        if (out.isEmpty()) throw IllegalArgumentException("folder is empty or unreadable")
        return PackageArchive.stripCommonRoot(out)
    }

    /** Downloads a package (blocking; call off the main thread). */
    fun download(url: String): ByteArray {
        val resolved = PackageUrls.resolve(url)
        var current = URL(resolved)
        var redirects = 0
        while (true) {
            val c = current.openConnection() as HttpURLConnection
            c.connectTimeout = 15_000
            c.readTimeout = 30_000
            c.instanceFollowRedirects = false
            c.setRequestProperty("User-Agent", "MuseBridge-Android")
            val code = c.responseCode
            if (code in 300..399) {
                val loc = c.getHeaderField("Location") ?: throw IllegalArgumentException("redirect without location")
                c.disconnect()
                val next = URL(current, loc)
                if (next.protocol != "https" && next.protocol != "http") throw IllegalArgumentException("bad redirect")
                if (current.protocol == "https" && next.protocol == "http") throw IllegalArgumentException("refusing https → http redirect")
                current = next
                if (++redirects > 5) throw IllegalArgumentException("too many redirects")
                continue
            }
            if (code != 200) throw IllegalArgumentException("download failed: HTTP $code")
            if (c.contentLengthLong > MAX_DOWNLOAD) throw IllegalArgumentException("package larger than ${MAX_DOWNLOAD / 1024 / 1024} MB")
            return c.inputStream.use { limitedBytes(it, MAX_DOWNLOAD) }.also { c.disconnect() }
        }
    }

    private fun limitedBytes(input: java.io.InputStream, max: Long): ByteArray {
        val bos = ByteArrayOutputStream()
        val buf = ByteArray(32 * 1024)
        var total = 0L
        while (true) {
            val n = input.read(buf)
            if (n < 0) break
            total += n
            if (total > max) throw IllegalArgumentException("file larger than ${max / 1024 / 1024} MB")
            bos.write(buf, 0, n)
        }
        return bos.toByteArray()
    }

    /** Parses and analyses a package. Throws IllegalArgumentException with a readable reason. */
    fun parse(
        files: Map<String, ByteArray>,
        sourceLabel: String,
        archiveSha: String,
        insecure: Boolean = false,
        expectedSha: String? = null,
        fallbackName: String = "Imported package"
    ): ParsedPackage {
        val manifestBytes = files[PackageArchive.MANIFEST]
        val declared = manifestBytes != null
        val notes = mutableListOf<ImportNote>()
        val manifest: PackageManifest = if (manifestBytes != null) {
            val mo = Json.parseObject(String(manifestBytes, Charsets.UTF_8))
            PackageManifest.fromJson(mo)
        } else {
            synthesizeMaaManifest(files, fallbackName, notes)
        }
        if (manifest.kind == PackageManifest.KIND_BACKUP) {
            throw IllegalArgumentException("this file is a Muse Bridge backup — use Backup / Restore instead")
        }
        val verify = PackageVerifier.verify(if (declared) manifest else null, files)
        manifest.capabilities.filter { it !in PackageManifest.KNOWN_CAPABILITIES }.forEach {
            notes.add(ImportNote(ReportLevel.WARN, null, "unknown capability '$it' requested (ignored)"))
        }
        verify.codeFiles.forEach { notes.add(ImportNote(ReportLevel.WARN, null, "code-like file ignored, never executed: $it")) }
        val modes = when (manifest.kind) {
            PackageManifest.KIND_SHARE -> listOf(parseShare(files, notes))
            else -> parseMaa(files, manifest, notes)
        }
        val expectedOk = expectedSha?.let { it.equals(archiveSha, ignoreCase = true) }
        return ParsedPackage(files, manifest, declared, verify, modes, notes, sourceLabel, insecure, expectedOk, archiveSha)
    }

    private fun parseShare(files: Map<String, ByteArray>, notes: MutableList<ImportNote>): ImportedMode {
        val gj = files["graph.json"] ?: throw IllegalArgumentException("share package has no graph.json")
        val parsed = Json.parse(String(gj, Charsets.UTF_8))
        val sensitive = PackageSafety.sensitiveKeys(parsed)
        if (sensitive.isNotEmpty()) throw IllegalArgumentException("refusing package: it contains credential-like fields (${sensitive.take(3).joinToString()})")
        val graph = StoryboardGraph.fromJson(io.github.atuynee.musebridge.engine.asObj(parsed) ?: throw IllegalArgumentException("graph.json is not an object"))
        val templates = mutableMapOf<String, String>()
        val alternates = mutableMapOf<String, List<AltSource>>()
        for (s in graph.steps) {
            val alts = s.altTemplates.mapNotNull { a ->
                val path = "templates/${a.cropFile}"
                if (files.containsKey(path)) AltSource(path, a.region) else {
                    notes.add(ImportNote(ReportLevel.WARN, s.name, "extra template $path missing; ignored"))
                    null
                }
            }
            if (alts.isNotEmpty()) alternates[s.id] = alts
            val crop = s.cropFile ?: continue
            val path = "templates/$crop"
            if (files.containsKey(path)) templates[s.id] = path
            else if (alts.isNotEmpty()) notes.add(ImportNote(ReportLevel.WARN, s.name, "template $path missing; its first extra template stands in"))
            else notes.add(ImportNote(ReportLevel.WARN, s.name, "template $path missing; step will rely on text only"))
        }
        return ImportedMode(graph, templates, alternates)
    }

    /** Finds pipeline bundles (JSON files under a "pipeline" folder) and their image folders. */
    private fun bundles(files: Map<String, ByteArray>): List<String> =
        files.keys.mapNotNull { p ->
            val i = p.indexOf("pipeline/")
            if (i >= 0 && (i == 0 || p[i - 1] == '/') && (p.endsWith(".json") || p.endsWith(".jsonc"))) p.substring(0, i) else null
        }.distinct().sorted()

    private fun synthesizeMaaManifest(files: Map<String, ByteArray>, fallbackName: String, notes: MutableList<ImportNote>): PackageManifest {
        if (bundles(files).isEmpty()) throw IllegalArgumentException("not a Muse Bridge package and no MaaFramework pipeline/ folder found")
        notes.add(ImportNote(ReportLevel.WARN, null, "no musebridge.json: plain MaaFramework resource, checksum unverified"))
        val iface = files.keys.firstOrNull { it == "interface.json" || it.endsWith("/interface.json") }
            ?.let { runCatching { Json.parseObject(MaaImporter.stripJsonComments(String(files.getValue(it), Charsets.UTF_8))) }.getOrNull() }
        return PackageManifest(
            kind = PackageManifest.KIND_MAA,
            name = (iface?.get("name") as? String) ?: fallbackName,
            version = (iface?.get("version") as? String) ?: "unknown",
            source = iface?.get("url") as? String,
            entries = iface?.let { MaaImporter.entriesFromInterface(it) } ?: emptyList(),
            capabilities = listOf("gestures", "screenshot")
        )
    }

    private fun parseMaa(files: Map<String, ByteArray>, m: PackageManifest, notes: MutableList<ImportNote>): List<ImportedMode> {
        val roots = bundles(files)
        if (roots.isEmpty()) throw IllegalArgumentException("package has no pipeline/*.json")
        val pipelineTexts = LinkedHashMap<String, String>()
        roots.forEachIndexed { bi, root ->
            files.keys.filter { it.startsWith(root + "pipeline/") && (it.endsWith(".json") || it.endsWith(".jsonc")) }.sorted().forEach {
                // Prefix with bundle index so later bundles override earlier ones in order.
                pipelineTexts["%03d/%s".format(bi, it)] = String(files.getValue(it), Charsets.UTF_8)
            }
        }
        val nodes = MaaImporter.parsePipelines(pipelineTexts, notes)
        var entries = m.entries
        if (entries.isEmpty()) {
            files.keys.firstOrNull { it == "interface.json" || it.endsWith("/interface.json") }?.let { p ->
                runCatching { MaaImporter.entriesFromInterface(Json.parseObject(MaaImporter.stripJsonComments(String(files.getValue(p), Charsets.UTF_8)))) }
                    .getOrNull()?.let { entries = it }
            }
        }
        fun imagePath(tpl: String): String? = roots.reversed().map { it + "image/" + tpl.trimStart('/') }.firstOrNull { files.containsKey(it) }
        val sizeCache = HashMap<String, Pair<Int, Int>?>()
        val size: (String) -> Pair<Int, Int>? = { tpl ->
            sizeCache.getOrPut(tpl) {
                imagePath(tpl)?.let { p ->
                    val o = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                    val b = files.getValue(p)
                    BitmapFactory.decodeByteArray(b, 0, b.size, o)
                    if (o.outWidth > 0 && o.outHeight > 0) o.outWidth to o.outHeight else null
                }
            }
        }
        val result = MaaImporter.import(nodes, entries, m.resolution, size, System.currentTimeMillis(), "tmp")
        notes.addAll(result.notes)
        return result.modes.map { mode ->
            mode.copy(
                templates = mode.templates.mapNotNull { (k, v) -> imagePath(v)?.let { k to it } }.toMap(),
                alternates = mode.alternates.mapValues { (_, l) -> l.mapNotNull { a -> imagePath(a.path)?.let { a.copy(path = it) } } }
                    .filterValues { it.isNotEmpty() }
            )
        }
    }

    class Outcome(val packageId: String, val storyboards: List<StoryboardGraph>)

    /** Installs an approved package. [allowApps] adds the manifest's apps to the allowlist. */
    fun install(ctx: Context, p: ParsedPackage, allowApps: Boolean): Outcome {
        require(p.blocking.isEmpty()) { p.blocking.joinToString("; ") }
        val store = StoryboardStore(ctx)
        val now = System.currentTimeMillis()
        val pkgId = "pkg" + java.lang.Long.toString(now, 36)
        val kindLabel = if (p.manifest.kind == PackageManifest.KIND_SHARE) "share" else "maa"
        val installed = mutableListOf<StoryboardGraph>()
        p.modes.forEachIndexed { i, mode ->
            val gid = "${pkgId}_$i"
            val steps = mode.graph.steps.map { s ->
                val crop = mode.templates[s.id]?.let { storeImage(store, gid, "${s.id}_crop.png", it, p.files) }
                val alts = mode.alternates[s.id].orEmpty().mapIndexedNotNull { j, a ->
                    storeImage(store, gid, "${s.id}_alt${j + 1}.png", a.path, p.files)?.let { AltTemplate(it, a.region) }
                }
                val out = s.copy(cropFile = crop, altTemplates = alts, frameFile = null, afterFile = null, lastScore = null)
                // First image unusable but extra templates are: the first of them becomes the step's template.
                if (crop == null && alts.isNotEmpty()) {
                    out.copy(cropFile = alts[0].cropFile, polygon = Polygon.rect(alts[0].region), altTemplates = alts.drop(1))
                } else out
            }
            val extra = buildList {
                add("INFO: installed from ${p.sourceLabel} (${p.verify.status.label})")
                if (p.insecureSource) add("WARN: downloaded over unencrypted http")
            }
            val g = mode.graph.copy(
                id = gid,
                name = if (p.modes.size > 1) "${p.manifest.name}: ${mode.graph.name}" else mode.graph.name.ifBlank { p.manifest.name },
                source = "$kindLabel:${p.manifest.name}",
                steps = steps,
                report = extra + mode.graph.report,
                packageId = pkgId,
                createdAtMs = now,
                updatedAtMs = now
            )
            store.saveNew(g, "installed ${p.manifest.name} ${p.manifest.version}")
            installed.add(g)
        }
        if (allowApps && p.manifest.apps.isNotEmpty()) {
            val s = BridgeSettings(ctx)
            s.allowlist = s.allowlist + p.manifest.apps
        }
        PackageRegistry(ctx).add(InstalledPackage(
            id = pkgId, name = p.manifest.name, version = p.manifest.version, kind = p.manifest.kind,
            source = p.manifest.source ?: p.sourceLabel, license = p.manifest.license, author = p.manifest.author,
            checksum = p.manifest.checksum ?: p.archiveSha, storyboards = installed.map { it.id }, installedMs = now
        ))
        BridgeHub.log("installed package ${p.manifest.name} ${p.manifest.version}: ${installed.size} mode(s)")
        return Outcome(pkgId, installed)
    }

    /** Writes a package image as a PNG template file; null when it is absent or cannot be decoded. */
    private fun storeImage(store: StoryboardStore, gid: String, name: String, path: String, files: Map<String, ByteArray>): String? {
        val bytes = files[path] ?: return null
        if (path.endsWith(".png", true)) return store.writeFile(gid, name, bytes)
        val bmp = BitmapFactory.decodeByteArray(bytes, 0, bytes.size) ?: return null
        return store.saveBitmap(gid, name, bmp, png = true)
    }

    fun uninstall(ctx: Context, pkg: InstalledPackage) {
        val store = StoryboardStore(ctx)
        pkg.storyboards.forEach { store.delete(it) }
        PackageRegistry(ctx).remove(pkg.id)
        BridgeHub.log("uninstalled package ${pkg.name}")
    }

    /** One-paragraph text used by the overlay approval (daemon-initiated installs), in the UI language. */
    fun summary(p: ParsedPackage): String = buildString {
        append("${p.manifest.name} ${p.manifest.version}")
        if (p.manifest.author.isNotBlank()) append(tr("pkgsum.by", p.manifest.author))
        append("\n" + tr("pkgsum.from", p.sourceLabel))
        append("\n" + tr("checksum.${p.verify.status.name}"))
        if (p.insecureSource) append(tr("pkgsum.http"))
        append("\n" + tr("pkgsum.modes", p.modes.size, p.modes.sumOf { it.graph.steps.size }))
        val unsupported = p.notes.count { it.level == ReportLevel.UNSUPPORTED }
        if (unsupported > 0) append(tr("pkgsum.unsupported", unsupported))
        if (p.manifest.capabilities.isNotEmpty()) append("\n" + tr("pkgsum.needs", p.manifest.capabilities.joinToString()))
        if (p.manifest.apps.isNotEmpty()) append("\n" + tr("pkgsum.apps", p.manifest.apps.joinToString()))
    }
}
