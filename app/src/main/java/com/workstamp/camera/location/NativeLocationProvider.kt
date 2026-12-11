package com.workstamp.camera.location

import android.annotation.SuppressLint
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.os.Build
import android.os.Bundle
import android.os.CancellationSignal
import android.os.Looper
import android.os.SystemClock
import androidx.core.content.ContextCompat
import com.workstamp.camera.model.CoordinateSystem
import com.workstamp.camera.model.LocationInfo
import com.workstamp.camera.utils.AppLogger
import com.workstamp.camera.utils.PermissionUtils
import java.util.concurrent.TimeUnit

/**
 * Android 原生 LocationManager 多源定位实现：
 * - Android 12+ 优先纳入 FUSED_PROVIDER（融合 Wi-Fi / 基站 / GNSS，解决室内 network 关闭且 GPS 搜星慢的问题）；
 * - 同时监听 GPS_PROVIDER（室外高精度 WGS-84）、NETWORK_PROVIDER 与 PASSIVE_PROVIDER；
 * - Android 11+ 主动触发一次 getCurrentLocation 加速冷启动首次出点。
 */
class NativeLocationProvider(
    private val context: Context,
) {
    private val locationManager: LocationManager? =
        context.applicationContext.getSystemService(Context.LOCATION_SERVICE) as? LocationManager

    private var activeListener: LocationListener? = null
    private val registeredProviders = mutableSetOf<String>()
    private val activeSignals = mutableListOf<CancellationSignal>()

    // 定位会话代号：已排队到主线程的旧会话回调在 stop 后到达时据此丢弃
    @Volatile
    private var generation: Long = 0L

    private var serviceStateReceiver: BroadcastReceiver? = null

    fun hasPermission(): Boolean = PermissionUtils.hasLocationPermission(context)

    /**
     * 监听系统定位总开关（快捷设置里切换不会触发页面 onPause/onResume），回调在主线程。
     * 重复调用只保留一个监听。
     */
    fun watchServiceState(onChanged: (enabled: Boolean) -> Unit) {
        if (serviceStateReceiver != null) return
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(ctx: Context, intent: Intent) {
                onChanged(isLocationServiceEnabled())
            }
        }
        val registered = runCatching {
            ContextCompat.registerReceiver(
                context.applicationContext,
                receiver,
                IntentFilter(LocationManager.MODE_CHANGED_ACTION),
                ContextCompat.RECEIVER_NOT_EXPORTED,
            )
        }.isSuccess
        if (registered) serviceStateReceiver = receiver
    }

    fun unwatchServiceState() {
        val receiver = serviceStateReceiver ?: return
        serviceStateReceiver = null
        runCatching { context.applicationContext.unregisterReceiver(receiver) }
    }

    fun isLocationServiceEnabled(): Boolean {
        val lm = locationManager ?: return false
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            lm.isLocationEnabled
        } else {
            runCatching {
                lm.isProviderEnabled(LocationManager.GPS_PROVIDER) ||
                    lm.isProviderEnabled(LocationManager.NETWORK_PROVIDER)
            }.getOrDefault(false)
        }
    }

    /**
     * 读取系统最近一次定位（覆盖 FUSED / GPS / NETWORK / PASSIVE），仅在满足时效与精度时返回。
     */
    @SuppressLint("MissingPermission")
    fun getFreshLastKnownLocation(nowMs: Long = System.currentTimeMillis()): LocationInfo? {
        if (!hasPermission()) return null
        val lm = locationManager ?: return null
        val providerList = buildList {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                add(LocationManager.FUSED_PROVIDER)
            }
            add(LocationManager.GPS_PROVIDER)
            add(LocationManager.NETWORK_PROVIDER)
            add(LocationManager.PASSIVE_PROVIDER)
        }
        val candidates = providerList.mapNotNull { provider ->
            runCatching {
                if (lm.allProviders.contains(provider) && lm.isProviderEnabled(provider)) {
                    lm.getLastKnownLocation(provider)
                } else {
                    null
                }
            }.getOrNull()
        }

        val usable = candidates.map { toLocationInfo(it) }.filter { it.isUsableAt(nowMs) }
        // 有新鲜点取最精确的；否则退而取最新的较新缓存点（冷启动/室内立即出地址）
        return usable.filter { it.isFreshAt(nowMs) }.minByOrNull { it.accuracy }
            ?: usable.maxByOrNull { it.timestamp }
    }

    enum class Mode {
        /** 首次出点阶段：FUSED + GPS + NETWORK + PASSIVE 高频监听，并触发即时定位。 */
        HIGH_ACCURACY,

        /** 已有可用位置且无 GMS：关闭 GPS，仅 FUSED/NETWORK 低频 + PASSIVE。 */
        LOW_POWER,

        /** 已有可用位置且 GMS 在维持更新：仅 PASSIVE 搭便车，不主动驱动任何定位硬件。 */
        PASSIVE_ONLY,
    }

    /**
     * 注册多源原生定位监听；[Mode.HIGH_ACCURACY] 下在 Android 11+ 主动触发一次单次即时定位加速首帧出点。
     */
    @SuppressLint("MissingPermission")
    fun startUpdates(
        onLocationUpdate: (LocationInfo) -> Unit,
        onProviderStateChanged: () -> Unit,
        mode: Mode = Mode.HIGH_ACCURACY,
    ): Boolean {
        if (!hasPermission()) return false
        val lm = locationManager ?: return false
        stopUpdates()
        val gen = generation

        val listener = object : LocationListener {
            override fun onLocationChanged(location: Location) {
                if (gen != generation) return
                val info = toLocationInfo(location)
                if (info.isValid) {
                    onLocationUpdate(info)
                }
            }

            override fun onProviderEnabled(provider: String) {
                onProviderStateChanged()
            }

            override fun onProviderDisabled(provider: String) {
                onProviderStateChanged()
            }

            @Deprecated("Deprecated in Android API 29")
            override fun onStatusChanged(provider: String?, status: Int, extras: Bundle?) = Unit
        }
        activeListener = listener

        val providers = buildList {
            when (mode) {
                Mode.HIGH_ACCURACY -> {
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                        add(Triple(LocationManager.FUSED_PROVIDER, FUSED_INTERVAL_MS, MIN_DISTANCE_METERS))
                    }
                    add(Triple(LocationManager.GPS_PROVIDER, GPS_INTERVAL_MS, MIN_DISTANCE_METERS))
                    add(Triple(LocationManager.NETWORK_PROVIDER, NETWORK_INTERVAL_MS, MIN_DISTANCE_METERS))
                }
                Mode.LOW_POWER -> {
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                        add(Triple(LocationManager.FUSED_PROVIDER, LOW_POWER_INTERVAL_MS, MIN_DISTANCE_METERS))
                    }
                    add(Triple(LocationManager.NETWORK_PROVIDER, LOW_POWER_INTERVAL_MS, MIN_DISTANCE_METERS))
                }
                Mode.PASSIVE_ONLY -> Unit
            }
            add(Triple(LocationManager.PASSIVE_PROVIDER, PASSIVE_INTERVAL_MS, MIN_DISTANCE_METERS))
        }

        var anyRegistered = false
        for ((provider, intervalMs, minDist) in providers) {
            val supported = runCatching { lm.allProviders.contains(provider) }.getOrDefault(false)
            val enabled = runCatching { lm.isProviderEnabled(provider) }.getOrDefault(false)
            if (supported && enabled) {
                runCatching {
                    lm.requestLocationUpdates(
                        provider,
                        intervalMs,
                        minDist,
                        listener,
                        Looper.getMainLooper(),
                    )
                    registeredProviders += provider
                    anyRegistered = true
                }.onFailure { t ->
                    AppLogger.w(TAG, "系统定位源注册失败：$provider", t)
                }
            }
        }

        // Android 11+ 主动触发单次即时定位，显著缩短室内/冷启动首次出点时间
        if (mode == Mode.HIGH_ACCURACY && Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            val immediateProviders = buildList {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                    add(LocationManager.FUSED_PROVIDER)
                }
                add(LocationManager.NETWORK_PROVIDER)
                add(LocationManager.GPS_PROVIDER)
            }
            val executor = ContextCompat.getMainExecutor(context)
            for (provider in immediateProviders) {
                val enabled = runCatching {
                    lm.allProviders.contains(provider) && lm.isProviderEnabled(provider)
                }.getOrDefault(false)
                if (!enabled) continue
                val signal = CancellationSignal()
                activeSignals += signal
                runCatching {
                    lm.getCurrentLocation(provider, signal, executor) { loc ->
                        if (gen != generation) return@getCurrentLocation
                        if (loc != null) {
                            val info = toLocationInfo(loc)
                            if (info.isValid) {
                                onLocationUpdate(info)
                            }
                        }
                    }
                    anyRegistered = true
                }.onFailure { t ->
                    AppLogger.w(TAG, "系统单次定位请求失败：$provider", t)
                }
            }
        }

        val modeText = when (mode) {
            Mode.HIGH_ACCURACY -> "高精度"
            Mode.LOW_POWER -> "低功耗"
            Mode.PASSIVE_ONLY -> "仅被动监听"
        }
        AppLogger.i(TAG, "系统定位已启动：模式=$modeText，定位源=$registeredProviders")
        return anyRegistered
    }

    fun stopUpdates() {
        generation++
        activeSignals.forEach { runCatching { it.cancel() } }
        activeSignals.clear()
        val lm = locationManager ?: return
        val listener = activeListener ?: return
        runCatching { lm.removeUpdates(listener) }
        activeListener = null
        registeredProviders.clear()
    }

    private fun toLocationInfo(loc: Location): LocationInfo {
        val validCoords = !(loc.latitude == 0.0 && loc.longitude == 0.0) &&
            loc.latitude in -90.0..90.0 &&
            loc.longitude in -180.0..180.0
        // 优先用 elapsedRealtimeNanos 换算真实单调年龄，彻底规避 GPS 与系统墙钟偏差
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
            provider = loc.provider.orEmpty(),
        )
    }

    private companion object {
        const val TAG = "NativeLocation"
        const val FUSED_INTERVAL_MS = 3_000L
        const val GPS_INTERVAL_MS = 3_000L
        const val NETWORK_INTERVAL_MS = 5_000L
        const val PASSIVE_INTERVAL_MS = 10_000L
        const val LOW_POWER_INTERVAL_MS = 20_000L
        const val MIN_DISTANCE_METERS = 0f
        const val DEFAULT_UNKNOWN_ACCURACY = 100f
    }
}
