package com.workstamp.camera.ui.camera

import com.workstamp.camera.R
import com.workstamp.camera.camera.CameraCapabilities
import com.workstamp.camera.camera.CaptureTempFiles
import com.workstamp.camera.camera.FlashMode
import com.workstamp.camera.i18n.UiText
import com.workstamp.camera.model.PhotoInfo
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files

class CameraViewModelTest {

    @Test
    fun flashAndLensSwitch_respectCapabilitiesAndResetFlashOnFront() {
        val vm = CameraViewModel()
        vm.onCameraBound(
            CameraCapabilities(
                hasBackCamera = true,
                hasFrontCamera = true,
                hasFlashUnit = true,
                minZoomRatio = 1f,
                maxZoomRatio = 8f,
            ),
        )

        assertTrue(vm.uiState.value.canSwitchCamera)
        assertTrue(vm.uiState.value.canUseFlash)
        assertEquals(FlashMode.AUTO, vm.cycleFlashMode())
        assertEquals(FlashMode.ON, vm.cycleFlashMode())

        assertTrue(vm.toggleCameraLens())
        assertTrue(vm.uiState.value.useFrontCamera)
        assertEquals(FlashMode.OFF, vm.uiState.value.flashMode)
        assertFalse(vm.uiState.value.canUseFlash)
        assertNull(vm.cycleFlashMode())
    }

    @Test
    fun singleCameraDevice_disablesLensSwitch() {
        val vm = CameraViewModel()
        vm.onCameraBound(
            CameraCapabilities(
                hasBackCamera = true,
                hasFrontCamera = false,
                hasFlashUnit = false,
            ),
        )
        assertFalse(vm.uiState.value.canSwitchCamera)
        assertFalse(vm.toggleCameraLens())
    }

    @Test
    fun captureLock_preventsReentryUntilReleased() {
        val vm = CameraViewModel()
        assertFalse(vm.tryBeginCapture())

        vm.onCameraBound(CameraCapabilities(hasBackCamera = true, hasFrontCamera = true))
        // 设置尚未从 DataStore 加载完成前禁止拍照，避免首张使用默认水印配置
        assertFalse(vm.tryBeginCapture())
        vm.setSettingsReady(true)
        assertTrue(vm.tryBeginCapture())
        assertTrue(vm.uiState.value.isCapturing)
        assertFalse(vm.tryBeginCapture())
        assertFalse(vm.toggleCameraLens())
    }

    private fun readyViewModel() = CameraViewModel().apply {
        onCameraBound(CameraCapabilities(hasBackCamera = true, hasFrontCamera = true))
        setSettingsReady(true)
    }

    private fun tempCaptureFiles(): Pair<File, File> {
        val dir = Files.createTempDirectory("captures").toFile()
        val raw = File(dir, "raw.jpg").apply { writeText("raw") }
        val wm = File(dir, "wm.jpg").apply { writeText("wm") }
        CaptureTempFiles.register(raw, wm)
        return raw to wm
    }

    @Test
    fun savePipeline_releasesShutterImmediatelyAndCountsPendingSaves() = runBlocking {
        val vm = readyViewModel()
        val (raw, wm) = tempCaptureFiles()
        val gate = CompletableDeferred<PhotoInfo>()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

        assertTrue(vm.tryBeginCapture())
        val job = vm.launchSavePipeline(scope, raw, wm) { gate.await() }

        // 原图落盘即释放快门，后台合成期间可继续拍下一张
        assertFalse(vm.uiState.value.isCapturing)
        assertEquals(1, vm.uiState.value.pendingSaveCount)
        assertTrue(vm.tryBeginCapture())

        val saved = PhotoInfo(id = 7L, uriString = "content://media/external/images/media/7", displayName = "a.jpg", dateTakenMs = 1L)
        gate.complete(saved)
        job.join()

        assertEquals(0, vm.uiState.value.pendingSaveCount)
        assertEquals(7L, vm.uiState.value.latestPhoto?.id)
        assertFalse(raw.exists())
        assertFalse(wm.exists())
        assertFalse(CaptureTempFiles.isInFlight(raw))
    }

    @Test
    fun savePipeline_cancellationStillCleansTempFilesAndPendingCount() = runBlocking {
        val vm = readyViewModel()
        val (raw, wm) = tempCaptureFiles()
        val never = CompletableDeferred<PhotoInfo>()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

        assertTrue(vm.tryBeginCapture())
        val job = vm.launchSavePipeline(scope, raw, wm) { never.await() }
        job.cancelAndJoin()

        assertEquals(0, vm.uiState.value.pendingSaveCount)
        assertFalse(vm.uiState.value.isCapturing)
        assertNull(vm.uiState.value.latestPhoto)
        assertFalse(raw.exists())
        assertFalse(wm.exists())
        assertFalse(CaptureTempFiles.isInFlight(wm))
    }

    @Test
    fun permissionAndErrorStates_transitionCleanly() {
        val vm = CameraViewModel()
        vm.updateCameraPermission(granted = false, permanentlyDenied = true)
        assertFalse(vm.uiState.value.hasCameraPermission)
        assertTrue(vm.uiState.value.permissionPermanentlyDenied)

        vm.updateCameraPermission(granted = true, permanentlyDenied = false)
        assertTrue(vm.uiState.value.hasCameraPermission)
        assertFalse(vm.uiState.value.permissionPermanentlyDenied)

        vm.onCameraError(UiText.of(R.string.camera_start_failed_busy))
        assertFalse(vm.uiState.value.isCameraReady)
        assertEquals(UiText.Res(R.string.camera_start_failed_busy), vm.uiState.value.errorMessage)
    }

    @Test
    fun noCamera_reportsLocalizableError() {
        val vm = CameraViewModel()
        vm.onCameraProviderReady(hasBack = false, hasFront = false)
        assertEquals(UiText.Res(R.string.camera_no_device), vm.uiState.value.errorMessage)
    }

    @Test
    fun latestPhoto_singleSourceOfTruthPreventsDeletedPhotoReappearing() {
        val vm = CameraViewModel()
        val p1 = PhotoInfo(
            id = 101L,
            uriString = "content://media/external/images/media/101",
            displayName = "20261210_082300.jpg",
            dateTakenMs = 1_765_326_180_000L,
        )
        vm.updateLatestPhoto(p1)
        assertEquals(101L, vm.uiState.value.latestPhoto?.id)

        // 模拟用户在预览页删除该照片后返回相机页同步为空
        vm.updateLatestPhoto(null)
        assertNull(vm.uiState.value.latestPhoto)

        // 后续发生旋转/变焦等状态更新，绝不能把已删照片重新刷回
        vm.onOrientationChanged(90)
        assertNull(vm.uiState.value.latestPhoto)
    }
}
