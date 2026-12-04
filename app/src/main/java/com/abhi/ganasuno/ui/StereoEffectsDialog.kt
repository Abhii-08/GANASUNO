package com.abhi.ganasuno.ui

import android.app.Activity
import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.MotionEvent
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.SeekBar
import android.widget.TextView
import androidx.appcompat.widget.AppCompatSeekBar
import androidx.core.content.ContextCompat
import com.abhi.ganasuno.R
import com.abhi.ganasuno.data.LibraryStore
import com.abhi.ganasuno.player.EffectsSettings
import com.google.android.material.button.MaterialButton
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.materialswitch.MaterialSwitch
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.roundToInt
import kotlin.math.sin

internal object AudioControlStyle {
    fun slider(bar: SeekBar) {
        val context = bar.context
        bar.minimumHeight = GlassFeatureStyle.dp(context, 48)
        bar.progressTintList = ColorStateList.valueOf(ContextCompat.getColor(context, R.color.brand_primary))
        bar.progressBackgroundTintList = ColorStateList.valueOf(ContextCompat.getColor(context, R.color.titanium_grey))
        bar.thumbTintList = null
        bar.thumb = GradientDrawable(
            GradientDrawable.Orientation.TOP_BOTTOM,
            intArrayOf(0xfff5f8fd.toInt(), 0xffa1abb9.toInt(), 0xff515b6c.toInt()),
        ).apply {
            shape = GradientDrawable.OVAL
            val diameter = GlassFeatureStyle.dp(context, 22)
            setSize(diameter, diameter)
            setStroke(GlassFeatureStyle.dp(context, 1), 0xffd2dfeb.toInt())
        }
    }

    fun panel(activity: Activity) = LinearLayout(activity).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(GlassFeatureStyle.dp(activity, 20), GlassFeatureStyle.dp(activity, 8),
            GlassFeatureStyle.dp(activity, 20), GlassFeatureStyle.dp(activity, 16))
    }
}

internal object StereoEffectsDialog {
    @androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
    fun show(activity: Activity) {
        fun dp(value: Int) = GlassFeatureStyle.dp(activity, value)
        fun save(key: String, value: Int) {
            LibraryStore.option(key, value, true)
            EffectsSettings.refresh()
        }

        val panel = AudioControlStyle.panel(activity)
        val rotation = MaterialSwitch(activity).apply {
            text = "8D stereo rotation"
            minHeight = dp(48)
            isChecked = LibraryStore.option("rotate") == 1
            setOnCheckedChangeListener { _, enabled -> save("rotate", if (enabled) 1 else 0) }
        }
        panel.addView(rotation)
        val dialPanel = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            background = GlassFeatureStyle.surface(activity, 20)
            setPadding(dp(12), dp(12), dp(12), dp(12))
        }
        panel.addView(dialPanel, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(12) })
        val periodLabel = TextView(activity)
        dialPanel.addView(periodLabel)
        val dial = RotarySeekBar(activity).apply {
            min = 3
            max = 30
            progress = LibraryStore.option("rotate_period", 8).coerceIn(min, max)
            contentDescription = "Rotation period in seconds"
        }
        dialPanel.addView(dial, LinearLayout.LayoutParams(dp(108), dp(108)))
        fun periodChanged(value: Int) {
            periodLabel.text = "Rotation period · $value s"
            androidx.core.view.ViewCompat.setStateDescription(dial, "$value seconds")
        }
        periodChanged(dial.progress)
        dial.setOnSeekBarChangeListener(listener { value ->
            periodChanged(value)
            save("rotate_period", value)
        })

        val directions = listOf("Right first", "Left first")
        val direction = MaterialButton(activity).apply { isAllCaps = false }
        fun updateDirection() {
            direction.text = "Direction · ${directions[if (LibraryStore.option("rotate_direction", 1) == 1) 0 else 1]}"
        }
        updateDirection()
        direction.setOnClickListener {
            MaterialAlertDialogBuilder(activity).setTitle("Rotation direction")
                .setSingleChoiceItems(directions.toTypedArray(), if (LibraryStore.option("rotate_direction", 1) == 1) 0 else 1) { dialog, selected ->
                    save("rotate_direction", if (selected == 0) 1 else -1)
                    updateDirection()
                    dialog.dismiss()
                }.setNegativeButton("Cancel", null).show()
        }
        panel.addView(direction)

        var applyingPreset = false
        fun delaySlider(title: String, key: String, maxValue: Int, default: Int, unit: String): SeekBar {
            val label = TextView(activity).apply { setPadding(0, dp(6), 0, 0) }
            panel.addView(label)
            val bar = SeekBar(activity).apply {
                AudioControlStyle.slider(this)
                max = maxValue
                progress = LibraryStore.option(key, default).coerceIn(0, max)
                contentDescription = title
            }
            fun update(value: Int) { label.text = "$title · $value$unit" }
            update(bar.progress)
            bar.setOnSeekBarChangeListener(listener { value ->
                update(value)
                if (!applyingPreset) save(key, value)
            })
            panel.addView(bar, LinearLayout.LayoutParams(-1, -2))
            return bar
        }

        val presets = MaterialButton(activity).apply { text = "Delay presets"; isAllCaps = false }
        panel.addView(presets)
        val time = delaySlider("Delay time", "delay_ms", 500, 0, " ms")
        val feedback = delaySlider("Feedback", "delay_feedback", 65, 20, "%")
        val mix = delaySlider("Wet mix", "delay_mix", 45, 20, "%")
        presets.setOnClickListener {
            val names = arrayOf("Off", "Slapback", "Quarter-style", "Dub")
            val values = listOf(intArrayOf(0, 0, 0), intArrayOf(95, 12, 15), intArrayOf(350, 28, 22), intArrayOf(480, 53, 30))
            val selected = values.indexOfFirst { it.contentEquals(intArrayOf(time.progress, feedback.progress, mix.progress)) }
            MaterialAlertDialogBuilder(activity).setTitle("Delay presets")
                .setSingleChoiceItems(names, selected) { dialog, index ->
                    val (ms, amount, wet) = values[index]
                    applyingPreset = true
                    time.progress = ms
                    feedback.progress = amount
                    mix.progress = wet
                    applyingPreset = false
                    LibraryStore.option("delay_feedback", amount, true)
                    LibraryStore.option("delay_mix", wet, true)
                    save("delay_ms", ms)
                    dialog.dismiss()
                }.setNegativeButton("Cancel", null).show()
        }
        panel.addView(TextView(activity).apply {
            text = "Rotation and delay apply to stereo PCM playback."
            textSize = 13f
            setTextColor(GlassFeatureStyle.secondary(activity))
        })
        MaterialAlertDialogBuilder(activity)
            .setBackground(GlassFeatureStyle.dialog(activity))
            .setTitle("8D audio & delay")
            .setView(ScrollView(activity).apply { addView(panel) })
            .setPositiveButton("Close", null)
            .show()
    }

    private fun listener(change: (Int) -> Unit) = object : SeekBar.OnSeekBarChangeListener {
        override fun onProgressChanged(bar: SeekBar?, progress: Int, fromUser: Boolean) = change(progress)
        override fun onStartTrackingTouch(bar: SeekBar?) = Unit
        override fun onStopTrackingTouch(bar: SeekBar?) = Unit
    }
}

/** Keeps native SeekBar keyboard and accessibility actions while using angular touch input. */
private class RotarySeekBar(context: Context) : AppCompatSeekBar(context) {
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val ring = RectF()
    private val blue = ContextCompat.getColor(context, R.color.ice_blue)
    private var metal: Shader? = null

    init {
        isFocusable = true
        isClickable = true
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        val radius = minOf(w, h) * .4f
        ring.set(w / 2f - radius, h / 2f - radius, w / 2f + radius, h / 2f + radius)
        metal = LinearGradient(0f, ring.top, 0f, ring.bottom,
            intArrayOf(0xffc2cad5.toInt(), 0xff697684.toInt(), 0xff313b4b.toInt()),
            null, Shader.TileMode.CLAMP)
    }

    @Synchronized override fun onDraw(canvas: Canvas) {
        val cx = ring.centerX()
        val cy = ring.centerY()
        val radius = ring.width() / 2f
        val sweep = 270f * (progress - min) / (max - min).coerceAtLeast(1)
        paint.style = Paint.Style.STROKE
        paint.strokeWidth = radius * .09f
        paint.strokeCap = Paint.Cap.ROUND
        paint.color = 0xff8e8e93.toInt()
        canvas.drawArc(ring, 135f, 270f, false, paint)
        paint.color = blue
        canvas.drawArc(ring, 135f, sweep, false, paint)
        paint.style = Paint.Style.FILL
        paint.color = Color.WHITE
        paint.shader = metal
        canvas.drawCircle(cx, cy, radius * .77f, paint)
        paint.shader = null
        paint.color = 0xff101c2e.toInt()
        canvas.drawCircle(cx, cy, radius * .65f, paint)
        val angle = Math.toRadians((135f + sweep).toDouble())
        paint.color = blue
        canvas.drawCircle(cx + cos(angle).toFloat() * radius * .51f,
            cy + sin(angle).toFloat() * radius * .51f, radius * .095f, paint)
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (!isEnabled) return false
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                parent.requestDisallowInterceptTouchEvent(true)
                requestFocus()
            }
            MotionEvent.ACTION_MOVE -> Unit
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> parent.requestDisallowInterceptTouchEvent(false)
            else -> return true
        }
        if (event.actionMasked != MotionEvent.ACTION_CANCEL) {
            val angle = Math.toDegrees(atan2((event.y - ring.centerY()).toDouble(), (event.x - ring.centerX()).toDouble()))
            val sweep = (angle - 135 + 360) % 360
            progress = min + if (sweep > 315) 0 else ((max - min) * (sweep.coerceAtMost(270.0) / 270.0)).roundToInt()
            invalidate()
        }
        if (event.actionMasked == MotionEvent.ACTION_UP) performClick()
        return true
    }

    override fun performClick(): Boolean {
        super.performClick()
        return true
    }
}

