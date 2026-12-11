package com.workstamp.camera.ui.common

import android.Manifest
import android.content.Intent
import android.net.Uri
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.activity.result.contract.ActivityResultContracts
import com.workstamp.camera.R
import com.workstamp.camera.utils.PermissionUtils

/**
 * Android 8.0~9.0（API 26~28）删除相册照片前需先持有 WRITE_EXTERNAL_STORAGE，否则 MediaStore 删除会被拒绝。
 *
 * 须在 Activity 构造期（字段初始化）创建，以便注册返回结果回调。
 */
class LegacyDeleteAccess(private val activity: ComponentActivity) {

    private var pendingAction: (() -> Unit)? = null

    private val launcher = activity.registerForActivityResult(
        ActivityResultContracts.RequestPermission(),
    ) { granted ->
        val action = pendingAction
        pendingAction = null
        if (granted) {
            action?.invoke()
        } else {
            val permanentlyDenied = !activity.shouldShowRequestPermissionRationale(
                Manifest.permission.WRITE_EXTERNAL_STORAGE,
            )
            AppToast.show(
                activity = activity,
                message = activity.getString(R.string.delete_storage_permission_needed),
                type = AppToast.Type.WARNING,
                bottomExtraDp = 96,
                onClick = if (permanentlyDenied) ({ openAppSettings() }) else null,
            )
        }
    }

    fun runWithAccess(action: () -> Unit) {
        if (!PermissionUtils.needsLegacyStoragePermission() || PermissionUtils.hasLegacyStoragePermission(activity)) {
            action()
            return
        }
        pendingAction = action
        launcher.launch(Manifest.permission.WRITE_EXTERNAL_STORAGE)
    }

    private fun openAppSettings() {
        runCatching {
            activity.startActivity(
                Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:${activity.packageName}")),
            )
        }
    }
}
