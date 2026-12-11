package com.workstamp.camera.utils

import android.app.Activity
import android.app.Application
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.Build
import android.os.Bundle
import android.util.Log
import androidx.core.content.ContextCompat
import com.workstamp.camera.BuildConfig
import java.io.File

/**
 * 统一日志工具，替代随意的 println / android.util.Log。
 *
 * - 级别：[Level.VERBOSE] < [Level.DEBUG] < [Level.INFO] < [Level.WARN] < [Level.ERROR] < [Level.NONE]，
 *   低于当前级别的日志直接丢弃；release 构建固定 ERROR，且 R8 会移除 v/d/i/w 调用（见 proguard-rules.pro）。
 * - 输出：logcat 标签统一 `WC/<模块>`，正文带线程名；同时按 fileLevel 写入滚动日志文件，崩溃前同步落盘。
 * - 切换（仅 debug 构建）：
 *   `adb shell am broadcast -a com.workstamp.camera.action.SET_LOG_LEVEL -p com.workstamp.camera --es level VERBOSE`
 *   切换结果持久化，重启后仍生效；`--es level RESET` 恢复构建默认级别。
 */
object AppLogger {

    enum class Level(val priority: Int, val letter: Char) {
        VERBOSE(Log.VERBOSE, 'V'),
        DEBUG(Log.DEBUG, 'D'),
        INFO(Log.INFO, 'I'),
        WARN(Log.WARN, 'W'),
        ERROR(Log.ERROR, 'E'),
        NONE(Int.MAX_VALUE, '-');

        companion object {
            /** 支持全名或首字母（大小写不敏感），无法识别返回 null。 */
            fun parse(value: String?): Level? {
                val v = value?.trim()?.uppercase().orEmpty()
                if (v.isEmpty()) return null
                return entries.firstOrNull { it.name == v } ?: entries.firstOrNull { v.length == 1 && it.letter == v[0] }
            }
        }
    }

    const val TAG_PREFIX = "WC/"
    const val ACTION_SET_LOG_LEVEL = "com.workstamp.camera.action.SET_LOG_LEVEL"
    const val EXTRA_LEVEL = "level"

    private const val SELF_TAG = "AppLogger"
    private const val PREFS_NAME = "wc_logger"
    private const val KEY_LEVEL_OVERRIDE = "level_override"
    private const val LOGCAT_CHUNK_CHARS = 4000
    private const val CRASH_FLUSH_TIMEOUT_MS = 1_500L

    @Volatile
    var level: Level = Level.ERROR
        private set

    @Volatile
    private var defaultLevel: Level = Level.ERROR

    @Volatile
    var fileLevel: Level = Level.ERROR
        private set

    @Volatile
    private var runtimeSwitchEnabled: Boolean = false

    @Volatile
    private var fileSink: LogFileSink? = null

    @Volatile
    private var crashHandlerInstalled: Boolean = false

    /**
     * 应用启动时调用一次：确定级别、挂载日志文件、安装崩溃记录，debug 构建注册级别切换广播。
     */
    fun init(
        app: Application,
        defaultLevel: Level,
        fileLevel: Level,
        allowRuntimeSwitch: Boolean,
    ) {
        val prefs = app.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val override = if (allowRuntimeSwitch) Level.parse(prefs.getString(KEY_LEVEL_OVERRIDE, null)) else null
        val sink = LogFileSink(
            dirProvider = { app.getExternalFilesDir(LogFileSink.DIR_NAME) ?: File(app.filesDir, LogFileSink.DIR_NAME) },
        )
        configure(
            level = override ?: defaultLevel,
            defaultLevel = defaultLevel,
            fileLevel = fileLevel,
            allowRuntimeSwitch = allowRuntimeSwitch,
            sink = sink,
        )
        sink.appendRaw(sessionHeader(app))
        installCrashHandler()
        app.registerActivityLifecycleCallbacks(LifecycleTracer)
        if (allowRuntimeSwitch) {
            registerLevelSwitchReceiver(app, prefs)
        }
    }

    /** 不依赖 Android 上下文的配置入口（单元测试直接使用）。 */
    internal fun configure(
        level: Level,
        defaultLevel: Level = level,
        fileLevel: Level = Level.ERROR,
        allowRuntimeSwitch: Boolean = false,
        sink: LogFileSink? = null,
    ) {
        this.level = level
        this.defaultLevel = defaultLevel
        this.fileLevel = fileLevel
        this.runtimeSwitchEnabled = allowRuntimeSwitch
        this.fileSink = sink
    }

    /** 运行时切换级别；release 构建（未开启切换）返回 false 且不生效。 */
    fun setLevel(newLevel: Level): Boolean {
        if (!runtimeSwitchEnabled) return false
        level = newLevel
        // 切换记录本身不受新级别过滤，保证日志里能看到级别变化点
        emit(Level.INFO, SELF_TAG, "日志级别切换为 $newLevel", null, force = true)
        return true
    }

    fun isLoggable(target: Level): Boolean = target.priority >= level.priority

    fun v(tag: String, message: String, throwable: Throwable? = null) = log(Level.VERBOSE, tag, message, throwable)

    fun d(tag: String, message: String, throwable: Throwable? = null) = log(Level.DEBUG, tag, message, throwable)

    fun i(tag: String, message: String, throwable: Throwable? = null) = log(Level.INFO, tag, message, throwable)

    fun w(tag: String, message: String, throwable: Throwable? = null) = log(Level.WARN, tag, message, throwable)

    fun e(tag: String, message: String, throwable: Throwable? = null) = log(Level.ERROR, tag, message, throwable)

    /** 惰性版本：高频路径（定位回调、逐帧逻辑）使用，级别关闭时不构造消息字符串。 */
    inline fun v(tag: String, message: () -> String) {
        if (BuildConfig.LOG_VERBOSE_COMPILED && isLoggable(Level.VERBOSE)) log(Level.VERBOSE, tag, message(), null)
    }

    inline fun d(tag: String, message: () -> String) {
        if (BuildConfig.LOG_VERBOSE_COMPILED && isLoggable(Level.DEBUG)) log(Level.DEBUG, tag, message(), null)
    }

    @PublishedApi
    internal fun log(level: Level, tag: String, message: String, throwable: Throwable?) {
        if (!isLoggable(level)) return
        emit(level, tag, message, throwable, force = false)
    }

    /** 同步等待日志文件写完（崩溃、测试场景）。 */
    fun flush(timeoutMs: Long = CRASH_FLUSH_TIMEOUT_MS) {
        fileSink?.flushBlocking(timeoutMs)
    }

    /** 现有日志文件（新到旧）；调用前应先 [flush]。 */
    fun logFiles(): List<File> = fileSink?.logFiles().orEmpty()

    private fun emit(level: Level, tag: String, message: String, throwable: Throwable?, force: Boolean) {
        val fullTag = TAG_PREFIX + tag
        val thread = Thread.currentThread().name
        val body = if (throwable != null) "[$thread] $message\n${throwable.stackTraceToString()}" else "[$thread] $message"
        // logcat 单条约 4KB 上限，超长内容（长堆栈）按行切块输出，避免尾部丢失
        chunkForLogcat(body).forEach { Log.println(level.priority, fullTag, it) }

        val sink = fileSink ?: return
        if (force || level.priority >= fileLevel.priority) {
            sink.append(System.currentTimeMillis(), level.letter, fullTag, thread, message, throwable)
        }
    }

    internal fun chunkForLogcat(text: String, limit: Int = LOGCAT_CHUNK_CHARS): List<String> {
        if (text.length <= limit) return listOf(text)
        val chunks = mutableListOf<String>()
        val current = StringBuilder()
        for (line in text.lineSequence()) {
            var rest = line
            while (rest.length > limit) {
                if (current.isNotEmpty()) {
                    chunks += current.toString()
                    current.clear()
                }
                chunks += rest.substring(0, limit)
                rest = rest.substring(limit)
            }
            if (current.length + rest.length + 1 > limit && current.isNotEmpty()) {
                chunks += current.toString()
                current.clear()
            }
            if (current.isNotEmpty()) current.append('\n')
            current.append(rest)
        }
        if (current.isNotEmpty()) chunks += current.toString()
        return chunks
    }

    private fun installCrashHandler() {
        if (crashHandlerInstalled) return
        crashHandlerInstalled = true
        val previous = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, error ->
            runCatching {
                emit(Level.ERROR, "Crash", "应用崩溃：线程 '${thread.name}' 出现未捕获异常", error, force = true)
                flush()
            }
            previous?.uncaughtException(thread, error)
        }
    }

    private fun registerLevelSwitchReceiver(app: Application, prefs: android.content.SharedPreferences) {
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(context: Context, intent: Intent) {
                val raw = intent.getStringExtra(EXTRA_LEVEL)
                if (raw.equals("RESET", ignoreCase = true)) {
                    prefs.edit().remove(KEY_LEVEL_OVERRIDE).apply()
                    setLevel(defaultLevel)
                    return
                }
                val target = Level.parse(raw)
                if (target == null) {
                    emit(Level.WARN, SELF_TAG, "忽略无法识别的日志级别 '$raw'", null, force = true)
                    return
                }
                prefs.edit().putString(KEY_LEVEL_OVERRIDE, target.name).apply()
                setLevel(target)
            }
        }
        // adb shell 发出的广播来自 shell uid，必须 EXPORTED；仅 debug 构建注册
        ContextCompat.registerReceiver(
            app,
            receiver,
            IntentFilter(ACTION_SET_LOG_LEVEL),
            ContextCompat.RECEIVER_EXPORTED,
        )
    }

    private fun sessionHeader(app: Application): String {
        val version = runCatching {
            val info = app.packageManager.getPackageInfo(app.packageName, 0)
            "${info.versionName} (${if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) info.longVersionCode else @Suppress("DEPRECATION") info.versionCode.toLong()})"
        }.getOrDefault("?")
        val time = java.text.SimpleDateFormat("yyyy-MM-dd HH:mm:ss.SSS", java.util.Locale.US).format(java.util.Date())
        return "===== 本次启动 $time：版本=$version 设备=${Build.MANUFACTURER} ${Build.MODEL} " +
            "安卓=${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT}) 日志级别=$level 文件级别=$fileLevel ====="
    }

    /** DEBUG 级别下记录页面生命周期，便于把问题日志对齐到用户操作路径。 */
    private object LifecycleTracer : Application.ActivityLifecycleCallbacks {
        private const val TAG = "Lifecycle"
        private fun Activity.label() = "${javaClass.simpleName}@${Integer.toHexString(System.identityHashCode(this))}"

        override fun onActivityCreated(activity: Activity, savedInstanceState: Bundle?) =
            d(TAG) { "${activity.label()} 创建${if (savedInstanceState != null) "（从重建恢复）" else ""}" }

        override fun onActivityStarted(activity: Activity) = d(TAG) { "${activity.label()} 可见" }

        override fun onActivityResumed(activity: Activity) = d(TAG) { "${activity.label()} 前台" }

        override fun onActivityPaused(activity: Activity) = d(TAG) { "${activity.label()} 暂停" }

        override fun onActivityStopped(activity: Activity) = d(TAG) { "${activity.label()} 不可见" }

        override fun onActivitySaveInstanceState(activity: Activity, outState: Bundle) = Unit

        override fun onActivityDestroyed(activity: Activity) =
            d(TAG) { "${activity.label()} 销毁（${if (activity.isFinishing) "正常关闭" else "系统重建"}）" }
    }
}
