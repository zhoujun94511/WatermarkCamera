package com.workstamp.camera.location

import android.content.Context
import android.content.SharedPreferences
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import androidx.activity.result.IntentSenderRequest
import com.workstamp.camera.i18n.ContentLanguage
import com.workstamp.camera.model.AddressSource
import com.workstamp.camera.model.LocationInfo
import com.workstamp.camera.utils.AddressFormatter
import com.workstamp.camera.utils.AppLogger
import com.workstamp.camera.utils.CoordinateConverter
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.concurrent.atomic.AtomicLong

/**
 * 定位仓库：统一调度原生定位源、多级逆地理编码链、轻量本地缓存、时效/精度校验与超时降级。
 * 核心原则：
 * 1. 绝不使用过期位置冒充当前拍摄地点；
 * 2. 逆地理失败或无网时，保留有效 GPS 坐标用于 EXIF，地址可降级至离线行政区划、经纬度文本或「位置暂不可用」；
 * 3. 任何定位失败或超时均不阻塞相机拍照。
 */
class LocationRepository(
    private val locationProvider: NativeLocationProvider?,
    private val geocodingProvider: GeocodingProvider,
    private val prefs: SharedPreferences? = null,
    private val clockMs: () -> Long = { System.currentTimeMillis() },
    private val externalScope: CoroutineScope? = null,
    private val gmsLocationProvider: GmsFusedLocationProvider? = null,
    private val ipFallbackProvider: IpLocationFallbackProvider? = null,
) : LocationService {

    constructor(context: Context) : this(
        locationProvider = NativeLocationProvider(context.applicationContext),
        geocodingProvider = ChainedGeocodingProvider(
            providers = listOf(
                BaiduGeocodingProvider(),
                NativeGeocodingProvider(context.applicationContext),
                NominatimGeocodingProvider(),
                OfflineCityGeoProvider(context.applicationContext),
                CoordinateTextProvider(),
            ),
            isNetworkAvailable = { isNetworkConnected(context.applicationContext) },
        ),
        prefs = context.applicationContext.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE),
        gmsLocationProvider = GmsFusedLocationProvider(context.applicationContext),
        ipFallbackProvider = IpLocationFallbackProvider(),
    )

    private val scope: CoroutineScope = externalScope ?: CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val stateLock = Any()
    private val geocodeRequestSeq = AtomicLong(0L)

    private val _locationState = MutableStateFlow<LocationState>(LocationState.Idle)
    override val locationState: StateFlow<LocationState> = _locationState.asStateFlow()

    @Volatile
    private var latestLocation: LocationInfo? = null

    // 最近解析过的地址（新到旧，stateLock 保护）：室内定位在两处间来回跳时也能命中，避免反复请求在线逆地理
    private val recentAddresses = ArrayDeque<CachedAddress>()

    private var geocodeJob: Job? = null
    private var geocodeTargetLat: Double = 0.0
    private var geocodeTargetLng: Double = 0.0
    private var geocodeTargetAccuracy: Float = 0f
    private var watchdogJob: Job? = null
    private var ipOnlyJob: Job? = null

    @Volatile
    private var isLocatingActive: Boolean = false

    // 页面要求定位（start 之后、stop 之前）；系统定位开关变化时据此决定是否自动恢复
    @Volatile
    private var locatingWanted: Boolean = false

    @Volatile
    private var offlinePrewarmStarted: Boolean = false

    // 定位功耗分级：首次出点用高精度，拿到可用位置后降级维持，位置过旧时再升回高精度
    @Volatile
    private var powerMode: LocationPowerMode = LocationPowerMode.HIGH_ACCURACY

    // 每次 start/stop 自增；延迟执行的功耗切换据此丢弃上一会话的过期请求
    @Volatile
    private var locatingSession: Long = 0L

    private var powerJob: Job? = null

    // 最近一次逆地理失败的位置与时间（stateLock 保护），用于失败退避
    private var lastGeocodeFailLat: Double = 0.0
    private var lastGeocodeFailLng: Double = 0.0
    private var lastGeocodeFailAtMs: Long = 0L

    // 最近一次真实（非 IP）定位，含已过期的缓存点；stateLock 保护
    private var realFixHint: LocationInfo? = null

    init {
        restoreLightweightCache()
    }

    override fun startLocating() {
        val provider = locationProvider ?: return
        if (!provider.hasPermission()) {
            startIpOnlyLocating(LocationState.PermissionDenied)
            return
        }
        locatingWanted = true
        provider.watchServiceState(::onServiceStateChanged)
        if (!provider.isLocationServiceEnabled()) {
            startIpOnlyLocating(LocationState.ServiceDisabled)
            return
        }
        ipOnlyJob?.cancel()
        ipOnlyJob = null

        if (isLocatingActive) {
            return
        }

        if (!offlinePrewarmStarted) {
            offlinePrewarmStarted = true
            scope.launch { geocodingProvider.prewarm() }
        }

        // 未授权期间拿到的 IP 城市先保留展示，硬件点到达后直接替换，不再回退到「正在定位」
        val ipCarryOver = synchronized(stateLock) {
            latestLocation?.takeIf { it.provider == IpLocationFallbackProvider.PROVIDER_NAME && it.isUsableAt(clockMs()) }
        }
        _locationState.value = if (ipCarryOver != null) LocationState.Success(ipCarryOver) else LocationState.Locating
        locatingSession++
        powerMode = LocationPowerMode.HIGH_ACCURACY

        val freshLastKnown = provider.getFreshLastKnownLocation(clockMs())
        if (freshLastKnown != null) {
            onRawLocationReceived(freshLastKnown)
        }

        val started = startProviderUpdates(LocationPowerMode.HIGH_ACCURACY)
        if (!started && freshLastKnown == null) {
            _locationState.value = LocationState.Unavailable("定位服务暂不可用")
            return
        }

        isLocatingActive = true
        startWatchdog()
    }

    /**
     * 未授予定位权限或系统定位开关关闭：GPS、Wi-Fi、基站均不可用，只能按网络 IP 估算城市。
     * 结果仅用于水印城市级地址，不写入 EXIF 坐标；同一进程内 30 分钟内复用，避免重复请求。
     * IP 也拿不到（如无网）时保持 [blockedState]，界面据此提示去授权或开启定位。
     */
    private fun startIpOnlyLocating(blockedState: LocationState) {
        val cached = synchronized(stateLock) {
            latestLocation?.takeIf { it.provider == IpLocationFallbackProvider.PROVIDER_NAME && it.isUsableAt(clockMs()) }
        }
        if (cached != null) {
            _locationState.value = LocationState.Success(cached)
            return
        }
        _locationState.value = blockedState
        val ipProvider = ipFallbackProvider ?: return
        if (ipOnlyJob?.isActive == true) return
        val session = locatingSession
        ipOnlyJob = scope.launch {
            val reason = if (blockedState is LocationState.ServiceDisabled) "系统定位已关闭" else "未授予定位权限"
            AppLogger.i(TAG, "${reason}，改用网络IP估算城市")
            val ipLoc = ipProvider.fetchIpLocation(clockMs())
            if (ipLoc == null) {
                AppLogger.w(TAG, "网络IP估算城市失败，保持「${reason}」提示")
                return@launch
            }
            synchronized(stateLock) {
                if (session != locatingSession || isLocatingActive) return@launch
                latestLocation = ipLoc
                _locationState.value = LocationState.Success(ipLoc)
            }
        }
    }

    private fun startProviderUpdates(mode: LocationPowerMode): Boolean {
        val lowPower = mode == LocationPowerMode.LOW_POWER
        val gmsStarted = gmsLocationProvider?.startUpdates(
            onLocationUpdate = { raw -> onRawLocationReceived(raw) },
            lowPower = lowPower,
        ) ?: false
        val nativeMode = when {
            !lowPower -> NativeLocationProvider.Mode.HIGH_ACCURACY
            gmsStarted -> NativeLocationProvider.Mode.PASSIVE_ONLY
            else -> NativeLocationProvider.Mode.LOW_POWER
        }
        val nativeStarted = locationProvider?.startUpdates(
            onLocationUpdate = { raw -> onRawLocationReceived(raw) },
            onProviderStateChanged = {
                if (locationProvider?.isLocationServiceEnabled() == false) {
                    _locationState.value = LocationState.ServiceDisabled
                }
            },
            mode = nativeMode,
        ) ?: false
        return gmsStarted || nativeStarted
    }

    /** 收到首个可用硬件定位点后，保持短暂高精度校准，再降级为低功耗维持。 */
    private fun maybeScheduleLowPowerLocked(raw: LocationInfo) {
        if (locationProvider == null && gmsLocationProvider == null) return
        if (!isLocatingActive || powerMode != LocationPowerMode.HIGH_ACCURACY) return
        if (powerJob?.isActive == true) return
        if (!qualifiesForLowPower(raw, clockMs())) return
        val session = locatingSession
        // 网络点很快就能达到降级门槛，而 GPS 首次搜星常需 15~30 秒；未拿到卫星级点时多留些时间再降级
        val dwellMs = if (isSatelliteGrade(raw)) HIGH_ACCURACY_DWELL_MS else HIGH_ACCURACY_DWELL_NO_SATELLITE_MS
        powerJob = scope.launch {
            delay(dwellMs)
            switchPowerMode(session, LocationPowerMode.LOW_POWER)
        }
    }

    private suspend fun switchPowerMode(session: Long, target: LocationPowerMode) {
        withContext(Dispatchers.Main.immediate) {
            if (!isLocatingActive || session != locatingSession || powerMode == target) return@withContext
            powerMode = target
            AppLogger.i(TAG, "定位功耗模式切换为 ${if (target == LocationPowerMode.LOW_POWER) "低功耗" else "高精度"}")
            startProviderUpdates(target)
            if (target == LocationPowerMode.LOW_POWER) {
                powerJob = scope.launch { monitorLowPowerFreshness(session) }
            }
        }
    }

    /** 低功耗下 Wi-Fi/基站可能长期无点（如户外无网），位置过旧时升回高精度，保证拍照时坐标仍新鲜。 */
    private suspend fun monitorLowPowerFreshness(session: Long) {
        while (true) {
            delay(LOW_POWER_CHECK_INTERVAL_MS)
            val latest = latestLocation
            if (isLowPowerFixStale(latest, clockMs())) {
                switchPowerMode(session, LocationPowerMode.HIGH_ACCURACY)
                return
            }
        }
    }

    override fun checkLocationSettings(onResolutionRequired: (IntentSenderRequest) -> Unit) {
        gmsLocationProvider?.checkLocationSettings(onResolutionRequired)
    }

    override fun refreshLocation() {
        stopLocating()
        synchronized(stateLock) {
            recentAddresses.clear()
            // 用户主动刷新时跳过失败退避，立即重试逆地理
            lastGeocodeFailAtMs = 0L
            // 仅清除弱可信的 IP 兜底点，避免刷新后依然展示旧 IP 城市
            if (latestLocation?.provider == IpLocationFallbackProvider.PROVIDER_NAME) {
                latestLocation = null
            }
        }
        startLocating()
    }

    /** 应用语言切换后丢弃旧语言的地址（缓存与当前点），定位中则立即按新语言重新解析。 */
    fun onContentLanguageChanged() {
        synchronized(stateLock) {
            recentAddresses.clear()
            lastGeocodeFailAtMs = 0L
            latestLocation = null
        }
        if (locatingWanted) {
            refreshLocation()
        } else {
            _locationState.value = LocationState.Idle
        }
    }

    override fun stopLocating() {
        locatingWanted = false
        locationProvider?.unwatchServiceState()
        haltLocating()
    }

    /** 定位期间用户在快捷设置里开关系统定位：关闭时停掉定位源，重新打开时自动恢复。 */
    private fun onServiceStateChanged(enabled: Boolean) {
        if (!locatingWanted) return
        if (enabled) {
            if (!isLocatingActive) {
                AppLogger.i(TAG, "系统定位已重新开启，恢复定位")
                startLocating()
            }
        } else if (isLocatingActive || _locationState.value !is LocationState.ServiceDisabled) {
            AppLogger.i(TAG, "系统定位已被关闭，暂停定位")
            if (isLocatingActive) haltLocating()
            startIpOnlyLocating(LocationState.ServiceDisabled)
        }
    }

    private fun haltLocating() {
        isLocatingActive = false
        locatingSession++
        powerJob?.cancel()
        powerJob = null
        powerMode = LocationPowerMode.HIGH_ACCURACY
        geocodeRequestSeq.incrementAndGet()
        watchdogJob?.cancel()
        watchdogJob = null
        ipOnlyJob?.cancel()
        ipOnlyJob = null
        geocodeJob?.cancel()
        geocodeJob = null
        gmsLocationProvider?.stopUpdates()
        locationProvider?.stopUpdates()
    }

    override fun getFreshLocationForCapture(nowMs: Long): LocationInfo? {
        val current = synchronized(stateLock) { latestLocation } ?: return null
        return current.takeIf { it.isUsableAt(nowMs) }
    }

    /**
     * 接收新的原始坐标点（同时供单元测试直接驱动验证）。
     */
    internal fun onRawLocationReceived(raw: LocationInfo) {
        val now = clockMs()
        rememberRealFixHint(raw)
        if (!raw.isUsableAt(now)) {
            AppLogger.d(TAG) { "忽略过旧或精度过低的定位点：来源=${raw.provider}，精度=${raw.accuracy}m，距今=${(now - raw.timestamp) / 1000}秒" }
            return
        }
        val reqSeq: Long
        synchronized(stateLock) {
            val prev = latestLocation
            val rejectReason = prev?.let { worseThanCurrentReason(raw, it, now) }
            if (rejectReason != null) {
                AppLogger.d(TAG) { "忽略定位点（$rejectReason）：来源=${raw.provider}，精度=${raw.accuracy}m" }
                return
            }
            if (!raw.isFreshAt(now, MAX_LOCATION_AGE_MS, MAX_ACCURACY_METERS)) {
                AppLogger.i(TAG, "暂无实时定位，先用系统缓存位置：来源=${raw.provider}，精度=${raw.accuracy}m，距今=${(now - raw.timestamp) / 1000}秒")
            }

            maybeScheduleLowPowerLocked(raw)

            // 附近解析过的地址仍在有效期内则直接复用，不再请求逆地理
            val cached = findReusableAddressLocked(raw, now)
            if (cached != null) {
                geocodeRequestSeq.incrementAndGet()
                geocodeJob?.cancel()
                val resolved = raw.copy(
                    address = cached.address,
                    city = cached.city,
                    district = cached.district,
                    addressSource = cached.source,
                )
                latestLocation = resolved
                watchdogJob?.cancel()
                emitSuccessLocked(resolved)
                return
            }

            // 仅复用同位置附近的真实硬件解析地址，不将 IP 兜底地址延续到硬件点
            val prevValidAddr = prev?.takeIf {
                it.provider != IpLocationFallbackProvider.PROVIDER_NAME &&
                    it.address.isNotBlank() &&
                    it.address != AddressFormatter.FALLBACK_UNAVAILABLE &&
                    CoordinateConverter.distanceMeters(it.latitude, it.longitude, raw.latitude, raw.longitude) <= ADDRESS_CACHE_DISTANCE_METERS
            }

            val provisional = if (prevValidAddr != null) {
                raw.copy(
                    address = prevValidAddr.address,
                    city = prevValidAddr.city,
                    district = prevValidAddr.district,
                    addressSource = prevValidAddr.addressSource,
                )
            } else {
                raw.copy(address = AddressFormatter.FALLBACK_UNAVAILABLE)
            }
            latestLocation = provisional

            if (geocodeJob?.isActive == true &&
                CoordinateConverter.distanceMeters(geocodeTargetLat, geocodeTargetLng, raw.latitude, raw.longitude) <=
                addressReuseDistanceMeters(geocodeTargetAccuracy, raw.accuracy)
            ) {
                return
            }

            // 同一位置附近刚失败过（弱网/限流），退避期内不重复发起整条逆地理链；
            // 但需给出明确状态，避免暖启动点落在退避期时一直停在「定位中」
            if (isInGeocodeFailureBackoffLocked(raw.latitude, raw.longitude, now)) {
                watchdogJob?.cancel()
                if (prevValidAddr != null) {
                    emitSuccessLocked(provisional)
                } else if (_locationState.value is LocationState.Locating) {
                    _locationState.value = LocationState.Unavailable(AddressFormatter.FALLBACK_UNAVAILABLE)
                }
                return
            }

            watchdogJob?.cancel()
            geocodeJob?.cancel()
            geocodeTargetLat = raw.latitude
            geocodeTargetLng = raw.longitude
            geocodeTargetAccuracy = raw.accuracy
            reqSeq = geocodeRequestSeq.incrementAndGet()
        }

        geocodeJob = scope.launch {
            val addrResult = geocodingProvider.reverseGeocode(
                latitude = raw.latitude,
                longitude = raw.longitude,
                coordinateSystem = raw.coordinateSystem,
            )
            val resolvedOk = addrResult.success &&
                addrResult.formattedAddress.isNotBlank() &&
                addrResult.formattedAddress != AddressFormatter.FALLBACK_UNAVAILABLE
            val resolvedAddress = if (resolvedOk) {
                addrResult.formattedAddress
            } else {
                AddressFormatter.FALLBACK_UNAVAILABLE
            }
            val finalInfo = raw.copy(
                address = resolvedAddress,
                city = addrResult.city,
                district = addrResult.district,
                addressSource = if (resolvedOk) addrResult.source else AddressSource.NONE,
            )
            synchronized(stateLock) {
                if (reqSeq != geocodeRequestSeq.get()) {
                    AppLogger.d(TAG, "丢弃已过期的地址解析结果（请求序号=$reqSeq）")
                    return@launch
                }
                // 解析期间若已收到附近更新的点，把地址套到最新点上，不把坐标回退到发起请求时的旧点
                val current = latestLocation
                val applied = if (current != null &&
                    current.timestamp > raw.timestamp &&
                    CoordinateConverter.distanceMeters(current.latitude, current.longitude, raw.latitude, raw.longitude) <=
                    addressReuseDistanceMeters(raw.accuracy, current.accuracy)
                ) {
                    current.copy(
                        address = finalInfo.address,
                        city = finalInfo.city,
                        district = finalInfo.district,
                        addressSource = finalInfo.addressSource,
                    )
                } else {
                    finalInfo
                }
                latestLocation = applied
                if (resolvedOk) {
                    lastGeocodeFailAtMs = 0L
                    saveLightweightCache(
                        lat = raw.latitude,
                        lng = raw.longitude,
                        address = resolvedAddress,
                        city = addrResult.city,
                        district = addrResult.district,
                        source = addrResult.source,
                        accuracy = raw.accuracy,
                        nowMs = clockMs(),
                    )
                    emitSuccessLocked(applied)
                } else {
                    lastGeocodeFailLat = raw.latitude
                    lastGeocodeFailLng = raw.longitude
                    lastGeocodeFailAtMs = clockMs()
                    // 保留有效 WGS-84 坐标供 EXIF 写入，但对外明确报告地址不可用，避免 UI 误显成功态
                    _locationState.value = LocationState.Unavailable(AddressFormatter.FALLBACK_UNAVAILABLE)
                }
            }
        }
    }

    private fun isInGeocodeFailureBackoffLocked(lat: Double, lng: Double, nowMs: Long): Boolean {
        if (lastGeocodeFailAtMs <= 0L) return false
        if (nowMs - lastGeocodeFailAtMs >= GEOCODE_FAILURE_BACKOFF_MS) return false
        val dist = CoordinateConverter.distanceMeters(lastGeocodeFailLat, lastGeocodeFailLng, lat, lng)
        return dist <= ADDRESS_CACHE_DISTANCE_METERS
    }

    /**
     * 地址与来源未变且位移小于 [EMIT_MIN_DISTANCE_METERS] 时不重复发射状态，
     * 仅静默刷新 latestLocation 时间戳，避免定位高频回调造成 UI 重绘风暴。
     */
    private fun emitSuccessLocked(info: LocationInfo) {
        val current = (_locationState.value as? LocationState.Success)?.location
        if (current != null &&
            current.address == info.address &&
            current.addressSource == info.addressSource &&
            current.provider != IpLocationFallbackProvider.PROVIDER_NAME &&
            CoordinateConverter.distanceMeters(current.latitude, current.longitude, info.latitude, info.longitude) < EMIT_MIN_DISTANCE_METERS
        ) {
            return
        }
        _locationState.value = LocationState.Success(info)
    }

    private fun startWatchdog() {
        watchdogJob?.cancel()
        watchdogJob = scope.launch {
            delay(IP_FALLBACK_DELAY_MS)
            // 已失效的旧点（进程常驻、隔天在室内重开）不应阻止 IP 兜底
            val shouldTryIp = synchronized(stateLock) {
                latestLocation?.isUsableAt(clockMs()) != true && _locationState.value is LocationState.Locating
            }
            if (shouldTryIp && ipFallbackProvider != null) {
                val ipLoc = ipFallbackProvider.fetchIpLocation(clockMs())
                    ?.takeUnless { conflictsWithRealFixHint(it, clockMs()) }
                if (ipLoc != null) {
                    val applied = synchronized(stateLock) {
                        // 绝不覆盖已到达的硬件定位点
                        if (latestLocation?.isUsableAt(clockMs()) != true && _locationState.value is LocationState.Locating) {
                            latestLocation = ipLoc
                            _locationState.value = LocationState.Success(ipLoc)
                            true
                        } else {
                            false
                        }
                    }
                    if (applied) return@launch
                }
            }
            delay((LOCATING_WATCHDOG_MS - IP_FALLBACK_DELAY_MS).coerceAtLeast(1_000L))
            synchronized(stateLock) {
                if (_locationState.value is LocationState.Locating) {
                    AppLogger.w(TAG, "定位超时：${LOCATING_WATCHDOG_MS / 1000}秒内未获得任何可用位置")
                    _locationState.value = LocationState.Unavailable(AddressFormatter.FALLBACK_UNAVAILABLE)
                }
            }
        }
    }

    /** 记录系统给出的最近一次真实定位（不论新旧），用于甄别 VPN/代理导致的 IP 定位漂移。 */
    private fun rememberRealFixHint(raw: LocationInfo) {
        if (raw.provider == IpLocationFallbackProvider.PROVIDER_NAME) return
        if (!raw.isFreshAt(raw.timestamp, Long.MAX_VALUE, Float.MAX_VALUE)) return
        synchronized(stateLock) {
            val hint = realFixHint
            if (hint == null || raw.timestamp > hint.timestamp) realFixHint = raw
        }
    }

    private fun conflictsWithRealFixHint(ipLoc: LocationInfo, nowMs: Long): Boolean {
        val hint = synchronized(stateLock) { realFixHint } ?: return false
        if (nowMs - hint.timestamp > REAL_FIX_HINT_MAX_AGE_MS) return false
        val dist = CoordinateConverter.distanceMeters(hint.latitude, hint.longitude, ipLoc.latitude, ipLoc.longitude)
        if (dist <= IP_FALLBACK_MAX_DISTANCE_METERS) return false
        AppLogger.w(TAG, "丢弃IP定位结果：与最近一次真实定位相距${dist.toLong() / 1000}公里（可能开了VPN或代理）")
        return true
    }

    private fun findReusableAddressLocked(raw: LocationInfo, nowMs: Long): CachedAddress? =
        recentAddresses.firstOrNull { entry ->
            entry.lang == ContentLanguage.current &&
                nowMs - entry.savedAtMs <= entry.ttlMs &&
                CoordinateConverter.distanceMeters(entry.lat, entry.lng, raw.latitude, raw.longitude) <=
                addressReuseDistanceMeters(entry.accuracy, raw.accuracy)
        }

    private fun restoreLightweightCache() {
        val p = prefs ?: return
        val savedAt = p.getLong(KEY_SAVED_AT, 0L)
        if (savedAt <= 0L || clockMs() - savedAt > ADDRESS_CACHE_TTL_MS) {
            return
        }
        val lat = java.lang.Double.longBitsToDouble(p.getLong(KEY_LAT, 0L))
        val lng = java.lang.Double.longBitsToDouble(p.getLong(KEY_LNG, 0L))
        val addr = p.getString(KEY_ADDRESS, "").orEmpty()
        if (addr.isNotBlank() && !(lat == 0.0 && lng == 0.0)) {
            recentAddresses.addFirst(
                CachedAddress(
                    lat = lat,
                    lng = lng,
                    accuracy = p.getFloat(KEY_ACCURACY, 0f),
                    address = addr,
                    city = p.getString(KEY_CITY, "").orEmpty(),
                    district = p.getString(KEY_DISTRICT, "").orEmpty(),
                    source = runCatching {
                        AddressSource.valueOf(p.getString(KEY_SOURCE, AddressSource.NONE.name) ?: AddressSource.NONE.name)
                    }.getOrDefault(AddressSource.NONE),
                    savedAtMs = savedAt,
                    ttlMs = ADDRESS_CACHE_TTL_MS,
                    // 旧版本缓存未记录语言，均为简体中文
                    lang = runCatching { ContentLanguage.valueOf(p.getString(KEY_LANG, null) ?: ContentLanguage.ZH.name) }
                        .getOrDefault(ContentLanguage.ZH),
                ),
            )
        }
    }

    /**
     * 在线解析结果缓存 30 分钟并持久化；离线行政区划与经纬度文本只是近似兜底，
     * 仅短暂缓存避免弱网下逐点重试在线链，且不持久化，联网后尽快升级为街道级地址。
     */
    private fun saveLightweightCache(
        lat: Double,
        lng: Double,
        address: String,
        city: String,
        district: String,
        source: AddressSource,
        accuracy: Float,
        nowMs: Long,
    ) {
        val offline = source == AddressSource.OFFLINE_CITY_GEO || source == AddressSource.COORDINATES
        recentAddresses.addFirst(
            CachedAddress(
                lat = lat,
                lng = lng,
                accuracy = accuracy,
                address = address,
                city = city,
                district = district,
                source = source,
                savedAtMs = nowMs,
                ttlMs = if (offline) OFFLINE_ADDRESS_CACHE_TTL_MS else ADDRESS_CACHE_TTL_MS,
                lang = ContentLanguage.current,
            ),
        )
        while (recentAddresses.size > ADDRESS_CACHE_MAX_ENTRIES) recentAddresses.removeLast()
        if (offline) return

        prefs?.edit()
            ?.putLong(KEY_LAT, java.lang.Double.doubleToRawLongBits(lat))
            ?.putLong(KEY_LNG, java.lang.Double.doubleToRawLongBits(lng))
            ?.putString(KEY_ADDRESS, address)
            ?.putString(KEY_CITY, city)
            ?.putString(KEY_DISTRICT, district)
            ?.putString(KEY_SOURCE, source.name)
            ?.putFloat(KEY_ACCURACY, accuracy)
            ?.putString(KEY_LANG, ContentLanguage.current.name)
            ?.putLong(KEY_SAVED_AT, nowMs)
            ?.apply()
    }

    companion object {
        private const val TAG = "LocationRepo"
        private const val PREF_NAME = "wc_location_cache"
        private const val KEY_LAT = "lat"
        private const val KEY_LNG = "lng"
        private const val KEY_ADDRESS = "address"
        private const val KEY_CITY = "city"
        private const val KEY_DISTRICT = "district"
        private const val KEY_SOURCE = "source"
        private const val KEY_SAVED_AT = "saved_at"
        private const val KEY_LANG = "lang"
        private const val KEY_ACCURACY = "accuracy"

        const val MAX_LOCATION_AGE_MS = LocationInfo.DEFAULT_MAX_AGE_MS
        const val MAX_ACCURACY_METERS = LocationInfo.DEFAULT_MAX_ACCURACY_METERS
        const val ADDRESS_CACHE_TTL_MS = 30 * 60_000L
        const val ADDRESS_CACHE_DISTANCE_METERS = 50.0
        const val ADDRESS_CACHE_MAX_REUSE_METERS = 150.0
        const val ADDRESS_CACHE_MAX_ENTRIES = 8
        const val OFFLINE_ADDRESS_CACHE_TTL_MS = 60_000L

        /**
         * 两点相距不超过二者中较好的定位误差即视为同一地点，复用已解析地址，避免误差抖动反复请求在线逆地理。
         * 下限保证精确点之间的小位移不重复请求，上限防止粗定位点把较远的地址带过来。
         */
        internal fun addressReuseDistanceMeters(accuracyA: Float, accuracyB: Float): Double =
            minOf(accuracyA, accuracyB).toDouble()
                .coerceIn(ADDRESS_CACHE_DISTANCE_METERS, ADDRESS_CACHE_MAX_REUSE_METERS)
        const val GPS_PRIORITY_WINDOW_MS = 15_000L
        const val SATELLITE_GRADE_ACCURACY_METERS = 30f

        const val SIGNIFICANTLY_NEWER_MS = 60_000L
        const val SIGNIFICANTLY_LESS_ACCURATE_METERS = 200f

        internal fun isSatelliteGrade(info: LocationInfo): Boolean =
            info.provider == "gps" ||
                (info.provider != IpLocationFallbackProvider.PROVIDER_NAME && info.accuracy <= SATELLITE_GRADE_ACCURACY_METERS)

        /**
         * 参照谷歌 isBetterLocation 判断新点是否应被忽略，返回原因；可接受时返回 null。
         * - IP 兜底点或已失效的当前点，任何真实新点都可替换；
         * - 比当前点更旧的点（如异步返回的系统缓存）一律忽略；
         * - 卫星级当前点在 15 秒内不被明显更差的网络/基站点替换（融合定位命中 GPS 时 provider 为 fused，按精度判断）；
         * - 1 分钟内不被精度差 200m 以上的点替换。
         */
        internal fun worseThanCurrentReason(raw: LocationInfo, prev: LocationInfo, nowMs: Long): String? {
            if (prev.provider == IpLocationFallbackProvider.PROVIDER_NAME || !prev.isUsableAt(nowMs)) return null
            if (raw.timestamp < prev.timestamp) return "比当前位置更旧"
            val newerBy = raw.timestamp - prev.timestamp
            if (isSatelliteGrade(prev) &&
                raw.provider != "gps" &&
                newerBy < GPS_PRIORITY_WINDOW_MS &&
                raw.accuracy > maxOf(prev.accuracy * 1.5f, SATELLITE_GRADE_ACCURACY_METERS)
            ) {
                return "已有精度${prev.accuracy}m的卫星级定位"
            }
            if (newerBy < SIGNIFICANTLY_NEWER_MS && raw.accuracy - prev.accuracy > SIGNIFICANTLY_LESS_ACCURATE_METERS) {
                return "精度比当前位置差200m以上"
            }
            return null
        }
        const val IP_FALLBACK_DELAY_MS = 6_000L
        const val LOCATING_WATCHDOG_MS = 12_000L
        const val GEOCODE_FAILURE_BACKOFF_MS = 15_000L
        const val EMIT_MIN_DISTANCE_METERS = 5.0
        const val HIGH_ACCURACY_DWELL_MS = 10_000L
        const val HIGH_ACCURACY_DWELL_NO_SATELLITE_MS = 30_000L
        const val LOW_POWER_ENTRY_ACCURACY_METERS = 200f
        const val LOW_POWER_CHECK_INTERVAL_MS = 15_000L
        const val LOW_POWER_STALE_MS = 90_000L
        const val REAL_FIX_HINT_MAX_AGE_MS = 6 * 60 * 60_000L
        const val IP_FALLBACK_MAX_DISTANCE_METERS = 100_000.0

        /** 只有新鲜的精确点才允许降级；冷启动借用的旧缓存点必须继续高精度搜星。 */
        internal fun qualifiesForLowPower(raw: LocationInfo, nowMs: Long = raw.timestamp): Boolean =
            raw.provider != IpLocationFallbackProvider.PROVIDER_NAME &&
                raw.accuracy <= LOW_POWER_ENTRY_ACCURACY_METERS &&
                nowMs - raw.timestamp <= MAX_LOCATION_AGE_MS

        internal fun isLowPowerFixStale(latest: LocationInfo?, nowMs: Long): Boolean =
            latest == null || nowMs - latest.timestamp > LOW_POWER_STALE_MS

        /**
         * 要求 VALIDATED：连上无外网的 Wi-Fi / 认证门户时直接走离线兜底，不再串行等待在线请求超时。
         */
        private fun isNetworkConnected(context: Context): Boolean {
            val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
                ?: return false
            val active = cm.activeNetwork ?: return false
            val caps = cm.getNetworkCapabilities(active) ?: return false
            return caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) &&
                caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)
        }
    }
}

private data class CachedAddress(
    val lat: Double,
    val lng: Double,
    val accuracy: Float,
    val address: String,
    val city: String,
    val district: String,
    val source: AddressSource,
    val savedAtMs: Long,
    val ttlMs: Long,
    val lang: ContentLanguage,
)

internal enum class LocationPowerMode {
    HIGH_ACCURACY,
    LOW_POWER,
}
