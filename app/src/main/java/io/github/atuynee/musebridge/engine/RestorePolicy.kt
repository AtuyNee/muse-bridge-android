package io.github.atuynee.musebridge.engine

/**
 * Pure rules for restoring settings from a backup (kept out of Android code so they are unit
 * tested). Safety rules that hold in both modes:
 *  - a restore never turns the global pause OFF (paused stays on if it is on locally);
 *  - allowlist entries that are not valid app ids are dropped;
 *  - the pairing token is never part of these settings.
 */
object RestorePolicy {
    val KEYS = listOf("host", "port", "device_label", "paused", "allow_all", "allowlist", "adb_address", "adb_status", "adb_notes")

    private fun list(o: JObj): List<String> =
        (o["allowlist"] as? List<*>)?.mapNotNull { it as? String }?.filter { Action.PACKAGE_RE.matches(it) } ?: emptyList()

    fun settings(local: JObj, backup: JObj, replace: Boolean): Map<String, Any?> {
        val localPaused = local["paused"] as? Boolean ?: false
        if (!replace) {
            val out = LinkedHashMap(local.filterKeys { it in KEYS })
            out["allowlist"] = (list(local) + list(backup)).distinct().sorted()
            if ((local["host"] as? String).isNullOrBlank()) (backup["host"] as? String)?.let { out["host"] = it.trim() }
            if ((local["adb_address"] as? String).isNullOrBlank()) (backup["adb_address"] as? String)?.let { out["adb_address"] = it.trim() }
            return out
        }
        return linkedMapOf(
            "host" to ((backup["host"] as? String)?.trim() ?: ""),
            "port" to ((backup["port"] as? Number)?.toInt()?.takeIf { it in 1..65535 } ?: local["port"]),
            "device_label" to ((backup["device_label"] as? String)?.trim()?.ifEmpty { null } ?: "phone"),
            "paused" to (localPaused || (backup["paused"] as? Boolean ?: false)),
            "allow_all" to (backup["allow_all"] as? Boolean ?: false),
            "allowlist" to list(backup).distinct().sorted(),
            "adb_address" to ((backup["adb_address"] as? String)?.trim() ?: ""),
            "adb_status" to ((backup["adb_status"] as? Number)?.toInt()?.coerceIn(0, 3) ?: 0),
            "adb_notes" to (backup["adb_notes"] as? String ?: "")
        )
    }

    /** Preview lines that need the user's attention before they choose Replace. */
    fun warnings(local: JObj, backup: JObj): List<String> = buildList {
        if (backup["allow_all"] == true && local["allow_all"] != true) add("Replace turns ON \"allow all apps\" (the backup had it enabled).")
        val dropped = ((backup["allowlist"] as? List<*>)?.size ?: 0) - list(backup).size
        if (dropped > 0) add("$dropped invalid allowlist entr${if (dropped == 1) "y" else "ies"} will be ignored.")
        if (local["paused"] == true) add("Automation stays paused after restore.")
    }
}
