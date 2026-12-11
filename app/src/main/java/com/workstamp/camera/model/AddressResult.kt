package com.workstamp.camera.model

/**
 * 逆地理编码数据来源。
 */
enum class AddressSource {
    BAIDU,
    ANDROID_GEOCODER,
    NOMINATIM,
    OFFLINE_CITY_GEO,
    COORDINATES,
    IP_FALLBACK,
    NONE,
}

/**
 * 统一地址解析结果模型。
 */
data class AddressResult(
    val formattedAddress: String = "",
    val province: String = "",
    val city: String = "",
    val district: String = "",
    val street: String = "",
    val streetNumber: String = "",
    val township: String = "",
    val poiName: String = "",
    val success: Boolean = false,
    val errorMessage: String? = null,
    val source: AddressSource = AddressSource.NONE,
) {
    companion object {
        fun failure(message: String, source: AddressSource = AddressSource.NONE): AddressResult =
            AddressResult(
                success = false,
                errorMessage = message,
                source = source,
            )
    }
}
