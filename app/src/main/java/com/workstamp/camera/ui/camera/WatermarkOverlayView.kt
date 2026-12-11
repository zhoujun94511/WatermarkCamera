package com.workstamp.camera.ui.camera

import android.content.Context
import android.graphics.Canvas
import android.util.AttributeSet
import android.view.View
import com.workstamp.camera.watermark.WatermarkConfig
import com.workstamp.camera.watermark.WatermarkLayouts

/**
 * 取景实时水印：用与成片相同的绘制器按取景区域尺寸绘制，所见即所得。
 * 页面固定竖屏，横持时成片为横图，这里按持机方向旋转画布，使水印落在横向照片对应的角上且文字正向可读。
 */
class WatermarkOverlayView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0,
) : View(context, attrs, defStyleAttr) {

    private var config: WatermarkConfig? = null
    private var orientationDegrees: Int = 0
    private var pendingDegrees: Int = 0
    private var contentInsetTop: Int = 0
    private var contentInsetBottom: Int = 0

    init {
        isClickable = false
        isFocusable = false
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
    }

    fun setConfig(value: WatermarkConfig) {
        if (value == config) return
        config = value
        invalidate()
    }

    /**
     * 宽幅取景时操作栏浮在画面上。这里按屏幕上的顶栏、底栏高度留出可见区，
     * 只平移绘制原点，不缩小取景宽度，字号仍按成片的短边计算。
     */
    fun setContentInsets(topPx: Int, bottomPx: Int) {
        val top = topPx.coerceAtLeast(0)
        val bottom = bottomPx.coerceAtLeast(0)
        if (top == contentInsetTop && bottom == contentInsetBottom) return
        contentInsetTop = top
        contentInsetBottom = bottom
        invalidate()
    }

    /**
     * [degrees] 为设备顺时针旋转角（0 / 90 / 180 / 270），与 CameraController 一致。
     * 可见时先淡出、换到新方向的角再淡入，避免水印瞬间跳角；连续转向时以最后一次为准。
     */
    fun setOrientationDegrees(degrees: Int) {
        val normalized = ((degrees % 360) + 360) % 360
        if (normalized == pendingDegrees) return
        pendingDegrees = normalized
        animate().cancel()
        if (!isShown || width == 0 || config == null) {
            applyOrientation(normalized)
            alpha = 1f
            return
        }
        animate().alpha(0f).setDuration(ROTATE_FADE_MS).withEndAction {
            applyOrientation(pendingDegrees)
            animate().alpha(1f).setDuration(ROTATE_FADE_MS).start()
        }.start()
    }

    private fun applyOrientation(degrees: Int) {
        if (degrees == orientationDegrees) return
        orientationDegrees = degrees
        invalidate()
    }

    override fun onDetachedFromWindow() {
        animate().cancel()
        alpha = 1f
        applyOrientation(pendingDegrees)
        super.onDetachedFromWindow()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val cfg = config ?: return
        val w = width
        val h = height
        if (w <= 0 || h <= 0) return

        val save = canvas.save()
        // 设备顺时针转了多少，画布就逆时针转回多少：成片的「上」在屏幕上对应的方向
        val (photoW, photoH) = when (orientationDegrees) {
            90 -> {
                canvas.translate(0f, h.toFloat())
                canvas.rotate(-90f)
                h to w
            }
            180 -> {
                canvas.translate(w.toFloat(), h.toFloat())
                canvas.rotate(180f)
                w to h
            }
            270 -> {
                canvas.translate(w.toFloat(), 0f)
                canvas.rotate(90f)
                h to w
            }
            else -> w to h
        }
        val (dx, dy, drawW, drawH) = visibleFrame(photoW, photoH)
        if (drawW > 0 && drawH > 0) {
            canvas.translate(dx, dy)
            WatermarkLayouts.painterFor(cfg.template).render(canvas, drawW, drawH, cfg)
        }
        canvas.restoreToCount(save)
    }

    /**
     * 旋转之后的照片坐标系里，顶栏和底栏各自挡住的那一条。
     * 竖持只缩短高度，横持只缩短照片宽度，短边不变，字号与成片一致。
     */
    private fun visibleFrame(photoW: Int, photoH: Int): VisibleFrame {
        val top = contentInsetTop
        val bottom = contentInsetBottom
        return when (orientationDegrees) {
            90 -> VisibleFrame(bottom.toFloat(), 0f, photoW - top - bottom, photoH)
            180 -> VisibleFrame(0f, bottom.toFloat(), photoW, photoH - top - bottom)
            270 -> VisibleFrame(top.toFloat(), 0f, photoW - top - bottom, photoH)
            else -> VisibleFrame(0f, top.toFloat(), photoW, photoH - top - bottom)
        }
    }

    private data class VisibleFrame(val dx: Float, val dy: Float, val width: Int, val height: Int)

    private companion object {
        /** 淡出、淡入各一段，合计约 250ms。 */
        const val ROTATE_FADE_MS = 125L
    }
}
