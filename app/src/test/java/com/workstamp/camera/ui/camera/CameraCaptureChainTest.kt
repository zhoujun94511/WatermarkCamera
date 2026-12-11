package com.workstamp.camera.ui.camera

import com.workstamp.camera.R
import com.workstamp.camera.camera.CameraCapabilities
import com.workstamp.camera.camera.CaptureTempFiles
import com.workstamp.camera.camera.FlashMode
import com.workstamp.camera.i18n.UiText
import com.workstamp.camera.model.PhotoInfo
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files

/**
 * 白盒链路 C：快门 → 后台合成保存 → 结果提示。
 * 覆盖保存失败的三类异常映射为可本地化提示、拍照失败清理与快门释放、提示消费、
 * 相机解绑/错误/仅前置摄像头等状态机分支。
 */
class CameraCaptureChainTest {

    private fun readyVm() = CameraViewModel().apply {
        onCameraBound(CameraCapabilities(hasBackCamera = true, hasFrontCamera = true, hasFlashUnit = true))
        setSettingsReady(true)
    }

    private fun tempFiles(): Pair<File, File> {
        val dir = Files.createTempDirectory("chain").toFile()
        val raw = File(dir, "raw.jpg").apply { writeText("raw") }
        val wm = File(dir, "wm.jpg").apply { writeText("wm") }
        CaptureTempFiles.register(raw, wm)
        return raw to wm
    }

    private fun assertSaveFailureMapsTo(error: Throwable, expected: Int) = runBlocking {
        val vm = readyVm()
        val (raw, wm) = tempFiles()
        assertTrue(vm.tryBeginCapture())
        vm.launchSavePipeline(CoroutineScope(SupervisorJob() + Dispatchers.Default), raw, wm) { throw error }.join()
        val s = vm.uiState.value
        assertEquals(UiText.Res(expected), s.toastMessage)
        assertEquals(0, s.pendingSaveCount)
        assertEquals("失败不计入已拍张数", 0, s.captureCount)
        assertNull(s.latestPhoto)
        assertFalse(raw.exists())
        assertFalse(wm.exists())
        assertFalse(CaptureTempFiles.isInFlight(raw))
    }

    @Test
    fun saveFailure_securityException_mapsToNoPermission() =
        assertSaveFailureMapsTo(SecurityException("denied"), R.string.camera_save_no_permission)

    @Test
    fun saveFailure_outOfMemory_mapsToOutOfMemory() =
        assertSaveFailureMapsTo(OutOfMemoryError("bitmap"), R.string.camera_save_out_of_memory)

    @Test
    fun saveFailure_otherError_mapsToGenericFailure() =
        assertSaveFailureMapsTo(IllegalStateException("io"), R.string.camera_save_failed)

    @Test
    fun saveSuccess_incrementsCountAndEmitsNoToast() = runBlocking {
        val vm = readyVm()
        val (raw, wm) = tempFiles()
        val photo = PhotoInfo(id = 1L, uriString = "content://x/1", displayName = "1.jpg", dateTakenMs = 1L)
        vm.launchSavePipeline(CoroutineScope(SupervisorJob() + Dispatchers.Default), raw, wm) { photo }.join()
        vm.launchSavePipeline(CoroutineScope(SupervisorJob() + Dispatchers.Default), tempFiles().first, tempFiles().second) {
            photo.copy(id = 2L)
        }.join()
        assertEquals(2, vm.uiState.value.captureCount)
        assertEquals(2L, vm.uiState.value.latestPhoto?.id)
        assertNull("保存成功不再弹「照片已保存」", vm.uiState.value.toastMessage)
    }

    @Test
    fun captureFailed_releasesShutter_showsMessage_andSweepsTempFiles() = runBlocking {
        val vm = readyVm()
        val (raw, wm) = tempFiles()
        assertTrue(vm.tryBeginCapture())
        val msg = UiText.of(R.string.camera_save_failed)
        vm.onCaptureFailed(listOf(raw, wm), msg)
        assertFalse(vm.uiState.value.isCapturing)
        assertEquals(msg, vm.uiState.value.toastMessage)
        assertTrue("快门已释放，可再次拍照", vm.tryBeginCapture())

        withTimeout(5_000) {
            while (raw.exists() || wm.exists() || CaptureTempFiles.isInFlight(raw)) delay(50)
        }

        vm.consumeToast()
        assertNull(vm.uiState.value.toastMessage)
    }

    @Test
    fun unboundAndError_closeShutterUntilRebound() {
        val vm = readyVm()
        vm.onCameraUnbound()
        assertFalse(vm.uiState.value.isCameraReady)
        assertFalse(vm.tryBeginCapture())

        vm.onCameraBound(CameraCapabilities(hasBackCamera = true, hasFrontCamera = true))
        assertTrue(vm.tryBeginCapture())
        vm.onCameraError(UiText.of(R.string.camera_start_failed))
        val s = vm.uiState.value
        assertFalse(s.isCameraReady)
        assertFalse("相机异常时释放快门锁", s.isCapturing)
        assertEquals(UiText.Res(R.string.camera_start_failed), s.errorMessage)

        vm.onCameraBound(CameraCapabilities(hasBackCamera = true, hasFrontCamera = true))
        assertNull("重新绑定清除错误", vm.uiState.value.errorMessage)
    }

    @Test
    fun frontOnlyDevice_defaultsToFrontAndDisablesFlash() {
        val vm = CameraViewModel()
        vm.onCameraProviderReady(hasBack = false, hasFront = true)
        assertTrue(vm.uiState.value.useFrontCamera)
        assertNull(vm.uiState.value.errorMessage)
        vm.onCameraBound(CameraCapabilities(hasBackCamera = false, hasFrontCamera = true, hasFlashUnit = true))
        assertEquals(FlashMode.OFF, vm.uiState.value.flashMode)
        assertFalse(vm.uiState.value.canUseFlash)
        assertFalse(vm.uiState.value.canSwitchCamera)
    }

    @Test
    fun flashOnBackCamera_survivesRebind_lensSwitchResetsZoom() {
        val vm = readyVm()
        vm.cycleFlashMode()
        val chosen = vm.uiState.value.flashMode
        vm.onCameraBound(CameraCapabilities(hasBackCamera = true, hasFrontCamera = true, hasFlashUnit = true))
        assertEquals("后置有闪光灯时保留用户选择", chosen, vm.uiState.value.flashMode)
        vm.onCameraBound(CameraCapabilities(hasBackCamera = true, hasFrontCamera = true, hasFlashUnit = false))
        assertEquals(FlashMode.OFF, vm.uiState.value.flashMode)

        vm.onZoomChanged(3f, 1f, 10f)
        assertEquals(10f, vm.uiState.value.capabilities.maxZoomRatio)
        assertTrue(vm.toggleCameraLens())
        assertEquals(1.0f, vm.uiState.value.zoomRatio)
    }

    @Test
    fun permissionGranted_clearsPreviousError_deniedKeepsIt() {
        val vm = CameraViewModel()
        vm.onCameraError(UiText.of(R.string.camera_start_failed))
        vm.updateCameraPermission(granted = false, permanentlyDenied = false)
        assertEquals(UiText.Res(R.string.camera_start_failed), vm.uiState.value.errorMessage)
        assertFalse(vm.uiState.value.permissionPermanentlyDenied)
        vm.updateCameraPermission(granted = true, permanentlyDenied = true)
        assertNull(vm.uiState.value.errorMessage)
        assertFalse("已授权时永久拒绝标记必须清除", vm.uiState.value.permissionPermanentlyDenied)
    }
}
