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
    private val circle = Path()
    private val clip = Region()
    private val touches = Region()
    private val gestureExclusion = Rect()
    private val gestureExclusions = listOf(gestureExclusion)

    fun setState(disabled: Boolean, live: Boolean) {
        if (this.disabled == disabled && this.live == live) return
        this.disabled = disabled
        this.live = live
        if (live) started = SystemClock.uptimeMillis()
        invalidate()
    }

    fun position(frame: FloatingMicFrame) {
        if (cx == frame.localCenterX && cy == frame.localCenterY && visibleWidth == frame.width &&
            visibleHeight == frame.height && radius == frame.radius) return
        radius = frame.radius
        cx = frame.localCenterX
        cy = frame.localCenterY
        visibleWidth = frame.width
        visibleHeight = frame.height
        if (isAttachedToWindow) updateTouches()
        invalidate()
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        updateTouches()
    }

    /** 旧系统靠实际窗宽裁掉隐藏的一半，Android 13 起透明圆角和光晕也不拦截。 */
    private fun updateTouches() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val left = (cx - radius).coerceAtLeast(0)
            val top = (cy - radius).coerceAtLeast(0)
            val right = (cx + radius).coerceAtMost(visibleWidth)
            val bottom = (cy + radius).coerceAtMost(visibleHeight)
            if (gestureExclusion.left != left || gestureExclusion.top != top ||
                gestureExclusion.right != right || gestureExclusion.bottom != bottom) {
                gestureExclusion.set(left, top, right, bottom)
                systemGestureExclusionRects = gestureExclusions
            }
        }
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return
        circle.rewind()
        circle.addCircle(cx.toFloat(), cy.toFloat(), radius.toFloat(), Path.Direction.CW)
        clip.set(0, 0, visibleWidth, visibleHeight)
        touches.setPath(circle, clip)
        rootSurfaceControl?.setTouchableRegion(touches)
    }

    override fun onDraw(canvas: Canvas) {
        val scale = radius / 28f
        val animate = live && ValueAnimator.areAnimatorsEnabled()
        val seconds = if (animate) (SystemClock.uptimeMillis() - started) / 1000f else 0.42f
        val offset = if (live) 0f else (visibleWidth / 2f - cx) / scale
        canvas.save()
        canvas.translate(cx.toFloat(), cy.toFloat())
        canvas.scale(scale, scale)
        holder.drawInto(canvas) { art.draw(this, offset, disabled, live, seconds) }
        canvas.restore()
        if (animate) postInvalidateOnAnimation()
    }
}
