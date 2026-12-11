package com.workstamp.camera.model

/**
 * 统一位置数据模型。
 * 所有定位结果必须明确记录坐标系、精度、时间戳与有效性。
 */
data class LocationInfo(
    val latitude: Double,
    val longitude: Double,
    val accuracy: Float,
    val address: String,
    val city: String = "",
    val district: String = "",
    val timestamp: Long,
    val coordinateSystem: CoordinateSystem = CoordinateSystem.WGS_84,
    val isValid: Boolean = true,
    val provider: String = "",
    val addressSource: AddressSource = AddressSource.NONE,
) {
    /**
     * 判断当前位置在给定时刻是否仍满足精度与时效要求。
     */
    fun isFreshAt(
        nowMs: Long,
        maxAgeMs: Long = DEFAULT_MAX_AGE_MS,
        maxAccuracyMeters: Float = DEFAULT_MAX_ACCURACY_METERS,
    ): Boolean {
        if (!isValid) return false
        if (latitude == 0.0 && longitude == 0.0) return false
        if (latitude !in -90.0..90.0 || longitude !in -180.0..180.0) return false
        if (accuracy <= 0f || accuracy > maxAccuracyMeters) return false
        val age = nowMs - timestamp
        // 允许 GPS 卫星时钟与本机系统时钟之间存在轻微正向偏差（如无 SIM 卡未同步 NTP 时）
        return age in -MAX_FUTURE_SKEW_MS..maxAgeMs
    }

    /**
     * 可用于展示与拍照：新鲜点（3 分钟 / 3000m），或系统缓存的较新真实点（10 分钟 / 500m）。
     * 后者用于室内/冷启动时立即出地址，避免长时间「定位中」或被 IP 粗定位顶替；新坐标到达后即被替换。
     * IP 兜底点本就是城市级、且不写 EXIF 坐标，允许沿用 30 分钟，避免状态显示城市而拍照时水印却无地址。
     */
    fun isUsableAt(nowMs: Long): Boolean =
        if (provider == IP_FALLBACK_PROVIDER) {
            isFreshAt(nowMs, IP_FALLBACK_MAX_AGE_MS)
        } else {
            isFreshAt(nowMs) || isFreshAt(nowMs, WARM_START_MAX_AGE_MS, WARM_START_MAX_ACCURACY_METERS)
        }

    companion object {
        const val DEFAULT_MAX_AGE_MS = 180_000L

        // Android 12+ 仅授予「大致位置」时系统给出的精度通常在 2km 左右，上限需覆盖它
        const val DEFAULT_MAX_ACCURACY_METERS = 3000f
        const val IP_FALLBACK_MAX_AGE_MS = 30 * 60_000L
        const val MAX_FUTURE_SKEW_MS = 60_000L
        const val WARM_START_MAX_AGE_MS = 600_000L
        const val WARM_START_MAX_ACCURACY_METERS = 500f
        const val IP_FALLBACK_PROVIDER = "ip_fallback"
    }
}
