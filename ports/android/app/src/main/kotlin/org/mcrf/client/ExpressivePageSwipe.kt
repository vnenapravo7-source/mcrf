package org.mcrf.client

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.ValueAnimator
import android.os.Build
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.VelocityTracker
import android.view.View
import android.view.ViewConfiguration
import android.view.animation.LinearInterpolator
import android.widget.FrameLayout
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.sin
import kotlin.math.sqrt

/** Keeps two real pages in the viewport during a swipe. The app selects the new tab after settling. */
internal class ExpressivePageSwipe(private val activity: MainActivity) {
    internal data class Page(val view: View, val refresh: () -> Unit = {})

    private var host: FrameLayout? = null
    private var current: View? = null
    private var previous: String? = null
    private var next: String? = null
    private var createPage: ((String) -> Page)? = null
    private var selectPage: ((String) -> Unit)? = null
    private val neighbors = mutableMapOf<String, Page>()
    private var warmup: Runnable? = null
    private var spring: ValueAnimator? = null
    private var velocity: VelocityTracker? = null
    private var offset = 0f
    private var originX = 0f
    private var originY = 0f
    private var originOffset = 0f
    private var tracking = false
    private var dragging = false
    private var consuming = false
    private val slop = ViewConfiguration.get(activity).scaledTouchSlop
    val isSettling get() = spring != null

    fun bind(
        viewport: FrameLayout, page: View, previous: String?, next: String?,
        createPage: (String) -> Page, warmUpNeighbors: Boolean = true, selectPage: (String) -> Unit
    ) {
        reset()
        if (previous == null && next == null) return
        host = viewport
        current = page
        this.previous = previous
        this.next = next
        this.createPage = createPage
        this.selectPage = selectPage
        fun prepare(name: String?, delay: Long, then: () -> Unit = {}) {
            warmup = Runnable {
                warmup = null
                if (host === viewport && !tracking && !isSettling) {
                    name?.let(::neighbor)
                    then()
                }
            }.also { viewport.postDelayed(it, delay) }
        }
        if (!warmUpNeighbors) return
        prepare(next ?: previous, 360L) {
            if (next != null && previous != null) prepare(previous, 220L)
        }
    }

    fun cancelWarmUp() {
        warmup?.let { host?.removeCallbacks(it) }
        warmup = null
    }

    fun reset() {
        cancelWarmUp()
        stopSpring()
        releasePointer()
        current?.translationX = 0f
        neighbors.values.forEach { host?.removeView(it.view) }
        neighbors.clear()
        host = null
        current = null
        selectPage = null
        createPage = null
        offset = 0f
    }

    fun cancelGesture() {
        cancelWarmUp()
        stopSpring()
        releasePointer()
        consuming = false
        move(0f)
    }

    fun touch(event: MotionEvent, eligible: () -> Boolean, cancelChild: () -> Unit): Boolean {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                consuming = false
                if (host == null || !eligible()) return false
                val caught = spring != null
                stopSpring()
                tracking = true
                dragging = caught
                consuming = caught
                originX = event.rawX
                originY = event.rawY
                originOffset = offset
                velocity = VelocityTracker.obtain().also { it.addMovement(event) }
                return consuming
            }
            MotionEvent.ACTION_MOVE -> {
                if (!tracking) return consuming
                velocity?.addMovement(event)
                val dx = event.rawX - originX
                val dy = event.rawY - originY
                if (!dragging) {
                    if (abs(dy) > slop && abs(dy) >= abs(dx)) {
                        releasePointer()
                        return false
                    }
                    if (abs(dx) <= slop || abs(dx) <= abs(dy)) return false
                    dragging = true
                    consuming = true
                    cancelChild()
                    originX += if (dx < 0) -slop else slop
                }
                val width = host?.width?.toFloat() ?: 0f
                move(limit(originOffset + event.rawX - originX, width, previous != null, next != null))
                return true
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL, MotionEvent.ACTION_POINTER_DOWN -> {
                val handled = consuming
                if (tracking && dragging) {
                    val speed = if (event.actionMasked == MotionEvent.ACTION_UP) {
                        velocity?.addMovement(event)
                        velocity?.computeCurrentVelocity(1000)
                        velocity?.xVelocity ?: 0f
                    } else 0f
                    val width = host?.width?.toFloat() ?: 0f
                    val direction = if (event.actionMasked == MotionEvent.ACTION_UP)
                        destination(offset, width, speed) else 0
                    settle(if (direction > 0) previous else if (direction < 0) next else null, direction, speed)
                }
                releasePointer()
                if (event.actionMasked != MotionEvent.ACTION_POINTER_DOWN) consuming = false
                return handled
            }
            else -> return consuming
        }
    }

    private fun neighbor(name: String): Page = neighbors.getOrPut(name) {
        val viewport = checkNotNull(host)
        val page = checkNotNull(createPage).invoke(name)
        page.view.importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
        if (viewport.width > 0 && viewport.height > 0) {
            page.view.measure(
                View.MeasureSpec.makeMeasureSpec(viewport.width, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(viewport.height, View.MeasureSpec.EXACTLY)
            )
            page.view.layout(0, 0, viewport.width, viewport.height)
        }
        page
    }

    private fun move(value: Float) {
        offset = value
        val viewport = host ?: return
        val width = viewport.width.toFloat()
        current?.translationX = value
        fun place(name: String?, entering: Boolean, position: Float) {
            if (name == null) return
            val page = (if (entering) neighbor(name) else neighbors[name]) ?: return
            val view = page.view
            if (entering) {
                view.translationX = position
                if (view.parent == null) {
                    page.refresh()
                    viewport.addView(view, 0, FrameLayout.LayoutParams(-1, -1))
                }
            } else if (view.parent === viewport) {
                viewport.removeView(view)
            }
        }
        place(previous, value > 0, value - width)
        place(next, value < 0, value + width)
    }

    private fun settle(target: String?, direction: Int, speed: Float) {
        val width = host?.width?.toFloat() ?: return
        val end = if (target != null) direction * width else 0f
        fun finish() {
            if (target == null) {
                move(0f)
            } else {
                val feedback = if (Build.VERSION.SDK_INT >= 34) HapticFeedbackConstants.SEGMENT_FREQUENT_TICK
                    else HapticFeedbackConstants.CLOCK_TICK
                host?.performHapticFeedback(feedback)
                selectPage?.invoke(target)
            }
        }
        if (width <= 0f || !DashboardUi.motionEnabled(activity) || abs(offset - end) < .5f) {
            finish()
            return
        }
        val start = offset
        spring = ValueAnimator.ofFloat(0f, .48f).apply {
            duration = 480L
            interpolator = LinearInterpolator()
            addUpdateListener { frame ->
                val value = springPosition(start, end, speed, frame.animatedValue as Float)
                move(limit(value, width, previous != null, next != null))
            }
            addListener(object : AnimatorListenerAdapter() {
                override fun onAnimationEnd(animation: Animator) {
                    if (spring !== animation) return
                    spring = null
                    finish()
                }
            })
        }.also { it.start() }
    }

    private fun stopSpring() {
        val animation = spring
        spring = null
        animation?.cancel()
    }

    private fun releasePointer() {
        velocity?.recycle()
        velocity = null
        tracking = false
        dragging = false
    }

    companion object {
        private const val FLING = 600f
        private const val DAMPING = .8
        private val natural = sqrt(340.0)
        private val damped = natural * sqrt(1.0 - DAMPING * DAMPING)

        internal fun limit(delta: Float, width: Float, previous: Boolean, next: Boolean): Float =
            delta.coerceIn(-width * (if (next) 1f else .15f), width * (if (previous) 1f else .15f))

        internal fun destination(offset: Float, width: Float, speed: Float): Int = when {
            width <= 0 || abs(offset) < .5f -> 0
            speed > FLING -> if (offset > 0) 1 else 0
            speed < -FLING -> if (offset < 0) -1 else 0
            offset >= width / 2 -> 1
            offset <= -width / 2 -> -1
            else -> 0
        }

        internal fun springPosition(from: Float, to: Float, velocity: Float, seconds: Float): Float {
            val distance = from - to
            val decay = DAMPING * natural
            return (to + exp(-decay * seconds) * (distance * cos(damped * seconds) +
                (velocity + decay * distance) / damped * sin(damped * seconds))).toFloat()
        }
    }
}
