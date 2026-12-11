package com.workstamp.camera.location

import android.annotation.SuppressLint
import android.content.Context
import android.location.Location
import android.os.Looper
import android.os.SystemClock
import androidx.activity.result.IntentSenderRequest
import com.google.android.gms.common.ConnectionResult
import com.google.android.gms.common.GoogleApiAvailability
import com.google.android.gms.common.api.ResolvableApiException
import com.google.android.gms.location.FusedLocationProviderClient
import com.google.android.gms.location.LocationCallback
import com.google.android.gms.location.LocationRequest
import com.google.android.gms.location.LocationResult
import com.google.android.gms.location.LocationServices
import com.google.android.gms.location.LocationSettingsRequest
import com.google.android.gms.location.Priority
import com.google.android.gms.tasks.CancellationTokenSource
import com.workstamp.camera.model.CoordinateSystem
import com.workstamp.camera.model.LocationInfo
import com.workstamp.camera.utils.AppLogger
import com.workstamp.camera.utils.PermissionUtils
import java.util.concurrent.TimeUnit

/**
 * Google Play Services (GMS) FusedLocationProviderClient 兼容适配器：
 * - 运行时检测设备是否具备可用 GMS；无 GMS 设备自动跳过，无缝回退至 Android 原生 LocationManager；
 * - 有 GMS 设备上自动调用 FusedLocationProviderClient（lastLocation + getCurrentLocation + 持续更新），
 *   兼顾室内 Wi-Fi/基站融合出点与室外 GNSS 高精度。
 */
class GmsFusedLocationProvider(
    private val context: Context,
) {
    private val appContext = context.applicationContext
    private var fusedClient: FusedLocationProviderClient? = null
    private var activeCallback: LocationCallback? = null
    private var currentLocationToken: CancellationTokenSource? = null

    // 定位会话代号：每次 stop/start 自增，回调携带启动时代号，不匹配即丢弃
    @Volatile
    private var generation: Long = 0L

    fun isAvailable(): Boolean {
        return runCatching {
            GoogleApiAvailability.getInstance()
                .isGooglePlayServicesAvailable(appContext) == ConnectionResult.SUCCESS
        }.getOrDefault(false)
    }

    /**
     * 检查 GMS 高精度定位设置（含 Google 位置信息精确度 / Wi-Fi 扫描）：
     * 若系统关闭了高精度网络定位，通过官方 ResolvableApiException 回调拉起一键开启弹窗。
     */
    fun checkLocationSettings(
        onResolutionRequired: (IntentSenderRequest) -> Unit,
    ) {
        if (!isAvailable()) return
        val request = LocationRequest.Builder(Priority.PRIORITY_HIGH_ACCURACY, UPDATE_INTERVAL_MS)
            .setMinUpdateIntervalMillis(MIN_UPDATE_INTERVAL_MS)
            .build()
        val settingsRequest = LocationSettingsRequest.Builder()
            .addLocationRequest(request)
            .setAlwaysShow(true)
            .build()
        runCatching {
            LocationServices.getSettingsClient(appContext)
                .checkLocationSettings(settingsRequest)
                .addOnSuccessListener {
                    AppLogger.i(TAG, "谷歌定位设置检查通过")
                }
                .addOnFailureListener { ex ->
                    if (ex is ResolvableApiException) {
                        AppLogger.i(TAG, "谷歌定位设置需用户确认开启高精度")
                        val req = IntentSenderRequest.Builder(ex.resolution.intentSender).build()
                        onResolutionRequired(req)
                    } else {
                        AppLogger.w(TAG, "谷歌定位设置检查失败：${ex.message}")
                    }
                }
        }
    }

    /**
     * @param lowPower 已拿到可用位置后的维持模式：仅注册平衡精度（Wi-Fi/基站）低频更新，
     * 不再触发即时定位，避免 GNSS 在相机预览期间持续满负荷工作。
     */
    @SuppressLint("MissingPermission")
    fun startUpdates(
        onLocationUpdate: (LocationInfo) -> Unit,
        lowPower: Boolean = false,
    ): Boolean {
        if (!PermissionUtils.hasLocationPermission(appContext)) return false
        if (!isAvailable()) {
            AppLogger.i(TAG, "设备无谷歌服务，跳过谷歌融合定位，仅使用系统定位")
            return false
        }

        stopUpdates()
        val gen = generation

        val client = fusedClient ?: LocationServices.getFusedLocationProviderClient(appContext).also {
            fusedClient = it
        }

        if (!lowPower) {
            requestImmediateFixes(client, gen, onLocationUpdate)
        }

        // 注册持续融合定位更新
        val request = if (lowPower) {
            LocationRequest.Builder(Priority.PRIORITY_BALANCED_POWER_ACCURACY, LOW_POWER_INTERVAL_MS)
                .setMinUpdateIntervalMillis(LOW_POWER_MIN_INTERVAL_MS)
                .build()
        } else {
            LocationRequest.Builder(Priority.PRIORITY_HIGH_ACCURACY, UPDATE_INTERVAL_MS)
                .setMinUpdateIntervalMillis(MIN_UPDATE_INTERVAL_MS)
                .setWaitForAccurateLocation(false)
                .build()
        }

        val callback = object : LocationCallback() {
            override fun onLocationResult(result: LocationResult) {
                if (gen != generation) return
                val loc = result.lastLocation ?: return
                val info = toLocationInfo(loc)
                if (info.isValid) {
                    onLocationUpdate(info)
                }
            }
        }
        activeCallback = callback

        return runCatching {
            client.requestLocationUpdates(request, callback, Looper.getMainLooper())
            AppLogger.i(TAG, "谷歌融合定位已启动：模式=${if (lowPower) "低功耗" else "高精度"}")
            true
        }.onFailure { t ->
            AppLogger.w(TAG, "谷歌融合定位启动失败", t)
            activeCallback = null
        }.getOrDefault(false)
    }

    @SuppressLint("MissingPermission")
    private fun requestImmediateFixes(
        client: FusedLocationProviderClient,
        gen: Long,
        onLocationUpdate: (LocationInfo) -> Unit,
    ) {
        // 1. 先尝试快速读取 GMS 缓存位置（该 Task 不可取消，依赖会话代号丢弃停止后才到达的回调）
        runCatching {
            client.lastLocation.addOnSuccessListener { loc ->
                if (gen != generation) return@addOnSuccessListener
                if (loc != null) {
                    val info = toLocationInfo(loc)
                    if (info.isValid) {
                        AppLogger.d(TAG) { "收到谷歌缓存位置：精度=${info.accuracy}m，距今=${(System.currentTimeMillis() - info.timestamp) / 1000}秒" }
                        onLocationUpdate(info)
                    }
                }
            }
        }

        // 2. 主动触发平衡精度（室内 Wi-Fi/基站快出点）与高精度即时定位
        val tokenSource = CancellationTokenSource()
        currentLocationToken = tokenSource
        for (priority in listOf(Priority.PRIORITY_BALANCED_POWER_ACCURACY, Priority.PRIORITY_HIGH_ACCURACY)) {
            runCatching {
                client.getCurrentLocation(priority, tokenSource.token)
                    .addOnSuccessListener { loc ->
                        if (gen != generation) return@addOnSuccessListener
                        if (loc != null) {
                            val info = toLocationInfo(loc)
                            if (info.isValid) {
                                AppLogger.d(TAG) { "收到谷歌即时定位（${priorityName(priority)}）：精度=${info.accuracy}m" }
                                onLocationUpdate(info)
                            }
                        }
                    }
                    .addOnFailureListener { t ->
                        AppLogger.w(TAG, "谷歌即时定位失败（${priorityName(priority)}）：${t.message}")
                    }
            }
        }
    }

    fun stopUpdates() {
        generation++
        currentLocationToken?.cancel()
        currentLocationToken = null
        val client = fusedClient ?: return
        val callback = activeCallback ?: return
        runCatching { client.removeLocationUpdates(callback) }
        activeCallback = null
    }

    private fun toLocationInfo(loc: Location): LocationInfo {
        val validCoords = !(loc.latitude == 0.0 && loc.longitude == 0.0) &&
            loc.latitude in -90.0..90.0 &&
            loc.longitude in -180.0..180.0
        val nowMs = System.currentTimeMillis()
        val ts = if (loc.elapsedRealtimeNanos > 0L) {
            val ageNanos = (SystemClock.elapsedRealtimeNanos() - loc.elapsedRealtimeNanos).coerceAtLeast(0L)
            nowMs - TimeUnit.NANOSECONDS.toMillis(ageNanos)
        } else if (loc.time > 0L) {
            loc.time
        } else {
            nowMs
        }
        val acc = if (loc.hasAccuracy() && loc.accuracy > 0f) loc.accuracy else DEFAULT_UNKNOWN_ACCURACY
        return LocationInfo(
            latitude = loc.latitude,
            longitude = loc.longitude,
            accuracy = acc,
            address = "",
            timestamp = ts,
            coordinateSystem = CoordinateSystem.WGS_84,
            isValid = validCoords,
            provider = "gms_fused",
        )
    }

    private companion object {
        const val TAG = "GmsLocation"

        fun priorityName(priority: Int): String = when (priority) {
            Priority.PRIORITY_HIGH_ACCURACY -> "高精度"
            Priority.PRIORITY_BALANCED_POWER_ACCURACY -> "均衡"
            Priority.PRIORITY_LOW_POWER -> "低功耗"
            Priority.PRIORITY_PASSIVE -> "被动"
            else -> priority.toString()
        }
        const val UPDATE_INTERVAL_MS = 3_000L
        const val MIN_UPDATE_INTERVAL_MS = 1_500L
        const val LOW_POWER_INTERVAL_MS = 20_000L
        const val LOW_POWER_MIN_INTERVAL_MS = 10_000L
        const val DEFAULT_UNKNOWN_ACCURACY = 100f
    }
}
