package com.workstamp.camera.ui.camera

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.util.AttributeSet
import android.view.View

/**
 * 轻量级 3×3 相机取景辅助九宫格（受设置「取景辅助九宫格」开关控制）。
 */
class GridOverlayView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0,
) : View(context, attrs, defStyleAttr) {

    private val linePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0x4DFFFFFF
        strokeWidth = 1.5f
        style = Paint.Style.STROKE
    }

    init {
        isClickable = false
        isFocusable = false
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 0f || h <= 0f) return

        val thirdW = w / 3f
        val thirdH = h / 3f
        canvas.drawLine(thirdW, 0f, thirdW, h, linePaint)
        canvas.drawLine(thirdW * 2f, 0f, thirdW * 2f, h, linePaint)
        canvas.drawLine(0f, thirdH, w, thirdH, linePaint)
        canvas.drawLine(0f, thirdH * 2f, w, thirdH * 2f, linePaint)
    }
}
