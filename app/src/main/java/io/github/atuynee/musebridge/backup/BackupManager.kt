package io.github.atuynee.musebridge.backup

import android.content.Context
import io.github.atuynee.musebridge.bridge.BridgeHub
import io.github.atuynee.musebridge.bridge.BridgeSettings
import io.github.atuynee.musebridge.engine.ChecksumStatus
import io.github.atuynee.musebridge.engine.GraphHistory
import io.github.atuynee.musebridge.engine.I18n
import io.github.atuynee.musebridge.engine.Lang
import io.github.atuynee.musebridge.engine.Json
import io.github.atuynee.musebridge.engine.PackageArchive
import io.github.atuynee.musebridge.engine.PackageManifest
import io.github.atuynee.musebridge.engine.PackageVerifier
import io.github.atuynee.musebridge.engine.SecretBox
import io.github.atuynee.musebridge.engine.TokenState
import io.github.atuynee.musebridge.engine.asObj
import io.github.atuynee.musebridge.pkg.InstalledPackage
import io.github.atuynee.musebridge.pkg.PackageRegistry
import io.github.atuynee.musebridge.storyboard.StoryboardStore
import java.io.File

/**
 * Full-app backup as one versioned zip:
 *   musebridge.json                 manifest (kind "backup", per-file SHA-256 + checksum)
 *   settings.json                   host, port, label, pause, allowlist, ADB notes — NO token
 *   token.enc.json                  only if the user opted in: token encrypted with a passphrase
 *   storyboards/<id>/graph.json     graph + full version history (keyframe, teach and installed modes)
 *   storyboards/<id>/<files>        crops/templates and frames
 *   packages/installed.json         installed package metadata
 * Restore validates format, version and every checksum in memory before touching anything, then
 * swaps a staging directory in.
 */
object BackupManager {
    private val SAFE_FILE = Regex("^storyboards/[A-Za-z0-9_.-]+/[A-Za-z0-9_.-]+$")

    fun export(ctx: Context, includeToken: Boolean, passphrase: String?): ByteArray {
        val settings = BridgeSettings(ctx)
        val store = StoryboardStore(ctx)
        val files = LinkedHashMap<String, ByteArray>()
        files["settings.json"] = Json.stringify(settings.exportJson()).toByteArray()
        if (includeToken) {
            require(!passphrase.isNullOrEmpty()) { "a passphrase is required to include the token" }
            // Decrypted from Keystore only here, and immediately re-sealed with the passphrase.
            val token = settings.token
            require(token.isNotEmpty()) {
                if (settings.tokenState() == TokenState.NOT_SET) "no token is set"
                else "the stored token can't be read (${settings.tokenState().label}); re-enter it on the dashboard first"
            }
            files["token.enc.json"] = Json.stringify(SecretBox.encrypt(passphrase, token)).toByteArray()
        }
        var boards = 0
        store.rootDir.listFiles()?.filter { it.isDirectory }?.forEach { d ->
            if (!File(d, "graph.json").isFile) return@forEach
            boards++
            d.listFiles()?.filter { it.isFile && !it.name.endsWith(".tmp") }?.forEach { f ->
                files["storyboards/${d.name}/${f.name}"] = f.readBytes()
            }
        }
        PackageRegistry(ctx).rawJson()?.let { files["packages/installed.json"] = it.toByteArray() }
        val manifest = PackageManifest(
            kind = PackageManifest.KIND_BACKUP,
            name = "Muse Bridge backup",
            version = appVersion(ctx),
            description = "$boards storyboard(s); token ${if (includeToken) "included (encrypted)" else "not included"}",
            createdMs = System.currentTimeMillis()
        ).sealed(files)
        files[PackageArchive.MANIFEST] = Json.stringify(manifest.toJson()).toByteArray()
        return PackageArchive.write(files)
    }

    class BoardInfo(val id: String, val name: String, val steps: Int, val versions: Int, val source: String, val updatedMs: Long)

    class Parsed(
        val files: Map<String, ByteArray>,
        val manifest: PackageManifest,
        val boards: List<BoardInfo>,
        val settings: Map<String, Any?>,
        val hasToken: Boolean,
        val packages: List<InstalledPackage>
    )

    /** Full validation, no side effects. Throws IllegalArgumentException with the reason. */
    fun parse(bytes: ByteArray): Parsed {
        val files = PackageArchive.read(bytes)
        val mb = files[PackageArchive.MANIFEST] ?: throw IllegalArgumentException("not a Muse Bridge backup (no musebridge.json)")
        val m = PackageManifest.fromJson(Json.parseObject(String(mb, Charsets.UTF_8)))
        require(m.kind == PackageManifest.KIND_BACKUP) { "this is a ${m.kind} package, not a backup — use Share / Import or Packages" }
        val v = PackageVerifier.verify(m, files)
        require(v.status == ChecksumStatus.VERIFIED) { "backup failed validation: ${(v.problems.ifEmpty { listOf(v.status.label) }).take(3).joinToString("; ")}" }
        val unknown = files.keys.filter { it != PackageArchive.MANIFEST && it != "settings.json" && it != "token.enc.json" &&
            it != "packages/installed.json" && !SAFE_FILE.matches(it) }
        require(unknown.isEmpty()) { "unexpected files in backup: ${unknown.take(3).joinToString()}" }
        val settings = files["settings.json"]?.let { asObj(Json.parse(String(it, Charsets.UTF_8))) } ?: emptyMap()
        require(!settings.containsKey("token")) { "backup settings unexpectedly contain a plain token; refusing" }
        val boards = files.keys.filter { it.endsWith("/graph.json") && it.startsWith("storyboards/") }.map { path ->
            val h = try {
                GraphHistory.fromJson(Json.parseObject(String(files.getValue(path), Charsets.UTF_8)))
            } catch (e: Exception) {
                throw IllegalArgumentException("damaged storyboard $path: ${e.message}")
            }
            val dirId = path.removePrefix("storyboards/").substringBefore('/')
            BoardInfo(dirId, h.graph.name, h.graph.steps.size, h.versions.size, h.graph.source, h.graph.updatedAtMs)
        }
        val packages = files["packages/installed.json"]?.let { PackageRegistry.parse(String(it, Charsets.UTF_8)) } ?: emptyList()
        return Parsed(files, m, boards, settings, files.containsKey("token.enc.json"), packages)
    }

    /** Checks a passphrase against the encrypted token without changing anything. */
    fun decryptToken(p: Parsed, passphrase: String): String {
        val box = files(p, "token.enc.json") ?: throw IllegalArgumentException("backup has no token")
        return SecretBox.decrypt(passphrase, Json.parseObject(String(box, Charsets.UTF_8)))
    }

    private fun files(p: Parsed, name: String) = p.files[name]

    /**
     * Restores. Replace: storyboards/settings/packages become exactly the backup's. Merge: local
     * data stays; backup storyboards are added, and on an id clash the newer one wins; allowlist is
     * unioned. The token is restored only when a correct passphrase is given (checked first).
     */
    fun restore(ctx: Context, p: Parsed, replace: Boolean, passphrase: String?): String {
        val token = if (p.hasToken && !passphrase.isNullOrEmpty()) decryptToken(p, passphrase) else null
        // Nothing may write storyboards while their folder is swapped.
        io.github.atuynee.musebridge.run.AutoRunner.stopCurrent("backup restore")
        io.github.atuynee.musebridge.a11y.MuseAccessibilityService.instance?.teach?.let { t ->
            android.os.Handler(android.os.Looper.getMainLooper()).post { t.stop() }
        }
        val (added, kept) = synchronized(StoryboardStore.LOCK) { swapStoryboards(ctx, p, replace) }
        BridgeSettings(ctx).importJson(p.settings, merge = !replace)
        // Re-sealed with the Keystore key; if that is impossible the token is skipped, never stored plain.
        val tokenSaved = token != null && BridgeSettings(ctx).saveToken(token)
        val reg = PackageRegistry(ctx)
        if (replace) reg.save(p.packages) else reg.save((reg.list().associateBy { it.id } + p.packages.associateBy { it.id }).values.toList())
        // Same keys twice: English for the log, the UI language for the status line returned.
        fun summary(lang: Lang): String = I18n.t(lang, if (replace) "bk.r_replaced" else "bk.r_merged", added) +
            (if (kept > 0) I18n.t(lang, "bk.r_kept", kept) else "") +
            I18n.t(lang, if (replace) "bk.r_settings_replaced" else "bk.r_settings_merged") +
            (when {
                tokenSaved -> I18n.t(lang, "bk.r_token_restored")
                token != null -> I18n.t(lang, "bk.r_token_failed")
                p.hasToken -> I18n.t(lang, "bk.r_token_skipped")
                else -> ""
            })
        BridgeHub.log("backup restore: ${summary(Lang.EN)}")
        return summary(I18n.lang)
    }

    /** Preview warnings for the settings part (e.g. Replace would enable "allow all apps"). */
    fun warnings(ctx: Context, p: Parsed): List<String> =
        io.github.atuynee.musebridge.engine.RestorePolicy.warnings(BridgeSettings(ctx).exportJson(), p.settings)

    private fun swapStoryboards(ctx: Context, p: Parsed, replace: Boolean): Pair<Int, Int> {
        val store = StoryboardStore(ctx)
        val root = store.rootDir
        val staging = File(root.parentFile, "storyboards_restore").apply { deleteRecursively(); mkdirs() }
        var added = 0
        var kept = 0
        try {
            if (!replace) root.copyRecursively(staging, overwrite = true)
            for (b in p.boards) {
                val target = File(staging, b.id)
                if (!replace && target.isDirectory) {
                    val local = store.load(b.id)?.graph?.updatedAtMs ?: 0L
                    if (local >= b.updatedMs) { kept++; continue }
                    target.deleteRecursively()
                }
                target.mkdirs()
                p.files.filterKeys { it.startsWith("storyboards/${b.id}/") }.forEach { (path, bytes) ->
                    File(target, path.substringAfterLast('/')).writeBytes(bytes)
                }
                added++
            }
            val old = File(root.parentFile, "storyboards_old").apply { deleteRecursively() }
            if (!root.renameTo(old)) throw IllegalStateException("could not move current data aside")
            if (!staging.renameTo(root)) {
                old.renameTo(root)
                throw IllegalStateException("could not activate restored data; nothing changed")
            }
            old.deleteRecursively()
        } finally {
            staging.deleteRecursively()
        }
        return added to kept
    }

    private fun appVersion(ctx: Context): String = try {
        ctx.packageManager.getPackageInfo(ctx.packageName, 0).versionName ?: "?"
    } catch (e: Exception) {
        "?"
    }
}
