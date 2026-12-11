package com.workstamp.camera.model

import android.net.Uri

/**
 * 已保存的水印照片元数据模型。
 * 以 uriString 存储底层路径，保证纯 JVM 单元测试与 Android 真机均可安全构造与比较。
 */
data class PhotoInfo(
    val id: Long,
    val uriString: String,
    val displayName: String,
    val dateTakenMs: Long,
    val dateAddedSec: Long = 0L,
    val sizeBytes: Long = 0L,
    val width: Int = 0,
    val height: Int = 0,
) {
    val uri: Uri
        get() = Uri.parse(uriString)

    /**
     * 用于相册按时间倒序排列的统一时间戳（毫秒）。
     */
    val sortTimestampMs: Long
        get() = if (dateTakenMs > 0L) dateTakenMs else dateAddedSec * 1000L
}
