package com.workstamp.camera.utils

import java.io.File
import java.io.FileOutputStream
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit

/**
 * 滚动日志文件：单后台线程顺序写入，文件按创建时刻命名 `app_yyyyMMdd_HHmmss_SSS.log`，
 * 当前文件超过 [maxBytes] 时新建下一个，最多保留 [maxFiles] 个（文件名字典序即时间序）。
 * 待写队列最多 [MAX_PENDING] 条，写不过来时丢掉最旧的一条，不占无界内存，也不堵住调用线程。
 *
 * 默认目录为应用外部私有目录（无需权限，卸载即清除），可直接拉取：
 * `adb pull /sdcard/Android/data/com.workstamp.camera/files/logs`
 */
class LogFileSink(
    private val dirProvider: () -> File,
    private val maxBytes: Long = DEFAULT_MAX_BYTES,
    private val maxFiles: Int = DEFAULT_MAX_FILES,
    private val zoneId: ZoneId = ZoneId.systemDefault(),
    private val clock: () -> Long = System::currentTimeMillis,
) {
    private val executor = ThreadPoolExecutor(
        1,
        1,
        0L,
        TimeUnit.MILLISECONDS,
        ArrayBlockingQueue(MAX_PENDING),
        { r -> Thread(r, "wc-log-writer").apply { isDaemon = true; priority = Thread.MIN_PRIORITY } },
        ThreadPoolExecutor.DiscardOldestPolicy(),
    )
    private val timeFormatter = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss.SSS")
    private val nameFormatter = DateTimeFormatter.ofPattern("yyyyMMdd_HHmmss_SSS")

    // 仅在写线程访问
    private var dir: File? = null
    private var current: File? = null
    private var output: FileOutputStream? = null
    private var lastNameMs = 0L
    @Volatile
    private var writeFailed = false

    fun append(
        timeMs: Long,
        levelLetter: Char,
        tag: String,
        thread: String,
        message: String,
        throwable: Throwable?,
    ) {
        submit {
            val time = timeFormatter.format(Instant.ofEpochMilli(timeMs).atZone(zoneId))
            buildString {
                append(time).append(' ').append(levelLetter).append('/').append(tag)
                append(" [").append(thread).append("] ").append(message).append('\n')
                if (throwable != null) append(throwable.stackTraceToString()).append('\n')
            }
        }
    }

    fun appendRaw(line: String) {
        submit { line + "\n" }
    }

    /** 等待此前提交的写入全部完成，超时直接返回（崩溃路径不能无限阻塞）。 */
    fun flushBlocking(timeoutMs: Long) {
        runCatching { executor.submit { }.get(timeoutMs, TimeUnit.MILLISECONDS) }
    }

    /** 按新到旧返回现有日志文件。 */
    fun logFiles(): List<File> {
        val d = runCatching { dirProvider() }.getOrNull() ?: return emptyList()
        return listLogFiles(d)
    }

    private fun submit(render: () -> String) {
        if (writeFailed) return
        runCatching {
            executor.execute {
                if (writeFailed) return@execute
                runCatching { write(render()) }.onFailure {
                    writeFailed = true
                    runCatching { output?.close() }
                    output = null
                }
            }
        }
    }

    private fun write(text: String) {
        val d = dir ?: dirProvider().also {
            it.mkdirs()
            dir = it
            LEGACY_NAMES.forEach { name -> File(it, name).delete() }
        }
        val bytes = text.toByteArray(Charsets.UTF_8)
        var file = current ?: listLogFiles(d).firstOrNull()?.takeIf { it.length() < maxBytes }
        if (file == null || (file.length() > 0 && file.length() + bytes.size > maxBytes)) {
            file = createNext(d)
        }
        if (file != current) {
            output?.close()
            output = FileOutputStream(file, true)
            current = file
        }
        output?.write(bytes)
    }

    private fun createNext(d: File): File {
        // 同一毫秒内连续轮转时顺延，保证文件名严格递增
        val ms = maxOf(clock(), lastNameMs + 1)
        lastNameMs = ms
        val name = nameFormatter.format(Instant.ofEpochMilli(ms).atZone(zoneId))
        val file = File(d, "${BASE_NAME}_$name.log").apply { createNewFile() }
        listLogFiles(d).drop(maxFiles).forEach { it.delete() }
        return file
    }

    private fun listLogFiles(d: File): List<File> =
        d.listFiles { f -> f.isFile && NAME_PATTERN.matches(f.name) }
            .orEmpty()
            .sortedByDescending { it.name }

    companion object {
        const val DIR_NAME = "logs"
        private const val BASE_NAME = "app"
        private val NAME_PATTERN = Regex("""${BASE_NAME}_\d{8}_\d{6}_\d{3}\.log""")
        private val LEGACY_NAMES = listOf("app.log", "app.1.log", "app.2.log")
        const val DEFAULT_MAX_BYTES = 512L * 1024
        const val DEFAULT_MAX_FILES = 3
        private const val MAX_PENDING = 256
    }
}
