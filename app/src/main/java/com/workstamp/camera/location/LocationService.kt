package com.workstamp.camera.location

import androidx.activity.result.IntentSenderRequest
import com.workstamp.camera.model.LocationInfo
import kotlinx.coroutines.flow.StateFlow

/**
 * 定位服务抽象接口，彻底隔离底层定位实现与 UI/ViewModel。
 */
interface LocationService {
    val locationState: StateFlow<LocationState>

    fun startLocating()

    fun refreshLocation()

    fun stopLocating()

    /**
     * 检查 GMS 高精度位置设置，若需用户一键开启（如 Google 位置信息精确度），通过回调返回 IntentSenderRequest。
     */
    fun checkLocationSettings(onResolutionRequired: (IntentSenderRequest) -> Unit) {}

    /**
     * 获取当前拍照瞬间可用的新鲜定位信息；若定位失效、过期或未授权则返回 null（绝不阻塞拍照）。
     */
    fun getFreshLocationForCapture(nowMs: Long = System.currentTimeMillis()): LocationInfo?
}
