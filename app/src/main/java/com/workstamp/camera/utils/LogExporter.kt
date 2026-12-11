package com.workstamp.camera.utils

import android.Manifest
import android.app.ActivityManager
import android.app.ApplicationExitInfo
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraManager
import android.location.LocationManager
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.BatteryManager
import android.os.Build
import android.os.Environment
import android.os.PowerManager
import android.os.StatFs
import android.os.SystemClock
import android.provider.MediaStore
import androidx.core.content.ContextCompat
import androidx.core.content.FileProvider
import androidx.core.location.LocationManagerCompat
import com.workstamp.camera.BuildConfig
import com.workstamp.camera.R
import java.io.File
import java.io.Writer
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone

/**
 * 导出诊断日志：应用版本 + 设备/运行环境概况 + 全部滚动日志（旧到新）合并为单个 txt，
 * 放在 cache/[EXPORT_DIR] 下供 [FileProvider] 分享。
 *
 * 不采集 IMEI、账号、经纬度等个人标识，只记录分析问题所需的软硬件环境与授权状态。
 */
object LogExporter {

    private const val TAG = "LogExporter"
    const val EXPORT_DIR = "log_export"
    private const val MAX_EXIT_REASONS = 5

    /** 生成报告文件；须在后台线程调用。 */
    fun export(context: Context): File {
        val app = context.applicationContext
        AppLogger.i(TAG, "开始导出日志")
        AppLogger.flush()

        val dir = File(app.cacheDir, EXPORT_DIR).apply { mkdirs() }
        dir.listFiles()?.forEach { it.delete() }

        val now = System.currentTimeMillis()
        val stamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date(now))
        val out = File(dir, "WatermarkCamera_log_v${BuildConfig.VERSION_NAME}_$stamp.txt")
        out.bufferedWriter(Charsets.UTF_8).use { writer ->
            writeReport(writer, collectInfo(app, now), AppLogger.logFiles().asReversed())
        }
        return out
    }

    fun shareIntent(context: Context, file: File): Intent {
        val uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", file)
        val send = Intent(Intent.ACTION_SEND).apply {
            type = "text/plain"
            putExtra(Intent.EXTRA_STREAM, uri)
            putExtra(Intent.EXTRA_SUBJECT, file.name)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        return Intent.createChooser(send, context.getString(R.string.log_export_share_title))
    }

    /** [sections] 为「分组名 → 键值行」；[logFiles] 需按旧到新传入。 */
    internal fun writeReport(writer: Writer, sections: List<Pair<String, List<Pair<String, String>>>>, logFiles: List<File>) {
        writer.appendLine("水印相机 诊断报告")
        for ((title, rows) in sections) {
            writer.appendLine()
            writer.appendLine("## $title")
            val width = rows.maxOfOrNull { displayWidth(it.first) } ?: 0
            for ((key, value) in rows) {
                writer.append(key).append(" ".repeat(width - displayWidth(key))).append(" : ").appendLine(value)
            }
        }
        writer.appendLine()
        writer.appendLine("## 运行日志（共${logFiles.size}个文件，按时间从旧到新）")
        if (logFiles.isEmpty()) writer.appendLine("（暂无日志文件）")
        for (file in logFiles) {
            writer.appendLine()
            writer.appendLine("----- ${file.name}（${file.length()} 字节）-----")
            runCatching {
                file.bufferedReader(Charsets.UTF_8).use { it.copyTo(writer) }
            }.onFailure { writer.appendLine("（读取失败：${it.message}）") }
        }
    }

    private fun collectInfo(app: Context, now: Long): List<Pair<String, List<Pair<String, String>>>> = listOf(
        "导出信息" to listOf(
            "导出时间" to formatTime(now),
            "时区" to TimeZone.getDefault().id,
            "系统语言" to Locale.getDefault().toLanguageTag(),
        ),
        "应用信息" to safe { appInfo(app) },
        "设备信息" to safe { deviceInfo(app) },
        "运行状态" to safe { runtimeInfo(app) },
        "权限与定位" to safe { permissionInfo(app) },
        "摄像头" to safe { cameraInfo(app) },
        "最近进程退出记录" to safe { exitReasons(app) },
    )

    private fun appInfo(app: Context): List<Pair<String, String>> {
        val pm = app.packageManager
        val info = pm.getPackageInfo(app.packageName, 0)
        val code = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            info.longVersionCode
        } else {
            @Suppress("DEPRECATION") info.versionCode.toLong()
        }
        val installer = runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                pm.getInstallSourceInfo(app.packageName).installingPackageName
            } else {
                @Suppress("DEPRECATION") pm.getInstallerPackageName(app.packageName)
            }
        }.getOrNull()
        return listOf(
            "包名" to app.packageName,
            "版本" to "${info.versionName} ($code)",
            "构建类型" to BuildConfig.BUILD_TYPE,
            "目标SDK" to app.applicationInfo.targetSdkVersion.toString(),
            "首次安装" to formatTime(info.firstInstallTime),
            "最近更新" to formatTime(info.lastUpdateTime),
            "安装来源" to (installer ?: "未知"),
            "日志级别" to "控制台 ${AppLogger.level}，文件 ${AppLogger.fileLevel}",
        )
    }

    private fun deviceInfo(app: Context): List<Pair<String, String>> {
        val metrics = app.resources.displayMetrics
        val rows = mutableListOf(
            "厂商" to Build.MANUFACTURER,
            "品牌" to Build.BRAND,
            "型号" to Build.MODEL,
            "设备代号" to "${Build.DEVICE} / ${Build.PRODUCT}",
            "硬件平台" to Build.HARDWARE,
        )
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            rows += "芯片" to "${Build.SOC_MANUFACTURER} ${Build.SOC_MODEL}"
        }
        rows += listOf(
            "安卓版本" to "${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT})",
            "安全补丁" to Build.VERSION.SECURITY_PATCH,
            "系统版本" to Build.DISPLAY,
            "系统指纹" to Build.FINGERPRINT,
            "CPU架构" to Build.SUPPORTED_ABIS.joinToString(),
            "屏幕" to "${metrics.widthPixels}x${metrics.heightPixels} @${metrics.densityDpi}dpi",
            "字体缩放" to app.resources.configuration.fontScale.toString(),
        )
        return rows
    }

    private fun runtimeInfo(app: Context): List<Pair<String, String>> {
        val am = app.getSystemService(ActivityManager::class.java)
        val mem = ActivityManager.MemoryInfo().also { am.getMemoryInfo(it) }
        val rt = Runtime.getRuntime()
        val data = StatFs(Environment.getDataDirectory().path)
        val rows = mutableListOf(
            "内存" to "可用 ${mb(mem.availMem)} / 总计 ${mb(mem.totalMem)}${if (mem.lowMemory) "（内存紧张）" else ""}",
            "应用堆内存" to "已用 ${mb(rt.totalMemory() - rt.freeMemory())} / 上限 ${mb(rt.maxMemory())}",
            "存储" to "剩余 ${mb(data.availableBytes)} / 总计 ${mb(data.totalBytes)}",
            "开机时长" to "${SystemClock.elapsedRealtime() / 60_000} 分钟",
        )
        val battery = app.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
        if (battery != null) {
            val level = battery.getIntExtra(BatteryManager.EXTRA_LEVEL, -1)
            val scale = battery.getIntExtra(BatteryManager.EXTRA_SCALE, 100).coerceAtLeast(1)
            val temp = battery.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, 0) / 10f
            val plugged = battery.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0) != 0
            rows += "电池" to "${level * 100 / scale}% ${temp}°C${if (plugged) " 充电中" else ""}"
        }
        val pm = app.getSystemService(PowerManager::class.java)
        val thermal = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) "，温控等级=${pm.currentThermalStatus}" else ""
        rows += "省电模式" to "${if (pm.isPowerSaveMode) "开" else "关"}$thermal"
        rows += "网络" to networkType(app)
        return rows
    }

    private fun networkType(app: Context): String {
        val cm = app.getSystemService(ConnectivityManager::class.java) ?: return "未知"
        val caps = cm.getNetworkCapabilities(cm.activeNetwork) ?: return "无网络"
        val types = buildList {
            if (caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)) add("WiFi")
            if (caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR)) add("移动数据")
            if (caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET)) add("有线")
            if (caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN)) add("VPN")
        }
        val validated = caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)
        return "${types.ifEmpty { listOf("其他") }.joinToString("+")}，${if (validated) "可上网" else "未连通互联网"}"
    }

    private fun permissionInfo(app: Context): List<Pair<String, String>> {
        fun granted(permission: String) =
            if (ContextCompat.checkSelfPermission(app, permission) == PackageManager.PERMISSION_GRANTED) "已授权" else "未授权"

        val rows = mutableListOf(
            "相机权限" to granted(Manifest.permission.CAMERA),
            "精确定位" to granted(Manifest.permission.ACCESS_FINE_LOCATION),
            "大致定位" to granted(Manifest.permission.ACCESS_COARSE_LOCATION),
        )
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            rows += "读取图片" to granted(Manifest.permission.READ_MEDIA_IMAGES)
        } else {
            rows += "读取存储" to granted(Manifest.permission.READ_EXTERNAL_STORAGE)
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            rows += "部分照片访问" to granted(Manifest.permission.READ_MEDIA_VISUAL_USER_SELECTED)
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            rows += "媒体管理" to if (MediaStore.canManageMedia(app)) "已授权" else "未授权"
        }
        val lm = app.getSystemService(LocationManager::class.java)
        if (lm != null) {
            rows += "系统定位开关" to if (LocationManagerCompat.isLocationEnabled(lm)) "开" else "关"
            rows += "可用定位源" to lm.getProviders(true).joinToString().ifEmpty { "无" }
        }
        val gms = runCatching { app.packageManager.getPackageInfo("com.google.android.gms", 0).versionName }.getOrNull()
        rows += "谷歌服务" to (gms ?: "未安装")
        return rows
    }

    private fun cameraInfo(app: Context): List<Pair<String, String>> {
        val cm = app.getSystemService(CameraManager::class.java) ?: return listOf("摄像头" to "无法获取")
        return cm.cameraIdList.map { id ->
            val chars = cm.getCameraCharacteristics(id)
            val facing = when (chars.get(CameraCharacteristics.LENS_FACING)) {
                CameraCharacteristics.LENS_FACING_BACK -> "后置"
                CameraCharacteristics.LENS_FACING_FRONT -> "前置"
                CameraCharacteristics.LENS_FACING_EXTERNAL -> "外接"
                else -> "未知"
            }
            val level = when (chars.get(CameraCharacteristics.INFO_SUPPORTED_HARDWARE_LEVEL)) {
                CameraCharacteristics.INFO_SUPPORTED_HARDWARE_LEVEL_LEGACY -> "LEGACY"
                CameraCharacteristics.INFO_SUPPORTED_HARDWARE_LEVEL_LIMITED -> "LIMITED"
                CameraCharacteristics.INFO_SUPPORTED_HARDWARE_LEVEL_FULL -> "FULL"
                CameraCharacteristics.INFO_SUPPORTED_HARDWARE_LEVEL_3 -> "LEVEL_3"
                CameraCharacteristics.INFO_SUPPORTED_HARDWARE_LEVEL_EXTERNAL -> "EXTERNAL"
                else -> "?"
            }
            val physical = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                chars.physicalCameraIds.takeIf { it.isNotEmpty() }?.let { " 物理镜头=$it" }.orEmpty()
            } else {
                ""
            }
            "摄像头$id" to "$facing 硬件级别=$level$physical"
        }.ifEmpty { listOf("摄像头" to "无") }
    }

    private fun exitReasons(app: Context): List<Pair<String, String>> {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return listOf("退出记录" to "需要安卓11及以上")
        val am = app.getSystemService(ActivityManager::class.java)
        val exits = am.getHistoricalProcessExitReasons(app.packageName, 0, MAX_EXIT_REASONS)
        if (exits.isEmpty()) return listOf("退出记录" to "无")
        return exits.mapIndexed { index, exit ->
            val desc = exit.description?.takeIf { it.isNotBlank() }?.let { " - $it" }.orEmpty()
            "#${index + 1}" to "${formatTime(exit.timestamp)} ${exitReasonName(exit.reason)} " +
                "优先级=${exit.importance} 内存=${exit.pss}KB$desc"
        }
    }

    private fun exitReasonName(reason: Int): String = when (reason) {
        ApplicationExitInfo.REASON_EXIT_SELF -> "自行退出"
        ApplicationExitInfo.REASON_SIGNALED -> "被信号终止"
        ApplicationExitInfo.REASON_LOW_MEMORY -> "内存不足被回收"
        ApplicationExitInfo.REASON_CRASH -> "崩溃"
        ApplicationExitInfo.REASON_CRASH_NATIVE -> "原生崩溃"
        ApplicationExitInfo.REASON_ANR -> "无响应(ANR)"
        ApplicationExitInfo.REASON_INITIALIZATION_FAILURE -> "初始化失败"
        ApplicationExitInfo.REASON_PERMISSION_CHANGE -> "权限变更"
        ApplicationExitInfo.REASON_EXCESSIVE_RESOURCE_USAGE -> "资源占用过高"
        ApplicationExitInfo.REASON_USER_REQUESTED -> "用户请求结束"
        ApplicationExitInfo.REASON_USER_STOPPED -> "用户强行停止"
        ApplicationExitInfo.REASON_DEPENDENCY_DIED -> "依赖进程结束"
        ApplicationExitInfo.REASON_OTHER -> "系统其他原因"
        ApplicationExitInfo.REASON_FREEZER -> "后台冻结"
        ApplicationExitInfo.REASON_PACKAGE_STATE_CHANGE -> "应用状态变更"
        ApplicationExitInfo.REASON_PACKAGE_UPDATED -> "应用更新"
        else -> "未知($reason)"
    }

    private inline fun safe(block: () -> List<Pair<String, String>>): List<Pair<String, String>> =
        runCatching(block).getOrElse { listOf("采集失败" to "${it.javaClass.simpleName}: ${it.message}") }

    private fun formatTime(ms: Long): String =
        SimpleDateFormat("yyyy-MM-dd HH:mm:ss.SSS", Locale.US).format(Date(ms))

    private fun mb(bytes: Long): String = "${bytes / (1024 * 1024)}MB"

    /** 等宽字体下中文占两格，用于对齐键名。 */
    private fun displayWidth(text: String): Int = text.length + text.count { it.code >= 0x2E80 }
}
