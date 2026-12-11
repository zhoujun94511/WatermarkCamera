package com.workstamp.camera.ui.camera

import com.workstamp.camera.camera.CameraCapabilities
import com.workstamp.camera.camera.FlashMode
import com.workstamp.camera.i18n.UiText
import com.workstamp.camera.location.LocationState
import com.workstamp.camera.model.PhotoInfo
import com.workstamp.camera.utils.AddressFormatter

/**
 * 主拍照页面不可变 UI 状态。
 */
data class CameraUiState(
    val hasCameraPermission: Boolean = false,
    val permissionPermanentlyDenied: Boolean = false,
    val isCameraReady: Boolean = false,
    val useFrontCamera: Boolean = false,
    val flashMode: FlashMode = FlashMode.OFF,
    val capabilities: CameraCapabilities = CameraCapabilities(),
    val zoomRatio: Float = 1.0f,
    val orientationDegrees: Int = 0,
    val locationState: LocationState = LocationState.Idle,
    val isCapturing: Boolean = false,
    val settingsReady: Boolean = false,
    val pendingSaveCount: Int = 0,
    val captureCount: Int = 0,
    val latestPhoto: PhotoInfo? = null,
    val errorMessage: UiText? = null,
    /** 仅异常/保存失败时提示；成功保存通过快门闪白与缩略图刷新静默反馈。 */
    val toastMessage: UiText? = null,
) {
    val canSwitchCamera: Boolean
        get() = capabilities.hasBackCamera && capabilities.hasFrontCamera

    val canUseFlash: Boolean
        get() = capabilities.hasFlashUnit && !useFrontCamera

    val canZoom: Boolean
        get() = capabilities.maxZoomRatio > capabilities.minZoomRatio + 0.05f

    /**
     * 当前水印应显示的地点文案，保证永远可读且不伪造地址。
     */
    val watermarkLocationText: String
        get() = when (val loc = locationState) {
            is LocationState.Success -> loc.location.address.ifBlank { AddressFormatter.FALLBACK_UNAVAILABLE }
            else -> AddressFormatter.FALLBACK_UNAVAILABLE
        }
}
