package org.mcrf.client

import android.graphics.Color
import android.graphics.Rect
import android.graphics.drawable.GradientDrawable
import android.os.SystemClock
import android.view.View
import android.view.ViewGroup
import android.view.ViewTreeObserver
import android.widget.ScrollView

internal object HelpSettingTarget {
    fun reveal(target: View, root: View) {
        CompactUi.expandFold(target)
        ServerEditorLayout.reveal(target, root)
    }

    fun await(
        activity: MainActivity,
        root: View,
        scroll: ScrollView,
        anchor: String,
    ) {
        var attempts = 0

        fun show(target: View) {
            reveal(target, root)
            present(activity, scroll, target)
        }

        fun find() {
            if (!root.isAttachedToWindow || activity.isDestroyed) return
            root.findViewWithTag<View>(anchor)?.let {
                show(it)
                return
            }
            if (attempts++ < 20) {
                root.postDelayed({ find() }, 150)
                return
            }
            val setup = if (anchor.startsWith("anubis-")) {
                listOf("anubis-accessibility-setup", "anubis-module-install")
                    .firstNotNullOfOrNull { root.findViewWithTag<View>(it) }
            } else null
            if (setup != null) {
                activity.toast("Сначала завершите настройку Anubis")
                show(setup)
            } else {
                activity.toast("Этот пункт сейчас недоступен. Проверьте выбранные функции приложения.")
            }
        }

        if (root.isAttachedToWindow) find()
        else root.addOnAttachStateChangeListener(object : View.OnAttachStateChangeListener {
            override fun onViewAttachedToWindow(view: View) {
                view.removeOnAttachStateChangeListener(this)
                find()
            }
            override fun onViewDetachedFromWindow(view: View) = Unit
        })
    }

    private fun present(activity: MainActivity, scroll: ScrollView, target: View) {
        val host = activity.window.decorView
        val observer = target.viewTreeObserver
        val content = scroll.getChildAt(0)?.takeIf {
            it !== target && generateSequence(target.parent) { parent -> parent.parent }.any { parent -> parent === scroll }
        }
        val originalTop = content?.paddingTop ?: 0
        val originalBottom = content?.paddingBottom ?: 0
        val frame = Rect()
        val scrollPosition = IntArray(2)
        val targetPosition = IntArray(2)
        val hostPosition = IntArray(2)
        val visibleOutline = Rect()
        var centeredTop = Int.MIN_VALUE
        var centeredBottom = Int.MIN_VALUE
        var settleUntil = 0L
        var outlined = false
        var layoutChanged = true
        val globalLayout = ViewTreeObserver.OnGlobalLayoutListener { layoutChanged = true }
        val outline = GradientDrawable().apply {
            setColor(Color.TRANSPARENT)
            setStroke(activity.dp(2), Loft.ACCENT)
            cornerRadius = activity.dp(8).toFloat()
        }
        fun positionOutline() {
            if (!target.getLocalVisibleRect(visibleOutline)) {
                outline.alpha = 0
                return
            }
            target.getLocationOnScreen(targetPosition)
            host.getLocationOnScreen(hostPosition)
            visibleOutline.offset(targetPosition[0] - hostPosition[0], targetPosition[1] - hostPosition[1])
            visibleOutline.inset(-activity.dp(7), -activity.dp(5))
            scroll.getWindowVisibleDisplayFrame(frame)
            if (!visibleOutline.intersect(frame.left-hostPosition[0],frame.top-hostPosition[1],
                    frame.right-hostPosition[0],frame.bottom-hostPosition[1])) {
                outline.alpha = 0
                return
            }
            outline.bounds = visibleOutline
            outline.alpha = 255
        }
        val scrollChanged = ViewTreeObserver.OnScrollChangedListener { if (outlined) positionOutline() }
        val preDraw = ViewTreeObserver.OnPreDrawListener {
            val now = SystemClock.uptimeMillis()
            if ((!layoutChanged && now >= settleUntil) || !target.isAttachedToWindow || !target.isShown ||
                target.width == 0 || target.height == 0
            ) return@OnPreDrawListener true

            if (content != null && scroll.isAttachedToWindow) {
                scroll.getLocationOnScreen(scrollPosition)
                scroll.getWindowVisibleDisplayFrame(frame)
                val top = maxOf(frame.top, scrollPosition[1] + scroll.paddingTop)
                val bottom = minOf(frame.bottom, scrollPosition[1] + scroll.height - scroll.paddingBottom)
                val viewportChanged = top != centeredTop || bottom != centeredBottom
                if (bottom > top && viewportChanged && outlined) settleUntil = now + 400
                if (bottom > top && (viewportChanged || now < settleUntil)) {
                    target.getLocationOnScreen(targetPosition)
                    val center = top + (bottom - top) / 2
                    val desired = scroll.scrollY + targetPosition[1] + target.height / 2 - center
                    val margins = content.layoutParams as? ViewGroup.MarginLayoutParams
                    val viewport = scroll.height - scroll.paddingTop - scroll.paddingBottom
                    val maxScroll = (content.height + (margins?.topMargin ?: 0) +
                        (margins?.bottomMargin ?: 0) - viewport).coerceAtLeast(0)
                    if (desired < 0 || desired > maxScroll) {
                        content.setPaddingRelative(
                            content.paddingStart,
                            content.paddingTop + (-desired).coerceAtLeast(0),
                            content.paddingEnd,
                            content.paddingBottom + (desired - maxScroll).coerceAtLeast(0),
                        )
                        return@OnPreDrawListener false
                    }

                    if (scroll.scrollY != desired) scroll.scrollTo(scroll.scrollX, desired)
                    if (now < settleUntil) scroll.postInvalidateOnAnimation()
                    centeredTop = top
                    centeredBottom = bottom
                }
            }

            layoutChanged = false
            positionOutline()
            if (!outlined) {
                host.overlay.add(outline)
                target.announceForAccessibility("Нужная настройка выделена рамкой")
                outlined = true
            }
            true
        }
        var attachListener: View.OnAttachStateChangeListener? = null
        val clear = Runnable {
            host.overlay.remove(outline)
            if (content != null && (content.paddingTop != originalTop || content.paddingBottom != originalBottom)) {
                val unpaddedPosition = (scroll.scrollY - (content.paddingTop - originalTop)).coerceAtLeast(0)
                content.setPaddingRelative(content.paddingStart, originalTop, content.paddingEnd, originalBottom)
                if (scroll.isAttachedToWindow) scroll.scrollTo(scroll.scrollX, unpaddedPosition)
            }
            val current = target.viewTreeObserver
            if (current.isAlive) {
                current.removeOnScrollChangedListener(scrollChanged)
                current.removeOnGlobalLayoutListener(globalLayout)
                current.removeOnPreDrawListener(preDraw)
            }
            if (observer !== current && observer.isAlive) {
                observer.removeOnScrollChangedListener(scrollChanged)
                observer.removeOnGlobalLayoutListener(globalLayout)
                observer.removeOnPreDrawListener(preDraw)
            }
            attachListener?.let(target::removeOnAttachStateChangeListener)
        }
        attachListener = object : View.OnAttachStateChangeListener {
            override fun onViewAttachedToWindow(view: View) = Unit
            override fun onViewDetachedFromWindow(view: View) {
                view.removeCallbacks(clear)
                clear.run()
            }
        }
        target.addOnAttachStateChangeListener(attachListener)
        observer.addOnScrollChangedListener(scrollChanged)
        observer.addOnGlobalLayoutListener(globalLayout)
        observer.addOnPreDrawListener(preDraw)
        target.postDelayed(clear, 12_000)
        target.invalidate()
    }
}
