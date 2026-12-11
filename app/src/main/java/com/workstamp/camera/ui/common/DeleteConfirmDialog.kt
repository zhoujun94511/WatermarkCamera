package com.workstamp.camera.ui.common

import android.app.Activity
import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import androidx.appcompat.app.AlertDialog
import com.workstamp.camera.R
import com.workstamp.camera.databinding.DialogConfirmDeleteBinding

/** 应用内统一风格的确认框（删除确认、媒体管理引导共用同一布局）。 */
object DeleteConfirmDialog {

    fun show(activity: Activity, count: Int, onConfirm: () -> Unit) {
        val title = if (count > 1) {
            activity.resources.getQuantityString(R.plurals.delete_confirm_title_multi, count, count)
        } else {
            activity.getString(R.string.preview_delete_confirm_title)
        }
        showDialog(
            activity = activity,
            title = title,
            message = activity.getString(R.string.preview_delete_confirm_message),
            confirmText = activity.getString(R.string.preview_delete_confirm_ok),
            destructive = true,
            onConfirm = onConfirm,
            onSecondary = null,
        )
    }

    /** 引导开启「媒体管理」；返回键/点外部视同暂不开启，保证删除流程继续。 */
    fun showManageMediaGuide(activity: Activity, onOpen: () -> Unit, onSkip: () -> Unit) {
        showDialog(
            activity = activity,
            title = activity.getString(R.string.manage_media_guide_title),
            message = activity.getString(R.string.manage_media_guide_message),
            confirmText = activity.getString(R.string.manage_media_guide_open),
            secondaryText = activity.getString(R.string.manage_media_guide_skip),
            destructive = false,
            onConfirm = onOpen,
            onSecondary = onSkip,
        )
    }

    private fun showDialog(
        activity: Activity,
        title: String,
        message: String,
        confirmText: String,
        destructive: Boolean,
        onConfirm: () -> Unit,
        onSecondary: (() -> Unit)?,
        secondaryText: String? = null,
    ) {
        val binding = DialogConfirmDeleteBinding.inflate(activity.layoutInflater)
        binding.tvDialogTitle.text = title
        binding.tvDialogMessage.text = message
        binding.btnDialogConfirm.text = confirmText
        if (!destructive) binding.btnDialogConfirm.setBackgroundResource(R.drawable.bg_segment_btn_selected)
        if (secondaryText != null) binding.btnDialogCancel.text = secondaryText

        val dialog = AlertDialog.Builder(activity)
            .setView(binding.root)
            .create()
        dialog.window?.setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
        var handled = false
        binding.btnDialogCancel.setOnClickListener {
            handled = true
            dialog.dismiss()
            onSecondary?.invoke()
        }
        binding.btnDialogConfirm.setOnClickListener {
            handled = true
            dialog.dismiss()
            onConfirm()
        }
        if (onSecondary != null) {
            dialog.setOnDismissListener { if (!handled) onSecondary() }
        }
        dialog.show()
    }
}
