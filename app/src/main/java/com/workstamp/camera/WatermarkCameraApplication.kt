package com.workstamp.camera

import android.app.ActivityManager
import android.app.Application
import com.workstamp.camera.data.repository.MediaStoreChangeTracker
import com.workstamp.camera.data.repository.PhotoRepository
import com.workstamp.camera.data.repository.SettingsRepository
import com.workstamp.camera.i18n.LocaleManager
import com.workstamp.camera.location.BaiduFaultInjector
import com.workstamp.camera.location.LocationRepository
import com.workstamp.camera.location.LocationService
import com.workstamp.camera.utils.AppLogger
import com.workstamp.camera.utils.BitmapUtils
import com.workstamp.camera.watermark.WatermarkBitmapProcessor
import com.workstamp.camera.watermark.WatermarkTemplateRegistry
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob

/**
 * 水印相机应用入口。
 * 保持极简，仅负责初始化日志与装配轻量级应用单例服务与仓库。
 */
class WatermarkCameraApplication : Application() {

    lateinit var locationService: LocationService
        private set

    lateinit var photoRepository: PhotoRepository
        private set

    lateinit var settingsRepository: SettingsRepository
        private set

    lateinit var watermarkProcessor: WatermarkBitmapProcessor
        private set

    /** 应用级作用域：承载拍后合成与保存，页面销毁不会中断在途照片的落盘。 */
    val appScope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    override fun onCreate() {
        super.onCreate()
        AppLogger.init(
            app = this,
            defaultLevel = AppLogger.Level.parse(BuildConfig.LOG_LEVEL) ?: AppLogger.Level.ERROR,
            fileLevel = AppLogger.Level.parse(BuildConfig.LOG_FILE_LEVEL) ?: AppLogger.Level.ERROR,
            allowRuntimeSwitch = BuildConfig.LOG_RUNTIME_SWITCH,
        )
        BaiduFaultInjector.install(this)
        WatermarkTemplateRegistry.install(this)
        settingsRepository = SettingsRepository(this)
        SettingsRepository.applyThemeMode(settingsRepository.readCachedThemeModeSync())
        val locationRepository = LocationRepository(this)
        locationService = locationRepository
        LocaleManager.addListener { locationRepository.onContentLanguageChanged() }
        photoRepository = PhotoRepository(this)
        MediaStoreChangeTracker.register(this)
        watermarkProcessor = WatermarkBitmapProcessor(memoryBudgetProvider = ::bitmapMemoryBudgetBytes)
        AppLogger.i(TAG, "水印相机 V${BuildConfig.VERSION_NAME} 启动")
    }

    /**
     * API 26+ 位图像素位于 native 堆，不受 Java 堆上限约束；
     * 以当前可用系统内存的 35% 作为合成预算（夹在 64MB~768MB），读取失败回退 Java 堆 40%。
     */
    private fun bitmapMemoryBudgetBytes(): Long {
        val am = getSystemService(ActivityManager::class.java) ?: return BitmapUtils.defaultMemoryBudgetBytes()
        val info = ActivityManager.MemoryInfo()
        am.getMemoryInfo(info)
        if (info.availMem <= 0L) return BitmapUtils.defaultMemoryBudgetBytes()
        return (info.availMem * 0.35).toLong().coerceIn(MIN_BITMAP_BUDGET, MAX_BITMAP_BUDGET)
    }

    private companion object {
        const val TAG = "WatermarkApp"
        const val MIN_BITMAP_BUDGET = 64L * 1024 * 1024
        const val MAX_BITMAP_BUDGET = 768L * 1024 * 1024
    }
}
