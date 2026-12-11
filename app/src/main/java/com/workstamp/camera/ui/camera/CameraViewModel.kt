package com.workstamp.camera.ui.camera

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.workstamp.camera.camera.CameraCapabilities
import com.workstamp.camera.camera.CaptureTempFiles
import com.workstamp.camera.R
import com.workstamp.camera.camera.FlashMode
import com.workstamp.camera.i18n.UiText
import com.workstamp.camera.data.repository.PhotoRepository
import com.workstamp.camera.location.LocationState
import com.workstamp.camera.model.LocationInfo
import com.workstamp.camera.model.PhotoInfo
import com.workstamp.camera.utils.AppLogger
import com.workstamp.camera.utils.ExifHelper
import com.workstamp.camera.watermark.WatermarkBitmapProcessor
import com.workstamp.camera.watermark.WatermarkConfig
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean

/**
 * 相机页面 ViewModel：负责协调相机状态、权限状态、防连拍重入与拍照结果处理。
 */
class CameraViewModel : ViewModel() {

    private val _uiState = MutableStateFlow(CameraUiState())
    val uiState: StateFlow<CameraUiState> = _uiState.asStateFlow()

    fun updateCameraPermission(granted: Boolean, permanentlyDenied: Boolean = false) {
        _uiState.update {
            it.copy(
                hasCameraPermission = granted,
                permissionPermanentlyDenied = if (granted) false else permanentlyDenied,
                errorMessage = if (granted) null else it.errorMessage,
            )
        }
    }

    fun onCameraProviderReady(hasBack: Boolean, hasFront: Boolean) {
        _uiState.update { state ->
            val defaultFront = !hasBack && hasFront
            state.copy(
                useFrontCamera = if (!hasBack && hasFront) true else state.useFrontCamera,
                capabilities = state.capabilities.copy(
                    hasBackCamera = hasBack,
                    hasFrontCamera = hasFront,
                ),
                errorMessage = if (!hasBack && !hasFront) UiText.of(R.string.camera_no_device) else null,
            ).also {
                if (defaultFront) {
                    AppLogger.w(TAG, "未检测到后置摄像头，改用前置摄像头")
                }
            }
        }
    }

    fun onCameraBound(capabilities: CameraCapabilities) {
        _uiState.update { state ->
            val effectiveFlash = if (capabilities.hasFlashUnit && !state.useFrontCamera) {
                state.flashMode
            } else {
                FlashMode.OFF
            }
            state.copy(
                isCameraReady = true,
                capabilities = capabilities,
                flashMode = effectiveFlash,
                errorMessage = null,
            )
        }
    }

    /** 页面重建后新的相机服务尚未绑定，旧的就绪状态不可沿用，否则快门会提前开放并报「相机尚未就绪」。 */
    fun onCameraUnbound() {
        _uiState.update { it.copy(isCameraReady = false) }
    }

    fun onCameraError(message: UiText) {
        _uiState.update {
            it.copy(
                isCameraReady = false,
                isCapturing = false,
                errorMessage = message,
            )
        }
    }

    fun toggleCameraLens(): Boolean {
        val current = _uiState.value
        if (!current.canSwitchCamera || current.isCapturing) return false
        val nextFront = !current.useFrontCamera
        _uiState.update {
            it.copy(
                useFrontCamera = nextFront,
                flashMode = if (nextFront) FlashMode.OFF else it.flashMode,
                zoomRatio = 1.0f,
            )
        }
        return true
    }

    fun cycleFlashMode(): FlashMode? {
        val current = _uiState.value
        if (!current.canUseFlash) return null
        val next = current.flashMode.next()
        _uiState.update { it.copy(flashMode = next) }
        return next
    }

    fun onZoomChanged(ratio: Float, min: Float, max: Float) {
        _uiState.update {
            it.copy(
                zoomRatio = ratio,
                capabilities = it.capabilities.copy(
                    minZoomRatio = min,
                    maxZoomRatio = max,
                ),
            )
        }
    }

    fun onOrientationChanged(degrees: Int) {
        _uiState.update { it.copy(orientationDegrees = degrees) }
    }

    fun updateLocationState(locationState: LocationState) {
        _uiState.update { it.copy(locationState = locationState) }
    }

    /**
     * 统一维护最近一张照片的单一数据源（拍照保存或从相册/预览返回刷新时同步）。
     */
    fun updateLatestPhoto(photo: PhotoInfo?) {
        _uiState.update { it.copy(latestPhoto = photo) }
    }

    fun setSettingsReady(ready: Boolean) {
        _uiState.update { it.copy(settingsReady = ready) }
    }

    /**
     * 尝试获取快门锁，防止用户快速连点造成并发 takePicture 冲突。
     * 快门锁只覆盖 takePicture 期间；原图落盘后即释放，水印合成在后台串行排队。
     */
    fun tryBeginCapture(): Boolean {
        val current = _uiState.value
        if (!current.isCameraReady || !current.settingsReady || current.isCapturing) {
            return false
        }
        _uiState.update { it.copy(isCapturing = true) }
        return true
    }

    /**
     * 完整后台照片处理链路：
     * 1. EXIF 归正 + 共享水印引擎绘制 + 高质量 JPEG 输出（处理器内部全局串行，限制位图内存峰值）；
     * 2. 写入完整 EXIF（拍摄时间、NORMAL 方向、有效 WGS-84 GPS、原始相机参数）；
     * 3. 通过 MediaStore 原子保存至 Pictures/水印相机/；
     * 4. finally 彻底清理所有内部临时文件，绝不保留多余无水印原图。
     *
     * [scope] 建议传入应用级作用域，使用户拍完立即退出页面时照片仍能完成保存。
     */
    fun processAndSaveCapturedPhoto(
        rawFile: File,
        watermarkedTempFile: File,
        takenAtMs: Long,
        locationInfo: LocationInfo?,
        watermarkConfig: WatermarkConfig,
        jpegQuality: Int,
        processor: WatermarkBitmapProcessor,
        photoRepository: PhotoRepository,
        scope: CoroutineScope = viewModelScope,
    ): Job = launchSavePipeline(scope, rawFile, watermarkedTempFile) {
        val processed = processor.process(
            sourceFile = rawFile,
            outputFile = watermarkedTempFile,
            config = watermarkConfig,
            jpegQuality = jpegQuality,
        )

        withContext(Dispatchers.IO) {
            ExifHelper.writeExif(
                jpegFile = processed.outputFile,
                takenAtMs = takenAtMs,
                locationInfo = locationInfo,
                sourceExifFile = rawFile,
            )
        }

        photoRepository.saveWatermarkedPhoto(
            watermarkedJpegFile = processed.outputFile,
            takenAtMs = takenAtMs,
            width = processed.width,
            height = processed.height,
        )
    }

    internal fun launchSavePipeline(
        scope: CoroutineScope,
        rawFile: File,
        watermarkedTempFile: File,
        pipeline: suspend () -> PhotoInfo,
    ): Job {
        _uiState.update { it.copy(isCapturing = false, pendingSaveCount = it.pendingSaveCount + 1) }
        val started = AtomicBoolean(false)
        val job = scope.launch {
            started.set(true)
            try {
                val saved = pipeline()
                _uiState.update {
                    it.copy(
                        captureCount = it.captureCount + 1,
                        latestPhoto = saved,
                    )
                }
            } catch (ce: CancellationException) {
                throw ce
            } catch (t: Throwable) {
                AppLogger.e(TAG, "照片加水印或保存失败", t)
                val friendlyMsg = when (t) {
                    is SecurityException -> UiText.of(R.string.camera_save_no_permission)
                    is OutOfMemoryError -> UiText.of(R.string.camera_save_out_of_memory)
                    else -> UiText.of(R.string.camera_save_failed)
                }
                _uiState.update { it.copy(toastMessage = friendlyMsg) }
            } finally {
                // 使用 NonCancellable 确保协程取消时仍能彻底删除临时原图与中间成片；
                // 计数回退须放在块内：取消后 withContext 返回原调度器时会再次抛出 CancellationException
                withContext(NonCancellable + Dispatchers.IO) {
                    cleanupSaveTempFiles(rawFile, watermarkedTempFile)
                    _uiState.update { it.copy(pendingSaveCount = (it.pendingSaveCount - 1).coerceAtLeast(0)) }
                }
            }
        }
        // 协程在开始执行前即被取消时 finally 不会运行，需在完成回调中兜底清理
        job.invokeOnCompletion {
            if (!started.get()) {
                cleanupSaveTempFiles(rawFile, watermarkedTempFile)
                _uiState.update { it.copy(pendingSaveCount = (it.pendingSaveCount - 1).coerceAtLeast(0)) }
            }
        }
        return job
    }

    private fun cleanupSaveTempFiles(rawFile: File, watermarkedTempFile: File) {
        deleteQuietly(rawFile)
        deleteQuietly(watermarkedTempFile)
        CaptureTempFiles.release(rawFile, watermarkedTempFile)
    }

    private fun deleteQuietly(file: File) {
        if (file.exists() && !file.delete()) {
            AppLogger.w(TAG, "临时文件删除失败：${file.absolutePath}")
        }
    }

    fun onCaptureFailed(tempFiles: List<File>, message: UiText) {
        viewModelScope.launch(NonCancellable + Dispatchers.IO) {
            tempFiles.forEach { deleteQuietly(it) }
            // CameraX may still rename its finished temp output onto our path just after
            // reporting an aborted capture ("Camera is closed"), so sweep once more.
            delay(FAILED_CAPTURE_RESWEEP_MS)
            tempFiles.forEach { deleteQuietly(it) }
            CaptureTempFiles.release(*tempFiles.toTypedArray())
        }
        _uiState.update {
            it.copy(
                isCapturing = false,
                toastMessage = message,
            )
        }
    }

    fun consumeToast() {
        _uiState.update { it.copy(toastMessage = null) }
    }

    private companion object {
        const val TAG = "CameraViewModel"
        const val FAILED_CAPTURE_RESWEEP_MS = 1_500L
    }
}
