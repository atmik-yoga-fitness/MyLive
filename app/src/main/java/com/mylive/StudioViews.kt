package com.mylive

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.View
import android.widget.Button
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.SeekBar
import android.widget.Switch
import android.widget.TextView

/**
 * Container that keeps the live camera/slate preview locked strictly to 16:9 or 9:16
 * inside any tablet split size, preventing squishing or distortion.
 */
class AspectFrameLayout(context: Context, private var aspectRatio: Float = 16f / 9f) : FrameLayout(context) {
    fun setAspectRatio(ratio: Float) {
        aspectRatio = ratio
        requestLayout()
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val availW = MeasureSpec.getSize(widthMeasureSpec)
        val availH = MeasureSpec.getSize(heightMeasureSpec)
        if (availW <= 0 || availH <= 0) {
            super.onMeasure(widthMeasureSpec, heightMeasureSpec)
            return
        }
        val boxRatio = availW.toFloat() / availH.toFloat()
        val w: Int
        val h: Int
        if (boxRatio > aspectRatio) {
            h = availH
            w = (availH * aspectRatio).toInt()
        } else {
            w = availW
            h = (availW / aspectRatio).toInt()
        }
        super.onMeasure(
            MeasureSpec.makeMeasureSpec(w, MeasureSpec.EXACTLY),
            MeasureSpec.makeMeasureSpec(h, MeasureSpec.EXACTLY)
        )
    }
}

/** Smooth studio VU audio level bar with green → amber → red gradient and peak hold marker. */
class VuMeterView(context: Context) : View(context) {
    private var level = 0f
    private var peak = 0f
    private val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xFF24212D.toInt() }
    private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val peakPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Palette.GOLD_LIGHT }
    private val rect = RectF()
    private var shaderWidth = 0f

    fun setLevel(value: Float) {
        val v = value.coerceIn(0f, 1f)
        level = v
        if (v > peak) peak = v else peak = (peak - 0.025f).coerceAtLeast(v)
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 0f || h <= 0f) return
        val r = h / 2f
        rect.set(0f, 0f, w, h)
        canvas.drawRoundRect(rect, r, r, bgPaint)

        if (shaderWidth != w) {
            shaderWidth = w
            fillPaint.shader = LinearGradient(
                0f, 0f, w, 0f,
                intArrayOf(Palette.LIVE, 0xFF84CC16.toInt(), Palette.WARN, Palette.ERROR),
                floatArrayOf(0f, 0.58f, 0.80f, 1f),
                Shader.TileMode.CLAMP
            )
        }
        val fillW = w * level
        if (fillW > 1f) {
            rect.set(0f, 0f, fillW, h)
            canvas.drawRoundRect(rect, r, r, fillPaint)
        }
        if (peak > 0.03f) {
            val px = (w * peak).coerceIn(2f, w - 2f)
            canvas.drawRect(px - 2f, 0f, px + 2f, h, peakPaint)
        }
    }
}

/** Shared Obsidian & Gold UI component builders. */
object StudioUi {
    fun dp(ctx: Context, v: Int): Int = (v * ctx.resources.displayMetrics.density).toInt()

    fun rounded(fill: Int, radiusDp: Int = 12, strokeColor: Int = 0, strokeDp: Int = 0, ctx: Context? = null): GradientDrawable =
        GradientDrawable().apply {
            setColor(fill)
            cornerRadius = if (ctx != null) dp(ctx, radiusDp).toFloat() else radiusDp.toFloat()
            if (strokeColor != 0 && strokeDp > 0 && ctx != null) setStroke(dp(ctx, strokeDp), strokeColor)
        }

    fun gradient(colors: IntArray, radiusDp: Int, ctx: Context, strokeColor: Int = 0, strokeDp: Int = 0): GradientDrawable =
        GradientDrawable(GradientDrawable.Orientation.TL_BR, colors).apply {
            cornerRadius = dp(ctx, radiusDp).toFloat()
            if (strokeColor != 0 && strokeDp > 0) setStroke(dp(ctx, strokeDp), strokeColor)
        }

    fun card(ctx: Context, fill: Int = Palette.CARD, stroke: Int = Palette.BORDER, padDp: Int = 12): LinearLayout =
        LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            val p = dp(ctx, padDp)
            setPadding(p, p, p, p)
            background = rounded(fill, 14, stroke, 1, ctx)
            layoutParams = LinearLayout.LayoutParams(-1, -2).apply { setMargins(0, dp(ctx, 5), 0, dp(ctx, 5)) }
        }

    fun row(ctx: Context, gravity: Int = Gravity.CENTER_VERTICAL): LinearLayout =
        LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            this.gravity = gravity
        }

    fun label(ctx: Context, text: String, sizeSp: Float = 13f, color: Int = Palette.CREAM, bold: Boolean = false): TextView =
        TextView(ctx).apply {
            this.text = text
            textSize = sizeSp
            setTextColor(color)
            if (bold) typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
        }

    fun sectionTitle(ctx: Context, title: String): TextView =
        label(ctx, title.uppercase(), 11f, Palette.GOLD, bold = true).apply {
            letterSpacing = 0.12f
            setPadding(dp(ctx, 2), dp(ctx, 8), dp(ctx, 2), dp(ctx, 4))
        }

    fun badge(ctx: Context, text: String, fg: Int, bg: Int): TextView =
        label(ctx, text, 11f, fg, bold = true).apply {
            background = rounded(bg, 20, fg and 0x55FFFFFF, 1, ctx)
            setPadding(dp(ctx, 10), dp(ctx, 4), dp(ctx, 10), dp(ctx, 4))
            gravity = Gravity.CENTER
        }

    fun button(
        ctx: Context,
        text: String,
        primary: Boolean = false,
        danger: Boolean = false,
        heightDp: Int = 44,
        onClick: () -> Unit
    ): Button = Button(ctx).apply {
        this.text = text
        isAllCaps = false
        textSize = 13f
        typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
        minHeight = dp(ctx, heightDp)
        minimumHeight = dp(ctx, heightDp)
        setPadding(dp(ctx, 12), dp(ctx, 6), dp(ctx, 12), dp(ctx, 6))
        when {
            danger -> {
                setTextColor(0xFFFFFFFF.toInt())
                background = gradient(intArrayOf(0xFFEF4444.toInt(), Palette.ERROR), 12, ctx)
            }
            primary -> {
                setTextColor(Palette.DARK_TEXT)
                background = gradient(intArrayOf(Palette.GOLD_LIGHT, Palette.GOLD, Palette.GOLD_DARK), 12, ctx)
            }
            else -> {
                setTextColor(Palette.CREAM)
                background = rounded(Palette.CARD_ALT, 12, Palette.BORDER, 1, ctx)
            }
        }
        layoutParams = LinearLayout.LayoutParams(-1, -2).apply { setMargins(0, dp(ctx, 3), 0, dp(ctx, 3)) }
        setOnClickListener { onClick() }
    }

    fun switchRow(
        ctx: Context,
        title: String,
        subtitle: String = "",
        checked: Boolean,
        onChange: (Boolean) -> Unit
    ): LinearLayout {
        val textCol = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, -2, 1f)
            addView(label(ctx, title, 13f, Palette.CREAM, bold = true))
            if (subtitle.isNotEmpty()) addView(label(ctx, subtitle, 11f, Palette.MUTED))
        }
        val sw = Switch(ctx).apply {
            isChecked = checked
            thumbTintList = ColorStateList.valueOf(if (checked) Palette.GOLD else 0xFF888888.toInt())
            trackTintList = ColorStateList.valueOf(if (checked) 0x66D4AF37 else 0x33FFFFFF)
            setOnCheckedChangeListener { _, on ->
                thumbTintList = ColorStateList.valueOf(if (on) Palette.GOLD else 0xFF888888.toInt())
                trackTintList = ColorStateList.valueOf(if (on) 0x66D4AF37 else 0x33FFFFFF)
                onChange(on)
            }
        }
        return row(ctx).apply {
            setPadding(0, dp(ctx, 4), 0, dp(ctx, 4))
            addView(textCol)
            addView(sw)
        }
    }

    fun sliderRow(
        ctx: Context,
        title: String,
        initial: Int,
        max: Int,
        format: (Int) -> String,
        onChange: (Int) -> Unit,
        onCommit: (Int) -> Unit
    ): Pair<LinearLayout, SeekBar> {
        val valText = label(ctx, format(initial), 12f, Palette.GOLD, bold = true)
        val header = row(ctx).apply {
            addView(label(ctx, title, 12f, Palette.CREAM, bold = true), LinearLayout.LayoutParams(0, -2, 1f))
            addView(valText)
        }
        val seek = SeekBar(ctx).apply {
            this.max = max
            progress = initial.coerceIn(0, max)
            progressTintList = ColorStateList.valueOf(Palette.GOLD)
            thumbTintList = ColorStateList.valueOf(Palette.GOLD_LIGHT)
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(sb: SeekBar, value: Int, fromUser: Boolean) {
                    valText.text = format(value)
                    if (fromUser) onChange(value)
                }
                override fun onStartTrackingTouch(sb: SeekBar) {}
                override fun onStopTrackingTouch(sb: SeekBar) { onCommit(sb.progress) }
            })
        }
        val container = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(0, dp(ctx, 4), 0, dp(ctx, 4))
            addView(header)
            addView(seek)
        }
        return container to seek
    }
}
