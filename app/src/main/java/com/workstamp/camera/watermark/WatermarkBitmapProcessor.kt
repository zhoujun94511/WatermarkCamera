package com.workstamp.camera.watermark

import com.workstamp.camera.utils.AppLogger
import com.workstamp.camera.utils.BitmapUtils
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File

/**
 * 高分辨率水印图片合成处理器（后台线程执行，及时释放位图内存）。
 */
class WatermarkBitmapProcessor(
    private val memoryBudgetProvider: () -> Long = BitmapUtils::defaultMemoryBudgetBytes,
) {

    // 连拍时多张照片排队串行合成，任一时刻只持有一张全尺寸位图
    private val processingMutex = Mutex()

    data class ProcessResult(
        val outputFile: File,
        val width: Int,
        val height: Int,
        val bounds: BoxF,
    )

    /**
     * 读取原始拍摄 JPEG -> EXIF 像素归正 -> 共享引擎绘制水印 -> 高质量 JPEG 输出 -> 立即回收位图。
     */
    suspend fun process(
        sourceFile: File,
        outputFile: File,
        config: WatermarkConfig,
        jpegQuality: Int = 95,
    ): ProcessResult = processingMutex.withLock { processLocked(sourceFile, outputFile, config, jpegQuality) }

    private suspend fun processLocked(
        sourceFile: File,
        outputFile: File,
        config: WatermarkConfig,
        jpegQuality: Int,
    ): ProcessResult = withContext(Dispatchers.Default) {
        val startMs = System.currentTimeMillis()
        val decoded = BitmapUtils.decodeUpright(sourceFile, memoryBudgetProvider())
        val uprightBitmap = decoded.bitmap
        val decodeMs = System.currentTimeMillis() - startMs
        try {
            val w = uprightBitmap.width
            val h = uprightBitmap.height
            val bounds = WatermarkRenderer.exportWatermarkedImage(
                mutableBitmap = uprightBitmap,
                config = config,
                outputFile = outputFile,
                jpegQuality = jpegQuality,
            )
            val costMs = System.currentTimeMillis() - startMs
            AppLogger.i(
                TAG,
                "水印图片已生成：样式=${config.template.label}(${config.template.id})，${w}x${h}（原图 ${decoded.sourceWidth}x${decoded.sourceHeight}，" +
                    "采样倍数=${decoded.sampleSize}），JPEG质量=$jpegQuality，大小=${outputFile.length() / 1024}KB，" +
                    "解码耗时=${decodeMs}ms，总耗时=${costMs}ms",
            )
            ProcessResult(
                outputFile = outputFile,
                width = w,
                height = h,
                bounds = bounds,
            )
        } finally {
            if (!uprightBitmap.isRecycled) {
                uprightBitmap.recycle()
            }
        }
    }

    private companion object {
        const val TAG = "WatermarkProcessor"
    }
}
