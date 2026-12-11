package com.workstamp.camera.utils

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import androidx.exifinterface.media.ExifInterface
import java.io.File

/**
 * 高分辨率位图解码与 EXIF 方向归正工具。
 * 原则：
 * 1. 优先全分辨率解码（inSampleSize = 1），仅在超出内存预算时按 2 的幂降采样，禁止默认降采样到 1080P；
 * 2. 无需旋转时就地可变解码，内存峰值仅 1 份 Bitmap；
 * 3. 需要旋转/翻转时生成归正图后立即回收原图，降低 OOM 风险。
 */
object BitmapUtils {

    private const val TAG = "BitmapUtils"

    data class ExifTransform(
        val rotationDegrees: Int,
        val flipHorizontal: Boolean = false,
        val flipVertical: Boolean = false,
    ) {
        val isIdentity: Boolean
            get() = rotationDegrees == 0 && !flipHorizontal && !flipVertical
    }

    fun readExifTransform(file: File): ExifTransform {
        val orientation = runCatching {
            ExifInterface(file.absolutePath).getAttributeInt(
                ExifInterface.TAG_ORIENTATION,
                ExifInterface.ORIENTATION_NORMAL,
            )
        }.getOrDefault(ExifInterface.ORIENTATION_NORMAL)
        return orientationToTransform(orientation)
    }

    fun orientationToTransform(orientation: Int): ExifTransform = when (orientation) {
        ExifInterface.ORIENTATION_ROTATE_90 -> ExifTransform(90)
        ExifInterface.ORIENTATION_ROTATE_180 -> ExifTransform(180)
        ExifInterface.ORIENTATION_ROTATE_270 -> ExifTransform(270)
        ExifInterface.ORIENTATION_FLIP_HORIZONTAL -> ExifTransform(0, flipHorizontal = true)
        ExifInterface.ORIENTATION_FLIP_VERTICAL -> ExifTransform(0, flipVertical = true)
        // Matrix 按先翻转后旋转应用：TRANSPOSE(5) 为水平翻转 + 顺时针 270°，TRANSVERSE(7) 为水平翻转 + 顺时针 90°
        ExifInterface.ORIENTATION_TRANSPOSE -> ExifTransform(270, flipHorizontal = true)
        ExifInterface.ORIENTATION_TRANSVERSE -> ExifTransform(90, flipHorizontal = true)
        else -> ExifTransform(0)
    }

    /**
     * 对已解码 Bitmap 应用 EXIF 归正变换并及时回收中间原图。
     */
    fun applyExifTransform(
        decoded: Bitmap,
        transform: ExifTransform,
        ensureMutable: Boolean = true,
    ): Bitmap {
        if (transform.isIdentity) {
            if (!ensureMutable || decoded.isMutable) return decoded
            val copy = decoded.copy(Bitmap.Config.ARGB_8888, true)
            decoded.recycle()
            return copy
        }

        val matrix = Matrix().apply {
            if (transform.flipHorizontal) postScale(-1f, 1f)
            if (transform.flipVertical) postScale(1f, -1f)
            if (transform.rotationDegrees != 0) postRotate(transform.rotationDegrees.toFloat())
        }

        val transformed = try {
            Bitmap.createBitmap(decoded, 0, 0, decoded.width, decoded.height, matrix, true)
        } finally {
            decoded.recycle()
        }

        return if (!ensureMutable || transformed.isMutable) {
            transformed
        } else {
            val mutable = transformed.copy(Bitmap.Config.ARGB_8888, true)
            transformed.recycle()
            mutable
        }
    }

    data class DecodeResult(
        val bitmap: Bitmap,
        val sampleSize: Int,
        val sourceWidth: Int,
        val sourceHeight: Int,
    )

    private const val BYTES_PER_PIXEL = 4L
    private const val MAX_SAMPLE_SIZE = 16

    /** 默认位图内存预算：Java 堆上限的 40%。 */
    fun defaultMemoryBudgetBytes(): Long = (Runtime.getRuntime().maxMemory() * 0.4).toLong()

    /**
     * 在预算内选择最小的 2 的幂采样倍数。
     * 需要旋转/翻转时归正阶段会短暂同时持有原图与归正图两份像素，按 2 份计算峰值。
     */
    fun computeSampleSize(
        width: Int,
        height: Int,
        needsTransformCopy: Boolean,
        budgetBytes: Long,
    ): Int {
        if (width <= 0 || height <= 0 || budgetBytes <= 0L) return 1
        val copies = if (needsTransformCopy) 2L else 1L
        var sample = 1
        while (sample < MAX_SAMPLE_SIZE) {
            val w = (width / sample).toLong()
            val h = (height / sample).toLong()
            if (w * h * BYTES_PER_PIXEL * copies <= budgetBytes) break
            sample *= 2
        }
        return sample
    }

    /**
     * 解码并按 EXIF 方向归正为可变 ARGB_8888 Bitmap。
     * 常规设备保持全分辨率（inSampleSize = 1）；仅当像素峰值超出 [memoryBudgetBytes] 时按 2 的幂降采样。
     * 解码或旋转归正任一步 OOM 都会回收已分配位图并翻倍采样重试，直到 [MAX_SAMPLE_SIZE]，尽量不丢这张照片。
     */
    fun decodeUpright(
        sourceFile: File,
        memoryBudgetBytes: Long = defaultMemoryBudgetBytes(),
    ): DecodeResult {
        val transform = readExifTransform(sourceFile)
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(sourceFile.absolutePath, bounds)
        var sample = computeSampleSize(
            width = bounds.outWidth,
            height = bounds.outHeight,
            needsTransformCopy = !transform.isIdentity,
            budgetBytes = memoryBudgetBytes,
        )
        while (true) {
            var decoded: Bitmap? = null
            try {
                decoded = decode(sourceFile, sample)
                    ?: throw IllegalStateException("无法解码原始照片文件：${sourceFile.name}")
                val upright = applyExifTransform(decoded, transform, ensureMutable = true)
                return DecodeResult(upright, sample, bounds.outWidth, bounds.outHeight)
            } catch (oom: OutOfMemoryError) {
                decoded?.takeUnless { it.isRecycled }?.recycle()
                if (sample >= MAX_SAMPLE_SIZE) throw oom
                AppLogger.w(TAG, "处理图片内存不足：${sourceFile.name}，采样倍数${sample}→${sample * 2}重试", oom)
                sample *= 2
                System.gc()
            }
        }
    }

    fun decodeUprightMutableBitmap(sourceFile: File): Bitmap = decodeUpright(sourceFile).bitmap

    private fun decode(file: File, sample: Int): Bitmap? {
        val opts = BitmapFactory.Options().apply {
            inPreferredConfig = Bitmap.Config.ARGB_8888
            inMutable = true
            inSampleSize = sample
        }
        return BitmapFactory.decodeFile(file.absolutePath, opts)
    }
}
