package com.workstamp.camera.camera

import android.content.Context
import android.view.OrientationEventListener
import android.view.Surface
import com.workstamp.camera.utils.AppLogger

/**
 * 相机物理持机方向控制器。
 * 将传感器 0~359 度连续角度量化为 Surface.ROTATION_*，带滞后防抖避免临界角度反复跳变。
 */
class CameraController(
    context: Context,
    private val onRotationChanged: (surfaceRotation: Int, orientationDegrees: Int) -> Unit,
) {
    private var lastSurfaceRotation: Int = Surface.ROTATION_0
    private var lastDegrees: Int = 0

    private val orientationListener = object : OrientationEventListener(context.applicationContext) {
        override fun onOrientationChanged(orientation: Int) {
            if (orientation == ORIENTATION_UNKNOWN) return
            val quantized = quantizeOrientation(orientation, lastDegrees)
            if (quantized != lastDegrees) {
                lastDegrees = quantized
                lastSurfaceRotation = degreesToSurfaceRotation(quantized)
                onRotationChanged(lastSurfaceRotation, quantized)
            }
        }
    }

    fun start() {
        if (orientationListener.canDetectOrientation()) {
            orientationListener.enable()
        } else {
            AppLogger.w(TAG, "设备不支持方向检测，照片方向可能不准")
        }
    }

    fun stop() {
        orientationListener.disable()
    }

    fun currentSurfaceRotation(): Int = lastSurfaceRotation

    fun currentOrientationDegrees(): Int = lastDegrees

    companion object {
        private const val TAG = "CameraController"
        private const val HYSTERESIS_DEGREES = 10

        /**
         * 将 0~359 度连续传感器角度量化为 0 / 90 / 180 / 270，带 ±10° 防抖滞后区间。
         */
        fun quantizeOrientation(rawOrientation: Int, currentQuantized: Int): Int {
            if (rawOrientation < 0) return currentQuantized
            val normalized = ((rawOrientation % 360) + 360) % 360
            val dist = angularDistance(normalized, currentQuantized)
            if (dist < 45 + HYSTERESIS_DEGREES) {
                return currentQuantized
            }
            return (((normalized + 45) / 90) * 90) % 360
        }

        /**
         * 将物理顺时针旋转角转换为 CameraX ImageCapture.targetRotation 对应的 Surface 旋转常量。
         */
        fun degreesToSurfaceRotation(quantizedDegrees: Int): Int = when (((quantizedDegrees % 360) + 360) % 360) {
            90 -> Surface.ROTATION_270
            180 -> Surface.ROTATION_180
            270 -> Surface.ROTATION_90
            else -> Surface.ROTATION_0
        }

        private fun angularDistance(a: Int, b: Int): Int {
            val diff = kotlin.math.abs(a - b) % 360
            return if (diff > 180) 360 - diff else diff
        }
    }
}
