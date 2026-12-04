package com.abhi.ganasuno.ui

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.ValueAnimator
import android.graphics.Rect
import android.text.TextUtils
import android.util.TypedValue
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.accessibility.AccessibilityManager
import android.view.animation.AccelerateDecelerateInterpolator
import android.widget.LinearLayout
import android.widget.TextView
import java.util.Calendar
import kotlin.math.abs

/** The two existing Home labels share one glass surface and rotate as a unit.
 * Restore original heading layout and styling on every non-Home screen. */
class AnimatedPlaylistGreeting(private val card: LinearLayout, private val title: TextView,
                               private val subtitle: TextView, private val reduced: () -> Boolean) {
    private var active = false
    private var foreground = false
    private enum class Face { LISTEN, GREETING, MUSIC }

    private var face = Face.LISTEN
    private var username: String? = null
    private var animator: ValueAnimator? = null
    private var downX = 0f
    private var downY = 0f
    private val originalCamera = card.cameraDistance
    private val originalMaxLines = title.maxLines
    private val originalClickable = card.isClickable
    private val originalFocusable = card.isFocusable
    private val originalDescription = card.contentDescription
    private val originalBackground = card.background
    private val originalForeground = card.foreground
    private val originalPaddingStart = card.paddingStart
    private val originalPaddingTop = card.paddingTop
    private val originalPaddingEnd = card.paddingEnd
    private val originalPaddingBottom = card.paddingBottom
    private val originalMinimumHeight = card.minimumHeight
    private val originalGravity = card.gravity
    private val originalTitleHeight = title.layoutParams.height
    private val originalTitleGravity = title.gravity
    private val originalTitleSize = title.textSize
    private val originalSubtitleHeight = subtitle.layoutParams.height
    private val originalSubtitleSize = subtitle.textSize
    private val originalSubtitleColors = subtitle.textColors
    private val originalSubtitleMaxLines = subtitle.maxLines
    private val originalSubtitleMinLines = subtitle.minLines
    private val originalSubtitleEllipsize = subtitle.ellipsize
    private val originalTitleAccessibility = title.importantForAccessibility
    private val originalSubtitleAccessibility = subtitle.importantForAccessibility
    private val originalSubtitleVisibility = subtitle.visibility
    private val bounds = Rect()
    private val next = Runnable { scheduled = false; if (eligible()) flip(false) else resetFace() }
    private val attach = object : View.OnAttachStateChangeListener {
        override fun onViewAttachedToWindow(v: View) { schedule() }
        override fun onViewDetachedFromWindow(v: View) { suspendAnimation() }
    }
    init { card.addOnAttachStateChangeListener(attach) }
    private fun visible(): Boolean = active && foreground && card.isAttachedToWindow &&
        card.isShown && card.hasWindowFocus() && card.getGlobalVisibleRect(bounds)

    private fun eligible(): Boolean = visible() && ValueAnimator.areAnimatorsEnabled() &&
        !reduced() && title.context.getSystemService(AccessibilityManager::class.java)?.isTouchExplorationEnabled != true

    fun setForeground(value: Boolean) { foreground = value; if (value) schedule() else suspendAnimation() }
    /** Called from the existing activity ticker, also notices window focus / accessibility changes. */
    fun visibilityChanged() {
        if (!active) return
        if (!eligible()) {
            if (scheduled || animator != null) suspendAnimation()
        } else if (animator == null && !scheduled) {
            schedule()
        }
    }

    fun updateUsername(value: String?) {
        if (username == value) return
        username = value
        if (active && face == Face.GREETING) showFace(face)
    }

    fun bind() {
        if (active) return
        active = true
        val context = card.context
        card.background = GlassFeatureStyle.surface(context, 24)
        card.foreground = GlassFeatureStyle.ripple(context, 24)
        card.minimumHeight = GlassFeatureStyle.dp(context, 94)
        card.gravity = Gravity.CENTER_VERTICAL
        card.setPaddingRelative(GlassFeatureStyle.dp(context, 12), GlassFeatureStyle.dp(context, 10),
            GlassFeatureStyle.dp(context, 12), GlassFeatureStyle.dp(context, 10))
        title.maxLines = 2
        title.layoutParams = title.layoutParams.apply {
            height = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, 60f, title.resources.displayMetrics).toInt()
        }
        title.setAutoSizeTextTypeUniformWithConfiguration(16, 28, 1, TypedValue.COMPLEX_UNIT_SP)
        subtitle.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
        subtitle.setTextColor(GlassFeatureStyle.secondary(context))
        subtitle.layoutParams = subtitle.layoutParams.apply {
            height = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, 24f, subtitle.resources.displayMetrics).toInt()
        }
        subtitle.setLines(1)
        subtitle.ellipsize = TextUtils.TruncateAt.END
        subtitle.visibility = View.VISIBLE
        title.importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        subtitle.importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        card.cameraDistance = 8000f * card.resources.displayMetrics.density
        card.setOnClickListener { flip(true) }
        card.setOnTouchListener { v, event ->
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> { downX = event.x; downY = event.y; false }
                MotionEvent.ACTION_UP -> {
                    val dx = event.x - downX
                    val dy = event.y - downY
                    if (abs(dx) > ViewConfiguration.get(v.context).scaledTouchSlop * 3 && abs(dx) > abs(dy)) {
                        // Cancel the normal click before consuming the swipe.
                        val cancel = MotionEvent.obtain(event)
                        cancel.action = MotionEvent.ACTION_CANCEL
                        v.onTouchEvent(cancel)
                        cancel.recycle()
                        flip(true)
                        true
                    } else false
                }
                else -> false
            }
        }
        showFace(Face.LISTEN)
        schedule()
    }

    private fun showFace(value: Face) {
        face = value
        val label = when (value) {
            Face.LISTEN -> "Now Playing"
            Face.GREETING -> PlaylistGreeting.greeting(Calendar.getInstance().get(Calendar.HOUR_OF_DAY))
            Face.MUSIC -> "Enjoy Your Music"
        }
        title.gravity = Gravity.BOTTOM
        title.text = label
        val detail = when (value) {
            Face.LISTEN -> "Listen Now · GANASUNO"
            Face.GREETING -> username ?: "GANASUNO"
            Face.MUSIC -> "ꜱʜʀɪ ᴊɪ ꜰɪx ᴇᴠᴇʀʏᴛʜɪɴɢ "
        }
        subtitle.text = detail
        card.contentDescription = "$label\n$detail"
    }

    private var scheduled = false
    private fun schedule(delay: Long = PlaylistGreeting.PERIOD_MS) {
        card.removeCallbacks(next); scheduled = false
        if (eligible() && animator == null) scheduled = card.postDelayed(next, delay)
    }

    private fun resetFace() {
        card.rotationY = 0f
        if (face != Face.LISTEN) showFace(Face.LISTEN)
    }

    private fun suspendAnimation() {
        card.removeCallbacks(next); scheduled = false
        animator?.let { it.removeAllListeners(); it.removeAllUpdateListeners(); it.cancel() }; animator = null
        if (active) resetFace()
    }
    private fun flip(manual: Boolean) {
        if (!visible() || animator != null) return
        val target = when (face) {
            Face.LISTEN -> Face.GREETING
            Face.GREETING -> Face.MUSIC
            Face.MUSIC -> Face.LISTEN
        }
        if (manual) card.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
        if (!eligible()) {
            if (manual) showFace(target)
            return
        }
        card.removeCallbacks(next); scheduled = false
        var swapped = false
        val animation = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = PlaylistGreeting.FLIP_MS
            interpolator = AccelerateDecelerateInterpolator()
            addUpdateListener { a ->
                val progress = a.animatedValue as Float
                if (!swapped && progress >= .5f) {
                    swapped = true
                    showFace(target)
                }
                card.rotationY = PlaylistGreeting.angle(progress)
            }
            addListener(object : AnimatorListenerAdapter() {
                override fun onAnimationEnd(a: Animator) {
                    animator = null
                    card.rotationY = 0f
                    schedule(PlaylistGreeting.PERIOD_MS - PlaylistGreeting.FLIP_MS)
                }
            })
        }
        animator = animation; animation.start()
    }
    fun unbind() {
        if (!active) return
        suspendAnimation(); active = false
        card.setOnTouchListener(null); card.setOnClickListener(null); card.isClickable = originalClickable; card.isFocusable = originalFocusable
        card.contentDescription = originalDescription; card.cameraDistance = originalCamera
        title.setAutoSizeTextTypeWithDefaults(TextView.AUTO_SIZE_TEXT_TYPE_NONE)
        title.setTextSize(TypedValue.COMPLEX_UNIT_PX, originalTitleSize)
        title.maxLines = originalMaxLines
        title.gravity = originalTitleGravity
        title.layoutParams = title.layoutParams.apply { height = originalTitleHeight }
        subtitle.setTextSize(TypedValue.COMPLEX_UNIT_PX, originalSubtitleSize)
        subtitle.setTextColor(originalSubtitleColors)
        subtitle.layoutParams = subtitle.layoutParams.apply { height = originalSubtitleHeight }
        subtitle.maxLines = originalSubtitleMaxLines
        subtitle.minLines = originalSubtitleMinLines
        subtitle.ellipsize = originalSubtitleEllipsize
        subtitle.visibility = originalSubtitleVisibility
        title.importantForAccessibility = originalTitleAccessibility
        subtitle.importantForAccessibility = originalSubtitleAccessibility
        card.background = originalBackground
        card.foreground = originalForeground
        card.minimumHeight = originalMinimumHeight
        card.gravity = originalGravity
        card.setPaddingRelative(originalPaddingStart, originalPaddingTop, originalPaddingEnd, originalPaddingBottom)
    }
    fun dispose() { unbind(); card.removeOnAttachStateChangeListener(attach) }
}
