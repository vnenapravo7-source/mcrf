package org.mcrf.client

import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.os.SystemClock
import android.view.MotionEvent
import kotlin.math.asin
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.math.tanh

/** Native adaptation of Bencho's MIT-licensed Eye tracker block, at launcher scale. */
internal class EyeParticleButton(private val activity: MainActivity) : AppearanceMotionView(activity) {
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val backdrop = Path()
    private val location = IntArray(2)
    private var gazeX = 0f
    private var gazeY = 0f
    private var targetX = 0f
    private var targetY = 0f
    private var velocityX = 0f
    private var velocityY = 0f
    private var lastFrame = 0L
    private var blinkStarted = 0L
    private val blink = Runnable {
        if (motionVisible() && hasWindowFocus()) {
            blinkStarted = SystemClock.uptimeMillis()
            invalidate()
        }
    }

    init {
        tag = "appearance-particle-eye"
        contentDescription = "Открыть помощник"
        isFocusable = true
        minimumWidth = activity.dp(48)
        minimumHeight = activity.dp(48)
        background = Loft.foldHeaderBackground(activity)
        setOnClickListener { SmartHelpUi.show(activity) }
    }

    override fun getAccessibilityClassName(): CharSequence = android.widget.Button::class.java.name

    fun followPointer(screenX: Float, screenY: Float, reset: Boolean) {
        if (!motionVisible()) return
        getLocationOnScreen(location)
        val dx = screenX - location[0] - width / 2f
        val dy = screenY - location[1] - height / 2f
        val distance = hypot(dx, dy).coerceAtLeast(1f)
        val reach = if (reset) 0f else (.9f * tanh(distance / activity.dp(60))).coerceAtMost(.85f)
        targetX = dx / distance * reach
        targetY = dy / distance * reach
        invalidate()
    }

    override fun onHoverEvent(event: MotionEvent): Boolean {
        followPointer(event.rawX, event.rawY, event.actionMasked == MotionEvent.ACTION_HOVER_EXIT)
        return super.onHoverEvent(event)
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        if (motionStyleAnimationsEnabled(context)) postDelayed(blink, 2200)
    }

    override fun onDetachedFromWindow() {
        removeCallbacks(blink)
        blinkStarted = 0L
        super.onDetachedFromWindow()
    }

    override fun onWindowFocusChanged(hasWindowFocus: Boolean) {
        super.onWindowFocusChanged(hasWindowFocus)
        removeCallbacks(blink)
        if (hasWindowFocus && motionStyleAnimationsEnabled(context)) postDelayed(blink, 2200)
    }

    override fun onDraw(canvas: Canvas) {
        val animate = motionVisible()
        if (animate) moveEyes() else {
            gazeX = 0f; gazeY = 0f
            velocityX = 0f; velocityY = 0f
            lastFrame = 0L
        }
        val size = minOf(width, height, activity.dp(48)).toFloat()
        canvas.save()
        canvas.translate((width - size) / 2, (height - size) / 2)
        canvas.scale(size / 100f, size / 100f)
        drawBackdrop(canvas)
        if (isPressed) canvas.scale(.96f, .96f, 50f, 50f)
        val yaw = asin(gazeX.coerceIn(-.92f, .92f))
        val pitch = -asin(gazeY.coerceIn(-.92f, .92f))
        paint.color = if (hasFocus()) Loft.INK else Loft.ACCENT
        val sinceBlink = SystemClock.uptimeMillis() - blinkStarted
        val blinkScale = if (animate && blinkStarted != 0L && sinceBlink < 160L) {
            postInvalidateOnAnimation()
            1f - .9f * sin(sinceBlink / 160f * kotlin.math.PI.toFloat())
        } else {
            if (blinkStarted != 0L) {
                blinkStarted = 0L
                if (animate && hasWindowFocus()) postDelayed(blink, kotlin.random.Random.nextLong(2600, 5801))
            }
            1f
        }
        drawEye(canvas, -.19f, yaw, pitch, blinkScale)
        drawEye(canvas, .19f, yaw, pitch, blinkScale)
        canvas.restore()
    }

    private fun moveEyes() {
        val time = SystemClock.uptimeMillis()
        val step = if (lastFrame == 0L) 1f else ((time - lastFrame) / 16.67f).coerceIn(.25f, 2.5f)
        velocityX += ((targetX - gazeX) * .06f - velocityX * .274f) * step
        velocityY += ((targetY - gazeY) * .06f - velocityY * .274f) * step
        gazeX += velocityX * step
        gazeY += velocityY * step
        val active = hypot(targetX - gazeX, targetY - gazeY) > .001f || hypot(velocityX, velocityY) > .001f
        lastFrame = if (active) time else 0L
        if (active) postInvalidateOnAnimation()
    }

    private fun drawBackdrop(canvas: Canvas) {
        backdrop.rewind()
        backdrop.moveTo(23f, 26f)
        backdrop.lineTo(78f, 26f)
        backdrop.quadTo(87f, 26f, 87f, 35f)
        backdrop.lineTo(87f, 57f)
        backdrop.lineTo(74f, 72f)
        backdrop.quadTo(72f, 74f, 68f, 74f)
        backdrop.lineTo(22f, 74f)
        backdrop.quadTo(13f, 74f, 13f, 65f)
        backdrop.lineTo(13f, 37f)
        backdrop.quadTo(13f, 29f, 23f, 26f)
        backdrop.close()
        paint.color = Loft.ACCENT
        paint.alpha = if (isPressed || hasFocus()) 50 else 27
        canvas.drawPath(backdrop, paint)
        paint.alpha = 255
    }

    private fun drawEye(canvas: Canvas, eye: Float, yaw: Float, pitch: Float, blinkScale: Float) {
        val surfaceZ = sqrt(1f - eye * eye)
        val x = eye * cos(yaw) + surfaceZ * sin(yaw)
        val rotatedZ = surfaceZ * cos(yaw) - eye * sin(yaw)
        val y = -rotatedZ * sin(pitch)
        val depth = (rotatedZ * cos(pitch)).coerceIn(0f, 1f)
        if (depth < .05f) return
        val foreshorten = .45f + .55f * depth
        val halfWidth = 4.5f * foreshorten * (.7f + .3f * depth)
        val halfHeight = (7.5f * foreshorten * blinkScale).coerceAtLeast(.3f)
        canvas.save()
        canvas.translate(50f + x * 42f, 50f + y * 42f)
        canvas.drawRect(-halfWidth, -halfHeight, halfWidth, halfHeight, paint)
        canvas.restore()
    }
}
