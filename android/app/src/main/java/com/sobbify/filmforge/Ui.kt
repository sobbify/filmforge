package com.sobbify.filmforge

import android.app.Activity
import android.app.Dialog
import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Typeface
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.view.Gravity
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.view.Window
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.SeekBar
import android.widget.TextView
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/** The look of the app: black, off-white and one red, with thin icons and round shapes. */
object Ui {
    val BACKGROUND = Color.rgb(0, 0, 0)
    val SURFACE = Color.rgb(20, 20, 20)
    val RAISED = Color.rgb(46, 46, 46)
    val PAPER = Color.rgb(242, 242, 242)
    val INK = Color.rgb(26, 26, 26)
    val TEXT = Color.rgb(255, 255, 255)
    val MUTED = Color.rgb(140, 140, 140)
    val LINE = Color.argb(40, 255, 255, 255)
    val ACCENT = Color.rgb(215, 25, 33)

    fun Context.dp(value: Int) = (value * resources.displayMetrics.density).roundToInt()

    // Schibsted Grotesk for the interface, Newsreader for titles, DM Mono for readings.
    fun Context.sans(): Typeface = resources.getFont(R.font.schibsted)
    fun Context.serif(): Typeface = resources.getFont(R.font.newsreader)
    fun Context.mono(): Typeface = resources.getFont(R.font.dmmono)

    /** The interface and title fonts are variable, so weight is set on their axis. */
    fun TextView.weight(value: Int) {
        fontVariationSettings = "'wght' $value"
    }

    fun Context.label(text: String, size: Float = 13f, color: Int = TEXT) = TextView(this).apply {
        this.text = text
        textSize = size
        setTextColor(color)
        typeface = sans()
        includeFontPadding = false
    }

    /** A rounded rectangle, optionally outlined. */
    fun Context.rounded(color: Int, radius: Int, outline: Int? = null) = GradientDrawable().apply {
        cornerRadius = dp(radius).toFloat()
        setColor(color)
        if (outline != null) setStroke(dp(1), outline)
    }

    fun circle(color: Int) = GradientDrawable().apply {
        shape = GradientDrawable.OVAL
        setColor(color)
    }

    fun ripple(content: Drawable?) =
        RippleDrawable(ColorStateList.valueOf(Color.argb(60, 255, 255, 255)), content, content ?: circle(Color.WHITE))

    /** Shrinks a little while pressed. */
    @Suppress("ClickableViewAccessibility")
    fun View.springy() = setOnTouchListener { v, e ->
        val down = e.actionMasked == android.view.MotionEvent.ACTION_DOWN
        val up = e.actionMasked == android.view.MotionEvent.ACTION_UP ||
            e.actionMasked == android.view.MotionEvent.ACTION_CANCEL
        if (down || up) v.animate().scaleX(if (down) 0.92f else 1f).scaleY(if (down) 0.92f else 1f).setDuration(90).start()
        false
    }

    /** A button that shows an icon; [description] is what screen readers say. */
    fun Context.icon(res: Int, description: String, onClick: (ImageView) -> Unit) = ImageView(this).apply {
        setImageResource(res)
        scaleType = ImageView.ScaleType.CENTER
        imageTintList = ColorStateList.valueOf(TEXT)
        background = ripple(null)
        minimumWidth = dp(48)
        minimumHeight = dp(48)
        contentDescription = description
        tooltipText = description // long press names the button
        setOnClickListener { onClick(this) }
    }

    /** A text button shaped as a pill. */
    fun Context.pill(text: String, fill: Int = SURFACE, color: Int = TEXT, onClick: (TextView) -> Unit) =
        label(text, 15f, color).apply {
            weight(600)
            gravity = Gravity.CENTER
            minHeight = dp(44)
            minWidth = dp(48)
            setPadding(dp(22), 0, dp(22), 0)
            background = ripple(rounded(fill, 22))
            setOnClickListener { onClick(this) }
        }

    /** An icon with a name under it; red when it is on. */
    class Tile(context: Context, res: Int, name: String) : LinearLayout(context) {
        private val picture = ImageView(context)
        private val caption = context.label(name, 12f)

        init {
            orientation = VERTICAL
            gravity = Gravity.CENTER
            minimumWidth = context.dp(84)
            minimumHeight = context.dp(80)
            setPadding(context.dp(6), context.dp(8), context.dp(6), context.dp(8))
            background = ripple(null)
            contentDescription = name
            isClickable = true
            picture.setImageResource(res)
            picture.scaleType = ImageView.ScaleType.CENTER
            addView(picture, LayoutParams(context.dp(32), context.dp(32)))
            caption.gravity = Gravity.CENTER
            caption.maxLines = 1
            addView(caption, LayoutParams(WRAP_CONTENT, WRAP_CONTENT).apply { topMargin = context.dp(8) })
            tint(TEXT)
        }

        private fun tint(color: Int) {
            picture.imageTintList = ColorStateList.valueOf(color)
            caption.setTextColor(color)
        }

        fun set(res: Int? = null, name: String? = null, on: Boolean = false) {
            res?.let { picture.setImageResource(it) }
            name?.let {
                caption.text = it
                contentDescription = it
            }
            isSelected = on
            tint(if (on) ACCENT else TEXT)
        }
    }

    /** A slider drawn as a row of dots, lit from its resting point to a red marker. */
    private class DotBar(context: Context, private val origin: Float) : SeekBar(context) {
        private val paint = Paint(Paint.ANTI_ALIAS_FLAG)

        init {
            thumb = null
            progressDrawable = null
            background = null
            splitTrack = false
            setPadding(context.dp(12), 0, context.dp(12), 0)
            minimumHeight = context.dp(36)
        }

        override fun onDraw(canvas: Canvas) {
            val span = (width - paddingLeft - paddingRight).toFloat()
            val y = height / 2f
            val here = progress.toFloat() / max(1, this.max)
            val dots = max(2, (span / context.dp(9)).toInt())
            for (i in 0..dots) {
                val at = i.toFloat() / dots
                val lit = at >= min(origin, here) && at <= max(origin, here)
                paint.color = if (lit) TEXT else Color.rgb(72, 72, 72)
                canvas.drawCircle(paddingLeft + span * at, y, context.dp(if (lit) 2 else 1) * 1f + 0.5f, paint)
            }
            paint.color = TEXT
            canvas.drawCircle(paddingLeft + span * origin, y - context.dp(12), context.dp(2).toFloat(), paint)
            paint.color = ACCENT
            canvas.drawCircle(paddingLeft + span * here, y, context.dp(8).toFloat(), paint)
        }
    }

    /** A named slider over [min]..[max] that reports values as it moves. */
    fun Context.slider(
        name: String, min: Float, max: Float, value: Float, step: Float,
        format: (Float) -> String, onChange: (Float) -> Unit,
    ): View {
        val title = label(name, 14f).apply { weight(500) }
        val reading = label(format(value), 13f, MUTED).apply { typeface = mono() }
        val rest = ((0f.coerceIn(min, max) - min) / (max - min))
        val bar = DotBar(this, rest).apply {
            this.max = ((max - min) / step).roundToInt()
            progress = ((value - min) / step).roundToInt()
            contentDescription = name
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(seekBar: SeekBar, progress: Int, fromUser: Boolean) {
                    invalidate()
                    if (!fromUser) return
                    val v = min + progress * step
                    reading.text = format(v)
                    onChange(v)
                }
                override fun onStartTrackingTouch(seekBar: SeekBar) {}
                override fun onStopTrackingTouch(seekBar: SeekBar) {}
            })
        }
        val header = LinearLayout(this).apply {
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(12), 0, dp(12), 0)
            addView(title, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
            addView(reading)
        }
        return LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(8), dp(16), 0)
            addView(header, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
            addView(bar, LinearLayout.LayoutParams(MATCH_PARENT, dp(40)))
            layoutParams = LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT)
        }
    }

    /** A card that rises from the bottom of the screen. [fill] adds its contents. */
    fun Activity.sheet(title: String, cancelable: Boolean = true, fill: LinearLayout.(Dialog) -> Unit): Dialog {
        val dialog = Dialog(this)
        dialog.requestWindowFeature(Window.FEATURE_NO_TITLE)
        val body = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        body.fill(dialog)
        val card = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = rounded(SURFACE, 28, LINE)
            setPadding(dp(8), dp(20), dp(8), dp(12))
            addView(label(title, 24f).apply {
                typeface = serif()
                setPadding(dp(16), 0, dp(16), dp(12))
            })
            addView(ScrollView(context).apply { addView(body) }, LinearLayout.LayoutParams(MATCH_PARENT, 0, 1f))
        }
        // The list scrolls once it is taller than most of the screen.
        val screen = resources.displayMetrics.heightPixels
        card.measure(
            View.MeasureSpec.makeMeasureSpec(resources.displayMetrics.widthPixels - dp(16), View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED),
        )
        val wanted = card.measuredHeight
        val holder = FrameLayout(this).apply {
            setPadding(dp(8), 0, dp(8), dp(8))
            addView(card, FrameLayout.LayoutParams(MATCH_PARENT, if (wanted > screen * 7 / 10) screen * 7 / 10 else WRAP_CONTENT))
        }
        dialog.setContentView(holder)
        dialog.setCancelable(cancelable)
        dialog.window?.apply {
            setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
            setLayout(MATCH_PARENT, WRAP_CONTENT)
            setGravity(Gravity.BOTTOM)
        }
        dialog.show()
        return dialog
    }

    /** One line in a [sheet]. */
    fun Context.sheetRow(text: String, onClick: (TextView) -> Unit) = label(text, 16f).apply {
        gravity = Gravity.CENTER_VERTICAL
        minHeight = dp(52)
        setPadding(dp(16), 0, dp(16), 0)
        background = ripple(null).apply { radius = dp(26) }
        setOnClickListener { onClick(this) }
    }

    fun Activity.choose(title: String, names: List<String>, pick: (Int) -> Unit) = sheet(title) { dialog ->
        names.forEachIndexed { i, name ->
            addView(context.sheetRow(name) {
                dialog.dismiss()
                pick(i)
            }, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
        }
    }

    /** Fades a view in from slightly below. */
    fun View.rise() {
        alpha = 0f
        translationY = context.dp(12).toFloat()
        animate().alpha(1f).translationY(0f).setDuration(180).start()
    }

    /** Keeps content clear of the status and navigation bars, which Android 15 draws over apps. */
    @Suppress("DEPRECATION")
    fun Activity.setContentInsideBars(view: View) {
        view.keepInsideBars()
        setContentView(view)
    }

    @Suppress("DEPRECATION")
    fun View.keepInsideBars() {
        setBackgroundColor(BACKGROUND)
        setOnApplyWindowInsetsListener { v, insets ->
            v.setPadding(
                insets.systemWindowInsetLeft, insets.systemWindowInsetTop,
                insets.systemWindowInsetRight, insets.systemWindowInsetBottom,
            )
            insets
        }
    }
}
