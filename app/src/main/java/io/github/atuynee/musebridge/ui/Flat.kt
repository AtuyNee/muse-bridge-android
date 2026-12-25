package io.github.atuynee.musebridge.ui

import android.app.Activity
import android.app.Application
import android.content.Context
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.LayerDrawable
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
 * Shared flat "Web 1.0 anime" look: pale sakura page, navy ink, layered flat borders (outer navy,
 * inner pink), solid fills only — no gradients, no shadows, no emboss. Every screen is built from
 * these helpers so the app looks like one site.
 */
object Flat {
    val BG = Color.parseColor("#FFF4F8")
    val INK = Color.parseColor("#2B2D42")
    val PINK = Color.parseColor("#FF8FB1")
    val PINK_SOFT = Color.parseColor("#FFE3EE")
    val MINT = Color.parseColor("#9AD6C9")
    val LAVENDER = Color.parseColor("#E6E0FF")
    val LAVENDER_DARK = Color.parseColor("#C9BEFF")
    val SKY = Color.parseColor("#CDEBFF")
    val RED = Color.parseColor("#E63946")
    val RED_DARK = Color.parseColor("#B71C2B")
    val OK_GREEN = Color.parseColor("#2E8B57")
    val WARN = Color.parseColor("#C77700")
    val WHITE = Color.WHITE

    enum class Kind { NORMAL, PRIMARY, DANGER, QUIET }

    fun dp(ctx: Context, v: Int): Int =
        TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v.toFloat(), ctx.resources.displayMetrics).toInt()

    fun box(ctx: Context, fill: Int, stroke: Int, strokeDp: Int = 2): GradientDrawable =
        GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            setColor(fill)
            setStroke(dp(ctx, strokeDp), stroke)
        }

    /** Outer navy border, 2dp gap, inner pink border: the layered frame used by every panel. */
    fun layeredFrame(ctx: Context, fill: Int = WHITE, inner: Int = PINK): Drawable {
        val outer = box(ctx, BG, INK, 2)
        val innerBox = box(ctx, fill, inner, 2)
        return LayerDrawable(arrayOf(outer, innerBox)).apply {
            val inset = dp(ctx, 4)
            setLayerInset(1, inset, inset, inset, inset)
        }
    }

    /**
     * Builds a scrolling screen with a title banner. Returns the content column to add panels
     * to. Handles edge-to-edge insets (status/nav bars and IME).
     */
    fun screen(activity: Activity, title: String, subtitle: String? = null): LinearLayout {
        val ctx = activity
        trackLanguage(activity)
        val scroll = ScrollView(ctx).apply {
            setBackgroundColor(BG)
            isFillViewport = true
        }
        val column = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            val p = dp(ctx, 10)
            setPadding(p, p, p, p)
        }
        scroll.addView(column, ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        column.addView(banner(ctx, title, subtitle))
        applyInsets(scroll)
        activity.setContentView(scroll)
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
        // Title/subtitle were already translated with this value. If the first load below changes
        // the language, the mismatch makes onActivityResumed rebuild the screen once.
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

    fun banner(ctx: Context, title: String, subtitle: String?): View {
        val wrap = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            background = layeredFrame(ctx, PINK, INK)
            val p = dp(ctx, 12)
            setPadding(p, p, p, p)
        }
        wrap.addView(TextView(ctx).apply {
            text = "★ $title ★"
            setTextColor(INK)
            textSize = 22f
            typeface = Typeface.create(Typeface.MONOSPACE, Typeface.BOLD)
            gravity = Gravity.CENTER
        })
        if (subtitle != null) {
            wrap.addView(TextView(ctx).apply {
                text = subtitle
                setTextColor(INK)
                textSize = 12f
                typeface = Typeface.MONOSPACE
                gravity = Gravity.CENTER
            })
        }
        wrap.layoutParams = blockParams(ctx)
        return wrap
    }

    fun blockParams(ctx: Context, topDp: Int = 8): LinearLayout.LayoutParams =
        LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            topMargin = dp(ctx, topDp)
        }

    /** Adds a framed panel with a header strip to [parent] and returns its body column. */
    fun panel(parent: LinearLayout, title: String, fill: Int = WHITE): LinearLayout {
        val ctx = parent.context
        val frame = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            background = layeredFrame(ctx, fill)
            val p = dp(ctx, 6)
            setPadding(p, p, p, p)
        }
        frame.addView(TextView(ctx).apply {
            text = "▌$title"
            setTextColor(INK)
            textSize = 14f
            typeface = Typeface.create(Typeface.MONOSPACE, Typeface.BOLD)
            setBackgroundColor(PINK_SOFT)
            val p = dp(ctx, 6)
            setPadding(p, dp(ctx, 4), p, dp(ctx, 4))
        }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        val body = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            val p = dp(ctx, 6)
            setPadding(p, p, p, p)
        }
        frame.addView(body)
        parent.addView(frame, blockParams(ctx, 10))
        return body
    }

    fun button(ctx: Context, label: String, kind: Kind = Kind.NORMAL, onClick: (View) -> Unit): Button {
        val (fill, pressed, textColor) = when (kind) {
            Kind.NORMAL -> Triple(LAVENDER, LAVENDER_DARK, INK)
            Kind.PRIMARY -> Triple(MINT, Color.parseColor("#6FC2B1"), INK)
            Kind.DANGER -> Triple(RED, RED_DARK, WHITE)
            Kind.QUIET -> Triple(WHITE, PINK_SOFT, INK)
        }
        return Button(ctx).apply {
            text = label
            isAllCaps = false
            stateListAnimator = null
            elevation = 0f
            setTextColor(textColor)
            textSize = 14f
            typeface = Typeface.create(Typeface.MONOSPACE, Typeface.BOLD)
            background = StateListDrawable().apply {
                addState(intArrayOf(android.R.attr.state_pressed), box(ctx, pressed, INK))
                addState(intArrayOf(-android.R.attr.state_enabled), box(ctx, Color.parseColor("#EEEEEE"), Color.parseColor("#999999")))
                addState(intArrayOf(), box(ctx, fill, INK))
            }
            minHeight = dp(ctx, 44)
            minimumHeight = dp(ctx, 44)
            val p = dp(ctx, 10)
            setPadding(p, dp(ctx, 6), p, dp(ctx, 6))
            setOnClickListener { onClick(it) }
            layoutParams = blockParams(ctx, 6)
        }
    }

    fun label(ctx: Context, text: CharSequence, mono: Boolean = false, sizeSp: Float = 14f, color: Int = INK, bold: Boolean = false): TextView =
        TextView(ctx).apply {
            this.text = text
            setTextColor(color)
            textSize = sizeSp
            typeface = when {
                mono && bold -> Typeface.create(Typeface.MONOSPACE, Typeface.BOLD)
                mono -> Typeface.MONOSPACE
                bold -> Typeface.DEFAULT_BOLD
                else -> Typeface.DEFAULT
            }
            setTextIsSelectable(mono)
            layoutParams = blockParams(ctx, 4)
        }

    /** Small "[ OK ]" / "[ !! ]" status line. */
    fun status(ctx: Context, ok: Boolean?, text: String): TextView {
        val tag = when (ok) { true -> "[ OK ]"; false -> "[ !! ]"; null -> "[ -- ]" }
        val color = when (ok) { true -> OK_GREEN; false -> RED; null -> WARN }
        return label(ctx, "$tag $text", mono = true, sizeSp = 13f, color = color, bold = true)
    }

    fun field(ctx: Context, hint: String, value: String = "", password: Boolean = false, numeric: Boolean = false, multiLine: Boolean = false): EditText =
        EditText(ctx).apply {
            this.hint = hint
            setText(value)
            setTextColor(INK)
            setHintTextColor(Color.parseColor("#8A8CA0"))
            textSize = 14f
            typeface = Typeface.MONOSPACE
            background = box(ctx, WHITE, INK, 2)
            val p = dp(ctx, 8)
            setPadding(p, p, p, p)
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
            layoutParams = blockParams(ctx, 4)
        }

    fun caption(ctx: Context, text: String): TextView = label(ctx, text, sizeSp = 12f, color = Color.parseColor("#55576B"))

    /** Horizontal row whose children share the width equally. */
    fun row(ctx: Context, vararg views: View): LinearLayout = LinearLayout(ctx).apply {
        orientation = LinearLayout.HORIZONTAL
        layoutParams = blockParams(ctx, 2)
        views.forEachIndexed { i, v ->
            addView(v, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                if (i > 0) leftMargin = dp(ctx, 6)
                topMargin = dp(ctx, 6)
            })
        }
    }

    /**
     * Single-choice group of flat buttons wrapped in rows of [perRow]. The selected button is
     * pink. Returns the container; [onSelect] receives the index.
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
                b.background = box(ctx, if (i == current) PINK else WHITE, INK)
            }
        }
        options.chunked(perRow).forEachIndexed { r, chunk ->
            val views = chunk.mapIndexed { c, opt ->
                val index = r * perRow + c
                Button(ctx).apply {
                    text = opt
                    isAllCaps = false
                    stateListAnimator = null
                    textSize = 12f
                    setTextColor(INK)
                    typeface = Typeface.MONOSPACE
                    minHeight = dp(ctx, 40)
                    minimumHeight = dp(ctx, 40)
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
                row.addView(View(ctx), LinearLayout.LayoutParams(0, 1, 1f).apply { leftMargin = dp(ctx, 6) })
            }
            container.addView(row)
        }
        paint()
        return container
    }

    fun divider(ctx: Context): View = View(ctx).apply {
        setBackgroundColor(PINK)
        layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(ctx, 2)).apply {
            topMargin = dp(ctx, 8); bottomMargin = dp(ctx, 4)
        }
    }

    fun toast(ctx: Context, text: String) = Toast.makeText(ctx, text, Toast.LENGTH_LONG).show()
}
