package com.workstamp.camera.camera

import android.content.Context
import com.workstamp.camera.utils.AppLogger
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger

/**
 * 拍照临时文件登记表（进程级）：
 * Activity 重建时只清理"未登记且足够陈旧"的残留文件，绝不误删仍在拍摄/合成中的原图与中间成片。
 */
object CaptureTempFiles {

    private const val TAG = "CaptureTempFiles"
    private const val DIR_NAME = "captures"
    const val STALE_AGE_MS: Long = 10 * 60 * 1000L

    private val sequence = AtomicInteger(0)
    private val inFlight: MutableSet<String> = ConcurrentHashMap.newKeySet()

    data class CaptureFiles(val raw: File, val watermarked: File)

    fun directory(context: Context): File = File(context.cacheDir, DIR_NAME).apply { mkdirs() }

    /**
     * 生成唯一的原图/成片临时文件名（时间戳 + 进程内自增序号）并立即登记为在途。
     */
    fun newCaptureFiles(dir: File, capturedAtMs: Long): CaptureFiles {
        val seq = sequence.incrementAndGet()
        val files = CaptureFiles(
            raw = File(dir, "raw_${capturedAtMs}_$seq.jpg"),
            watermarked = File(dir, "wm_${capturedAtMs}_$seq.jpg"),
        )
        register(files.raw, files.watermarked)
        return files
    }

    fun register(vararg files: File) {
        files.forEach { inFlight.add(it.absolutePath) }
    }

    fun release(vararg files: File) {
        files.forEach { inFlight.remove(it.absolutePath) }
    }

    fun isInFlight(file: File): Boolean = inFlight.contains(file.absolutePath)

    // 所有临时文件都经本对象登记后才创建，早于本对象加载的文件必然来自已结束的旧进程
    private val processStartMs = System.currentTimeMillis()

    /**
     * 删除未登记、且来自旧进程或最后修改时间早于 [minAgeMs] 的残留临时文件，需在 IO 线程调用。
     */
    fun cleanupStale(
        dir: File,
        nowMs: Long = System.currentTimeMillis(),
        minAgeMs: Long = STALE_AGE_MS,
        previousProcessBeforeMs: Long = processStartMs,
    ): Int {
        val files = dir.listFiles() ?: return 0
        var deleted = 0
        for (file in files) {
            if (!file.isFile || isInFlight(file)) continue
            val modified = file.lastModified()
            if (modified >= previousProcessBeforeMs && nowMs - modified < minAgeMs) continue
            if (file.delete()) deleted++
        }
        if (deleted > 0) AppLogger.i(TAG, "已清理${deleted}个残留的拍照临时文件")
        return deleted
    }
}
