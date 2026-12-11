package com.workstamp.camera.ui.camera

import android.Manifest
import android.annotation.SuppressLint
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Shader
import android.net.Uri
import android.os.Bundle
import android.provider.Settings
import android.view.MotionEvent
import android.view.ScaleGestureDetector
import android.view.View
import android.view.ViewConfiguration
import android.widget.GridLayout
import android.widget.ImageView
import androidx.activity.OnBackPressedCallback
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.constraintlayout.widget.ConstraintLayout
import androidx.constraintlayout.widget.ConstraintSet
import androidx.core.view.doOnLayout
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import com.workstamp.camera.R
import com.workstamp.camera.WatermarkCameraApplication
import com.workstamp.camera.camera.CameraController
import com.workstamp.camera.camera.CameraService
import com.workstamp.camera.camera.CaptureTempFiles
import com.workstamp.camera.camera.FlashMode
import com.workstamp.camera.data.repository.MediaStoreChangeTracker
import com.workstamp.camera.data.repository.SettingsRepository
import com.workstamp.camera.databinding.ActivityCameraBinding
import com.workstamp.camera.databinding.ItemWatermarkStyleBinding
import com.workstamp.camera.location.LocationService
import com.workstamp.camera.location.LocationState
import com.workstamp.camera.model.AppSettings
import com.workstamp.camera.model.CaptureAspectRatio
import com.workstamp.camera.model.PhotoInfo
import com.workstamp.camera.ui.base.FontScaleActivity
import com.workstamp.camera.ui.common.AppToast
import com.workstamp.camera.ui.gallery.GalleryActivity
import com.workstamp.camera.ui.gallery.PhotoThumbnailLoader
import com.workstamp.camera.ui.preview.PhotoPreviewActivity
import com.workstamp.camera.ui.settings.SettingsActivity
import com.workstamp.camera.utils.AddressFormatter
import com.workstamp.camera.utils.AppLogger
import com.workstamp.camera.i18n.UiText
import com.workstamp.camera.utils.DateTimeUtils
import com.workstamp.camera.utils.PermissionUtils
import com.workstamp.camera.watermark.WatermarkConfig
import com.workstamp.camera.watermark.WatermarkConfigFactory
import com.workstamp.camera.watermark.WatermarkLayouts
import com.workstamp.camera.watermark.WatermarkTemplateRegistry
import com.workstamp.camera.watermark.spec.WatermarkTemplateSpec
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import java.util.Locale
import kotlin.math.abs
import kotlin.math.pow
import kotlin.math.roundToInt

/**
 * 主拍照页面：
 * - 实时取景画面叠加与成片一致的实时水印（同一配置与绘制器），选中样式后立即可见；
 * - 顶部极简闪光灯 + 设置；底部深底焦距胶囊条（0.6×/1×/2×/4×）+ 缩略图相册 + 84dp 蓝紫渐变大快门 + 镜头翻转。
 */
class CameraActivity : FontScaleActivity() {

    override val useDarkSystemBars: Boolean = true

    private lateinit var binding: ActivityCameraBinding
    private val viewModel: CameraViewModel by viewModels()

    private lateinit var cameraService: CameraService
    private lateinit var cameraController: CameraController
    private lateinit var locationService: LocationService
    private lateinit var settingsRepository: SettingsRepository
    private lateinit var scaleGestureDetector: ScaleGestureDetector

    private var cameraProviderInitialized = false
    private var cameraProviderInitializing = false
    private var requestedCameraPermissionOnce = false
    private var requestedLocationPermissionOnce = false
    private var checkedGmsLocationSettingsOnce = false
    private var lastLoadedThumbId: Long = -1L
    private var focusHideRunnable: Runnable? = null
    private var dragStartZoomRatio: Float = 1f
    private var dragAccumDeltaX: Float = 0f
    private var lastHapticZoomStep: Int = -1
    private var previewTouchDownX: Float = 0f
    private var previewTouchDownY: Float = 0f
    private var previewHadScaleOrMultiTouch: Boolean = false
    private var pinchTargetRatio: Float = 1f
    private var thumbSyncedMediaVersion: Long = MediaStoreChangeTracker.NEVER_SYNCED
    private var thumbPermissionKey: String? = null
    private var thumbRefreshJob: Job? = null
    private var swallowPreviewGesture: Boolean = false
    /** 样式卡片按样式 id 索引，卡片顺序与注册表 order 一致。 */
    private val styleCards = linkedMapOf<String, ItemWatermarkStyleBinding>()
    private var stylePreviewsRendered = false
    private var widePreview = false

    private val popoverBackCallback = object : OnBackPressedCallback(false) {
        override fun handleOnBackPressed() {
            closePopovers()
        }
    }

    private val cameraPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission(),
    ) { granted ->
        val permanentlyDenied = !granted && !shouldShowRequestPermissionRationale(Manifest.permission.CAMERA)
        viewModel.updateCameraPermission(granted = granted, permanentlyDenied = permanentlyDenied)
        if (granted) {
            ensureCameraStarted(forceRebind = true)
            requestLocationPermissionIfNeeded()
        }
    }

    private val locationSettingsLauncher = registerForActivityResult(
        ActivityResultContracts.StartIntentSenderForResult(),
    ) { result ->
        if (result.resultCode == RESULT_OK) {
            locationService.refreshLocation()
        }
    }

    private val locationPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions(),
    ) { results ->
        val granted = results[Manifest.permission.ACCESS_FINE_LOCATION] == true ||
            results[Manifest.permission.ACCESS_COARSE_LOCATION] == true
        if (granted) {
            locationService.startLocating()
            promptGmsLocationSettingsOnce()
        } else {
            locationService.startLocating()
        }
    }

    private var pendingCaptureAfterStorageGrant = false

    private val legacyStoragePermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission(),
    ) { granted ->
        val shouldCapture = pendingCaptureAfterStorageGrant
        pendingCaptureAfterStorageGrant = false
        if (granted) {
            if (shouldCapture) {
                capturePhoto()
            }
        } else {
            val permanentlyDenied = !shouldShowRequestPermissionRationale(
                Manifest.permission.WRITE_EXTERNAL_STORAGE,
            )
            AppToast.show(
                activity = this,
                message = getString(R.string.camera_storage_permission_needed),
                type = AppToast.Type.WARNING,
                bottomExtraDp = 176,
                onClick = if (permanentlyDenied) ({ openAppSettings() }) else null,
            )
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityCameraBinding.inflate(layoutInflater)
        setContentView(binding.root)
        applySystemBarInsets(topView = binding.topBar, bottomView = binding.bottomBar)
        val insetListener = View.OnLayoutChangeListener { _, _, _, _, _, _, _, _, _ -> updateWatermarkInsets() }
        binding.topBar.addOnLayoutChangeListener(insetListener)
        binding.bottomBar.addOnLayoutChangeListener(insetListener)

        cameraService = CameraService(this)
        viewModel.onCameraUnbound()
        val app = application as WatermarkCameraApplication
        locationService = app.locationService
        settingsRepository = app.settingsRepository
        cameraController = CameraController(this) { surfaceRotation, degrees ->
            cameraService.setTargetRotation(surfaceRotation)
            viewModel.onOrientationChanged(degrees)
        }

        cleanupStaleCaptureTempFiles()
        setupInteractions()
        observeUiState()
        checkAndRequestCameraPermission()
    }

    override fun onStart() {
        super.onStart()
        cameraController.start()
    }

    override fun onResume() {
        super.onResume()
        val granted = PermissionUtils.hasCameraPermission(this)
        if (granted) {
            viewModel.updateCameraPermission(granted = true, permanentlyDenied = false)
            ensureCameraStarted(forceRebind = false)
        }
        // 未授权且本次已询问过时，startLocating 会改走 IP 城市估算
        if (PermissionUtils.hasLocationPermission(this) || requestedLocationPermissionOnce) {
            locationService.startLocating()
        }
        refreshRecentThumbnail()
    }

    override fun onStop() {
        super.onStop()
        cameraController.stop()
        locationService.stopLocating()
    }

    override fun onDestroy() {
        super.onDestroy()
        focusHideRunnable?.let { binding.focusRingView.removeCallbacks(it) }
        cameraService.release()
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun setupInteractions() {
        val touchSlop = ViewConfiguration.get(this).scaledTouchSlop
        scaleGestureDetector = ScaleGestureDetector(
            this,
            object : ScaleGestureDetector.SimpleOnScaleGestureListener() {
                override fun onScaleBegin(detector: ScaleGestureDetector): Boolean {
                    previewHadScaleOrMultiTouch = true
                    pinchTargetRatio = cameraService.currentZoomRatio()
                    return true
                }

                override fun onScale(detector: ScaleGestureDetector): Boolean {
                    val state = viewModel.uiState.value
                    if (!state.canZoom) return false
                    previewHadScaleOrMultiTouch = true
                    // 基于本地累积目标倍率计算，而非异步回传的 zoomState，避免连续手势时缩放回弹/跳变
                    pinchTargetRatio = cameraService.setZoomRatio(pinchTargetRatio * detector.scaleFactor)
                    return true
                }
            },
        )

        binding.previewView.setOnTouchListener { _, event ->
            // 悬浮层展开时，点取景框只负责收起悬浮层，本次手势不触发对焦或缩放
            if (event.actionMasked == MotionEvent.ACTION_DOWN && closePopovers()) {
                swallowPreviewGesture = true
            }
            if (swallowPreviewGesture) {
                if (event.actionMasked == MotionEvent.ACTION_UP || event.actionMasked == MotionEvent.ACTION_CANCEL) {
                    swallowPreviewGesture = false
                }
                return@setOnTouchListener true
            }
            scaleGestureDetector.onTouchEvent(event)
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    previewTouchDownX = event.x
                    previewTouchDownY = event.y
                    previewHadScaleOrMultiTouch = false
                }
                MotionEvent.ACTION_POINTER_DOWN -> {
                    previewHadScaleOrMultiTouch = true
                }
                MotionEvent.ACTION_UP -> {
                    val moved = abs(event.x - previewTouchDownX) > touchSlop ||
                        abs(event.y - previewTouchDownY) > touchSlop
                    if (!previewHadScaleOrMultiTouch && !scaleGestureDetector.isInProgress && !moved) {
                        if (cameraService.focusAndMeter(event.x, event.y)) {
                            showFocusRing(event.x, event.y)
                        }
                    }
                    previewHadScaleOrMultiTouch = false
                }
                MotionEvent.ACTION_CANCEL -> {
                    previewHadScaleOrMultiTouch = false
                }
            }
            true
        }

        binding.locationStatusPill.setOnClickListener {
            onLocationStatusPillClicked()
        }

        binding.btnFlash.setOnClickListener {
            val nextMode = viewModel.cycleFlashMode() ?: return@setOnClickListener
            cameraService.setFlashMode(nextMode)
        }

        binding.btnAspectRatio.setOnClickListener { togglePopover(binding.ratioBar) }
        ratioOptions().forEach { (ratio, view) ->
            view.setOnClickListener { onAspectRatioSelected(ratio) }
        }
        binding.btnWatermarkStyle.setOnClickListener {
            if (togglePopover(binding.watermarkPanel)) renderStylePreviews()
        }
        setupWatermarkStyleCards()
        onBackPressedDispatcher.addCallback(this, popoverBackCallback)

        binding.btnZoom1x.setOnClickListener { selectPresetZoom(1.0f) }
        binding.btnZoom2x.setOnClickListener { selectPresetZoom(2.0f) }
        binding.btnZoom4x.setOnClickListener { selectPresetZoom(4.0f) }

        binding.zoomTrack.onHorizontalDragStart = {
            dragStartZoomRatio = viewModel.uiState.value.zoomRatio
            dragAccumDeltaX = 0f
            lastHapticZoomStep = (dragStartZoomRatio * 5f).toInt()
        }
        binding.zoomTrack.onHorizontalDrag = { deltaX ->
            val state = viewModel.uiState.value
            if (state.canZoom) {
                dragAccumDeltaX += deltaX
                val pxPerDouble = 88f * resources.displayMetrics.density
                val factor = 2.0.pow((dragAccumDeltaX / pxPerDouble).toDouble()).toFloat()
                val minZ = state.capabilities.minZoomRatio
                val maxZ = state.capabilities.maxZoomRatio.coerceAtMost(10f).coerceAtLeast(minZ)
                val target = (dragStartZoomRatio * factor).coerceIn(minZ, maxZ)
                cameraService.setZoomRatio(target)
                // 每 0.2× 触发一次轻触震动反馈，模拟实体滚轮刻度手感
                val step = (target * 5f).toInt()
                if (step != lastHapticZoomStep) {
                    lastHapticZoomStep = step
                    binding.zoomTrack.performHapticFeedback(android.view.HapticFeedbackConstants.CLOCK_TICK)
                }
            }
        }

        binding.btnSwitchCamera.setOnClickListener {
            if (viewModel.toggleCameraLens()) {
                bindCameraUseCases(forceRebind = true)
            }
        }

        binding.btnShutter.setOnClickListener {
            closePopovers()
            capturePhoto()
        }

        binding.btnGallery.setOnClickListener {
            val latest = viewModel.uiState.value.latestPhoto
            if (latest != null) {
                openPhotoPreview(latest, showGalleryEntry = true)
            } else {
                startActivity(Intent(this, GalleryActivity::class.java))
            }
        }

        binding.btnSettings.setOnClickListener {
            startActivity(Intent(this, SettingsActivity::class.java))
        }

        binding.btnOverlayAction.setOnClickListener {
            val state = viewModel.uiState.value
            when {
                !state.hasCameraPermission && state.permissionPermanentlyDenied -> openAppSettings()
                !state.hasCameraPermission -> cameraPermissionLauncher.launch(Manifest.permission.CAMERA)
                else -> ensureCameraStarted(forceRebind = true)
            }
        }
    }

    private fun observeUiState() {
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                launch {
                    settingsRepository.settings
                        .map { it.showGridLines }
                        .distinctUntilChanged()
                        .collect { showGrid ->
                            binding.gridOverlayView.visibility = if (showGrid) View.VISIBLE else View.GONE
                        }
                }
                launch {
                    settingsRepository.settings
                        .map { it.aspectRatio }
                        .distinctUntilChanged()
                        .collect { applyAspectRatio(it) }
                }
                launch {
                    settingsRepository.settings
                        .map { WatermarkTemplateRegistry.resolve(it.watermarkTemplateId).id }
                        .distinctUntilChanged()
                        .collect { renderSelectedStyle(it) }
                }
                launch {
                    settingsRepository.settingsLoaded.collect { loaded ->
                        viewModel.setSettingsReady(loaded)
                    }
                }
                // 取景实时水印：设置、定位或分钟变化时按快门同款配置重绘；设置未加载完前不显示，避免先闪默认样式
                launch {
                    combine(
                        settingsRepository.settings,
                        settingsRepository.settingsLoaded,
                        locationService.locationState,
                        minuteTicks(),
                    ) { settings, loaded, _, nowMs -> if (loaded) buildWatermarkConfig(nowMs, settings) else null }
                        .distinctUntilChanged()
                        .collect { config ->
                            binding.watermarkOverlayView.visibility = if (config != null) View.VISIBLE else View.INVISIBLE
                            config?.let { binding.watermarkOverlayView.setConfig(it) }
                        }
                }
                launch {
                    locationService.locationState.collect { locState ->
                        viewModel.updateLocationState(locState)
                    }
                }
                // 按区块拆分订阅，变焦/方向等高频状态变化不再触发整页重绘与资源重新加载
                val uiState = viewModel.uiState
                launch {
                    uiState.map { ControlsRenderState.from(it) }
                        .distinctUntilChanged()
                        .collect { renderControls(it) }
                }
                launch {
                    uiState.map { ZoomRenderState.from(it) }
                        .distinctUntilChanged()
                        .collect { renderZoomTrack(it) }
                }
                launch {
                    uiState.map { it.locationState }
                        .distinctUntilChanged()
                        .collect { renderLocationPill(it) }
                }
                launch {
                    uiState.map { it.orientationDegrees }
                        .distinctUntilChanged()
                        .collect { binding.watermarkOverlayView.setOrientationDegrees(it) }
                }
                launch {
                    uiState.map { it.latestPhoto }
                        .distinctUntilChanged()
                        .collect { renderLatestThumbnail(it) }
                }
                launch {
                    uiState.map { OverlayRenderState.from(it) }
                        .distinctUntilChanged()
                        .collect { renderOverlay(it) }
                }
                launch {
                    uiState.map { it.toastMessage }
                        .distinctUntilChanged()
                        .filterNotNull()
                        .collect { renderToast(it) }
                }
            }
        }
    }

    /** 立即发出当前时刻，之后在每分钟整点后发出，水印时间只精确到分钟。 */
    private fun minuteTicks() = flow {
        while (true) {
            val now = System.currentTimeMillis()
            emit(now)
            delay(MINUTE_MS - now % MINUTE_MS + MINUTE_TICK_SLACK_MS)
        }
    }

    private data class ControlsRenderState(
        val canUseFlash: Boolean,
        val flashMode: FlashMode,
        val canSwitchCamera: Boolean,
        val shutterEnabled: Boolean,
        val switchEnabled: Boolean,
    ) {
        companion object {
            fun from(state: CameraUiState) = ControlsRenderState(
                canUseFlash = state.canUseFlash,
                flashMode = state.flashMode,
                canSwitchCamera = state.canSwitchCamera,
                shutterEnabled = state.isCameraReady && state.settingsReady && !state.isCapturing,
                switchEnabled = !state.isCapturing,
            )
        }
    }

    private data class ZoomRenderState(
        val canZoom: Boolean,
        val zoomTenths: Int,
        val maxZoomRatio: Float,
    ) {
        val zoomRatio: Float get() = zoomTenths / 10f

        companion object {
            // 变焦文案只显示 1 位小数，按 0.1× 量化后去重，避免 CameraX 每帧上报导致高频重绘
            fun from(state: CameraUiState) = ZoomRenderState(
                canZoom = state.canZoom,
                zoomTenths = (state.zoomRatio * 10f).roundToInt(),
                maxZoomRatio = state.capabilities.maxZoomRatio,
            )
        }
    }

    private data class OverlayRenderState(
        val hasCameraPermission: Boolean,
        val permissionPermanentlyDenied: Boolean,
        val errorMessage: UiText?,
    ) {
        companion object {
            fun from(state: CameraUiState) = OverlayRenderState(
                hasCameraPermission = state.hasCameraPermission,
                permissionPermanentlyDenied = state.permissionPermanentlyDenied,
                errorMessage = state.errorMessage,
            )
        }
    }

    private fun renderControls(state: ControlsRenderState) {
        binding.btnFlash.visibility = if (state.canUseFlash) View.VISIBLE else View.INVISIBLE
        binding.btnFlash.setImageResource(
            when (state.flashMode) {
                FlashMode.OFF -> R.drawable.ic_flash_off
                FlashMode.AUTO -> R.drawable.ic_flash_auto
                FlashMode.ON -> R.drawable.ic_flash_on
            },
        )
        binding.btnFlash.contentDescription = getString(R.string.camera_flash_prefix, getString(state.flashMode.labelRes))

        binding.btnSwitchCamera.visibility = if (state.canSwitchCamera) View.VISIBLE else View.INVISIBLE
        binding.btnSwitchCamera.isEnabled = state.switchEnabled
        binding.btnShutter.isEnabled = state.shutterEnabled
    }

    /**
     * 统一以 ViewModel.latestPhoto 为单一数据源更新左下角缩略图，避免已删除照片回流。
     */
    private fun renderLatestThumbnail(latest: PhotoInfo?) {
        if (latest == null) {
            lastLoadedThumbId = -1L
            binding.ivRecentThumb.setPadding(dpToPx(10), dpToPx(10), dpToPx(10), dpToPx(10))
            binding.ivRecentThumb.scaleType = ImageView.ScaleType.CENTER_INSIDE
            binding.ivRecentThumb.setImageResource(R.drawable.ic_gallery)
        } else if (latest.id != lastLoadedThumbId) {
            loadThumbIntoGalleryButton(latest.id, latest.uri)
        }
    }

    private fun renderOverlay(state: OverlayRenderState) {
        when {
            !state.hasCameraPermission -> {
                binding.stateOverlay.visibility = View.VISIBLE
                binding.tvOverlayTitle.text = getString(R.string.camera_permission_title)
                binding.tvOverlayDesc.text = getString(R.string.camera_permission_desc)
                binding.btnOverlayAction.text = if (state.permissionPermanentlyDenied) {
                    getString(R.string.camera_permission_open_settings)
                } else {
                    getString(R.string.camera_permission_grant)
                }
            }
            state.errorMessage != null -> {
                binding.stateOverlay.visibility = View.VISIBLE
                binding.tvOverlayTitle.text = getString(R.string.camera_error_title)
                binding.tvOverlayDesc.text = state.errorMessage.resolve(this)
                binding.btnOverlayAction.text = getString(R.string.camera_retry)
            }
            else -> {
                binding.stateOverlay.visibility = View.GONE
            }
        }
    }

    private fun renderToast(msg: UiText) {
        AppToast.show(
            activity = this,
            message = msg.resolve(this),
            type = AppToast.Type.ERROR,
            bottomExtraDp = 176,
        )
        viewModel.consumeToast()
    }

    private fun renderLocationPill(locState: LocationState) {
        when (locState) {
            is LocationState.Idle,
            is LocationState.Locating,
            -> {
                binding.locationStatusPill.setBackgroundResource(R.drawable.bg_status_pill_neutral)
                binding.tvLocationStatus.text = getString(R.string.location_status_locating)
            }
            is LocationState.Success -> {
                val address = locState.location.address
                    .takeUnless { it.isBlank() || it == AddressFormatter.FALLBACK_UNAVAILABLE }
                    ?: getString(R.string.location_unavailable)
                binding.locationStatusPill.setBackgroundResource(R.drawable.bg_status_pill_success)
                binding.tvLocationStatus.text = address
            }
            is LocationState.PermissionDenied -> {
                binding.locationStatusPill.setBackgroundResource(R.drawable.bg_status_pill_warning)
                binding.tvLocationStatus.text = getString(R.string.location_status_no_permission_short)
            }
            is LocationState.ServiceDisabled -> {
                binding.locationStatusPill.setBackgroundResource(R.drawable.bg_status_pill_warning)
                binding.tvLocationStatus.text = getString(R.string.location_status_service_disabled_short)
            }
            is LocationState.Unavailable -> {
                binding.locationStatusPill.setBackgroundResource(R.drawable.bg_status_pill_warning)
                binding.tvLocationStatus.text = getString(R.string.location_status_unavailable)
            }
        }
    }

    private fun onLocationStatusPillClicked() {
        val state = viewModel.uiState.value.locationState
        val missingPermission = state is LocationState.PermissionDenied
        val serviceDisabled = state is LocationState.ServiceDisabled
        when {
            missingPermission -> {
                val permanentlyDenied = requestedLocationPermissionOnce &&
                    !shouldShowRequestPermissionRationale(Manifest.permission.ACCESS_FINE_LOCATION) &&
                    !shouldShowRequestPermissionRationale(Manifest.permission.ACCESS_COARSE_LOCATION)
                if (permanentlyDenied) {
                    openAppSettings()
                } else {
                    requestLocationPermissions()
                }
            }
            serviceDisabled -> {
                runCatching {
                    startActivity(Intent(Settings.ACTION_LOCATION_SOURCE_SETTINGS))
                }.onFailure {
                    openAppSettings()
                }
            }
            else -> {
                locationService.refreshLocation()
            }
        }
    }

    private fun selectPresetZoom(targetZoom: Float) {
        val state = viewModel.uiState.value
        val minZ = state.capabilities.minZoomRatio
        val maxZ = state.capabilities.maxZoomRatio
        cameraService.setZoomRatio(targetZoom.coerceIn(minZ, maxZ))
    }

    private fun ratioOptions(): List<Pair<CaptureAspectRatio, View>> = listOf(
        CaptureAspectRatio.RATIO_1_1 to binding.ratioOpt1x1,
        CaptureAspectRatio.RATIO_4_3 to binding.ratioOpt4x3,
        CaptureAspectRatio.RATIO_16_9 to binding.ratioOpt16x9,
        CaptureAspectRatio.FULL to binding.ratioOptFull,
    )

    /** 展开 [target] 并收起另一个悬浮层；返回操作后 [target] 是否处于展开状态。 */
    private fun togglePopover(target: View): Boolean {
        val willOpen = target.visibility != View.VISIBLE
        closePopovers()
        if (willOpen) {
            target.visibility = View.VISIBLE
            binding.locationStatusPill.visibility = View.INVISIBLE
            popoverBackCallback.isEnabled = true
        }
        return willOpen
    }

    /** 收起所有悬浮层；返回是否确实收起了某个悬浮层。 */
    private fun closePopovers(): Boolean {
        var closed = false
        for (popover in listOf(binding.ratioBar, binding.watermarkPanel)) {
            if (popover.visibility == View.VISIBLE) {
                popover.visibility = View.GONE
                closed = true
            }
        }
        binding.locationStatusPill.visibility = View.VISIBLE
        popoverBackCallback.isEnabled = false
        return closed
    }

    private fun onAspectRatioSelected(ratio: CaptureAspectRatio) {
        closePopovers()
        if (ratio == settingsRepository.settings.value.aspectRatio) return
        // 切比例需要重绑相机，拍照进行中重绑会中断本次 takePicture
        if (viewModel.uiState.value.isCapturing) {
            AppToast.show(this, getString(R.string.camera_ratio_busy), AppToast.Type.WARNING, bottomExtraDp = 176)
            return
        }
        AppLogger.i(TAG, "切换拍照比例：${settingsRepository.settings.value.aspectRatio.label} → ${ratio.label}")
        lifecycleScope.launch { settingsRepository.setAspectRatio(ratio) }
    }

    /**
     * 切换取景框比例：1:1 / 4:3 夹在上下栏之间；16:9 / 全屏延伸到栏下，栏改为渐变浮层。
     * 布局完成后按新的取景框尺寸重绑相机，ViewPort 随之裁切成片。
     */
    private fun applyAspectRatio(ratio: CaptureAspectRatio) {
        val ratioText = ratio.labelRes?.let(::getString) ?: ratio.label
        binding.tvAspectRatio.text = ratioText
        binding.btnAspectRatio.contentDescription = getString(R.string.camera_ratio_desc, ratioText)
        ratioOptions().forEach { (option, view) ->
            view.setBackgroundResource(if (option == ratio) R.drawable.bg_zoom_opt_active else R.drawable.bg_zoom_opt_inactive)
        }

        val root = binding.root as ConstraintLayout
        val id = R.id.previewContainer
        val set = ConstraintSet().apply { clone(root) }
        set.clear(id, ConstraintSet.TOP)
        set.clear(id, ConstraintSet.BOTTOM)
        if (ratio.wideSensor) {
            set.connect(id, ConstraintSet.TOP, ConstraintSet.PARENT_ID, ConstraintSet.TOP)
            set.connect(id, ConstraintSet.BOTTOM, ConstraintSet.PARENT_ID, ConstraintSet.BOTTOM)
        } else {
            set.connect(id, ConstraintSet.TOP, R.id.topBar, ConstraintSet.BOTTOM)
            set.connect(id, ConstraintSet.BOTTOM, R.id.bottomBar, ConstraintSet.TOP)
        }
        set.setDimensionRatio(id, ratio.portraitWidth?.let { "$it:${ratio.portraitHeight}" })
        set.applyTo(root)

        widePreview = ratio.wideSensor
        if (ratio.wideSensor) {
            binding.topBar.setBackgroundResource(R.drawable.bg_camera_bar_top)
            binding.bottomBar.setBackgroundResource(R.drawable.bg_camera_bar_bottom)
            binding.zoomTrack.setBackgroundResource(R.drawable.bg_zoom_track_translucent)
        } else {
            val barColor = getColor(R.color.camera_bar_bg)
            binding.topBar.setBackgroundColor(barColor)
            binding.bottomBar.setBackgroundColor(barColor)
            binding.zoomTrack.setBackgroundResource(R.drawable.bg_zoom_track)
        }
        updateWatermarkInsets()

        binding.previewContainer.doOnLayout {
            updateWatermarkInsets()
            if (cameraProviderInitialized && !isFinishing && !isDestroyed) {
                bindCameraUseCases(forceRebind = false)
            }
        }
    }

    /** 宽幅时水印让开浮在画面上的顶栏和底栏；窄幅取景本来就在两栏之间。 */
    private fun updateWatermarkInsets() {
        if (!::binding.isInitialized) return
        binding.watermarkOverlayView.setContentInsets(
            if (widePreview) binding.topBar.height else 0,
            if (widePreview) binding.bottomBar.height else 0,
        )
    }

    private fun setupWatermarkStyleCards() {
        val gap = dpToPx(8)
        WatermarkTemplateRegistry.localizedTemplates().forEachIndexed { index, template ->
            val card = ItemWatermarkStyleBinding.inflate(layoutInflater, binding.watermarkStyleGrid, false)
            card.tvStyleName.text = template.label
            card.root.contentDescription = template.label
            card.root.setOnClickListener { onWatermarkTemplateSelected(template) }
            card.root.layoutParams = GridLayout.LayoutParams(
                GridLayout.spec(GridLayout.UNDEFINED),
                GridLayout.spec(GridLayout.UNDEFINED, 1f),
            ).apply {
                width = 0
                setMargins(if (index % 2 == 0) 0 else gap / 2, if (index < 2) 0 else gap, if (index % 2 == 0) gap / 2 else 0, 0)
            }
            binding.watermarkStyleGrid.addView(card.root)
            styleCards[template.id] = card
        }
    }

    private fun onWatermarkTemplateSelected(template: WatermarkTemplateSpec) {
        closePopovers()
        val currentId = WatermarkTemplateRegistry.resolve(settingsRepository.settings.value.watermarkTemplateId).id
        if (template.id == currentId) return
        AppLogger.i(TAG, "切换水印样式：${template.label}(${template.id})")
        lifecycleScope.launch { settingsRepository.setWatermarkTemplate(template.id) }
    }

    private fun renderSelectedStyle(selected: String) {
        styleCards.forEach { (template, card) ->
            card.root.setBackgroundResource(
                if (template == selected) R.drawable.bg_wm_style_selected else R.drawable.bg_wm_style_unselected,
            )
            card.root.isSelected = template == selected
        }
    }

    /** 首次展开面板时用各模板实际绘制器渲染示例缩略图（示例地址，不含真实位置）。 */
    private fun renderStylePreviews() {
        if (stylePreviewsRendered) return
        stylePreviewsRendered = true
        binding.watermarkPanel.doOnLayout { renderStylePreviewsLaidOut() }
    }

    private fun renderStylePreviewsLaidOut() {
        val iv = styleCards.values.firstOrNull()?.ivStylePreview ?: return
        val aspect = if (iv.width > 0 && iv.height > 0) iv.width.toFloat() / iv.height else STYLE_PREVIEW_FALLBACK_ASPECT
        val settings = settingsRepository.settings.value
        val nowMs = System.currentTimeMillis()
        val sample = WatermarkConfig(
            timeText = DateTimeUtils.formatTime(nowMs, settings.use24HourFormat),
            dateWeekdayText = DateTimeUtils.formatDateAndWeekday(nowMs, showDate = true, showWeekday = true),
            locationText = getString(R.string.camera_watermark_sample_location),
        )
        lifecycleScope.launch {
            val previews = withContext(Dispatchers.Default) {
                WatermarkTemplateRegistry.localizedTemplates().associate { it.id to renderStylePreview(sample.copy(template = it), aspect) }
            }
            if (isFinishing || isDestroyed) return@launch
            previews.forEach { (template, bitmap) -> styleCards[template]?.ivStylePreview?.setImageBitmap(bitmap) }
        }
    }

    private fun renderStylePreview(config: WatermarkConfig, aspect: Float): Bitmap {
        val w = STYLE_PREVIEW_CANVAS_W
        val h = STYLE_PREVIEW_CANVAS_H
        // 先在透明画布上绘制水印，完整截取后居中贴到按卡片比例留边的渐变底图上，任何样式的文字都不会被裁掉
        val canvasBitmap = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val bounds = WatermarkLayouts.painterFor(config.template).render(Canvas(canvasBitmap), w, h, config)
        val crop = StylePreviewCrop.compute(bounds, w, h, margin = w * 0.03f)
        val (outW, outH) = StylePreviewCrop.paddedSize(crop.width, crop.height, aspect)
        val out = Bitmap.createBitmap(outW, outH, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(out)
        canvas.drawPaint(
            Paint().apply {
                shader = LinearGradient(0f, 0f, outW.toFloat(), outH.toFloat(), 0xFF3A4256.toInt(), 0xFF1C2030.toInt(), Shader.TileMode.CLAMP)
            },
        )
        canvas.drawBitmap(
            canvasBitmap,
            android.graphics.Rect(crop.left, crop.top, crop.right, crop.bottom),
            android.graphics.Rect((outW - crop.width) / 2, (outH - crop.height) / 2, (outW + crop.width) / 2, (outH + crop.height) / 2),
            Paint(Paint.FILTER_BITMAP_FLAG),
        )
        canvasBitmap.recycle()
        return out
    }

    private fun renderZoomTrack(state: ZoomRenderState) {
        if (!state.canZoom) {
            binding.zoomTrack.visibility = View.INVISIBLE
            return
        }
        binding.zoomTrack.visibility = View.VISIBLE

        val z = state.zoomRatio
        val maxZ = state.maxZoomRatio
        val show2x = maxZ >= 1.95f
        val show4x = maxZ >= 3.95f

        binding.btnZoom1x.visibility = View.VISIBLE
        binding.btnZoom2x.visibility = if (show2x) View.VISIBLE else View.GONE
        binding.btnZoom4x.visibility = if (show4x) View.VISIBLE else View.GONE

        val is1 = abs(z - 1.0f) <= 0.08f
        val is2 = show2x && !is1 && abs(z - 2.0f) <= 0.08f
        val is4 = show4x && !is1 && !is2 && abs(z - 4.0f) <= 0.08f
        val isDynamic = !is1 && !is2 && !is4

        binding.btnZoom1x.setBackgroundResource(if (is1) R.drawable.bg_zoom_opt_active else R.drawable.bg_zoom_opt_inactive)
        binding.btnZoom2x.setBackgroundResource(if (is2) R.drawable.bg_zoom_opt_active else R.drawable.bg_zoom_opt_inactive)
        binding.btnZoom4x.setBackgroundResource(if (is4) R.drawable.bg_zoom_opt_active else R.drawable.bg_zoom_opt_inactive)

        if (isDynamic) {
            binding.tvZoomDynamic.visibility = View.VISIBLE
            binding.tvZoomDynamic.text = String.format(Locale.US, "%.1f×", z)
        } else {
            binding.tvZoomDynamic.visibility = View.GONE
        }
    }

    private fun openPhotoPreview(photo: PhotoInfo, showGalleryEntry: Boolean = false) {
        val intent = Intent(this, PhotoPreviewActivity::class.java).apply {
            putExtra(PhotoPreviewActivity.EXTRA_PHOTO_URI, photo.uriString)
            putExtra(PhotoPreviewActivity.EXTRA_PHOTO_NAME, photo.displayName)
            putExtra(PhotoPreviewActivity.EXTRA_PHOTO_TAKEN_MS, photo.sortTimestampMs)
            putExtra(PhotoPreviewActivity.EXTRA_SHOW_GALLERY_ENTRY, showGalleryEntry)
        }
        startActivity(intent)
    }

    /**
     * 仅在系统相册或媒体权限变化后才重新读取最新一张照片；缩略图渲染统一由 latestPhoto 订阅驱动。
     */
    private fun refreshRecentThumbnail() {
        val permissionKey = "${PermissionUtils.hasMediaReadPermission(this)}|${PermissionUtils.isPartialMediaAccess(this)}"
        val permissionChanged = permissionKey != thumbPermissionKey
        if (!permissionChanged && !MediaStoreChangeTracker.hasChangedSince(thumbSyncedMediaVersion)) return
        thumbPermissionKey = permissionKey
        val versionAtStart = MediaStoreChangeTracker.currentVersion()
        val repo = (application as WatermarkCameraApplication).photoRepository
        thumbRefreshJob?.cancel()
        thumbRefreshJob = lifecycleScope.launch {
            val latest = repo.queryLatestPhoto()
            // 查询期间相册又变化（如后台刚保存完新照片），丢弃可能过期的结果，避免旧照片覆盖新缩略图
            if (MediaStoreChangeTracker.currentVersion() != versionAtStart) return@launch
            thumbSyncedMediaVersion = versionAtStart
            viewModel.updateLatestPhoto(latest)
        }
    }

    private fun loadThumbIntoGalleryButton(photoId: Long, uri: Uri) {
        lifecycleScope.launch {
            val bmp = PhotoThumbnailLoader.loadThumbnail(contentResolver, photoId, uri)
            if (bmp != null && !bmp.isRecycled && !isFinishing && !isDestroyed) {
                if (viewModel.uiState.value.latestPhoto?.id == photoId) {
                    lastLoadedThumbId = photoId
                    binding.ivRecentThumb.setPadding(0, 0, 0, 0)
                    binding.ivRecentThumb.scaleType = ImageView.ScaleType.CENTER_CROP
                    binding.ivRecentThumb.setImageBitmap(bmp)
                }
            }
        }
    }

    private fun dpToPx(dp: Int): Int = (dp * resources.displayMetrics.density).toInt()

    private fun checkAndRequestCameraPermission() {
        if (PermissionUtils.hasCameraPermission(this)) {
            viewModel.updateCameraPermission(granted = true)
            ensureCameraStarted(forceRebind = true)
            requestLocationPermissionIfNeeded()
        } else if (!requestedCameraPermissionOnce) {
            requestedCameraPermissionOnce = true
            cameraPermissionLauncher.launch(Manifest.permission.CAMERA)
        }
    }

    private fun requestLocationPermissionIfNeeded() {
        if (PermissionUtils.hasLocationPermission(this)) {
            locationService.startLocating()
            promptGmsLocationSettingsOnce()
        } else if (!requestedLocationPermissionOnce) {
            requestLocationPermissions()
        }
    }

    private fun promptGmsLocationSettingsOnce() {
        if (checkedGmsLocationSettingsOnce) return
        checkedGmsLocationSettingsOnce = true
        locationService.checkLocationSettings { req ->
            if (!isFinishing && !isDestroyed) {
                runCatching { locationSettingsLauncher.launch(req) }
            }
        }
    }

    private fun requestLocationPermissions() {
        requestedLocationPermissionOnce = true
        locationPermissionLauncher.launch(
            arrayOf(
                Manifest.permission.ACCESS_FINE_LOCATION,
                Manifest.permission.ACCESS_COARSE_LOCATION,
            ),
        )
    }

    private fun ensureCameraStarted(forceRebind: Boolean) {
        if (!PermissionUtils.hasCameraPermission(this)) return
        if (!cameraProviderInitialized) {
            if (cameraProviderInitializing) return
            cameraProviderInitializing = true
            cameraService.initialize(
                onReady = { hasBack, hasFront ->
                    cameraProviderInitializing = false
                    cameraProviderInitialized = true
                    viewModel.onCameraProviderReady(hasBack = hasBack, hasFront = hasFront)
                    if (hasBack || hasFront) {
                        bindCameraUseCases(forceRebind = true)
                    }
                },
                onError = { _ ->
                    cameraProviderInitializing = false
                    viewModel.onCameraError(UiText.of(R.string.camera_start_failed))
                },
            )
        } else {
            bindCameraUseCases(forceRebind = forceRebind)
        }
    }

    private fun bindCameraUseCases(forceRebind: Boolean) {
        if (isFinishing || isDestroyed) return
        binding.previewView.post {
            if (isFinishing || isDestroyed) return@post
            val state = viewModel.uiState.value
            cameraService.setTargetRotation(cameraController.currentSurfaceRotation())
            cameraService.bindToLifecycle(
                lifecycleOwner = this,
                previewView = binding.previewView,
                useFrontCamera = state.useFrontCamera,
                flashMode = state.flashMode,
                forceRebind = forceRebind,
                aspectRatio = settingsRepository.settings.value.aspectRatio,
                onZoomChanged = { ratio, min, max ->
                    viewModel.onZoomChanged(ratio, min, max)
                },
                onBound = { capabilities ->
                    viewModel.onCameraBound(capabilities)
                },
                onError = { _ ->
                    // 异常详情已由 CameraService 记录日志，界面只展示本地化的通用提示
                    viewModel.onCameraError(UiText.of(R.string.camera_start_failed_busy))
                },
            )
        }
    }

    private fun capturePhoto() {
        // Android 8.0~9.0（API 26~28）写入系统相册前需显式申请 WRITE_EXTERNAL_STORAGE 权限
        if (PermissionUtils.needsLegacyStoragePermission() && !PermissionUtils.hasLegacyStoragePermission(this)) {
            pendingCaptureAfterStorageGrant = true
            legacyStoragePermissionLauncher.launch(Manifest.permission.WRITE_EXTERNAL_STORAGE)
            return
        }
        if (!viewModel.tryBeginCapture()) return

        // 快门瞬间冻结时间、有效定位与水印配置快照，拍后合成到成片上
        val capturedAtMs = System.currentTimeMillis()
        val settings = settingsRepository.settings.value
        playShutterFlash()
        val freshLocation = locationService.getFreshLocationForCapture(capturedAtMs)
        val frozenWatermark = buildWatermarkConfig(capturedAtMs, settings)

        val app = application as WatermarkCameraApplication
        val captureFiles = CaptureTempFiles.newCaptureFiles(
            dir = CaptureTempFiles.directory(app),
            capturedAtMs = capturedAtMs,
        )
        val captureFailedMessage = UiText.of(R.string.camera_capture_failed)

        cameraService.takePhoto(
            outputFile = captureFiles.raw,
            onSuccess = { file ->
                viewModel.processAndSaveCapturedPhoto(
                    rawFile = file,
                    watermarkedTempFile = captureFiles.watermarked,
                    takenAtMs = capturedAtMs,
                    locationInfo = freshLocation,
                    watermarkConfig = frozenWatermark,
                    jpegQuality = settings.imageQuality.jpegQuality,
                    processor = app.watermarkProcessor,
                    photoRepository = app.photoRepository,
                    scope = app.appScope,
                )
            },
            onError = { t ->
                // 异常详情已由 CameraService 按严重程度记录，这里只记录流程走向
                AppLogger.d(TAG) { "拍照失败（${t.javaClass.simpleName}），清理临时文件" }
                viewModel.onCaptureFailed(
                    listOf(captureFiles.raw, captureFiles.watermarked),
                    captureFailedMessage,
                )
            },
        )
    }

    /** 取景实时水印与快门成片共用：地址取拍照时同样会写入的有效定位，没有则显示「位置暂不可用」。 */
    private fun buildWatermarkConfig(nowMs: Long, settings: AppSettings = settingsRepository.settings.value): WatermarkConfig {
        val locationText = locationService.getFreshLocationForCapture(nowMs)?.address?.ifBlank { null }
            ?: getString(R.string.location_unavailable)
        return WatermarkConfigFactory.create(
            nowMs = nowMs,
            settings = settings,
            locationText = locationText,
            systemFontScale = resources.configuration.fontScale,
        )
    }

    private fun playShutterFlash() {
        val flash = binding.shutterFlashView
        flash.animate().cancel()
        flash.alpha = 0.65f
        flash.visibility = View.VISIBLE
        flash.animate().alpha(0f).setDuration(140L).withEndAction {
            flash.visibility = View.GONE
        }.start()
    }

    private fun cleanupStaleCaptureTempFiles() {
        val appContext = applicationContext
        lifecycleScope.launch(Dispatchers.IO) {
            CaptureTempFiles.cleanupStale(CaptureTempFiles.directory(appContext))
        }
    }

    private fun showFocusRing(x: Float, y: Float) {
        val ring = binding.focusRingView
        focusHideRunnable?.let { ring.removeCallbacks(it) }
        val ringSizePx = if (ring.width > 0) ring.width.toFloat() else dpToPx(72).toFloat()
        val half = ringSizePx / 2f
        val maxX = (binding.previewContainer.width - ringSizePx).coerceAtLeast(0f)
        val maxY = (binding.previewContainer.height - ringSizePx).coerceAtLeast(0f)
        ring.x = (x - half).coerceIn(0f, maxX)
        ring.y = (y - half).coerceIn(0f, maxY)
        ring.alpha = 1f
        ring.visibility = View.VISIBLE
        val hide = Runnable {
            ring.animate().alpha(0f).setDuration(220L).withEndAction {
                ring.visibility = View.GONE
            }.start()
        }
        focusHideRunnable = hide
        ring.postDelayed(hide, 900L)
    }

    private fun openAppSettings() {
        val intent = Intent(
            Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
            Uri.fromParts("package", packageName, null),
        )
        startActivity(intent)
    }

    private companion object {
        const val TAG = "CameraActivity"
        const val STYLE_PREVIEW_CANVAS_W = 720
        const val STYLE_PREVIEW_CANVAS_H = 960
        const val STYLE_PREVIEW_FALLBACK_ASPECT = 2.3f
        const val MINUTE_MS = 60_000L
        const val MINUTE_TICK_SLACK_MS = 50L
    }
}
