package com.workstamp.camera.camera

import android.view.Surface
import org.junit.Assert.assertEquals
import org.junit.Test

class CameraControllerTest {

    @Test
    fun quantizeOrientation_appliesHysteresisAroundBoundaries() {
        // 初始 0°，偏转 50° 仍在 45°+10° 滞后区内，保持 0°
        assertEquals(0, CameraController.quantizeOrientation(50, 0))
        // 偏转 60° 超过滞后区，切换到 90°
        assertEquals(90, CameraController.quantizeOrientation(60, 0))
        // 在 90° 时回退到 40° 仍在滞后区内，保持 90°
        assertEquals(90, CameraController.quantizeOrientation(40, 90))
        // 倒置 180°
        assertEquals(180, CameraController.quantizeOrientation(178, 90))
        // 左横屏 270°
        assertEquals(270, CameraController.quantizeOrientation(268, 0))
        // 非法负值保持原角度
        assertEquals(90, CameraController.quantizeOrientation(-1, 90))
    }

    @Test
    fun degreesToSurfaceRotation_mapsCorrectly() {
        assertEquals(Surface.ROTATION_0, CameraController.degreesToSurfaceRotation(0))
        assertEquals(Surface.ROTATION_270, CameraController.degreesToSurfaceRotation(90))
        assertEquals(Surface.ROTATION_180, CameraController.degreesToSurfaceRotation(180))
        assertEquals(Surface.ROTATION_90, CameraController.degreesToSurfaceRotation(270))
    }

    @Test
    fun flashModeNext_cyclesOffAutoOnOff() {
        assertEquals(FlashMode.AUTO, FlashMode.OFF.next())
        assertEquals(FlashMode.ON, FlashMode.AUTO.next())
        assertEquals(FlashMode.OFF, FlashMode.ON.next())
    }
}
