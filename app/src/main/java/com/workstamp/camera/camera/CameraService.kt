package com.workstamp.camera.camera

import android.content.Context
import android.view.Surface
import androidx.camera.core.Camera
import androidx.camera.core.CameraInfo
import androidx.camera.core.CameraSelector
import androidx.camera.core.FocusMeteringAction
import androidx.camera.core.ImageCapture
import androidx.camera.core.ImageCaptureException
import androidx.camera.core.MeteringPointFactory
import androidx.camera.core.Preview
import androidx.camera.core.UseCaseGroup
import androidx.camera.core.ViewPort
import androidx.camera.core.ZoomState
import androidx.camera.core.resolutionselector.AspectRatioStrategy
import androidx.camera.core.resolutionselector.ResolutionSelector
import androidx.camera.core.resolutionselector.ResolutionStrategy
import android.util.Range
import android.util.Size
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.core.content.ContextCompat
import androidx.lifecycle.LifecycleOwner
import androidx.annotation.StringRes
import androidx.lifecycle.Observer
import com.workstamp.camera.R
import com.workstamp.camera.model.CaptureAspectRatio
import com.workstamp.camera.utils.AppLogger
import java.io.File
import java.util.concurrent.TimeUnit
import android.util.Rational

/**
 * 相机闪光灯模式（与 CameraX ImageCapture 常量解耦的领域枚举）。
 */
enum class FlashMode(@StringRes val labelRes: Int, val cameraXMode: Int) {
    OFF(R.string.camera_flash_off, ImageCapture.FLASH_MODE_OFF),
    ON(R.string.camera_flash_on, ImageCapture.FLASH_MODE_ON),
    AUTO(R.string.camera_flash_auto, ImageCapture.FLASH_MODE_AUTO);

    fun next(): FlashMode = when (this) {
        OFF -> AUTO
        AUTO -> ON
        ON -> OFF
    }
}

/**
 * 当前绑定相机的硬件能力快照。
 */
data class CameraCapabilities(
    val hasBackCamera: Boolean = true,
    val hasFrontCamera: Boolean = false,
    val hasFlashUnit: Boolean = false,
    val minZoomRatio: Float = 1f,
    val maxZoomRatio: Float = 1f,
)

/**
 * 相机核心服务：封装 CameraX Preview + 高分辨率 ImageCapture 生命周期与硬件控制。
 * 关键避坑要点：
 * 1. ViewPort 始终使用显示系旋转（displayRotation），不传入重力 targetRotation，避免横持拍照被错误裁切；
 * 2. 绑定失败自动逐级回退（先带 ViewPort，失败则去 ViewPort 重绑），确保相机最大可用性；
 * 3. 尽量保留镜头原生最高 4:3 分辨率，禁止默认降采样到 1080P。
 */
class CameraService(
    private val context: Context,
) {
    private var cameraProvider: ProcessCameraProvider? = null
    private var camera: Camera? = null
    private var imageCapture: ImageCapture? = null
    private var meteringPointFactory: MeteringPointFactory? = null

    private var zoomObserver: Observer<ZoomState>? = null
    private var observedCameraInfo: CameraInfo? = null

    @Volatile
    private var currentLensFacing: Int = CameraSelector.LENS_FACING_BACK

    @Volatile
    private var currentFlashMode: FlashMode = FlashMode.OFF

    @Volatile
    private var currentTargetRotation: Int = Surface.ROTATION_0

    private var lastBindSignature: String? = null

    /**
     * 异步初始化 ProcessCameraProvider。
     */
    fun initialize(
        onReady: (hasBack: Boolean, hasFront: Boolean) -> Unit,
        onError: (Throwable) -> Unit,
    ) {
        val future = ProcessCameraProvider.getInstance(context)
        future.addListener(
            {
                try {
                    val provider = future.get()
                    cameraProvider = provider
                    val hasBack = runCatching {
                        provider.hasCamera(CameraSelector.DEFAULT_BACK_CAMERA)
                    }.getOrDefault(false)
                    val hasFront = runCatching {
                        provider.hasCamera(CameraSelector.DEFAULT_FRONT_CAMERA)
                    }.getOrDefault(false)
                    AppLogger.i(TAG, "相机服务就绪：后置=${if (hasBack) "有" else "无"}，前置=${if (hasFront) "有" else "无"}")
                    onReady(hasBack, hasFront)
                } catch (t: Throwable) {
                    AppLogger.e(TAG, "相机服务初始化失败", t)
                    onError(t)
                }
            },
            ContextCompat.getMainExecutor(context),
        )
    }

    /**
     * 绑定 Preview 与高分辨率 ImageCapture 到指定 LifecycleOwner。
     */
    fun bindToLifecycle(
        lifecycleOwner: LifecycleOwner,
        previewView: PreviewView,
        useFrontCamera: Boolean,
        flashMode: FlashMode,
        forceRebind: Boolean = false,
        aspectRatio: CaptureAspectRatio = CaptureAspectRatio.RATIO_4_3,
        onZoomChanged: (ratio: Float, min: Float, max: Float) -> Unit,
        onBound: (CameraCapabilities) -> Unit,
        onError: (Throwable) -> Unit,
    ) {
        val provider = cameraProvider
        if (provider == null) {
            onError(IllegalStateException("相机服务尚未初始化"))
            return
        }

        val targetLens = if (useFrontCamera) {
            CameraSelector.LENS_FACING_FRONT
        } else {
            CameraSelector.LENS_FACING_BACK
        }
        val selector = CameraSelector.Builder()
            .requireLensFacing(targetLens)
            .build()

        val vw = previewView.width
        val vh = previewView.height
        val bindSignature = "$targetLens|$vw|$vh|${aspectRatio.name}"
        if (!forceRebind && bindSignature == lastBindSignature && camera != null) {
            setFlashMode(flashMode)
            return
        }

        // 1:1 / 4:3 用传感器 4:3 全幅；16:9 / 全屏用 16:9 出图模式，再由 ViewPort 按取景框裁切，像素损失最少
        val sensorStrategy = if (aspectRatio.wideSensor) {
            AspectRatioStrategy.RATIO_16_9_FALLBACK_AUTO_STRATEGY
        } else {
            AspectRatioStrategy.RATIO_4_3_FALLBACK_AUTO_STRATEGY
        }
        val resolutionSelector = ResolutionSelector.Builder()
            .setAspectRatioStrategy(sensorStrategy)
            .build()
        // 取景区宽度约等于屏宽（≈1080px），预览流超过该档位只会增加 ISP 与合成负载
        val previewResolutionSelector = ResolutionSelector.Builder()
            .setAspectRatioStrategy(sensorStrategy)
            .setResolutionStrategy(
                ResolutionStrategy(
                    if (aspectRatio.wideSensor) PREVIEW_MAX_SIZE_WIDE else PREVIEW_MAX_SIZE,
                    ResolutionStrategy.FALLBACK_RULE_CLOSEST_LOWER_THEN_HIGHER,
                ),
            )
            .build()

        val previewFps = runCatching { selector.filter(provider.availableCameraInfos).firstOrNull() }
            .getOrNull()
            ?.supportedFrameRateRanges
            ?.map { it.lower to it.upper }
            ?.let { pickPreviewFrameRate(it) }

        val preview = Preview.Builder()
            .setResolutionSelector(previewResolutionSelector)
            .apply { previewFps?.let { setTargetFrameRate(Range(it.first, it.second)) } }
            .build()
            .also { it.surfaceProvider = previewView.surfaceProvider }

        val capture = ImageCapture.Builder()
            .setResolutionSelector(resolutionSelector)
            .setCaptureMode(ImageCapture.CAPTURE_MODE_MAXIMIZE_QUALITY)
            .setFlashMode(flashMode.cameraXMode)
            .setTargetRotation(currentTargetRotation)
            .build()

        val displayRotation = previewView.display?.rotation ?: Surface.ROTATION_0

        fun tryBind(withViewPort: Boolean): Camera? {
            return try {
                provider.unbindAll()
                val groupBuilder = UseCaseGroup.Builder()
                    .addUseCase(preview)
                    .addUseCase(capture)
                if (withViewPort && vw > 0 && vh > 0) {
                    val viewPort = ViewPort.Builder(Rational(vw, vh), displayRotation)
                        .setScaleType(ViewPort.FILL_CENTER)
                        .build()
                    groupBuilder.setViewPort(viewPort)
                }
                provider.bindToLifecycle(lifecycleOwner, selector, groupBuilder.build())
            } catch (t: Throwable) {
                AppLogger.w(TAG, "绑定相机失败（${if (withViewPort) "带" else "不带"}取景裁剪）", t)
                null
            }
        }

        val boundCamera = tryBind(withViewPort = true) ?: tryBind(withViewPort = false)
        if (boundCamera == null) {
            AppLogger.e(TAG, "绑定相机彻底失败（带/不带取景裁剪均失败）：镜头=$targetLens，预览尺寸=${vw}x$vh")
            lastBindSignature = null
            camera = null
            imageCapture = null
            onError(IllegalStateException("无法启动相机，请重试或检查相机是否被其他应用占用"))
            return
        }

        currentLensFacing = targetLens
        currentFlashMode = flashMode
        camera = boundCamera
        imageCapture = capture
        meteringPointFactory = previewView.meteringPointFactory
        lastBindSignature = bindSignature

        observeZoom(lifecycleOwner, boundCamera.cameraInfo, onZoomChanged)

        val hasBack = runCatching { provider.hasCamera(CameraSelector.DEFAULT_BACK_CAMERA) }.getOrDefault(false)
        val hasFront = runCatching { provider.hasCamera(CameraSelector.DEFAULT_FRONT_CAMERA) }.getOrDefault(false)
        val hasFlash = boundCamera.cameraInfo.hasFlashUnit() && !useFrontCamera
        val zoomState = boundCamera.cameraInfo.zoomState.value
        val capabilities = CameraCapabilities(
            hasBackCamera = hasBack,
            hasFrontCamera = hasFront,
            hasFlashUnit = hasFlash,
            minZoomRatio = zoomState?.minZoomRatio ?: 1f,
            maxZoomRatio = zoomState?.maxZoomRatio ?: 1f,
        )
        AppLogger.i(
            TAG,
            "相机已绑定：${if (useFrontCamera) "前置" else "后置"}，画面比例=${aspectRatio.label}（取景 ${vw}x$vh），闪光灯=${if (hasFlash) "有" else "无"}，" +
                "变焦范围=${capabilities.minZoomRatio}~${capabilities.maxZoomRatio}，预览帧率=${previewFps ?: "默认"}",
        )
        onBound(capabilities)
    }

    private fun observeZoom(
        lifecycleOwner: LifecycleOwner,
        cameraInfo: CameraInfo,
        onZoomChanged: (ratio: Float, min: Float, max: Float) -> Unit,
    ) {
        clearZoomObserver()
        val observer = Observer<ZoomState> { state ->
            onZoomChanged(state.zoomRatio, state.minZoomRatio, state.maxZoomRatio)
        }
        zoomObserver = observer
        observedCameraInfo = cameraInfo
        cameraInfo.zoomState.observe(lifecycleOwner, observer)
    }

    private fun clearZoomObserver() {
        val oldInfo = observedCameraInfo
        val oldObs = zoomObserver
        if (oldInfo != null && oldObs != null) {
            oldInfo.zoomState.removeObserver(oldObs)
        }
        observedCameraInfo = null
        zoomObserver = null
    }

    fun setFlashMode(mode: FlashMode) {
        currentFlashMode = mode
        imageCapture?.flashMode = mode.cameraXMode
    }

    fun setTargetRotation(surfaceRotation: Int) {
        if (currentTargetRotation == surfaceRotation) return
        currentTargetRotation = surfaceRotation
        imageCapture?.targetRotation = surfaceRotation
    }

    fun currentZoomRatio(): Float = camera?.cameraInfo?.zoomState?.value?.zoomRatio ?: 1f

    fun setZoomRatio(ratio: Float): Float {
        val cam = camera ?: return 1f
        val state = cam.cameraInfo.zoomState.value ?: return 1f
        val clamped = ratio.coerceIn(state.minZoomRatio, state.maxZoomRatio)
        cam.cameraControl.setZoomRatio(clamped)
        return clamped
    }

    /**
     * 点击预览画面进行自动对焦与测光，4 秒后自动恢复连续对焦。
     */
    fun focusAndMeter(x: Float, y: Float): Boolean {
        val cam = camera ?: return false
        val factory = meteringPointFactory ?: return false
        return try {
            val point = factory.createPoint(x, y)
            val action = FocusMeteringAction.Builder(
                point,
                FocusMeteringAction.FLAG_AF or FocusMeteringAction.FLAG_AE or FocusMeteringAction.FLAG_AWB,
            )
                .setAutoCancelDuration(4, TimeUnit.SECONDS)
                .build()
            if (cam.cameraInfo.isFocusMeteringSupported(action)) {
                cam.cameraControl.startFocusAndMetering(action)
                true
            } else {
                false
            }
        } catch (t: Throwable) {
            AppLogger.w(TAG, "对焦测光失败", t)
            false
        }
    }

    /**
     * 拍摄原始高分辨率照片并输出到应用内部临时文件。
     */
    fun takePhoto(
        outputFile: File,
        onSuccess: (File) -> Unit,
        onError: (Throwable) -> Unit,
    ) {
        val capture = imageCapture
        if (capture == null) {
            onError(IllegalStateException("相机尚未就绪，请稍后再试"))
            return
        }
        // 回调仅做轻量分发（JPEG 落盘由 CameraX 内部线程完成），使用主线程执行器，
        // 避免 Activity 销毁时关闭私有线程池导致在途拍照回调丢失、快门锁无法释放
        val executor = ContextCompat.getMainExecutor(context)
        // 前置镜头开启水平镜像，使自拍成片与实时预览左右一致
        val metadata = ImageCapture.Metadata().apply {
            isReversedHorizontal = (currentLensFacing == CameraSelector.LENS_FACING_FRONT)
        }
        val outputOptions = ImageCapture.OutputFileOptions.Builder(outputFile)
            .setMetadata(metadata)
            .build()
        capture.takePicture(
            outputOptions,
            executor,
            object : ImageCapture.OnImageSavedCallback {
                override fun onImageSaved(outputFileResults: ImageCapture.OutputFileResults) {
                    onSuccess(outputFile)
                }

                override fun onError(exception: ImageCaptureException) {
                    if (exception.imageCaptureError == ImageCapture.ERROR_CAMERA_CLOSED) {
                        // 曝光完成前离开页面/重建时 CameraX 主动中止，属正常流程，不计入生产错误
                        AppLogger.w(TAG, "拍照中止：曝光完成前相机已关闭（离开页面或页面重建）")
                    } else {
                        AppLogger.e(TAG, "拍照失败：错误码=${exception.imageCaptureError}", exception)
                    }
                    onError(exception)
                }
            },
        )
    }

    fun unbind() {
        clearZoomObserver()
        cameraProvider?.unbindAll()
        camera = null
        imageCapture = null
        lastBindSignature = null
    }

    fun release() {
        unbind()
        meteringPointFactory = null
    }

    private companion object {
        const val TAG = "CameraService"
        val PREVIEW_MAX_SIZE = Size(1440, 1080)
        val PREVIEW_MAX_SIZE_WIDE = Size(1920, 1080)
    }
}

private const val PREVIEW_FPS_MIN_UPPER = 24
private const val PREVIEW_FPS_MAX_UPPER = 25
private const val PREVIEW_FPS_MAX_LOWER = 15

/**
 * 取景帧率：30fps 预览会让 ISP 持续满载发热，选上限 24~25fps 的可变区间即可保持流畅；
 * 下限必须 ≤15fps，否则弱光下曝光时间被锁短，预览与成片都会变暗。无合适区间时返回 null（保持系统默认）。
 */
internal fun pickPreviewFrameRate(supported: List<Pair<Int, Int>>): Pair<Int, Int>? {
    return supported
        .filter { (lower, upper) ->
            upper in PREVIEW_FPS_MIN_UPPER..PREVIEW_FPS_MAX_UPPER && lower <= PREVIEW_FPS_MAX_LOWER
        }
        .minWithOrNull(compareBy<Pair<Int, Int>> { it.first }.thenByDescending { it.second })
}
