package io.github.atuynee.musebridge.bridge

import android.content.Context
import android.content.SharedPreferences

/**
 * Locally stored settings (app-private SharedPreferences, excluded from backup and device
 * transfer). Nothing here has a real default: host/token are empty until the user types them.
 */
class BridgeSettings(ctx: Context) {
    private val p: SharedPreferences = ctx.applicationContext.getSharedPreferences("muse_bridge", Context.MODE_PRIVATE)

    var host: String
        get() = p.getString("host", "") ?: ""
        set(v) = p.edit().putString("host", v.trim()).apply()

    var port: Int
        get() = p.getInt("port", DEFAULT_PORT)
        set(v) = p.edit().putInt("port", v).apply()

    var token: String
        get() = p.getString("token", "") ?: ""
        set(v) = p.edit().putString("token", v).apply()

    /** Free label the user picks so the daemon can tell phones apart (no hardware identifiers). */
    var deviceLabel: String
        get() = p.getString("device_label", "phone") ?: "phone"
        set(v) = p.edit().putString("device_label", v.trim().ifEmpty { "phone" }).apply()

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

    /** Settings for backups. The pairing token is deliberately NOT included. */
    fun exportJson(): Map<String, Any?> = linkedMapOf(
        "host" to host, "port" to port, "device_label" to deviceLabel, "paused" to paused,
        "allow_all" to allowAll, "allowlist" to allowlist.sorted(),
        "adb_address" to adbAddress, "adb_status" to adbStatus, "adb_notes" to adbNotes
    )

    /** Applies backup settings; [merge] keeps local values and only unions the allowlist / fills blanks. */
    fun importJson(o: Map<String, Any?>, merge: Boolean) {
        fun s(k: String) = o[k] as? String
        val list = (o["allowlist"] as? List<*>)?.mapNotNull { it as? String }?.toSet() ?: emptySet()
        if (merge) {
            allowlist = allowlist + list
            if (host.isBlank()) s("host")?.let { host = it }
            if (adbAddress.isBlank()) s("adb_address")?.let { adbAddress = it }
            return
        }
        host = s("host") ?: ""
        (o["port"] as? Number)?.toInt()?.takeIf { it in 1..65535 }?.let { port = it }
        deviceLabel = s("device_label") ?: "phone"
        paused = o["paused"] as? Boolean ?: false
        allowAll = o["allow_all"] as? Boolean ?: false
        allowlist = list
        adbAddress = s("adb_address") ?: ""
        adbStatus = (o["adb_status"] as? Number)?.toInt() ?: 0
        adbNotes = s("adb_notes") ?: ""
    }

    val isConfigured: Boolean get() = host.isNotBlank() && token.isNotBlank() && port in 1..65535

    fun isPackageAllowed(pkg: String?, ownPackage: String): Boolean {
        if (pkg.isNullOrEmpty() || pkg == ownPackage) return false
        return allowAll || pkg in allowlist
    }

    companion object {
        const val DEFAULT_PORT = 8765
        val ADB_STATES = listOf("Not set up", "Paired", "Connected", "Daemon running")
    }
}
