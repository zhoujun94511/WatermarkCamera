package com.workstamp.camera.data.repository

import android.content.ContentResolver
import android.content.ContentUris
import android.content.ContentValues
import android.content.Context
import android.media.MediaScannerConnection
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.provider.MediaStore
import com.workstamp.camera.model.PhotoInfo
import com.workstamp.camera.utils.AppLogger
import com.workstamp.camera.utils.DateTimeUtils
import com.workstamp.camera.utils.PermissionUtils
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.util.concurrent.atomic.AtomicInteger

/**
 * 照片存储与查询仓库：
 * - 统一保存至系统相册 Pictures/水印相机/ 目录；
 * - Android 10+ 严格使用 MediaStore IS_PENDING 原子发布，写入异常自动清理占位记录；
 * - 仅保存最终带水印照片，不产生无水印副本；
 * - 仅查询和管理本应用目录下的照片，绝不误删其他应用照片。
 */
class PhotoRepository(
    private val context: Context,
) {
    private val appContext = context.applicationContext

    @Volatile
    private var lastSecondKey: Long = -1L
    private val sameSecondCounter = AtomicInteger(0)

    /**
     * 生成唯一文件名：默认 yyyyMMdd_HHmmss.jpg，同秒连拍自动追加毫秒/序号防止覆盖。
     */
    fun generateUniqueFileName(takenAtMs: Long): String {
        val sec = takenAtMs / 1000L
        synchronized(this) {
            return if (sec == lastSecondKey) {
                val seq = sameSecondCounter.incrementAndGet()
                val base = DateTimeUtils.formatPhotoFileName(takenAtMs, includeMillis = true)
                    .removeSuffix(".jpg")
                "${base}_$seq.jpg"
            } else {
                lastSecondKey = sec
                sameSecondCounter.set(0)
                DateTimeUtils.formatPhotoFileName(takenAtMs, includeMillis = false)
            }
        }
    }

    /**
     * 将已完成水印合成与 EXIF 写入的最终 JPEG 文件原子发布至 MediaStore。
     */
    suspend fun saveWatermarkedPhoto(
        watermarkedJpegFile: File,
        takenAtMs: Long,
        width: Int = 0,
        height: Int = 0,
    ): PhotoInfo = withContext(Dispatchers.IO) {
        if (!watermarkedJpegFile.exists() || watermarkedJpegFile.length() <= 0L) {
            throw IllegalStateException("待保存的照片文件不存在或为空")
        }

        val displayName = generateUniqueFileName(takenAtMs)
        val sizeBytes = watermarkedJpegFile.length()

        val saved = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            saveViaMediaStoreApi29Plus(watermarkedJpegFile, displayName, takenAtMs, width, height, sizeBytes)
        } else {
            saveViaLegacyPicturesDir(watermarkedJpegFile, displayName, takenAtMs, width, height, sizeBytes)
        }
        MediaStoreChangeTracker.markDirty()
        saved
    }

    private fun saveViaMediaStoreApi29Plus(
        srcFile: File,
        displayName: String,
        takenAtMs: Long,
        width: Int,
        height: Int,
        sizeBytes: Long,
    ): PhotoInfo {
        val resolver = appContext.contentResolver
        val values = ContentValues().apply {
            put(MediaStore.Images.Media.DISPLAY_NAME, displayName)
            put(MediaStore.Images.Media.MIME_TYPE, MIME_JPEG)
            put(MediaStore.Images.Media.DATE_TAKEN, takenAtMs)
            put(MediaStore.Images.Media.RELATIVE_PATH, RELATIVE_PATH)
            put(MediaStore.Images.Media.IS_PENDING, 1)
            if (width > 0) put(MediaStore.Images.Media.WIDTH, width)
            if (height > 0) put(MediaStore.Images.Media.HEIGHT, height)
        }

        val collection = MediaStore.Images.Media.EXTERNAL_CONTENT_URI
        val insertedUri = resolver.insert(collection, values)
            ?: throw IllegalStateException("无法在系统相册中创建照片记录")

        try {
            resolver.openOutputStream(insertedUri)?.use { out ->
                FileInputStream(srcFile).use { input ->
                    input.copyTo(out)
                }
                out.flush()
            } ?: throw IllegalStateException("无法打开相册输出流")

            val publishValues = ContentValues().apply {
                put(MediaStore.Images.Media.IS_PENDING, 0)
            }
            val updated = resolver.update(insertedUri, publishValues, null, null)
            if (updated <= 0) {
                throw IllegalStateException("照片发布到系统相册失败")
            }

            val id = runCatching { ContentUris.parseId(insertedUri) }.getOrDefault(0L)
            AppLogger.i(TAG, "照片已保存到系统相册：$displayName（${sizeBytes / 1024}KB），uri=$insertedUri")
            return PhotoInfo(
                id = id,
                uriString = insertedUri.toString(),
                displayName = displayName,
                dateTakenMs = takenAtMs,
                dateAddedSec = takenAtMs / 1000L,
                sizeBytes = sizeBytes,
                width = width,
                height = height,
            )
        } catch (t: Throwable) {
            // 写入或发布失败时立即删除未完成占位项，绝不暴露残损文件
            runCatching { resolver.delete(insertedUri, null, null) }
            AppLogger.e(TAG, "保存到系统相册失败，已回滚未完成的记录", t)
            throw t
        }
    }

    @Suppress("DEPRECATION")
    private fun saveViaLegacyPicturesDir(
        srcFile: File,
        requestedName: String,
        takenAtMs: Long,
        width: Int,
        height: Int,
        sizeBytes: Long,
    ): PhotoInfo {
        if (!PermissionUtils.hasLegacyStoragePermission(appContext)) {
            throw SecurityException("缺少存储权限，无法保存照片")
        }
        val picturesRoot = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_PICTURES)
        val targetDir = File(picturesRoot, ALBUM_FOLDER_NAME).apply { mkdirs() }
        // 时钟回拨或进程重启后同秒重拍可能撞名；旧版直接写文件会覆盖已有照片，必须避让
        var targetFile = File(targetDir, requestedName)
        var suffix = 1
        while (targetFile.exists()) {
            targetFile = File(targetDir, "${requestedName.removeSuffix(".jpg")}_${suffix++}.jpg")
        }
        val displayName = targetFile.name

        try {
            FileInputStream(srcFile).use { input ->
                FileOutputStream(targetFile).use { out ->
                    input.copyTo(out)
                    out.flush()
                }
            }
            val values = ContentValues().apply {
                put(MediaStore.Images.Media.DISPLAY_NAME, displayName)
                put(MediaStore.Images.Media.MIME_TYPE, MIME_JPEG)
                put(MediaStore.Images.Media.DATE_TAKEN, takenAtMs)
                put(MediaStore.Images.Media.DATA, targetFile.absolutePath)
            }
            val uri = appContext.contentResolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values)
                ?: Uri.fromFile(targetFile)
            MediaScannerConnection.scanFile(
                appContext,
                arrayOf(targetFile.absolutePath),
                arrayOf(MIME_JPEG),
                null,
            )
            val id = runCatching { ContentUris.parseId(uri) }.getOrDefault(0L)
            return PhotoInfo(
                id = id,
                uriString = uri.toString(),
                displayName = displayName,
                dateTakenMs = takenAtMs,
                dateAddedSec = takenAtMs / 1000L,
                sizeBytes = sizeBytes,
                width = width,
                height = height,
            )
        } catch (t: Throwable) {
            if (targetFile.exists()) targetFile.delete()
            throw t
        }
    }

    /**
     * 查询系统相册全部已发布照片（含相机、水印相机、系统相册等），按拍摄时间倒序排列。
     */
    suspend fun queryAllSystemPhotos(): List<PhotoInfo> = queryPhotosInternal(onlyAppFolder = false)

    /**
     * 仅查询本应用保存在 Pictures/水印相机/ 下的已发布照片，按拍摄时间倒序排列。
     */
    suspend fun queryAppPhotos(): List<PhotoInfo> = queryPhotosInternal(onlyAppFolder = true)

    /**
     * 仅读取最新一张照片（相机页缩略图），不再为一张缩略图全量扫描相册。
     * 分别按拍摄时间与入库时间各取前几条再合并，兼容缺失 DATE_TAKEN 的照片排序。
     */
    suspend fun queryLatestPhoto(): PhotoInfo? {
        val byTaken = queryPhotosInternal(onlyAppFolder = false, limit = LATEST_WINDOW, sortOrder = SORT_BY_TAKEN)
        val byAdded = queryPhotosInternal(onlyAppFolder = false, limit = LATEST_WINDOW, sortOrder = SORT_BY_ADDED)
        return (byTaken + byAdded).maxWithOrNull(
            compareBy<PhotoInfo> { it.sortTimestampMs }.thenBy { it.id },
        )
    }

    private suspend fun queryPhotosInternal(
        onlyAppFolder: Boolean,
        limit: Int? = null,
        sortOrder: String = SORT_BY_TAKEN,
    ): List<PhotoInfo> = withContext(Dispatchers.IO) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q &&
            !PermissionUtils.hasMediaReadPermission(appContext)
        ) {
            return@withContext emptyList()
        }

        val result = mutableListOf<PhotoInfo>()
        val resolver = appContext.contentResolver
        val collection = MediaStore.Images.Media.EXTERNAL_CONTENT_URI
        val projection = arrayOf(
            MediaStore.Images.Media._ID,
            MediaStore.Images.Media.DISPLAY_NAME,
            MediaStore.Images.Media.DATE_TAKEN,
            MediaStore.Images.Media.DATE_ADDED,
            MediaStore.Images.Media.SIZE,
            MediaStore.Images.Media.WIDTH,
            MediaStore.Images.Media.HEIGHT,
        )

        val selection: String?
        val selectionArgs: Array<String>?
        if (onlyAppFolder) {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                // 精确匹配 Pictures/水印相机/（兼容部分 OEM 省略末尾斜杠），避免 LIKE 误匹配同前缀目录
                selection = "${MediaStore.Images.Media.RELATIVE_PATH} IN (?, ?) AND ${MediaStore.Images.Media.IS_PENDING} = 0"
                selectionArgs = arrayOf(RELATIVE_PATH, "Pictures/$ALBUM_FOLDER_NAME")
            } else {
                selection = "${MediaStore.Images.Media.DATA} LIKE ?"
                selectionArgs = arrayOf("%/$ALBUM_FOLDER_NAME/%")
            }
        } else {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                selection = "${MediaStore.Images.Media.IS_PENDING} = 0"
                selectionArgs = null
            } else {
                selection = null
                selectionArgs = null
            }
        }

        runCatching {
            if (limit != null && Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                val args = Bundle().apply {
                    putString(ContentResolver.QUERY_ARG_SQL_SELECTION, selection)
                    putStringArray(ContentResolver.QUERY_ARG_SQL_SELECTION_ARGS, selectionArgs)
                    putString(ContentResolver.QUERY_ARG_SQL_SORT_ORDER, sortOrder)
                    putInt(ContentResolver.QUERY_ARG_LIMIT, limit)
                }
                resolver.query(collection, projection, args, null)
            } else {
                resolver.query(collection, projection, selection, selectionArgs, sortOrder)
            }
        }.getOrNull()?.use { cursor ->
            val idCol = cursor.getColumnIndexOrThrow(MediaStore.Images.Media._ID)
            val nameCol = cursor.getColumnIndexOrThrow(MediaStore.Images.Media.DISPLAY_NAME)
            val takenCol = cursor.getColumnIndex(MediaStore.Images.Media.DATE_TAKEN)
            val addedCol = cursor.getColumnIndex(MediaStore.Images.Media.DATE_ADDED)
            val sizeCol = cursor.getColumnIndex(MediaStore.Images.Media.SIZE)
            val widthCol = cursor.getColumnIndex(MediaStore.Images.Media.WIDTH)
            val heightCol = cursor.getColumnIndex(MediaStore.Images.Media.HEIGHT)

            while ((limit == null || result.size < limit) && cursor.moveToNext()) {
                val id = cursor.getLong(idCol)
                val uri = ContentUris.withAppendedId(collection, id)
                result += PhotoInfo(
                    id = id,
                    uriString = uri.toString(),
                    displayName = cursor.getString(nameCol).orEmpty(),
                    dateTakenMs = if (takenCol >= 0) cursor.getLong(takenCol) else 0L,
                    dateAddedSec = if (addedCol >= 0) cursor.getLong(addedCol) else 0L,
                    sizeBytes = if (sizeCol >= 0) cursor.getLong(sizeCol) else 0L,
                    width = if (widthCol >= 0) cursor.getInt(widthCol) else 0,
                    height = if (heightCol >= 0) cursor.getInt(heightCol) else 0,
                )
            }
        }

        // SQL 已按 DATE_TAKEN 倒序，这里仅修正缺失拍摄时间的少数条目；TimSort 对近乎有序输入接近线性
        result.sortWith(
            compareByDescending<PhotoInfo> { it.sortTimestampMs }
                .thenByDescending { it.id },
        )
        result
    }

    /**
     * 删除指定照片记录。
     * 注意：SecurityException / RecoverableSecurityException 将直接向上抛出，
     * 以便 Android 10 (API 29) 调用方拉起系统删除授权弹窗。
     */
    suspend fun deletePhoto(uri: Uri): Boolean = withContext(Dispatchers.IO) {
        try {
            (appContext.contentResolver.delete(uri, null, null) > 0).also { deleted ->
                if (deleted) MediaStoreChangeTracker.markDirty()
            }
        } catch (se: SecurityException) {
            throw se
        } catch (t: Throwable) {
            AppLogger.w(TAG, "删除照片失败：$uri", t)
            false
        }
    }

    /**
     * 是否全部为本应用写入的照片（Android 10+ 依据 MediaStore 归属记录）。
     * 归属本应用的条目可直接删除，无需拉起系统授权弹窗；重装前拍摄或其他应用写入的条目不属于本应用。
     */
    suspend fun allOwnedByApp(uris: List<Uri>): Boolean = withContext(Dispatchers.IO) {
        if (uris.isEmpty() || Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) return@withContext false
        val ids = uris.map { runCatching { ContentUris.parseId(it) }.getOrDefault(-1L) }
        if (ids.any { it < 0 }) return@withContext false
        val collection = MediaStore.Images.Media.getContentUri(MediaStore.VOLUME_EXTERNAL)
        val owned = HashSet<Long>()
        runCatching {
            ids.chunked(OWNER_QUERY_CHUNK).forEach { chunk ->
                appContext.contentResolver.query(
                    collection,
                    arrayOf(MediaStore.Images.Media._ID, MediaStore.MediaColumns.OWNER_PACKAGE_NAME),
                    "${MediaStore.Images.Media._ID} IN (${chunk.joinToString(",")})",
                    null,
                    null,
                )?.use { cursor ->
                    val idCol = cursor.getColumnIndexOrThrow(MediaStore.Images.Media._ID)
                    val ownerCol = cursor.getColumnIndexOrThrow(MediaStore.MediaColumns.OWNER_PACKAGE_NAME)
                    while (cursor.moveToNext()) {
                        if (cursor.getString(ownerCol) == appContext.packageName) owned += cursor.getLong(idCol)
                    }
                }
            }
        }.onFailure { AppLogger.w(TAG, "查询照片归属失败", it) }
        owned.containsAll(ids)
    }

    companion object {
        private const val TAG = "PhotoRepository"
        private const val OWNER_QUERY_CHUNK = 500
        const val ALBUM_FOLDER_NAME = "水印相机"
        const val RELATIVE_PATH = "Pictures/$ALBUM_FOLDER_NAME/"
        private const val MIME_JPEG = "image/jpeg"
        private const val LATEST_WINDOW = 4
        private const val SORT_BY_TAKEN =
            "${MediaStore.Images.Media.DATE_TAKEN} DESC, ${MediaStore.Images.Media.DATE_ADDED} DESC"
        private const val SORT_BY_ADDED =
            "${MediaStore.Images.Media.DATE_ADDED} DESC, ${MediaStore.Images.Media._ID} DESC"
    }
}
