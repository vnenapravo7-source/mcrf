package org.mcrf.client

import android.animation.ValueAnimator
import android.graphics.Rect
import android.view.View
import android.view.ViewTreeObserver
import android.widget.LinearLayout
import android.widget.ScrollView
import kotlin.math.abs

/** Vertical Flow follows the existing page scroller and retains the native row actions. */
internal class ClassicServerFlow(private val page: LinearLayout) :
    View.OnAttachStateChangeListener, ViewTreeObserver.OnScrollChangedListener,
    ViewTreeObserver.OnGlobalLayoutListener {
    private val groups = mutableListOf<LinearLayout>()
    private val moved = mutableListOf<View>()
    private val previouslyMoved = mutableListOf<View>()
    private val visible = Rect()
    private val viewportBounds = Rect()
    private val groupLocation = IntArray(2)
    private val viewportLocation = IntArray(2)
    private var observer: ViewTreeObserver? = null
    private var scroller: ScrollView? = null
    private val travel = 150f * page.resources.displayMetrics.density
    private val shift = 7f * page.resources.displayMetrics.density

    init {
        page.addOnAttachStateChangeListener(this)
        if (page.isAttachedToWindow) onViewAttachedToWindow(page)
    }

    fun include(body: LinearLayout) {
        groups.add(body)
    }

    override fun onViewAttachedToWindow(view: View) {
        val parent = generateSequence(view.parent) { it.parent }.filterIsInstance<ScrollView>().firstOrNull()
        scroller = parent ?: return
        observer = view.viewTreeObserver.also {
            it.addOnScrollChangedListener(this)
            it.addOnGlobalLayoutListener(this)
        }
    }

    override fun onViewDetachedFromWindow(view: View) {
        observer?.takeIf { it.isAlive }?.let {
            it.removeOnScrollChangedListener(this)
            it.removeOnGlobalLayoutListener(this)
        }
        observer = null
        scroller = null
        moved.forEach(::reset)
        moved.clear()
        previouslyMoved.clear()
    }

    override fun onScrollChanged() = positionRows()
    override fun onGlobalLayout() = positionRows()

    private fun positionRows() {
        val viewport = scroller ?: return
        previouslyMoved.clear()
        previouslyMoved.addAll(moved)
        moved.clear()
        if (ValueAnimator.areAnimatorsEnabled() && viewport.getLocalVisibleRect(viewportBounds)) {
            viewport.getLocationInWindow(viewportLocation)
            val top = viewportLocation[1].toFloat()
            val bottom = top + viewportBounds.height()
            val center = (top + bottom) / 2f
            groups.forEach { body ->
                if (!body.isShown || !body.getLocalVisibleRect(visible)) return@forEach
                body.getLocationInWindow(groupLocation)
                val origin = groupLocation[1]
                var index = firstVisibleChild(body, top - origin)
                while (index < body.childCount) {
                    val card = body.getChildAt(index++)
                    if (origin + card.top >= bottom) break
                    if (card !is ServerSwipeRow || card.height == 0) continue
                    val position = origin + (card.top + card.bottom) / 2f
                    val distance = ((position - center) / travel).coerceIn(-1f, 1f)
                    val amount = abs(distance)
                    card.translationX = amount * shift * if (body.layoutDirection == View.LAYOUT_DIRECTION_RTL) -1 else 1
                    card.rotation = distance * 1.35f
                    card.scaleX = 1f - amount * .035f
                    moved.add(card)
                }
            }
        }
        previouslyMoved.forEach { if (it !in moved) reset(it) }
    }

    private fun firstVisibleChild(group: LinearLayout, top: Float): Int {
        var start = 0
        var end = group.childCount
        while (start < end) {
            val middle = (start + end) / 2
            if (group.getChildAt(middle).bottom < top) start = middle + 1 else end = middle
        }
        return start
    }

    private fun reset(view: View) {
        view.translationX = 0f
        view.rotation = 0f
        view.scaleX = 1f
    }
}
