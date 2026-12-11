package com.workstamp.camera.ui.camera

import android.content.Context
import android.util.AttributeSet
import android.view.MotionEvent
import android.view.ViewConfiguration
import android.widget.LinearLayout
import kotlin.math.abs

/**
 * 焦距快捷档位胶囊条容器：
 * - 单击子档位（0.6× / 1× / 2× / 4×）时透传给子 View 触发精准切换；
 * - 在胶囊条任意位置左右横向滑动超过 touchSlop 时拦截事件，驱动连续平滑变焦。
 */
class ZoomTrackLayout @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0,
) : LinearLayout(context, attrs, defStyleAttr) {

    var onHorizontalDragStart: (() -> Unit)? = null
    var onHorizontalDrag: ((deltaX: Float) -> Unit)? = null
    var onHorizontalDragEnd: (() -> Unit)? = null

    private val touchSlop = ViewConfiguration.get(context).scaledTouchSlop
    private var downX = 0f
    private var downY = 0f
    private var lastX = 0f
    private var isDragging = false

    override fun onInterceptTouchEvent(ev: MotionEvent): Boolean {
        when (ev.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                downX = ev.x
                downY = ev.y
                lastX = ev.x
                isDragging = false
            }
            MotionEvent.ACTION_MOVE -> {
                val dx = abs(ev.x - downX)
                val dy = abs(ev.y - downY)
                if (dx > touchSlop && dx > dy) {
                    isDragging = true
                    lastX = ev.x
                    parent?.requestDisallowInterceptTouchEvent(true)
                    onHorizontalDragStart?.invoke()
                    return true
                }
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                isDragging = false
            }
        }
        return super.onInterceptTouchEvent(ev)
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                downX = event.x
                downY = event.y
                lastX = event.x
                return true
            }
            MotionEvent.ACTION_MOVE -> {
                if (!isDragging) {
                    val dx = abs(event.x - downX)
                    val dy = abs(event.y - downY)
                    if (dx > touchSlop && dx > dy) {
                        isDragging = true
                        lastX = event.x
                        parent?.requestDisallowInterceptTouchEvent(true)
                        onHorizontalDragStart?.invoke()
                    }
                }
                if (isDragging) {
                    val deltaX = event.x - lastX
                    lastX = event.x
                    if (deltaX != 0f) {
                        onHorizontalDrag?.invoke(deltaX)
                    }
                    return true
                }
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                if (isDragging) {
                    isDragging = false
                    parent?.requestDisallowInterceptTouchEvent(false)
                    onHorizontalDragEnd?.invoke()
                    return true
                }
            }
        }
        return super.onTouchEvent(event)
    }
}
