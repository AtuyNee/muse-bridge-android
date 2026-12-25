package io.github.atuynee.musebridge.ui

import android.app.Activity
import android.app.Application
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorFilter
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.Typeface
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.StateListDrawable
import android.os.Build
import android.os.Bundle
import android.text.InputType
import android.text.method.PasswordTransformationMethod
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.WindowInsets
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import io.github.atuynee.musebridge.bridge.BridgeSettings
import io.github.atuynee.musebridge.engine.I18n
import io.github.atuynee.musebridge.engine.Lang
import java.util.WeakHashMap

/**
 * Lone Trail design system (dark only for now). Charcoal surfaces, 1dp lines, 2dp corners,
 * bone text, one strong orange accent, muted secondary bands; no glass, gradients, shadows or
 * emboss. Body text is a normal sans; monospace is only for small uppercase micro-labels and
 * machine text (JSON, logs). Every screen is built from these helpers (plus [Trail] for the
 * rail, ticket plates and rings), so the whole app reads as one system.
 *
 * The object keeps its historical name `Flat` so every screen switched look without churn.
 */
object Flat {
    // --- tokens -----------------------------------------------------------------------------
    val BG = Color.parseColor("#14161A")
    val SURFACE = Color.parseColor("#191C21")
    val SURFACE2 = Color.parseColor("#1F2228")
    val DEEP = Color.parseColor("#101215")
    val LINE = Color.parseColor("#2B2F36")
    val LINE2 = Color.parseColor("#3A3F48")
    val BONE = Color.parseColor("#ECE6DA")
    val TEXT = Color.parseColor("#D6D0C4")
    val MUTE = Color.parseColor("#A39D92")
    /** Decoration only (rails, rules, inactive numerals): too low contrast for body text. */
    val DIM = Color.parseColor("#6F7279")
    val ORANGE = Color.parseColor("#FF6A1A")
    val ON_ORANGE = Color.parseColor("#16110D")
    /** Muted secondary bands (per task / per app), never used for text on charcoal. */
    val BANDS = listOf("#A2823F", "#9B4F3E", "#3F817A", "#5F7389").map { Color.parseColor(it) }
    val OK = Color.parseColor("#8DB59A")
    val WARN = Color.parseColor("#E2A85E")
    val RED = Color.parseColor("#E8735F")

    /** Body text colour (historical name). */
    val INK = TEXT
    /** Historical name of [OK]. */
    val OK_GREEN = OK

    enum class Kind { NORMAL, PRIMARY, DANGER, QUIET }

    fun dp(ctx: Context, v: Int): Int =
        TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v.toFloat(), ctx.resources.displayMetrics).toInt()

    fun dpf(ctx: Context, v: Float): Float =
        TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v, ctx.resources.displayMetrics)

    val MONO: Typeface get() = Typeface.MONOSPACE
    val SANS_MEDIUM: Typeface get() = Typeface.create("sans-serif-medium", Typeface.NORMAL)
    val SANS_BOLD: Typeface get() = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)

    /** Flat rectangle: solid fill, 1dp line, 2dp corners. */
    fun box(ctx: Context, fill: Int, stroke: Int, strokeDp: Int = 1, radiusDp: Int = 2): GradientDrawable =
        GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            setColor(fill)
            if (strokeDp > 0) setStroke(dp(ctx, strokeDp), stroke)
            cornerRadius = dpf(ctx, radiusDp.toFloat())
        }

    /** Panel frame (historical name): surface fill with a 1dp line. [inner] is the line colour. */
    fun layeredFrame(ctx: Context, fill: Int = SURFACE, inner: Int = LINE): Drawable = box(ctx, fill, inner)

    /** Faint background grid for app screens (never used in overlays). */
    class GridDrawable(private val step: Float, private val bg: Int, line: Int) : Drawable() {
        private val p = Paint().apply { color = line; strokeWidth = 1f }
        override fun draw(canvas: Canvas) {
            canvas.drawColor(bg)
            val b = bounds
            var x = b.left.toFloat()
            while (x < b.right) { canvas.drawLine(x, b.top.toFloat(), x, b.bottom.toFloat(), p); x += step }
            var y = b.top.toFloat()
            while (y < b.bottom) { canvas.drawLine(b.left.toFloat(), y, b.right.toFloat(), y, p); y += step }
        }
        override fun setAlpha(alpha: Int) {}
        override fun setColorFilter(colorFilter: ColorFilter?) {}
        @Deprecated("Deprecated in Java")
        override fun getOpacity(): Int = PixelFormat.OPAQUE
    }

    fun gridBackground(ctx: Context): Drawable = GridDrawable(dpf(ctx, 32f), BG, Color.argb(26, 236, 230, 218))

    /**
     * Builds a screen: header + scrolling content column (+ the bottom rail when [nav] is
     * 0/1/2). Returns the content column. Handles edge-to-edge insets (status/nav bars, IME).
     */
    fun screen(activity: Activity, title: String, subtitle: String? = null, nav: Int = -1): LinearLayout {
        val ctx = activity
        trackLanguage(activity)
        val root = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            background = gridBackground(ctx)
        }
        val scroll = ScrollView(ctx).apply { isFillViewport = true }
        val column = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(ctx, 18), dp(ctx, 12), dp(ctx, 18), dp(ctx, 24))
        }
        scroll.addView(column, ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        column.addView(banner(ctx, title, subtitle))
        root.addView(scroll, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
        if (nav >= 0) root.addView(Trail.navRail(activity, nav))
        applyInsets(root)
        activity.setContentView(root)
        return column
    }

    /** Language each live screen was built in; a screen resumed after a language change is recreated. */
    private val builtIn = WeakHashMap<Activity, Lang>()
    private var callbacksRegistered = false

    /**
     * Every screen calls [screen] from onCreate, so this is the single place that makes the
     * language setting apply everywhere: it loads the persisted language (first screen after a
     * process start) and, once per process, registers a lifecycle hook that recreates any screen
     * built in another language when it comes back to the foreground. No app restart needed.
     */
    private fun trackLanguage(activity: Activity) {
        val argsLang = I18n.lang
        if (!callbacksRegistered) {
            BridgeSettings(activity).applyLanguage()
            callbacksRegistered = true
            activity.application.registerActivityLifecycleCallbacks(object : Application.ActivityLifecycleCallbacks {
                override fun onActivityResumed(a: Activity) {
                    val built = builtIn[a] ?: return
                    if (built != I18n.lang) a.recreate()
                }
                override fun onActivityDestroyed(a: Activity) { builtIn.remove(a) }
                override fun onActivityCreated(a: Activity, b: Bundle?) {}
                override fun onActivityStarted(a: Activity) {}
                override fun onActivityPaused(a: Activity) {}
                override fun onActivityStopped(a: Activity) {}
                override fun onActivitySaveInstanceState(a: Activity, b: Bundle) {}
            })
        }
        builtIn[activity] = argsLang
    }

    fun applyInsets(v: View) {
        val base = intArrayOf(v.paddingLeft, v.paddingTop, v.paddingRight, v.paddingBottom)
        v.setOnApplyWindowInsetsListener { view, insets ->
            if (Build.VERSION.SDK_INT >= 30) {
                val i = insets.getInsets(WindowInsets.Type.systemBars() or WindowInsets.Type.ime() or WindowInsets.Type.displayCutout())
                view.setPadding(base[0] + i.left, base[1] + i.top, base[2] + i.right, base[3] + i.bottom)
            } else {
                @Suppress("DEPRECATION")
                view.setPadding(
                    base[0] + insets.systemWindowInsetLeft, base[1] + insets.systemWindowInsetTop,
                    base[2] + insets.systemWindowInsetRight, base[3] + insets.systemWindowInsetBottom
                )
            }
            insets
        }
    }

    /** Screen header: micro label, large bone title, muted subtitle and an orange-stub rule. */
    fun banner(ctx: Context, title: String, subtitle: String?): View {
        val wrap = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(0, dp(ctx, 12), 0, dp(ctx, 4))
        }
        wrap.addView(micro(ctx, "MUSE BRIDGE"))
        wrap.addView(TextView(ctx).apply {
            text = title
            setTextColor(BONE)
            textSize = 28f
            typeface = SANS_BOLD
            letterSpacing = -0.02f
            setPadding(0, dp(ctx, 4), 0, 0)
        })
        if (subtitle != null) wrap.addView(TextView(ctx).apply {
            text = subtitle
            setTextColor(MUTE)
            textSize = 13f
            setPadding(0, dp(ctx, 2), 0, 0)
        })
        wrap.addView(Trail.stubRule(ctx), LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(ctx, 1)).apply {
            topMargin = dp(ctx, 12)
        })
        wrap.layoutParams = blockParams(ctx, 0)
        return wrap
    }

    fun blockParams(ctx: Context, topDp: Int = 8): LinearLayout.LayoutParams =
        LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            topMargin = dp(ctx, topDp)
        }

    /** Small uppercase monospace label (the only place monospace is used for UI words). */
    fun micro(ctx: Context, text: String, color: Int = MUTE): TextView = TextView(ctx).apply {
        this.text = text.uppercase()
        setTextColor(color)
        textSize = 11f
        typeface = MONO
        letterSpacing = 0.14f
    }

    /** Adds a panel (surface, 1dp line, micro-label header) to [parent] and returns its body column. */
    fun panel(parent: LinearLayout, title: String, fill: Int = SURFACE): LinearLayout {
        val ctx = parent.context
        val frame = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            background = box(ctx, fill, LINE)
            setPadding(dp(ctx, 14), dp(ctx, 12), dp(ctx, 14), dp(ctx, 14))
        }
        frame.addView(micro(ctx, title, BONE))
        val body = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(0, dp(ctx, 6), 0, 0)
        }
        frame.addView(body)
        parent.addView(frame, blockParams(ctx, 14))
        return body
    }

    fun button(ctx: Context, label: String, kind: Kind = Kind.NORMAL, onClick: (View) -> Unit): Button {
        val (fill, stroke, textColor) = when (kind) {
            Kind.PRIMARY -> Triple(ORANGE, ORANGE, ON_ORANGE)
            Kind.NORMAL -> Triple(Color.TRANSPARENT, LINE2, BONE)
            Kind.DANGER -> Triple(Color.TRANSPARENT, RED, RED)
            Kind.QUIET -> Triple(Color.TRANSPARENT, LINE, MUTE)
        }
        val pressed = if (kind == Kind.PRIMARY) Color.parseColor("#E85C10") else SURFACE2
        return Button(ctx).apply {
            text = label
            isAllCaps = false
            stateListAnimator = null
            elevation = 0f
            setTextColor(textColor)
            textSize = 15f
            typeface = if (kind == Kind.PRIMARY) SANS_BOLD else SANS_MEDIUM
            background = StateListDrawable().apply {
                addState(intArrayOf(android.R.attr.state_pressed), box(ctx, pressed, stroke))
                addState(intArrayOf(-android.R.attr.state_enabled), box(ctx, Color.TRANSPARENT, LINE))
                addState(intArrayOf(), box(ctx, fill, stroke))
            }
            minHeight = dp(ctx, 48)
            minimumHeight = dp(ctx, 48)
            setPadding(dp(ctx, 14), dp(ctx, 8), dp(ctx, 14), dp(ctx, 8))
            setOnClickListener { onClick(it) }
            layoutParams = blockParams(ctx, 8)
        }
    }

    /** Text. [mono] is for machine text (JSON, ids, logs) — never for sentences. */
    fun label(ctx: Context, text: CharSequence, mono: Boolean = false, sizeSp: Float = 15f, color: Int = TEXT, bold: Boolean = false): TextView =
        TextView(ctx).apply {
            this.text = text
            setTextColor(color)
            textSize = if (mono) minOf(sizeSp, 13f) else sizeSp
            typeface = when {
                mono && bold -> Typeface.create(Typeface.MONOSPACE, Typeface.BOLD)
                mono -> Typeface.MONOSPACE
                bold -> SANS_MEDIUM
                else -> Typeface.DEFAULT
            }
            setLineSpacing(0f, 1.15f)
            setTextIsSelectable(mono)
            layoutParams = blockParams(ctx, 4)
        }

    /** Status line with a small ring indicator: ok (sage), problem (brick) or unknown (amber). */
    fun status(ctx: Context, ok: Boolean?, text: String): TextView {
        val color = when (ok) { true -> OK; false -> RED; null -> WARN }
        return label(ctx, text, sizeSp = 14f, color = TEXT).apply {
            val ring = Trail.RingDrawable(color, dpf(ctx, 1.5f), filled = ok == true)
            val s = dp(ctx, 12)
            ring.setBounds(0, 0, s, s)
            setCompoundDrawables(ring, null, null, null)
            compoundDrawablePadding = dp(ctx, 10)
            gravity = Gravity.CENTER_VERTICAL
        }
    }

    fun field(ctx: Context, hint: String, value: String = "", password: Boolean = false, numeric: Boolean = false, multiLine: Boolean = false): EditText =
        EditText(ctx).apply {
            this.hint = hint
            setText(value)
            setTextColor(BONE)
            setHintTextColor(MUTE)
            textSize = 15f
            background = box(ctx, SURFACE2, LINE2)
            setPadding(dp(ctx, 12), dp(ctx, 10), dp(ctx, 12), dp(ctx, 10))
            inputType = when {
                password -> InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
                numeric -> InputType.TYPE_CLASS_NUMBER
                multiLine -> InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE
                else -> InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
            }
            if (!multiLine) isSingleLine = true
            // setSingleLine() installs SingleLineTransformationMethod, replacing the password mask that
            // inputType set (shows plain text on some ROMs, e.g. MIUI). Apply the mask explicitly, last.
            if (password) transformationMethod = PasswordTransformationMethod.getInstance()
            layoutParams = blockParams(ctx, 6)
        }

    fun caption(ctx: Context, text: String): TextView = label(ctx, text, sizeSp = 13f, color = MUTE)

    /** Horizontal row whose children share the width equally. */
    fun row(ctx: Context, vararg views: View): LinearLayout = LinearLayout(ctx).apply {
        orientation = LinearLayout.HORIZONTAL
        layoutParams = blockParams(ctx, 2)
        views.forEachIndexed { i, v ->
            addView(v, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                if (i > 0) leftMargin = dp(ctx, 8)
                topMargin = dp(ctx, 8)
            })
        }
    }

    /**
     * Single-choice group (segmented, PKL seg-toggle style) wrapped in rows of [perRow]. The
     * selected cell gets the orange line. Returns the container; [onSelect] receives the index.
     */
    fun choice(ctx: Context, options: List<String>, selected: Int, perRow: Int = 3, onSelect: (Int) -> Unit): LinearLayout {
        val container = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = blockParams(ctx, 2)
        }
        val buttons = mutableListOf<Button>()
        var current = selected
        fun paint() {
            buttons.forEachIndexed { i, b ->
                val on = i == current
                b.background = box(ctx, if (on) SURFACE2 else Color.TRANSPARENT, if (on) ORANGE else LINE2)
                b.setTextColor(if (on) BONE else MUTE)
            }
        }
        options.chunked(perRow).forEachIndexed { r, chunk ->
            val views = chunk.mapIndexed { c, opt ->
                val index = r * perRow + c
                Button(ctx).apply {
                    text = opt
                    isAllCaps = false
                    stateListAnimator = null
                    textSize = 13f
                    typeface = SANS_MEDIUM
                    minHeight = dp(ctx, 44)
                    minimumHeight = dp(ctx, 44)
                    setOnClickListener {
                        current = index
                        paint()
                        onSelect(index)
                    }
                }.also { buttons.add(it) }
            }
            val row = row(ctx, *views.toTypedArray())
            // keep columns aligned when the last row is short
            repeat(perRow - chunk.size) {
                row.addView(View(ctx), LinearLayout.LayoutParams(0, 1, 1f).apply { leftMargin = dp(ctx, 8) })
            }
            container.addView(row)
        }
        paint()
        return container
    }

    fun divider(ctx: Context): View = View(ctx).apply {
        setBackgroundColor(LINE)
        layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(ctx, 1)).apply {
            topMargin = dp(ctx, 10); bottomMargin = dp(ctx, 6)
        }
    }

    fun toast(ctx: Context, text: String) = Toast.makeText(ctx, text, Toast.LENGTH_LONG).show()
}
