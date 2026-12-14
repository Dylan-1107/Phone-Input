package app.phoneinput.android.stream

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.Path
import android.graphics.Rect
import android.graphics.Region
import android.os.Build
import android.os.SystemClock
import android.view.View
import androidx.compose.ui.graphics.CanvasHolder
import app.phoneinput.ui.FloatingMicArt

internal open class FloatingMicView(context: Context) : View(context) {
    private val art = FloatingMicArt()
    private val holder = CanvasHolder()
    private var disabled = false
    private var live = false
    private var started = 0L
    private var radius = 0
    private var cx = 0
    private var cy = 0
    private var visibleWidth = 0
    private var visibleHeight = 0
    private var artLeft = 0
    private var artRight = 0
    private var edgeHitTarget = false
    private val circle = Path()
    private val clip = Region()
    private val touches = Region()
    private var gestureExclusion = Rect()

    fun setState(disabled: Boolean, live: Boolean) {
        if (this.disabled == disabled && this.live == live) return
        this.disabled = disabled
        this.live = live
        if (live) started = SystemClock.uptimeMillis()
        invalidate()
    }

    fun position(frame: FloatingMicFrame) {
        if (cx == frame.localCenterX && cy == frame.localCenterY && visibleWidth == frame.width &&
            visibleHeight == frame.height && radius == frame.radius && edgeHitTarget == frame.edgeHitTarget &&
            artLeft == frame.artLeft && artRight == frame.artRight) return
        radius = frame.radius
        cx = frame.localCenterX
        cy = frame.localCenterY
        visibleWidth = frame.width
        visibleHeight = frame.height
        artLeft = frame.artLeft
        artRight = frame.artRight
        edgeHitTarget = frame.edgeHitTarget
        if (isAttachedToWindow && width == visibleWidth && height == visibleHeight) updateTouches()
        invalidate()
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        updateTouches()
    }

    /** 用布局后的本地坐标声明豁免。贴边整窗可点，展开后仍让圆角和光晕透传。 */
    private fun updateTouches() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val left = if (edgeHitTarget) 0 else (cx - radius).coerceAtLeast(0)
            val top = (cy - radius).coerceAtLeast(0)
            val right = if (edgeHitTarget) width else (cx + radius).coerceAtMost(width)
            val bottom = (cy + radius).coerceAtMost(height)
            if (gestureExclusion.left != left || gestureExclusion.top != top ||
                gestureExclusion.right != right || gestureExclusion.bottom != bottom) {
                // 不原地修改已交给系统的矩形，否则新旧列表可能比较相等。
                gestureExclusion = Rect(left, top, right, bottom)
                systemGestureExclusionRects = listOf(gestureExclusion)
            }
        }
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return
        if (edgeHitTarget) {
            touches.set(0, 0, width, height)
        } else {
            circle.rewind()
            circle.addCircle(cx.toFloat(), cy.toFloat(), radius.toFloat(), Path.Direction.CW)
            clip.set(0, 0, width, height)
            touches.setPath(circle, clip)
        }
        rootSurfaceControl?.setTouchableRegion(touches)
    }

    override fun onDraw(canvas: Canvas) {
        val scale = radius / 28f
        val animate = live && ValueAnimator.areAnimatorsEnabled()
        val seconds = if (animate) (SystemClock.uptimeMillis() - started) / 1000f else 0.42f
        val offset = if (live) 0f else ((artLeft + artRight) / 2f - cx) / scale
        canvas.save()
        canvas.clipRect(artLeft, 0, artRight, visibleHeight)
        canvas.translate(cx.toFloat(), cy.toFloat())
        canvas.scale(scale, scale)
        holder.drawInto(canvas) { art.draw(this, offset, disabled, live, seconds) }
        canvas.restore()
        if (animate) postInvalidateOnAnimation()
    }
}
