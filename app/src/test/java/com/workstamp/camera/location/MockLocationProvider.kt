package com.workstamp.camera.location

import com.workstamp.camera.model.AddressSource
import com.workstamp.camera.model.CoordinateSystem
import com.workstamp.camera.model.LocationInfo
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * 确定性 Mock 定位服务，专供单元测试与离线预览调试使用。
 */
class MockLocationProvider(
    initialState: LocationState = LocationState.Idle,
) : LocationService {

    private val _locationState = MutableStateFlow(initialState)
    override val locationState: StateFlow<LocationState> = _locationState.asStateFlow()

    var mockLocation: LocationInfo? = LocationInfo(
        latitude = 39.9348,
        longitude = 116.4224,
        accuracy = 15f,
        address = "示例市 · 示例小区",
        city = "示例市",
        district = "示例区",
        timestamp = System.currentTimeMillis(),
        coordinateSystem = CoordinateSystem.WGS_84,
        isValid = true,
        provider = "mock",
        addressSource = AddressSource.OFFLINE_CITY_GEO,
    )

    override fun startLocating() {
        val loc = mockLocation
        _locationState.value = if (loc != null && loc.isValid) {
            LocationState.Success(loc)
        } else {
            LocationState.Unavailable()
        }
    }

    override fun refreshLocation() = startLocating()

    override fun stopLocating() = Unit

    override fun getFreshLocationForCapture(nowMs: Long): LocationInfo? {
        val loc = mockLocation ?: return null
        return if (loc.isFreshAt(nowMs)) loc else null
    }
}
