package io.github.atuynee.musebridge.bridge

import android.content.Context
import android.content.SharedPreferences
import io.github.atuynee.musebridge.engine.I18n
import io.github.atuynee.musebridge.engine.Lang
import io.github.atuynee.musebridge.engine.TokenMigration
import io.github.atuynee.musebridge.engine.TokenState

/**
 * Locally stored settings (app-private SharedPreferences, excluded from backup and device
 * transfer). Nothing here has a real default: host/token are empty until the user types them.
 * The pairing token is the only secret and is stored encrypted with an Android Keystore key.
 */
class BridgeSettings(ctx: Context) {
    private val p: SharedPreferences = ctx.applicationContext.getSharedPreferences("muse_bridge", Context.MODE_PRIVATE)

    var host: String
        get() = p.getString("host", "") ?: ""
        set(v) = p.edit().putString("host", v.trim()).apply()

    var port: Int
        get() = p.getInt("port", DEFAULT_PORT)
        set(v) = p.edit().putInt("port", v).apply()

    /**
     * Pairing token, decrypted. Stored only as an Android Keystore AES-GCM envelope under
     * "token_enc"; a plain "token" left by older versions is migrated on first read. Empty when
     * unset or unreadable — see [tokenState]. Write with [saveToken].
     */
    val token: String get() = readToken().token

    fun tokenState(): TokenState = readToken().state

    /**
     * Encrypts and stores [v] (empty clears it). Returns false, leaving storage untouched, when
     * Keystore cannot encrypt — the token is never written in plain text.
     */
    fun saveToken(v: String): Boolean = synchronized(LOCK) {
        if (v.isEmpty()) {
            p.edit().remove(K_TOKEN_ENC).remove(K_TOKEN_LEGACY).commit()
            cache = null
            return true
        }
        val env = TokenMigration.sealForSave(v, TokenKey.getOrCreate())
        if (env == null) {
            note(TokenState.KEYSTORE_UNAVAILABLE, "pairing token NOT saved: Android Keystore unavailable (never stored in plain text)")
            return false
        }
        if (!p.edit().putString(K_TOKEN_ENC, env).remove(K_TOKEN_LEGACY).commit()) return false
        cache = env to v
        true
    }

    private fun readToken(): TokenMigration.Resolution = synchronized(LOCK) {
        val sealed = p.getString(K_TOKEN_ENC, null)
        val legacy = p.getString(K_TOKEN_LEGACY, null)
        cache?.let { (env, tok) ->
            if (legacy.isNullOrEmpty() && env == sealed) return TokenMigration.Resolution(tok, TokenState.OK)
        }
        val needsKey = !sealed.isNullOrEmpty() || !legacy.isNullOrEmpty()
        val r = TokenMigration.resolve(sealed, legacy, if (needsKey) TokenKey.getOrCreate() else null)
        if (r.write != null || r.removeLegacy) {
            val e = p.edit()
            r.write?.let { e.putString(K_TOKEN_ENC, it) }
            // One synchronous commit: the plain copy is removed only together with the verified envelope.
            if (r.removeLegacy) e.remove(K_TOKEN_LEGACY)
            e.commit()
        }
        val finalEnv = r.write ?: sealed
        cache = if (r.state == TokenState.OK && finalEnv != null) finalEnv to r.token else null
        note(r.state, when {
            r.migrated -> "pairing token migrated to Android Keystore encryption" + (r.reason?.let { " ($it)" } ?: "")
            r.state == TokenState.NEEDS_REENTRY -> "pairing token needs re-entry: ${r.reason}"
            r.state == TokenState.KEYSTORE_UNAVAILABLE -> "pairing token unavailable: ${r.reason}"
            else -> null
        })
        r
    }

    /** Free label the user picks so the daemon can tell phones apart (no hardware identifiers). */
    var deviceLabel: String
        get() = p.getString("device_label", "phone") ?: "phone"
        set(v) = p.edit().putString("device_label", v.trim().ifEmpty { "phone" }).apply()

    /**
     * UI language (dashboard toggle). Default English. A device preference, deliberately not part
     * of backups. Setting it also switches [I18n.lang] for this process.
     */
    var language: Lang
        get() = Lang.fromCode(p.getString("ui_language", Lang.EN.code))
        set(v) {
            p.edit().putString("ui_language", v.code).apply()
            I18n.lang = v
        }

    /** Loads the persisted language into [I18n.lang] (activities, the services and overlays call this). */
    fun applyLanguage(): Lang = language.also { I18n.lang = it }

    /** Global pause: no automated action runs and no layout is sent while true. */
    var paused: Boolean
        get() = p.getBoolean("paused", false)
        set(v) = p.edit().putBoolean("paused", v).apply()

    /** User intent: keep the bridge service running (restored after app restart). */
    var bridgeEnabled: Boolean
        get() = p.getBoolean("bridge_enabled", false)
        set(v) = p.edit().putBoolean("bridge_enabled", v).apply()

    /** Not recommended; when false only allowlisted packages are read/automated. */
    var allowAll: Boolean
        get() = p.getBoolean("allow_all", false)
        set(v) = p.edit().putBoolean("allow_all", v).apply()

    /**
     * User opt-in for the daemon `screenshot` command. Defaults OFF, is turned off again by the
     * emergency stop, and is deliberately not part of backups (a restore never enables it).
     */
    var daemonScreenshots: Boolean
        get() = p.getBoolean("daemon_screenshots", false)
        set(v) = p.edit().putBoolean("daemon_screenshots", v).apply()

    /**
     * Timeline recording: also keep rate-limited, deduplicated screen frames (app-private,
     * never with a password field on screen). Default OFF; not part of backups.
     */
    var recordFrames: Boolean
        get() = p.getBoolean("record_frames", false)
        set(v) = p.edit().putBoolean("record_frames", v).apply()

    /** Separate opt-in: frames may be included when a recording batch is sent to Muse. Default OFF. */
    var sendFrames: Boolean
        get() = p.getBoolean("send_frames", false)
        set(v) = p.edit().putBoolean("send_frames", v).apply()

    /** Set by the emergency stop; cleared only when the user resumes automation on the phone. */
    var killSwitch: Boolean
        get() = p.getBoolean("kill_switch", false)
        set(v) = p.edit().putBoolean("kill_switch", v).apply()

    var allowlist: Set<String>
        get() = p.getStringSet("allowlist", emptySet())?.toSet() ?: emptySet()
        set(v) = p.edit().putStringSet("allowlist", v.toSet()).apply()

    // ADB fallback notes (manual, informational only).
    var adbAddress: String
        get() = p.getString("adb_address", "") ?: ""
        set(v) = p.edit().putString("adb_address", v.trim()).apply()

    var adbStatus: Int
        get() = p.getInt("adb_status", 0)
        set(v) = p.edit().putInt("adb_status", v).apply()

    var adbNotes: String
        get() = p.getString("adb_notes", "") ?: ""
        set(v) = p.edit().putString("adb_notes", v).apply()

    /** Settings for backups. The pairing token (plain or encrypted) is deliberately NOT included. */
    fun exportJson(): Map<String, Any?> = linkedMapOf(
        "host" to host, "port" to port, "device_label" to deviceLabel, "paused" to paused,
        "allow_all" to allowAll, "allowlist" to allowlist.sorted(),
        "adb_address" to adbAddress, "adb_status" to adbStatus, "adb_notes" to adbNotes
    )

    /** Applies backup settings; [merge] keeps local values and only unions the allowlist / fills blanks. */
    fun importJson(o: Map<String, Any?>, merge: Boolean) {
        // Rules live in RestorePolicy (unit tested): never unpauses, drops invalid app ids.
        val r = io.github.atuynee.musebridge.engine.RestorePolicy.settings(exportJson(), o, replace = !merge)
        host = r["host"] as? String ?: ""
        (r["port"] as? Number)?.toInt()?.takeIf { it in 1..65535 }?.let { port = it }
        deviceLabel = r["device_label"] as? String ?: "phone"
        paused = r["paused"] as? Boolean ?: paused
        allowAll = r["allow_all"] as? Boolean ?: false
        allowlist = (r["allowlist"] as? List<*>)?.mapNotNull { it as? String }?.toSet() ?: emptySet()
        adbAddress = r["adb_address"] as? String ?: ""
        adbStatus = (r["adb_status"] as? Number)?.toInt() ?: 0
        adbNotes = r["adb_notes"] as? String ?: ""
    }

    val isConfigured: Boolean get() = host.isNotBlank() && token.isNotBlank() && port in 1..65535

    fun isPackageAllowed(pkg: String?, ownPackage: String): Boolean {
        if (pkg.isNullOrEmpty() || pkg == ownPackage) return false
        return allowAll || pkg in allowlist
    }

    /** Logs a token status change once (not on every dashboard refresh). */
    private fun note(state: TokenState, msg: String?) {
        val key = "$state|$msg"
        if (key == lastNote) return
        lastNote = key
        if (msg != null) BridgeHub.log(msg)
    }

    companion object {
        private const val K_TOKEN_ENC = "token_enc"
        private const val K_TOKEN_LEGACY = "token" // plain text, pre-Keystore versions; migrated away
        private val LOCK = Any()
        /** Last verified envelope → decrypted token, so dashboard refreshes don't hit Keystore each time. */
        @Volatile private var cache: Pair<String, String>? = null
        @Volatile private var lastNote: String? = null

        const val DEFAULT_PORT = 8765
        /** ADB fallback states (index = stored adbStatus), in the current UI language. */
        val ADB_STATES: List<String> get() = (0..3).map { io.github.atuynee.musebridge.engine.tr("adb.state$it") }
    }
}
