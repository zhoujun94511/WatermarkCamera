package com.workstamp.camera.ui.gallery

import android.content.ContentResolver
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.os.Build
import android.util.LruCache
import android.util.Size
import androidx.exifinterface.media.ExifInterface
import com.workstamp.camera.utils.BitmapUtils
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * 轻量级本地相册缩略图加载器（无第三方重型图片框架依赖）。
 * - API 29+ 使用系统 ContentResolver.loadThumbnail；
 * - API 26~28 使用 BitmapFactory 采样解码；
 * - 使用 LruCache 缓存缩略图，限制最大内存占用避免 OOM。
 */
object PhotoThumbnailLoader {

    private const val THUMB_SIZE_PX = 360

    private val maxCacheKb: Int = (Runtime.getRuntime().maxMemory() / 1024L / 10L)
        .toInt()
        .coerceIn(8 * 1024, 32 * 1024)

    private val cache = object : LruCache<Long, Bitmap>(maxCacheKb) {
        override fun sizeOf(key: Long, value: Bitmap): Int = value.byteCount / 1024
    }

    fun getCached(photoId: Long): Bitmap? {
        val bmp = cache.get(photoId)
        return if (bmp != null && !bmp.isRecycled) bmp else null
    }

    suspend fun loadThumbnail(
        resolver: ContentResolver,
        photoId: Long,
        uri: Uri,
    ): Bitmap? {
        getCached(photoId)?.let { return it }
        return withContext(Dispatchers.IO) {
            val loaded = runCatching {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    resolver.loadThumbnail(uri, Size(THUMB_SIZE_PX, THUMB_SIZE_PX), null)
                } else {
                    decodeSampledFromUri(resolver, uri, THUMB_SIZE_PX, THUMB_SIZE_PX)
                }
            }.getOrNull()

            if (loaded != null && !loaded.isRecycled) {
                cache.put(photoId, loaded)
            }
            loaded
        }
    }

    suspend fun loadPreviewBitmap(
        resolver: ContentResolver,
        uri: Uri,
        reqWidth: Int,
        reqHeight: Int,
    ): Bitmap? = withContext(Dispatchers.IO) {
        runCatching {
            decodeSampledFromUri(
                resolver,
                uri,
                reqWidth.coerceAtLeast(720),
                reqHeight.coerceAtLeast(720),
            )
        }.getOrNull()
    }

    private fun decodeSampledFromUri(
        resolver: ContentResolver,
        uri: Uri,
        reqW: Int,
        reqH: Int,
    ): Bitmap? {
        val orientation = runCatching {
            resolver.openInputStream(uri)?.use { stream ->
                ExifInterface(stream).getAttributeInt(
                    ExifInterface.TAG_ORIENTATION,
                    ExifInterface.ORIENTATION_NORMAL,
                )
            }
        }.getOrNull() ?: ExifInterface.ORIENTATION_NORMAL
        val transform = BitmapUtils.orientationToTransform(orientation)

        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        resolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, bounds) }
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null

        val swapsAxes = transform.rotationDegrees == 90 || transform.rotationDegrees == 270
        val targetW = if (swapsAxes) reqH else reqW
        val targetH = if (swapsAxes) reqW else reqH

        var sample = 1
        while (bounds.outWidth / (sample * 2) >= targetW && bounds.outHeight / (sample * 2) >= targetH) {
            sample *= 2
        }
        val opts = BitmapFactory.Options().apply {
            inSampleSize = sample
            inPreferredConfig = Bitmap.Config.RGB_565
        }
        val decoded = resolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, opts) }
            ?: return null
        return BitmapUtils.applyExifTransform(decoded, transform, ensureMutable = false)
    }
}
