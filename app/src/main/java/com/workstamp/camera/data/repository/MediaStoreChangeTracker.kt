package com.workstamp.camera.data.repository

import android.content.Context
import android.database.ContentObserver
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.provider.MediaStore
import com.workstamp.camera.utils.AppLogger
import java.util.concurrent.atomic.AtomicLong

/**
 * 系统相册变化追踪：监听 MediaStore 图片集合，维护单调递增的版本号。
 * 各页面在 onResume 时比较自身已同步的版本，只有相册确实变化时才重新查询，
 * 避免每次返回页面都全量扫描 MediaStore。
 */
object MediaStoreChangeTracker {

    private const val TAG = "MediaStoreTracker"

    /** 页面初始应持有的版本号，保证首次进入一定会加载。 */
    const val NEVER_SYNCED: Long = -1L

    private val version = AtomicLong(0L)

    @Volatile
    private var registered = false

    fun register(context: Context) {
        if (registered) return
        synchronized(this) {
            if (registered) return
            val observer = object : ContentObserver(Handler(Looper.getMainLooper())) {
                override fun onChange(selfChange: Boolean, uri: Uri?) {
                    version.incrementAndGet()
                }
            }
            runCatching {
                context.applicationContext.contentResolver.registerContentObserver(
                    MediaStore.Images.Media.EXTERNAL_CONTENT_URI,
                    true,
                    observer,
                )
                registered = true
            }.onFailure { AppLogger.w(TAG, "注册系统相册变化监听失败", it) }
        }
    }

    fun currentVersion(): Long = version.get()

    /** 本应用自身写入/删除后主动标脏，不依赖系统通知的到达时机。 */
    fun markDirty() {
        version.incrementAndGet()
    }

    /**
     * 未注册监听（如注册失败）时总是返回 true，退化为每次都刷新，保证正确性优先。
     */
    fun hasChangedSince(syncedVersion: Long): Boolean {
        if (!registered) return true
        return syncedVersion != version.get()
    }
}
