package com.workstamp.camera.location

import android.app.Application
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import androidx.core.content.ContextCompat
import com.workstamp.camera.BuildConfig
import com.workstamp.camera.utils.AppLogger
import java.io.IOException
import java.net.URI

/**
 * 百度服务故障注入（仅 debug 构建；release 中 [BuildConfig.BAIDU_FAULT_SWITCH] 为 false，整段被 R8 移除）。
 * 用于验证百度 AK 失效、服务不可达、未配置 AK、配额用尽时兜底定位链路是否正常，模拟期间不会真正请求百度。
 *
 * 切换：`adb shell am broadcast -a com.workstamp.camera.action.SET_BAIDU_FAULT -p com.workstamp.camera --es mode ak_invalid`
 * 模式写入 SharedPreferences，强制停止后冷启动仍生效；`--es mode off` 复位。
 */
object BaiduFaultInjector {

    enum class Mode(val key: String) {
        OFF("off"),
        AK_INVALID("ak_invalid"),
        UNREACHABLE("unreachable"),
        NO_AK("no_ak"),
        QUOTA_EXCEEDED("quota_exceeded"),
        ;

        companion object {
            fun fromKey(raw: String?): Mode? = entries.firstOrNull { it.key.equals(raw?.trim(), ignoreCase = true) }
        }
    }

    const val ACTION_SET_BAIDU_FAULT = "com.workstamp.camera.action.SET_BAIDU_FAULT"
    const val EXTRA_MODE = "mode"
    private const val PREFS_NAME = "wc_debug_fault"
    private const val KEY_MODE = "baidu_mode"
    private const val TAG = "BaiduFault"
    private const val BAIDU_HOST = "api.map.baidu.com"

    @Volatile
    var mode: Mode = Mode.OFF
        internal set

    val isNoAk: Boolean get() = BuildConfig.BAIDU_FAULT_SWITCH && mode == Mode.NO_AK

    fun install(app: Application) {
        if (!BuildConfig.BAIDU_FAULT_SWITCH) return
        val prefs = app.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        mode = Mode.fromKey(prefs.getString(KEY_MODE, null)) ?: Mode.OFF
        if (mode != Mode.OFF) AppLogger.w(TAG, "百度故障注入已开启：模式=${mode.key}")
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(context: Context, intent: Intent) {
                val target = Mode.fromKey(intent.getStringExtra(EXTRA_MODE))
                if (target == null) {
                    AppLogger.w(TAG, "忽略无法识别的百度故障模式 '${intent.getStringExtra(EXTRA_MODE)}'")
                    return
                }
                prefs.edit().putString(KEY_MODE, target.key).commit()
                mode = target
                AppLogger.w(TAG, "百度故障注入已切换：模式=${target.key}（冷启动后完整生效）")
            }
        }
        // adb shell 发出的广播来自 shell uid，必须 EXPORTED；仅 debug 构建注册
        ContextCompat.registerReceiver(app, receiver, IntentFilter(ACTION_SET_BAIDU_FAULT), ContextCompat.RECEIVER_EXPORTED)
    }

    /** 命中百度域名且开启了故障模式时返回模拟响应或抛出模拟异常；其余情况返回 null 走真实请求。 */
    internal fun intercept(url: String): HttpResponse? {
        if (!BuildConfig.BAIDU_FAULT_SWITCH) return null
        val current = mode
        if (current == Mode.OFF || current == Mode.NO_AK) return null
        if (runCatching { URI(url).host }.getOrNull() != BAIDU_HOST) return null
        AppLogger.w(TAG, "模拟百度故障（${current.key}），未发出真实请求")
        return when (current) {
            Mode.AK_INVALID -> HttpResponse(200, """{"status":${BaiduQuota.STATUS_AK_INVALID},"message":"模拟故障：AK 无效"}""")
            Mode.QUOTA_EXCEEDED -> HttpResponse(200, """{"status":${BaiduQuota.STATUS_DAILY_QUOTA_EXCEEDED},"message":"模拟故障：今日配额已用完"}""")
            Mode.UNREACHABLE -> throw IOException("模拟故障：百度服务不可达")
            Mode.OFF, Mode.NO_AK -> null
        }
    }
}
