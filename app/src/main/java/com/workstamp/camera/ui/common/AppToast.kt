package com.workstamp.camera.ui.common

import android.app.Activity
import android.view.Gravity
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.TextView
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import com.workstamp.camera.R

/**
 * 全应用统一深色高对比胶囊 Toast：
 * - 悬停底部安全区上方 24dp（或指定偏移），2.5 秒自动收起；
 * - 兼容 Android 11+（不使用已弃用的 Toast.setView）；
 * - 支持成功（绿）、信息（蓝）、警告（琥珀）、错误（红）四种语义徽章。
 */
object AppToast {

    enum class Type {
        SUCCESS,
        INFO,
        WARNING,
        ERROR,
    }

    private const val AUTO_HIDE_MS = 2_500L
    private const val ENTER_MS = 200L
    private const val EXIT_MS = 150L
    private const val TAG_VIEW_ID = "wc_unified_app_toast"

    fun show(
        activity: Activity,
        message: String,
        type: Type = Type.SUCCESS,
        bottomExtraDp: Int = 24,
        onClick: (() -> Unit)? = null,
    ) {
        if (activity.isFinishing || activity.isDestroyed || message.isBlank()) return
        val contentRoot = activity.findViewById<ViewGroup>(android.R.id.content) ?: return

        // 移除同页面正在展示的旧 Toast
        val existing = contentRoot.findViewWithTag<View>(TAG_VIEW_ID)
        if (existing != null) {
            (existing.getTag(R.id.appToastRoot) as? Runnable)?.let { existing.removeCallbacks(it) }
            existing.animate().cancel()
            contentRoot.removeView(existing)
        }

        val toastView = LayoutInflater.from(activity).inflate(R.layout.view_app_toast, contentRoot, false)
        toastView.tag = TAG_VIEW_ID

        val badge = toastView.findViewById<View>(R.id.toastBadge)
        val icon = toastView.findViewById<ImageView>(R.id.toastIcon)
        val text = toastView.findViewById<TextView>(R.id.toastMessage)

        when (type) {
            Type.SUCCESS -> {
                badge.setBackgroundResource(R.drawable.bg_toast_badge_success)
                icon.setImageResource(R.drawable.ic_toast_check)
            }
            Type.INFO -> {
                badge.setBackgroundResource(R.drawable.bg_toast_badge_info)
                icon.setImageResource(R.drawable.ic_location_pin)
            }
            Type.WARNING -> {
                badge.setBackgroundResource(R.drawable.bg_toast_badge_warning)
                icon.setImageResource(R.drawable.ic_toast_warning)
            }
            Type.ERROR -> {
                badge.setBackgroundResource(R.drawable.bg_toast_badge_error)
                icon.setImageResource(R.drawable.ic_toast_close)
            }
        }
        text.text = message

        val density = activity.resources.displayMetrics.density
        val horizontalMarginPx = (16 * density).toInt()
        val navInsetBottom = ViewCompat.getRootWindowInsets(contentRoot)
            ?.getInsets(WindowInsetsCompat.Type.systemBars())
            ?.bottom ?: 0
        val bottomMarginPx = navInsetBottom + (bottomExtraDp * density).toInt()

        val lp = FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.WRAP_CONTENT,
            FrameLayout.LayoutParams.WRAP_CONTENT,
            Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL,
        ).apply {
            leftMargin = horizontalMarginPx
            rightMargin = horizontalMarginPx
            bottomMargin = bottomMarginPx
        }

        if (onClick != null) {
            toastView.isClickable = true
            toastView.setOnClickListener {
                dismissView(contentRoot, toastView)
                onClick()
            }
        }

        toastView.alpha = 0f
        toastView.translationY = 16 * density
        contentRoot.addView(toastView, lp)

        toastView.animate()
            .alpha(1f)
            .translationY(0f)
            .setDuration(ENTER_MS)
            .start()

        val hideRunnable = Runnable { dismissView(contentRoot, toastView) }
        toastView.setTag(R.id.appToastRoot, hideRunnable)
        toastView.postDelayed(hideRunnable, AUTO_HIDE_MS)
    }

    private fun dismissView(parent: ViewGroup, toastView: View) {
        (toastView.getTag(R.id.appToastRoot) as? Runnable)?.let { toastView.removeCallbacks(it) }
        toastView.animate()
            .alpha(0f)
            .translationY(12f)
            .setDuration(EXIT_MS)
            .withEndAction {
                parent.removeView(toastView)
            }
            .start()
    }
}
