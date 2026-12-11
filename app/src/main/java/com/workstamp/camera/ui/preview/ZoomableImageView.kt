package com.workstamp.camera.ui.preview

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Matrix
import android.graphics.RectF
import android.graphics.drawable.Drawable
import android.util.AttributeSet
import android.view.GestureDetector
import android.view.MotionEvent
import android.view.ScaleGestureDetector
import android.view.animation.DecelerateInterpolator
import androidx.appcompat.widget.AppCompatImageView
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/**
 * 大图预览专用图片控件：默认完整显示（等同 fitCenter，水印不被裁切），支持双指缩放、
 * 双击在「完整显示 ↔ 铺满屏幕」间切换、放大后拖动平移；单击通过 [onSingleTap] 回调。
 *
 * 放大状态下拖到图片左右边缘后继续拖动，会把事件交还给外层翻页 RecyclerView。
 */
class ZoomableImageView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0,
) : AppCompatImageView(context, attrs, defStyleAttr) {

    var onSingleTap: (() -> Unit)? = null

    private val drawMatrix = Matrix()
    private val values = FloatArray(9)
    private val tmpRect = RectF()
    private var baseScale = 1f
    private var animator: ValueAnimator? = null

    /** 相对「完整显示」的缩放倍数，1 = 未放大。 */
    val zoom: Float
        get() {
            drawMatrix.getValues(values)
            return if (baseScale > 0f) values[Matrix.MSCALE_X] / baseScale else 1f
        }

    val isZoomed: Boolean
        get() = zoom > 1f + ZOOM_EPSILON

    private val scaleDetector = ScaleGestureDetector(
        context,
        object : ScaleGestureDetector.SimpleOnScaleGestureListener() {
            override fun onScale(detector: ScaleGestureDetector): Boolean {
                if (drawable == null) return false
                val target = (zoom * detector.scaleFactor).coerceIn(MIN_PINCH_ZOOM, MAX_ZOOM)
                val factor = target / zoom
                drawMatrix.postScale(factor, factor, detector.focusX, detector.focusY)
                fixTranslation()
                imageMatrix = drawMatrix
                return true
            }
        },
    )

    private val gestureDetector = GestureDetector(
        context,
        object : GestureDetector.SimpleOnGestureListener() {
            override fun onDown(e: MotionEvent): Boolean = true

            override fun onSingleTapConfirmed(e: MotionEvent): Boolean {
                onSingleTap?.invoke()
                return true
            }

            override fun onDoubleTap(e: MotionEvent): Boolean {
                if (drawable == null) return false
                val target = if (isZoomed) 1f else fillZoom()
                animateZoomTo(target, e.x, e.y)
                return true
            }

            override fun onScroll(e1: MotionEvent?, e2: MotionEvent, distanceX: Float, distanceY: Float): Boolean {
                if (!isZoomed || scaleDetector.isInProgress) return false
                val atEdge = !canPanHorizontally(distanceX)
                if (atEdge && abs(distanceX) > abs(distanceY)) {
                    // 已拖到边缘且以横向为主：交还外层翻页
                    parent?.requestDisallowInterceptTouchEvent(false)
                    return false
                }
                drawMatrix.postTranslate(-distanceX, -distanceY)
                fixTranslation()
                imageMatrix = drawMatrix
                return true
            }
        },
    )

    init {
        scaleType = ScaleType.MATRIX
    }

    override fun setImageDrawable(drawable: Drawable?) {
        super.setImageDrawable(drawable)
        // 父类构造期间（XML 带 src 时）会先回调本方法，此时成员尚未初始化
        @Suppress("SENSELESS_COMPARISON")
        if (drawMatrix != null) resetZoom()
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        resetZoom()
    }

    /** 恢复为完整显示（翻页、换图时调用）。 */
    fun resetZoom() {
        animator?.cancel()
        val d = drawable
        val vw = width.toFloat()
        val vh = height.toFloat()
        if (d == null || vw <= 0f || vh <= 0f || d.intrinsicWidth <= 0 || d.intrinsicHeight <= 0) {
            drawMatrix.reset()
            imageMatrix = drawMatrix
            return
        }
        val dw = d.intrinsicWidth.toFloat()
        val dh = d.intrinsicHeight.toFloat()
        baseScale = min(vw / dw, vh / dh)
        drawMatrix.setScale(baseScale, baseScale)
        drawMatrix.postTranslate((vw - dw * baseScale) / 2f, (vh - dh * baseScale) / 2f)
        imageMatrix = drawMatrix
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (drawable == null) return super.onTouchEvent(event)
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                animator?.cancel()
                // 已放大时先由自身处理拖动；未放大时允许外层直接翻页
                parent?.requestDisallowInterceptTouchEvent(isZoomed)
            }
            MotionEvent.ACTION_POINTER_DOWN -> parent?.requestDisallowInterceptTouchEvent(true)
        }
        scaleDetector.onTouchEvent(event)
        gestureDetector.onTouchEvent(event)
        if (event.actionMasked == MotionEvent.ACTION_UP || event.actionMasked == MotionEvent.ACTION_CANCEL) {
            if (zoom < 1f) animateZoomTo(1f, width / 2f, height / 2f)
        }
        return true
    }

    /** 铺满屏幕所需倍数（短边贴满会裁去另一方向）；与完整显示过于接近时退化为 2 倍。 */
    private fun fillZoom(): Float {
        val d = drawable ?: return DOUBLE_TAP_FALLBACK_ZOOM
        val fill = max(width.toFloat() / d.intrinsicWidth, height.toFloat() / d.intrinsicHeight) / baseScale
        return if (fill < MIN_FILL_ZOOM) DOUBLE_TAP_FALLBACK_ZOOM else fill.coerceAtMost(MAX_ZOOM)
    }

    private fun animateZoomTo(target: Float, focusX: Float, focusY: Float) {
        animator?.cancel()
        animator = ValueAnimator.ofFloat(zoom, target).apply {
            duration = ZOOM_ANIM_MS
            interpolator = DecelerateInterpolator()
            addUpdateListener { anim ->
                val factor = (anim.animatedValue as Float) / zoom
                drawMatrix.postScale(factor, factor, focusX, focusY)
                fixTranslation()
                imageMatrix = drawMatrix
            }
            start()
        }
    }

    private fun currentImageRect(): RectF? {
        val d = drawable ?: return null
        tmpRect.set(0f, 0f, d.intrinsicWidth.toFloat(), d.intrinsicHeight.toFloat())
        drawMatrix.mapRect(tmpRect)
        return tmpRect
    }

    /** distanceX > 0 表示手指向左拖（内容右移查看右侧）。 */
    private fun canPanHorizontally(distanceX: Float): Boolean {
        val rect = currentImageRect() ?: return false
        return if (distanceX > 0) rect.right > width + EDGE_SLOP_PX else rect.left < -EDGE_SLOP_PX
    }

    /** 图片小于视图的方向居中，大于视图的方向不允许露出空白。 */
    private fun fixTranslation() {
        val rect = currentImageRect() ?: return
        val vw = width.toFloat()
        val vh = height.toFloat()
        val dx = when {
            rect.width() <= vw -> (vw - rect.width()) / 2f - rect.left
            rect.left > 0f -> -rect.left
            rect.right < vw -> vw - rect.right
            else -> 0f
        }
        val dy = when {
            rect.height() <= vh -> (vh - rect.height()) / 2f - rect.top
            rect.top > 0f -> -rect.top
            rect.bottom < vh -> vh - rect.bottom
            else -> 0f
        }
        drawMatrix.postTranslate(dx, dy)
    }

    override fun onDetachedFromWindow() {
        // 翻页滑出后 RecyclerView 会缓存并原样复用本页而不重新绑定，离屏即复位
        resetZoom()
        super.onDetachedFromWindow()
    }

    private companion object {
        const val MAX_ZOOM = 5f
        const val MIN_PINCH_ZOOM = 0.8f
        const val MIN_FILL_ZOOM = 1.2f
        const val DOUBLE_TAP_FALLBACK_ZOOM = 2f
        const val ZOOM_EPSILON = 0.01f
        const val ZOOM_ANIM_MS = 220L
        const val EDGE_SLOP_PX = 1f
    }
}
