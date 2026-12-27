package com.g1ya777.mmeslay

import android.content.Context
import android.content.res.Configuration
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Typeface
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.content.res.ColorStateList
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import kotlin.math.max

const val MATCH = ViewGroup.LayoutParams.MATCH_PARENT
const val WRAP = ViewGroup.LayoutParams.WRAP_CONTENT

fun Context.dp(v: Int) = (v * resources.displayMetrics.density + 0.5f).toInt()
fun Context.color(id: Int) = getColor(id)
val Context.landscape get() = resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE

fun Context.row(gravity: Int = Gravity.CENTER_VERTICAL) =
    LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; setGravity(gravity) }

fun Context.column(gravity: Int = Gravity.CENTER_HORIZONTAL) =
    LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setGravity(gravity) }

fun LinearLayout.put(v: View, w: Int = WRAP, h: Int = WRAP, weight: Float = 0f, top: Int = 0, start: Int = 0) {
    addView(v, LinearLayout.LayoutParams(w, h, weight).apply {
        topMargin = context.dp(top)
        marginStart = context.dp(start)
    })
}

fun Context.label(text: CharSequence, sp: Float = 16f, color: Int = R.color.ink, bold: Boolean = false) =
    TextView(this).apply {
        this.text = text
        textSize = sp
        setTextColor(color(color))
        if (bold) typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
    }

fun Context.icon(res: Int, color: Int = R.color.ink): Drawable =
    getDrawable(res)!!.mutate().apply { setTint(color(color)) }

/** Rounded shape with a touch ripple. */
fun Context.pressable(fill: Int?, radius: Int, stroke: Int? = null): Drawable {
    fun shape(c: Int) = GradientDrawable().apply { setCornerRadius(dp(radius).toFloat()); setColor(c) }
    val content = shape(fill?.let { color(it) } ?: 0)
    if (stroke != null) content.setStroke(dp(1), color(stroke))
    return RippleDrawable(ColorStateList.valueOf(color(R.color.ripple)), content, shape(-1))
}

fun Context.iconButton(res: Int, description: Int, color: Int = R.color.ink, onClick: (View) -> Unit) =
    ImageView(this).apply {
        setImageDrawable(icon(res, color))
        scaleType = ImageView.ScaleType.CENTER
        contentDescription = getString(description)
        background = pressable(null, 24)
        minimumWidth = dp(48)
        minimumHeight = dp(48)
        setOnClickListener(onClick)
    }

/** The big round start and stop button. */
fun Context.roundButton(res: Int, description: Int, fill: Int, size: Int, onClick: () -> Unit) =
    ImageView(this).apply {
        setImageDrawable(icon(res, R.color.on_accent))
        val pad = dp(size) * 3 / 10
        setPadding(pad, pad, pad, pad)
        contentDescription = getString(description)
        background = pressable(fill, size / 2)
        layoutParams = LinearLayout.LayoutParams(dp(size), dp(size))
        setOnClickListener { onClick() }
    }

fun Context.textButton(text: Int, icon: Int? = null, filled: Boolean = false, onClick: () -> Unit) =
    label(getString(text), 15f, if (filled) R.color.on_accent else R.color.accent, bold = true).apply {
        gravity = Gravity.CENTER
        minHeight = dp(48)
        setPadding(dp(20), dp(8), dp(20), dp(8))
        background = if (filled) pressable(R.color.accent, 24) else pressable(null, 24, R.color.line)
        if (icon != null) {
            compoundDrawablePadding = dp(10)
            setCompoundDrawablesRelativeWithIntrinsicBounds(
                icon(icon, if (filled) R.color.on_accent else R.color.accent), null, null, null,
            )
        }
        setOnClickListener { onClick() }
    }

/** Icon above a word, used for the row of actions under a transcript. */
fun Context.action(icon: Int, text: Int, tint: Int = R.color.ink, fill: Int? = null, onClick: () -> Unit): TextView =
    label(getString(text), 13f, tint, bold = true).apply {
        gravity = Gravity.CENTER
        setCompoundDrawablesRelativeWithIntrinsicBounds(null, icon(icon, tint), null, null)
        compoundDrawablePadding = dp(4)
        setPadding(dp(4), dp(10), dp(4), dp(10))
        minHeight = dp(64)
        background = pressable(fill, 16)
        setOnClickListener { onClick() }
    }

/** Bars that follow the real loudness of the microphone, newest on the right. */
class WaveView(ctx: Context, private val meter: LevelMeter) : View(ctx) {
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = ctx.color(R.color.record)
        strokeCap = Paint.Cap.ROUND
        strokeWidth = ctx.dp(3).toFloat()
    }
    private val step = ctx.dp(6).toFloat()
    private var values = FloatArray(0)

    init {
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        values = FloatArray((w / step).toInt().coerceIn(1, LevelMeter.SIZE))
    }

    override fun onDraw(canvas: Canvas) {
        meter.copy(values)
        val mid = height / 2f
        val reach = mid - paint.strokeWidth
        for (i in values.indices) {
            val x = width - (values.size - i - 0.5f) * step
            val half = max(0.5f, values[i] * reach)
            canvas.drawLine(x, mid - half, x, mid + half, paint)
        }
        postInvalidateDelayed(50) // one new bar every 50 ms
    }
}
