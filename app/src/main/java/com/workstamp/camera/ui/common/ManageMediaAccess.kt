package com.workstamp.camera.ui.common

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.MediaStore
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.activity.result.contract.ActivityResultContracts
import com.workstamp.camera.R
import com.workstamp.camera.utils.AppLogger

/**
 * Android 12+「媒体管理」(MANAGE_MEDIA) 特殊权限：授予后 MediaStore.createDeleteRequest 静默通过，不再弹系统确认框。
 *
 * 只能由用户在系统设置中开启；首次删除非本应用照片时引导一次，之后不再打扰。
 * 须在 Activity 构造期（字段初始化）创建，以便注册返回结果回调。
 */
class ManageMediaAccess(private val activity: ComponentActivity) {

    private var afterSettings: (() -> Unit)? = null

    private val settingsLauncher = activity.registerForActivityResult(
        ActivityResultContracts.StartActivityForResult(),
    ) {
        AppLogger.i(TAG, "从媒体管理设置页返回，已授权=${isGranted(activity)}")
        val proceed = afterSettings
        afterSettings = null
        if (proceed != null) {
            proceed()
        } else {
            // 设置页停留期间页面被重建，待删照片已丢失，提示用户重新发起而不是静默无响应
            AppToast.show(
                activity,
                activity.getString(R.string.delete_retry_after_settings),
                AppToast.Type.WARNING,
                bottomExtraDp = 96,
            )
        }
    }

    /** 系统删除请求是否会静默通过。 */
    fun isGranted(): Boolean = isGranted(activity)

    /** 尚未授予且从未引导过时返回 true。 */
    fun shouldOfferGuide(): Boolean =
        Build.VERSION.SDK_INT >= Build.VERSION_CODES.S &&
            !isGranted() &&
            !prefs(activity).getBoolean(KEY_GUIDE_SHOWN, false)

    /** 弹出一次性引导；无论用户开启与否，最后都会执行 [proceed]（授予后它将静默完成）。 */
    fun offerGuide(proceed: () -> Unit) {
        prefs(activity).edit().putBoolean(KEY_GUIDE_SHOWN, true).apply()
        DeleteConfirmDialog.showManageMediaGuide(
            activity,
            onOpen = {
                val intent = Intent(Settings.ACTION_REQUEST_MANAGE_MEDIA, Uri.parse("package:${activity.packageName}"))
                afterSettings = proceed
                runCatching { settingsLauncher.launch(intent) }.onFailure {
                    AppLogger.w(TAG, "无法打开媒体管理设置页", it)
                    afterSettings = null
                    proceed()
                }
            },
            onSkip = proceed,
        )
    }

    companion object {
        private const val TAG = "ManageMedia"
        private const val PREFS = "manage_media"
        private const val KEY_GUIDE_SHOWN = "guide_shown"

        fun isGranted(context: Context): Boolean =
            Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && MediaStore.canManageMedia(context)

        private fun prefs(context: Context) = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
    }
}
