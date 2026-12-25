package io.github.atuynee.musebridge.engine

/**
 * Slim task home (pure): one readiness state, at most one blocker, and exactly one primary next
 * action. Setup only shows up when it actually blocks that action.
 */
data class HomeInputs(
    val a11yOn: Boolean,
    /** Enabled in Android settings but not connected (process killed / MIUI). */
    val a11yListed: Boolean,
    val killSwitch: Boolean,
    val paused: Boolean,
    val hasAllowed: Boolean,
    val sessionActive: Boolean,
    val rec: RecState,
    val tasks: Int,
    val recordings: Int,
    val waitingOptions: Int,
    val unread: Int,
    val museConfigured: Boolean,
    val museConnected: Boolean,
    /** Enabled and disconnected only moments ago: system is rebinding, not yet a blocker. */
    val a11yRestarting: Boolean = false
)

enum class HomeBlocker(val key: String, val fixKey: String) {
    NONE("", ""),
    A11Y_OFF("home.block_a11y", "home.fix_a11y"),
    A11Y_STUCK("home.block_a11y_stuck", "home.fix_a11y"),
    KILL_SWITCH("home.block_kill", "home.fix_kill"),
    NO_APPS("home.block_apps", "home.fix_apps")
}

enum class HomePrimary(val key: String) {
    FIX_BLOCKER("home.primary_fix"),
    RESUME_AUTOMATION("home.primary_resume"),
    ANSWER("home.primary_answer"),
    STOP_RECORDING("home.primary_stop_rec"),
    RESUME_RECORDING("home.primary_resume_rec"),
    CONTINUE("home.primary_continue"),
    REVIEW_RECORDING("home.primary_review"),
    RECORD_FIRST("home.primary_record_first"),
    RECORD_NEW("home.primary_record")
}

enum class Readiness(val key: String) {
    READY("home.ready"), BUSY("home.busy"), ATTENTION("home.attention"), BLOCKED("home.blocked")
}

object HomeLogic {
    /**
     * "Restarting" only while the service is still enabled in Android settings: a recent
     * disconnect after the user (or the emergency stop) turned it off is simply "off".
     */
    fun restarting(i: HomeInputs): Boolean = !i.a11yOn && i.a11yRestarting && i.a11yListed

    /** The single setup problem that blocks the primary action, most fundamental first. */
    fun blocker(i: HomeInputs): HomeBlocker = when {
        restarting(i) -> blockerAfterA11y(i)
        !i.a11yOn && i.a11yListed -> HomeBlocker.A11Y_STUCK
        !i.a11yOn -> HomeBlocker.A11Y_OFF
        else -> blockerAfterA11y(i)
    }

    private fun blockerAfterA11y(i: HomeInputs): HomeBlocker = when {
        i.killSwitch -> HomeBlocker.KILL_SWITCH
        !i.hasAllowed -> HomeBlocker.NO_APPS
        else -> HomeBlocker.NONE
    }

    fun primary(i: HomeInputs): HomePrimary = when {
        blocker(i) != HomeBlocker.NONE -> HomePrimary.FIX_BLOCKER
        i.paused -> HomePrimary.RESUME_AUTOMATION
        i.waitingOptions > 0 -> HomePrimary.ANSWER
        i.rec == RecState.RECORDING -> HomePrimary.STOP_RECORDING
        i.rec == RecState.PAUSED -> HomePrimary.RESUME_RECORDING
        i.sessionActive -> HomePrimary.CONTINUE
        i.recordings > 0 && i.tasks == 0 -> HomePrimary.REVIEW_RECORDING
        i.tasks == 0 -> HomePrimary.RECORD_FIRST
        else -> HomePrimary.RECORD_NEW
    }

    fun readiness(i: HomeInputs): Readiness = when {
        blocker(i) != HomeBlocker.NONE -> Readiness.BLOCKED
        restarting(i) -> Readiness.ATTENTION
        i.paused || i.waitingOptions > 0 -> Readiness.ATTENTION
        i.rec != RecState.OFF || i.sessionActive -> Readiness.BUSY
        else -> Readiness.READY
    }

    /** The Muse strip is shown only once a connection was set up. */
    fun showMuseStrip(i: HomeInputs): Boolean = i.museConfigured
}
