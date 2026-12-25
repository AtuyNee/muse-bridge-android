package io.github.atuynee.musebridge.ui

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorFilter
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.drawable.Drawable
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.TextView
import io.github.atuynee.musebridge.engine.tr

/**
 * Lone Trail motifs on top of [Flat]: the orange-stub rule, status rings, perforation, ticket
 * plates with large numerals, the bottom month-rail navigation and overlay surfaces.
 */
object Trail {
    /** Near-opaque charcoal used by every overlay: readable over light and dark apps alike. */
    val OVERLAY_BG: Int = Color.argb(0xF5, 0x14, 0x16, 0x1A)
    /** Clear edge line for overlays (lighter than LINE2 so the edge shows on dark apps too). */
    val OVERLAY_EDGE: Int = Color.parseColor("#5C626D")

    fun band(i: Int): Int = Flat.BANDS[Math.floorMod(i, Flat.BANDS.size)]

    /** Stable band colour for a string (task id, app package). */
    fun bandFor(key: String): Int = band(key.hashCode())

    /** 1dp rule with a short orange stub at the start. */
    fun stubRule(ctx: Context): View = object : View(ctx) {
        private val line = Paint().apply { color = Flat.LINE }
        private val stub = Paint().apply { color = Flat.ORANGE }
        override fun onDraw(canvas: Canvas) {
            canvas.drawRect(0f, 0f, width.toFloat(), height.toFloat(), line)
            canvas.drawRect(0f, 0f, minOf(width.toFloat(), Flat.dpf(context, 28f)), height.toFloat(), stub)
        }
    }

    /** Ring indicator (outline, optionally with a centre dot). */
    class RingDrawable(private val color: Int, private val strokePx: Float, private val filled: Boolean) : Drawable() {
        private val ring = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = strokePx; this.color = this@RingDrawable.color }
        private val dot = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL; this.color = this@RingDrawable.color }
        override fun draw(canvas: Canvas) {
            val b = bounds
            val r = minOf(b.width(), b.height()) / 2f - strokePx
            canvas.drawCircle(b.exactCenterX(), b.exactCenterY(), r, ring)
            if (filled) canvas.drawCircle(b.exactCenterX(), b.exactCenterY(), r * 0.45f, dot)
        }
        override fun setAlpha(alpha: Int) { ring.alpha = alpha; dot.alpha = alpha }
        override fun setColorFilter(colorFilter: ColorFilter?) {}
        @Deprecated("Deprecated in Java")
        override fun getOpacity(): Int = PixelFormat.TRANSLUCENT
    }

    fun ring(ctx: Context, color: Int, sizeDp: Int = 18, filled: Boolean = true): View = View(ctx).apply {
        background = RingDrawable(color, Flat.dpf(ctx, 1.5f), filled)
        layoutParams = LinearLayout.LayoutParams(Flat.dp(ctx, sizeDp), Flat.dp(ctx, sizeDp))
    }

    /** Dotted perforation line (vertical between a ticket stub and its body, or horizontal). */
    fun perforation(ctx: Context, vertical: Boolean): View = object : View(ctx) {
        private val p = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Flat.LINE2 }
        override fun onDraw(canvas: Canvas) {
            val r = Flat.dpf(context, 1.3f)
            val gap = Flat.dpf(context, 6f)
            if (vertical) {
                var y = gap / 2
                while (y < height) { canvas.drawCircle(width / 2f, y, r, p); y += gap }
            } else {
                var x = gap / 2
                while (x < width) { canvas.drawCircle(x, height / 2f, r, p); x += gap }
            }
        }
    }

    /** Large tight numeral (task numbers, rail numbers, counts). */
    fun numeral(ctx: Context, text: String, sizeSp: Float = 30f, color: Int = Flat.BONE): TextView = TextView(ctx).apply {
        this.text = text
        setTextColor(color)
        textSize = sizeSp
        typeface = Flat.SANS_BOLD
        letterSpacing = -0.05f
        includeFontPadding = false
    }

    /**
     * Ticket plate: coloured top band, a stub with a large numeral, perforation, then the body
     * (title, meta, optional action buttons). Returns the plate; [onTap] makes the whole plate
     * a target.
     */
    fun ticket(
        ctx: Context, number: String, title: String, meta: String?, bandColor: Int,
        actions: List<Pair<String, () -> Unit>> = emptyList(), primaryFirst: Boolean = false, onTap: (() -> Unit)? = null
    ): View {
        val plate = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            background = Flat.box(ctx, Flat.SURFACE, Flat.LINE)
            layoutParams = Flat.blockParams(ctx, 10)
        }
        plate.addView(View(ctx).apply { setBackgroundColor(bandColor) },
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, Flat.dp(ctx, 3)))
        val rowL = LinearLayout(ctx).apply { orientation = LinearLayout.HORIZONTAL }
        val stub = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            setPadding(Flat.dp(ctx, 12), Flat.dp(ctx, 12), Flat.dp(ctx, 8), Flat.dp(ctx, 12))
        }
        stub.addView(numeral(ctx, number, 28f, Flat.MUTE))
        rowL.addView(stub, LinearLayout.LayoutParams(Flat.dp(ctx, 64), ViewGroup.LayoutParams.MATCH_PARENT))
        rowL.addView(perforation(ctx, true), LinearLayout.LayoutParams(Flat.dp(ctx, 6), ViewGroup.LayoutParams.MATCH_PARENT))
        val body = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(Flat.dp(ctx, 12), Flat.dp(ctx, 10), Flat.dp(ctx, 12), Flat.dp(ctx, 12))
        }
        body.addView(TextView(ctx).apply {
            text = title
            setTextColor(Flat.BONE)
            textSize = 17f
            typeface = Flat.SANS_MEDIUM
        })
        if (!meta.isNullOrEmpty()) body.addView(TextView(ctx).apply {
            text = meta
            setTextColor(Flat.MUTE)
            textSize = 13f
            setPadding(0, Flat.dp(ctx, 2), 0, 0)
        })
        if (actions.isNotEmpty()) {
            val buttons = actions.mapIndexed { i, (label, act) ->
                Flat.button(ctx, label, if (primaryFirst && i == 0) Flat.Kind.PRIMARY else Flat.Kind.NORMAL) { act() }
            }
            body.addView(Flat.row(ctx, *buttons.toTypedArray()))
        }
        rowL.addView(body, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        plate.addView(rowL)
        if (onTap != null) {
            plate.isClickable = true
            plate.setOnClickListener { onTap() }
        }
        return plate
    }

    /** Notice box: surface with an orange left edge (warnings, privacy notes, blockers). */
    fun notice(ctx: Context, text: String, accent: Int = Flat.ORANGE): View {
        val wrap = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            background = Flat.box(ctx, Flat.SURFACE2, Flat.LINE)
            layoutParams = Flat.blockParams(ctx, 10)
        }
        wrap.addView(View(ctx).apply { setBackgroundColor(accent) }, LinearLayout.LayoutParams(Flat.dp(ctx, 3), ViewGroup.LayoutParams.MATCH_PARENT))
        wrap.addView(TextView(ctx).apply {
            this.text = text
            setTextColor(Flat.TEXT)
            textSize = 14f
            setLineSpacing(0f, 1.15f)
            setPadding(Flat.dp(ctx, 12), Flat.dp(ctx, 10), Flat.dp(ctx, 12), Flat.dp(ctx, 10))
        }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        return wrap
    }

    /** A notice with one fix button underneath (the single setup blocker on home). */
    fun blocker(ctx: Context, text: String, fixLabel: String, onFix: () -> Unit): View {
        val col = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = Flat.blockParams(ctx, 10)
        }
        col.addView(notice(ctx, text))
        col.addView(Flat.button(ctx, fixLabel, Flat.Kind.NORMAL) { onFix() })
        return col
    }

    /** Door plate: numbered entry to a task area, with a one-line explanation. */
    fun door(ctx: Context, number: String, title: String, explain: String, onTap: () -> Unit): View {
        val plate = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            background = android.graphics.drawable.StateListDrawable().apply {
                addState(intArrayOf(android.R.attr.state_pressed), Flat.box(ctx, Flat.SURFACE2, Flat.LINE2))
                addState(intArrayOf(), Flat.box(ctx, Flat.SURFACE, Flat.LINE))
            }
            setPadding(Flat.dp(ctx, 12), Flat.dp(ctx, 10), Flat.dp(ctx, 12), Flat.dp(ctx, 12))
            minimumHeight = Flat.dp(ctx, 96)
            isClickable = true
            setOnClickListener { onTap() }
            contentDescription = "$title. $explain"
        }
        plate.addView(Flat.micro(ctx, number, Flat.DIM))
        plate.addView(TextView(ctx).apply {
            text = title
            setTextColor(Flat.BONE)
            textSize = 16f
            typeface = Flat.SANS_MEDIUM
            setPadding(0, Flat.dp(ctx, 4), 0, 0)
        })
        plate.addView(TextView(ctx).apply {
            text = explain
            setTextColor(Flat.MUTE)
            textSize = 12.5f
            setPadding(0, Flat.dp(ctx, 2), 0, 0)
        })
        return plate
    }

    /** Lays door plates out two per row. */
    fun doorGrid(ctx: Context, doors: List<View>): LinearLayout = LinearLayout(ctx).apply {
        orientation = LinearLayout.VERTICAL
        layoutParams = Flat.blockParams(ctx, 6)
        doors.chunked(2).forEach { pair ->
            val r = LinearLayout(ctx).apply { orientation = LinearLayout.HORIZONTAL }
            pair.forEachIndexed { i, d ->
                r.addView(d, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f).apply {
                    if (i > 0) leftMargin = Flat.dp(ctx, 8)
                })
            }
            if (pair.size == 1) r.addView(View(ctx), LinearLayout.LayoutParams(0, 1, 1f).apply { leftMargin = Flat.dp(ctx, 8) })
            addView(r, Flat.blockParams(ctx, 8))
        }
    }

    /** Section label with a count/index on the right (asymmetric, breathing room above). */
    fun section(ctx: Context, title: String, right: String? = null): View {
        val r = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.BOTTOM
            layoutParams = Flat.blockParams(ctx, 22)
        }
        r.addView(Flat.micro(ctx, title, Flat.BONE), LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        if (right != null) r.addView(Flat.micro(ctx, right, Flat.MUTE))
        return r
    }

    /** Destinations of the bottom rail. */
    val NAV_TARGETS: List<Class<out Activity>> = listOf(MainActivity::class.java, LibraryActivity::class.java, SettingsActivity::class.java)

    /** Bottom month-rail navigation: 01 TASKS · 02 LIBRARY · 03 SETTINGS. */
    fun navRail(activity: Activity, selected: Int): View {
        val ctx: Context = activity
        val labels = listOf(tr("nav.tasks"), tr("nav.library"), tr("nav.settings"))
        val bar = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            setBackgroundColor(Flat.BG)
        }
        val outer = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL }
        outer.addView(View(ctx).apply { setBackgroundColor(Flat.LINE) }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, Flat.dp(ctx, 1)))
        labels.forEachIndexed { i, label ->
            val on = i == selected
            val cell = LinearLayout(ctx).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(Flat.dp(ctx, 14), 0, Flat.dp(ctx, 8), Flat.dp(ctx, 10))
                isClickable = true
                contentDescription = label
                setOnClickListener {
                    if (!on) {
                        activity.startActivity(Intent(activity, NAV_TARGETS[i]).addFlags(Intent.FLAG_ACTIVITY_REORDER_TO_FRONT))
                        @Suppress("DEPRECATION")
                        activity.overridePendingTransition(0, 0)
                    }
                }
            }
            cell.addView(View(ctx).apply { setBackgroundColor(if (on) Flat.ORANGE else Color.TRANSPARENT) },
                LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, Flat.dp(ctx, 2)))
            cell.addView(numeral(ctx, "%02d".format(i + 1), 22f, if (on) Flat.BONE else Flat.DIM).apply { setPadding(0, Flat.dp(ctx, 8), 0, 0) })
            cell.addView(Flat.micro(ctx, label, if (on) Flat.BONE else Flat.MUTE).apply { textSize = 10f; setPadding(0, Flat.dp(ctx, 3), 0, 0) })
            bar.addView(cell, LinearLayout.LayoutParams(0, Flat.dp(ctx, 64), 1f))
        }
        outer.addView(bar)
        return outer
    }

    /** Overlay surface: near-opaque charcoal, clear edge, 2dp corners (no gradient, no shadow). */
    fun overlaySurface(ctx: Context): Drawable = Flat.box(ctx, OVERLAY_BG, OVERLAY_EDGE)
}
