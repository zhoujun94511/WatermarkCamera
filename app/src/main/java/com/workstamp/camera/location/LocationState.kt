package com.workstamp.camera.location

import com.workstamp.camera.model.LocationInfo

/**
 * 统一对外暴露的定位状态机。
 */
sealed interface LocationState {
    data object Idle : LocationState
    data object Locating : LocationState
    data class Success(val location: LocationInfo) : LocationState
    data object PermissionDenied : LocationState
    data object ServiceDisabled : LocationState
    data class Unavailable(val reason: String = "位置暂不可用") : LocationState
}
