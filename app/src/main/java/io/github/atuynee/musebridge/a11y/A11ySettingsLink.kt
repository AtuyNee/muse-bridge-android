package io.github.atuynee.musebridge.a11y

import android.content.ActivityNotFoundException
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.provider.Settings

/**
 * One tap from Muse Bridge to the place where the user switches the service back on. An app
 * cannot enable its own accessibility service without a system privilege (WRITE_SECURE_SETTINGS),
 * so this only opens the most specific settings page Android lets us open:
 *  1. the service's own detail page (Android 11+ `ACCESSIBILITY_DETAILS_SETTINGS`), which many
 *     builds restrict to privileged callers — then it throws and we fall back;
 *  2. the accessibility list with our entry highlighted (AOSP fragment-args extras; ignored where
 *     unsupported, e.g. some MIUI builds), which always exists.
 */
object A11ySettingsLink {
    private const val ACTION_DETAILS = "android.settings.ACCESSIBILITY_DETAILS_SETTINGS"
    private const val EXTRA_FRAGMENT_ARG_KEY = ":settings:fragment_args_key"
    private const val EXTRA_SHOW_FRAGMENT_ARGS = ":settings:show_fragment_args"

    /** Returns which page opened: "details", "list" or "none" (also recorded in the diagnosis). */
    fun open(ctx: Context): String {
        val me = ComponentName(ctx, MuseAccessibilityService::class.java).flattenToString()
        val newTask = if (ctx is android.app.Activity) 0 else Intent.FLAG_ACTIVITY_NEW_TASK
        val opened = when {
            Build.VERSION.SDK_INT >= 30 && start(ctx, Intent(ACTION_DETAILS).putExtra(Intent.EXTRA_COMPONENT_NAME, me).addFlags(newTask)) -> "details"
            start(ctx, Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS).addFlags(newTask)
                .putExtra(EXTRA_FRAGMENT_ARG_KEY, me)
                .putExtra(EXTRA_SHOW_FRAGMENT_ARGS, Bundle().apply { putString(EXTRA_FRAGMENT_ARG_KEY, me) })) -> "list"
            else -> "none"
        }
        A11yDiag.record(io.github.atuynee.musebridge.engine.DiagKind.ACTION, "open_a11y_settings page=$opened")
        return opened
    }

    // No resolveActivity() pre-check: package visibility (Android 11+) can hide the Settings app
    // from it although startActivity works. A missing or protected page throws, then we fall back.
    private fun start(ctx: Context, i: Intent): Boolean = try {
        ctx.startActivity(i)
        true
    } catch (e: SecurityException) {
        false // detail page reserved for privileged callers on this build
    } catch (e: ActivityNotFoundException) {
        false
    }
}
