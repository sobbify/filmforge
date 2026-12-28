package com.sobbify.filmforge

import android.app.Activity
import android.content.Context
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.SeekBar
import android.widget.TextView
import kotlin.math.roundToInt

object Ui {
    val BACKGROUND = Color.rgb(0, 0, 0)
    val TEXT = Color.rgb(255, 255, 255)
    val MUTED = Color.rgb(140, 140, 140)
    val ACCENT = Color.rgb(229, 57, 53)

    fun Context.dp(value: Int) = (value * resources.displayMetrics.density).roundToInt()

    fun Context.label(text: String, size: Float = 13f, color: Int = TEXT) = TextView(this).apply {
        this.text = text
        textSize = size
        setTextColor(color)
        typeface = Typeface.SANS_SERIF
    }

    fun Context.chip(text: String, onClick: (TextView) -> Unit) = label(text).apply {
        gravity = Gravity.CENTER
        minHeight = dp(44)
        minWidth = dp(48)
        setPadding(dp(12), dp(6), dp(12), dp(6))
        setSelectedLook(false)
        setOnClickListener { onClick(this) }
    }

    /** A button that shows an icon; [description] is what screen readers say. */
    fun Context.icon(res: Int, description: String, onClick: (TextView) -> Unit) = chip("", onClick).apply {
        setIcon(res)
        contentDescription = description
        tooltipText = description // long press names the button
    }

    fun TextView.setIcon(res: Int) {
        setCompoundDrawablesWithIntrinsicBounds(res, 0, 0, 0)
        compoundDrawableTintList = android.content.res.ColorStateList.valueOf(currentTextColor)
    }

    fun TextView.setSelectedLook(selected: Boolean) {
        val context = context
        background = GradientDrawable().apply {
            cornerRadius = context.dp(22).toFloat()
            setColor(Color.rgb(if (selected) 36 else 23, if (selected) 36 else 23, if (selected) 36 else 23))
            if (selected) setStroke(context.dp(1), Color.WHITE)
        }
        setTextColor(TEXT)
        compoundDrawableTintList = android.content.res.ColorStateList.valueOf(currentTextColor)
        isSelected = selected
    }

    fun Context.row(vararg children: View) = LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        children.forEach { child ->
            addView(child, LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT).apply { marginEnd = dp(8) })
        }
    }

    fun Context.strip(content: LinearLayout) = HorizontalScrollView(this).apply {
        isHorizontalScrollBarEnabled = false
        setPadding(dp(12), dp(4), dp(12), dp(4))
        addView(content)
    }

    /** A named slider over [min]..[max] that reports values as it moves. */
    fun Context.slider(
        name: String, min: Float, max: Float, value: Float, step: Float,
        format: (Float) -> String, onChange: (Float) -> Unit,
    ): View {
        val title = label(name, 12f, MUTED)
        val reading = label(format(value), 12f)
        val bar = SeekBar(this).apply {
            this.max = ((max - min) / step).roundToInt()
            progress = ((value - min) / step).roundToInt()
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(seekBar: SeekBar, progress: Int, fromUser: Boolean) {
                    if (!fromUser) return
                    val v = min + progress * step
                    reading.text = format(v)
                    onChange(v)
                }
                override fun onStartTrackingTouch(seekBar: SeekBar) {}
                override fun onStopTrackingTouch(seekBar: SeekBar) {}
            })
        }
        return LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(16), 0, dp(16), 0)
            minimumHeight = dp(40)
            addView(title, LinearLayout.LayoutParams(dp(92), WRAP_CONTENT))
            addView(bar, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
            addView(reading, LinearLayout.LayoutParams(dp(54), WRAP_CONTENT))
            layoutParams = LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT)
        }
    }

    /** Keeps content clear of the status and navigation bars, which Android 15 draws over apps. */
    @Suppress("DEPRECATION")
    fun Activity.setContentInsideBars(view: View) {
        view.setBackgroundColor(BACKGROUND)
        view.setOnApplyWindowInsetsListener { v, insets ->
            v.setPadding(
                insets.systemWindowInsetLeft, insets.systemWindowInsetTop,
                insets.systemWindowInsetRight, insets.systemWindowInsetBottom,
            )
            insets
        }
        setContentView(view)
    }
}
