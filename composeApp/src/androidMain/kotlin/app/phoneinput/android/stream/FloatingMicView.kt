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
    private var lastFrame = 0L
    private var waveStart = 0f
    private var voice = 0f
    private var radius = 0
    private var cx = 0
    private var cy = 0
    private var visibleWidth = 0
    private var visibleHeight = 0
    private var artLeft = 0
    private var artRight = 0
    private var hitLeft = 0
    private var hitRight = 0
    private var edgeHitTarget = false
    private val circle = Path()
    private val clip = Region()
    private val touches = Region()
    private var gestureExclusion = Rect()

    fun setState(disabled: Boolean, live: Boolean) {
        if (this.disabled == disabled && this.live == live) return
        this.disabled = disabled
        this.live = live
        if (live) {
            started = SystemClock.uptimeMillis()
            lastFrame = started
            waveStart = 0f
            voice = 0f
        }
        invalidate()
    }

    fun position(frame: FloatingMicFrame) {
        if (cx == frame.localCenterX && cy == frame.localCenterY && visibleWidth == frame.width &&
            visibleHeight == frame.height && radius == frame.radius && edgeHitTarget == frame.edgeHitTarget &&
            artLeft == frame.artLeft && artRight == frame.artRight &&
            hitLeft == frame.hitLeft && hitRight == frame.hitRight) return
        val touchChanged = cx != frame.localCenterX || cy != frame.localCenterY || radius != frame.radius ||
            edgeHitTarget != frame.edgeHitTarget || hitLeft != frame.hitLeft || hitRight != frame.hitRight
        hitLeft = frame.hitLeft
        hitRight = frame.hitRight
        radius = frame.radius
        cx = frame.localCenterX
        cy = frame.localCenterY
        visibleWidth = frame.width
        visibleHeight = frame.height
        artLeft = frame.artLeft
        artRight = frame.artRight
        edgeHitTarget = frame.edgeHitTarget
        if (touchChanged && isAttachedToWindow && width == visibleWidth && height == visibleHeight) updateTouches()
        invalidate()
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        updateTouches()
    }

    /** 贴边只保留一个球径的方形热区，透明画布不拦截触摸或返回手势。 */
    private fun updateTouches() {
        val top = (cy - radius).coerceAtLeast(0)
        val bottom = (cy + radius).coerceAtMost(height)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val left = hitLeft
            val right = hitRight
            if (gestureExclusion.left != left || gestureExclusion.top != top ||
                gestureExclusion.right != right || gestureExclusion.bottom != bottom) {
                // 不原地修改已交给系统的矩形，否则新旧列表可能比较相等。
                gestureExclusion = Rect(left, top, right, bottom)
                systemGestureExclusionRects = listOf(gestureExclusion)
            }
        }
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return
        if (edgeHitTarget) {
            touches.set(hitLeft, top, hitRight, bottom)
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
        val now = if (animate) SystemClock.uptimeMillis() else started
        val seconds = if (animate) (now - started) / 1000f else FloatingMicArt.WAVE_SECONDS
        if (animate) {
            // 用真实帧间隔平滑电平，快起慢落，避免高刷屏上抖动。
            val target = ((StreamController.state.value.levelDb + 52f) / 36f).coerceIn(0f, 1f)
            val tau = if (target > voice) 42f else 180f
            voice += (target - voice) * (1f - kotlin.math.exp((lastFrame - now) / tau))
            lastFrame = now
            // 每次收音先起一圈，上一圈消散后有声音才续波。
            if (seconds - waveStart >= FloatingMicArt.WAVE_SECONDS && target > 0.2f) waveStart = seconds
        }
        val waveAge = if (animate) seconds - waveStart else FloatingMicArt.WAVE_SECONDS
        // 光晕占整张画布，音波仍对齐可见的半球。
        val offset = if (edgeHitTarget) ((hitLeft + hitRight) / 2f - cx) / (2f * scale) else 0f
        canvas.save()
        canvas.clipRect(artLeft, 0, artRight, visibleHeight)
        canvas.translate(cx.toFloat(), cy.toFloat())
        canvas.scale(scale, scale)
        holder.drawInto(canvas) { art.draw(this, offset, disabled, live, seconds, voice, waveAge) }
        canvas.restore()
        if (animate) postInvalidateOnAnimation()
    }
}
