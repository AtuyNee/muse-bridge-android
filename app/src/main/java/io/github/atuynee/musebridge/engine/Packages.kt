package io.github.atuynee.musebridge.engine

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.security.MessageDigest
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream

/**
 * Muse Bridge package format (see docs/PACKAGES.md). A package is a zip with a JSON manifest
 * `musebridge.json` at its root plus data files. Packages are strictly declarative: JSON and
 * images are read, nothing in a package is ever executed.
 */
object PackageArchive {
    const val MANIFEST = "musebridge.json"

    class Limits(
        val maxEntries: Int = 4000,
        val maxEntryBytes: Long = 16L * 1024 * 1024,
        val maxTotalBytes: Long = 96L * 1024 * 1024
    )

    /** Files that are never used and are flagged in previews (packages are data only). */
    private val CODE_EXTENSIONS = setOf(
        "apk", "dex", "jar", "so", "dll", "exe", "sh", "bat", "cmd", "ps1", "py", "js", "mjs",
        "lua", "rb", "pl", "php", "class", "bin", "elf", "wasm"
    )

    fun isCodeFile(path: String): Boolean = path.substringAfterLast('.', "").lowercase() in CODE_EXTENSIONS

    /** Normalizes a zip entry path; returns null for directories and unsafe paths. */
    fun safePath(raw: String): String? {
        val p = raw.replace('\\', '/').trimStart('/')
        if (p.isEmpty() || p.endsWith("/")) return null
        val parts = p.split('/')
        if (parts.any { it == ".." }) throw IllegalArgumentException("unsafe path in package: $raw")
        if (raw.startsWith("/") || Regex("^[A-Za-z]:").containsMatchIn(raw)) throw IllegalArgumentException("absolute path in package: $raw")
        if (parts.any { it.startsWith("__MACOSX") }) return null
        return parts.filter { it.isNotEmpty() && it != "." }.joinToString("/")
    }

    /**
     * Reads a zip fully into memory with size/entry limits and path-traversal checks. If the
     * archive has a single top-level folder (GitHub "archive" zips), it is stripped.
     */
    fun read(input: InputStream, limits: Limits = Limits()): Map<String, ByteArray> {
        val out = LinkedHashMap<String, ByteArray>()
        var total = 0L
        ZipInputStream(input).use { zin ->
            while (true) {
                val e: ZipEntry = zin.nextEntry ?: break
                if (e.isDirectory) continue
                val path = safePath(e.name) ?: continue
                if (out.size >= limits.maxEntries) throw IllegalArgumentException("too many files (> ${limits.maxEntries})")
                val buf = ByteArrayOutputStream()
                val chunk = ByteArray(16 * 1024)
                var size = 0L
                while (true) {
                    val n = zin.read(chunk)
                    if (n < 0) break
                    size += n
                    total += n
                    if (size > limits.maxEntryBytes) throw IllegalArgumentException("file too large: $path")
                    if (total > limits.maxTotalBytes) throw IllegalArgumentException("package too large (> ${limits.maxTotalBytes / 1024 / 1024} MB unpacked)")
                    buf.write(chunk, 0, n)
                }
                out[path] = buf.toByteArray()
            }
        }
        if (out.isEmpty()) throw IllegalArgumentException("empty or invalid zip")
        return stripCommonRoot(out)
    }

    fun read(bytes: ByteArray, limits: Limits = Limits()): Map<String, ByteArray> = read(ByteArrayInputStream(bytes), limits)

    fun stripCommonRoot(files: Map<String, ByteArray>): Map<String, ByteArray> {
        if (files.containsKey(MANIFEST)) return files
        val roots = files.keys.map { it.substringBefore('/', "") }.toSet()
        if (roots.size != 1 || roots.first().isEmpty() || files.keys.any { !it.contains('/') }) return files
        val prefix = roots.first() + "/"
        return files.mapKeys { it.key.removePrefix(prefix) }
    }

    /** Deterministic zip (sorted entries, fixed timestamps). */
    fun write(files: Map<String, ByteArray>): ByteArray {
        val bos = ByteArrayOutputStream()
        ZipOutputStream(bos).use { z ->
            for (path in files.keys.sorted()) {
                val e = ZipEntry(path)
                e.time = 315532800000L // 1980-01-01, zip epoch
                z.putNextEntry(e)
                z.write(files.getValue(path))
                z.closeEntry()
            }
        }
        return bos.toByteArray()
    }

    fun sha256(bytes: ByteArray): String =
        MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }

    /** Per-file SHA-256 of everything except the manifest. */
    fun fileHashes(files: Map<String, ByteArray>): Map<String, String> =
        files.filterKeys { it != MANIFEST }.toSortedMap().mapValues { sha256(it.value) }

    /** Package checksum: SHA-256 over sorted "path\tsha256\n" lines. */
    fun aggregate(hashes: Map<String, String>): String =
        sha256(hashes.toSortedMap().entries.joinToString("") { "${it.key}\t${it.value}\n" }.toByteArray(Charsets.UTF_8))
}

data class PackageEntry(val name: String, val entry: String) {
    fun toJson(): Map<String, Any?> = linkedMapOf("name" to name, "entry" to entry)
}

/** The `musebridge.json` manifest. */
data class PackageManifest(
    val kind: String,
    val name: String,
    val version: String = "0.0.0",
    val author: String = "",
    val license: String = "",
    val source: String? = null,
    val description: String = "",
    /** Capabilities the package needs, e.g. gestures, screenshot, text_input, launch_app. */
    val capabilities: List<String> = emptyList(),
    /** Android packages the modes want to automate (offered for the allowlist, never auto-added). */
    val apps: List<String> = emptyList(),
    /** Reference resolution for pixel coordinates (MaaFramework default 1280x720). */
    val resolution: Pair<Int, Int> = 1280 to 720,
    val entries: List<PackageEntry> = emptyList(),
    val files: Map<String, String> = emptyMap(),
    val checksum: String? = null,
    val createdMs: Long = 0,
    val formatVersion: Int = FORMAT_VERSION
) {
    fun toJson(): Map<String, Any?> = linkedMapOf(
        "format" to FORMAT,
        "format_version" to formatVersion,
        "kind" to kind,
        "name" to name,
        "version" to version,
        "author" to author,
        "license" to license,
        "source" to source,
        "description" to description,
        "capabilities" to capabilities,
        "apps" to apps,
        "resolution" to listOf(resolution.first, resolution.second),
        "entries" to entries.map { it.toJson() },
        "created_ms" to createdMs,
        "files" to files.toSortedMap(),
        "checksum" to checksum
    )

    /** Returns this manifest with files/checksum computed from [files]. */
    fun sealed(files: Map<String, ByteArray>): PackageManifest {
        val hashes = PackageArchive.fileHashes(files)
        return copy(files = hashes, checksum = PackageArchive.aggregate(hashes))
    }

    companion object {
        const val FORMAT = "musebridge-package"
        const val FORMAT_VERSION = 1
        const val KIND_SHARE = "share"
        const val KIND_MAA = "maa"
        const val KIND_BACKUP = "backup"
        val KNOWN_CAPABILITIES = setOf("layout", "gestures", "screenshot", "text_input", "launch_app", "affirm")

        fun fromJson(o: JObj): PackageManifest {
            require(o.str("format") == FORMAT) { "not a Muse Bridge package (format '${o.str("format")}')" }
            val fv = o.int("format_version", 0)
            require(fv in 1..FORMAT_VERSION) { "unsupported package format version $fv (this app reads ≤ $FORMAT_VERSION)" }
            val kind = o.str("kind")
            require(kind in setOf(KIND_SHARE, KIND_MAA, KIND_BACKUP)) { "unknown package kind '$kind'" }
            val res = o.list("resolution").mapNotNull { (it as? Number)?.toInt() }
            return PackageManifest(
                kind = kind,
                name = o.str("name").ifBlank { "Unnamed package" }.take(120),
                version = o.str("version", "0.0.0").take(40),
                author = o.str("author").take(120),
                license = o.str("license").take(60),
                source = o.strOrNull("source")?.take(500),
                description = o.str("description").take(2000),
                capabilities = o.strList("capabilities"),
                apps = o.strList("apps").filter { Action.PACKAGE_RE.matches(it) },
                resolution = if (res.size == 2 && res[0] > 0 && res[1] > 0) res[0] to res[1] else 1280 to 720,
                entries = o.objList("entries").map { PackageEntry(it.str("name", it.str("entry")), it.str("entry")) }.filter { it.entry.isNotEmpty() },
                files = (o.obj("files") ?: emptyMap()).mapNotNull { (k, v) -> (v as? String)?.let { k to it.lowercase() } }.toMap(),
                checksum = o.strOrNull("checksum")?.lowercase(),
                createdMs = o.long("created_ms", 0),
                formatVersion = fv
            )
        }
    }
}

enum class ChecksumStatus(val label: String) {
    VERIFIED("checksum verified"),
    UNVERIFIED("no checksum declared (unverified)"),
    MISMATCH("CHECKSUM MISMATCH"),
}

data class VerifyResult(
    val status: ChecksumStatus,
    val problems: List<String>,
    /** Files present in the zip but not declared in the manifest (ignored). */
    val undeclared: List<String>,
    /** Code-like files (never executed, ignored). */
    val codeFiles: List<String>
) {
    val ok: Boolean get() = status != ChecksumStatus.MISMATCH
}

object PackageVerifier {
    /**
     * Verifies declared file hashes and the aggregate checksum. A package with no `files`
     * map and no checksum is UNVERIFIED (allowed, flagged in the preview); any mismatch or missing
     * declared file is MISMATCH (refused).
     */
    fun verify(m: PackageManifest?, files: Map<String, ByteArray>): VerifyResult {
        val codeFiles = files.keys.filter { PackageArchive.isCodeFile(it) }.sorted()
        if (m == null || (m.files.isEmpty() && m.checksum == null)) {
            return VerifyResult(ChecksumStatus.UNVERIFIED, emptyList(), emptyList(), codeFiles)
        }
        val problems = mutableListOf<String>()
        for ((path, want) in m.files) {
            val data = files[path]
            if (data == null) problems.add("missing file: $path")
            else if (PackageArchive.sha256(data) != want) problems.add("hash mismatch: $path")
        }
        if (m.checksum != null && PackageArchive.aggregate(m.files) != m.checksum) problems.add("manifest checksum does not match its file list")
        val undeclared = files.keys.filter { it != PackageArchive.MANIFEST && it !in m.files }.sorted()
        return VerifyResult(if (problems.isEmpty()) ChecksumStatus.VERIFIED else ChecksumStatus.MISMATCH, problems, undeclared, codeFiles)
    }
}

/** Guards against tokens or credentials ending up in share packages. */
object PackageSafety {
    private val SENSITIVE = Regex("(?i)^(token|proof|password|passwd|secret|api[_-]?key|auth|cookie|session|credential)s?$")

    /** JSON keys anywhere in [value] that look like credentials. */
    fun sensitiveKeys(value: Any?, path: String = ""): List<String> = when (value) {
        is Map<*, *> -> value.entries.flatMap { (k, v) ->
            val key = k.toString()
            val here = if (path.isEmpty()) key else "$path.$key"
            (if (SENSITIVE.matches(key) && v != null && v != "") listOf(here) else emptyList()) + sensitiveKeys(v, here)
        }
        is List<*> -> value.flatMapIndexed { i, v -> sensitiveKeys(v, "$path[$i]") }
        else -> emptyList()
    }
}

object PackageUrls {
    /**
     * Turns a repository URL into a downloadable zip URL:
     *  https://github.com/OWNER/REPO            → https://github.com/OWNER/REPO/archive/HEAD.zip
     *  https://github.com/OWNER/REPO/tree/REF   → …/archive/REF.zip
     * Direct .zip / .musebridge / release-asset URLs are returned unchanged.
     * Only http(s) is accepted; plain http is allowed but flagged as unencrypted in the preview.
     */
    fun resolve(url: String): String {
        val u = url.trim()
        require(u.startsWith("https://") || u.startsWith("http://")) { "only http(s) URLs are supported" }
        val gh = Regex("^https://github\\.com/([A-Za-z0-9_.-]+)/([A-Za-z0-9_.-]+?)(?:\\.git)?/?(?:tree/([^?#]+))?$").find(u)
        if (gh != null) {
            val (owner, repo, ref) = gh.destructured
            return "https://github.com/$owner/$repo/archive/${ref.ifEmpty { "HEAD" }.trimEnd('/')}.zip"
        }
        return u
    }

    fun isInsecure(url: String) = url.trim().startsWith("http://")

    /** Host for display, without any "user:password@" part a URL may carry. */
    fun host(url: String): String = url.substringAfter("://").substringBefore('/').substringBefore('?').substringBefore('#').substringAfterLast('@')
}
