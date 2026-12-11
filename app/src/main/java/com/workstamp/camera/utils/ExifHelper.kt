package com.workstamp.camera.utils

import androidx.exifinterface.media.ExifInterface
import com.workstamp.camera.model.LocationInfo
import java.io.File
import java.util.Locale
import java.util.TimeZone
import kotlin.math.abs
import kotlin.math.floor
import kotlin.math.roundToLong

/**
 * EXIF 读写工具：
 * 1. 写入与水印完全一致的拍摄时间（DateTimeOriginal / DateTimeDigitized / DateTime）；
 * 2. 强制将 Orientation 更新为 ORIENTATION_NORMAL（因合成阶段已完成像素归正，避免相册二次旋转）；
 * 3. 仅在真实定位有效时写入标准 WGS-84 GPS 坐标。
 */
object ExifHelper {

    private const val TAG = "ExifHelper"
    private const val EXIF_GPS_MAX_ACCURACY_METERS = 1500f

    /** EXIF 2.31 时区偏移格式：±HH:MM。 */
    internal fun formatExifOffset(offsetMs: Int): String {
        val totalMinutes = abs(offsetMs) / 60_000
        val sign = if (offsetMs < 0) '-' else '+'
        return String.format(Locale.US, "%c%02d:%02d", sign, totalMinutes / 60, totalMinutes % 60)
    }

    /** 从原始拍摄 JPEG 复制到成片的相机参数标签（合成重编码会丢失原 EXIF）。 */
    val CAMERA_TAGS: List<String> = listOf(
        ExifInterface.TAG_MAKE,
        ExifInterface.TAG_MODEL,
        ExifInterface.TAG_F_NUMBER,
        ExifInterface.TAG_APERTURE_VALUE,
        ExifInterface.TAG_EXPOSURE_TIME,
        ExifInterface.TAG_EXPOSURE_BIAS_VALUE,
        ExifInterface.TAG_PHOTOGRAPHIC_SENSITIVITY,
        ExifInterface.TAG_FOCAL_LENGTH,
        ExifInterface.TAG_FOCAL_LENGTH_IN_35MM_FILM,
        ExifInterface.TAG_FLASH,
        ExifInterface.TAG_WHITE_BALANCE,
        ExifInterface.TAG_METERING_MODE,
        ExifInterface.TAG_EXPOSURE_MODE,
        ExifInterface.TAG_LENS_MAKE,
        ExifInterface.TAG_LENS_MODEL,
    )

    fun writeExif(
        jpegFile: File,
        takenAtMs: Long,
        locationInfo: LocationInfo?,
        sourceExifFile: File? = null,
    ) {
        val exif = ExifInterface(jpegFile.absolutePath)
        val exifTime = DateTimeUtils.formatExifDateTime(takenAtMs)

        val copied = if (sourceExifFile != null) copyCameraTags(sourceExifFile, exif) else 0

        exif.setAttribute(ExifInterface.TAG_DATETIME, exifTime)
        exif.setAttribute(ExifInterface.TAG_DATETIME_ORIGINAL, exifTime)
        exif.setAttribute(ExifInterface.TAG_DATETIME_DIGITIZED, exifTime)
        val offset = formatExifOffset(TimeZone.getDefault().getOffset(takenAtMs))
        exif.setAttribute(ExifInterface.TAG_OFFSET_TIME, offset)
        exif.setAttribute(ExifInterface.TAG_OFFSET_TIME_ORIGINAL, offset)
        exif.setAttribute(ExifInterface.TAG_OFFSET_TIME_DIGITIZED, offset)
        exif.setAttribute(
            ExifInterface.TAG_ORIENTATION,
            ExifInterface.ORIENTATION_NORMAL.toString(),
        )

        // 「大致位置」或 IP 兜底只是区县/城市级，不写入 EXIF，避免伪装成精确拍摄坐标
        val hasHardwareGps = locationInfo != null &&
            locationInfo.isValid &&
            locationInfo.accuracy <= EXIF_GPS_MAX_ACCURACY_METERS &&
            locationInfo.provider != com.workstamp.camera.location.IpLocationFallbackProvider.PROVIDER_NAME &&
            !(locationInfo.latitude == 0.0 && locationInfo.longitude == 0.0)
        if (hasHardwareGps) {
            val loc = locationInfo!!
            val wgs = CoordinateConverter.toWgs84(
                loc.latitude,
                loc.longitude,
                loc.coordinateSystem,
            )
            exif.setAttribute(ExifInterface.TAG_GPS_LATITUDE, decimalToExifDms(wgs.latitude))
            exif.setAttribute(ExifInterface.TAG_GPS_LATITUDE_REF, latitudeRef(wgs.latitude))
            exif.setAttribute(ExifInterface.TAG_GPS_LONGITUDE, decimalToExifDms(wgs.longitude))
            exif.setAttribute(ExifInterface.TAG_GPS_LONGITUDE_REF, longitudeRef(wgs.longitude))
        }

        exif.saveAttributes()
        AppLogger.d(TAG) { "EXIF已写入：拍摄时间=$exifTime，含GPS=$hasHardwareGps，复制相机参数${copied}项" }
    }

    private fun copyCameraTags(source: File, target: ExifInterface): Int {
        if (!source.exists()) return 0
        val sourceExif = runCatching { ExifInterface(source.absolutePath) }
            .onFailure { AppLogger.w(TAG, "读取原图EXIF失败：${source.name}", it) }
            .getOrNull() ?: return 0
        var copied = 0
        for (tag in CAMERA_TAGS) {
            val value = sourceExif.getAttribute(tag) ?: continue
            target.setAttribute(tag, value)
            copied++
        }
        return copied
    }

    /**
     * 将十进制度转换为 EXIF 标准度分秒有理数格式："deg/1,min/1,secScaled/10000"。
     */
    fun decimalToExifDms(decimalDegree: Double): String {
        val positive = abs(decimalDegree)
        val degrees = floor(positive).toInt()
        val minutesFull = (positive - degrees) * 60.0
        val minutes = floor(minutesFull).toInt()
        val secondsScaled = ((minutesFull - minutes) * 60.0 * 10000.0).roundToLong().coerceIn(0L, 599999L)
        return String.format(Locale.US, "%d/1,%d/1,%d/10000", degrees, minutes, secondsScaled)
    }

    fun latitudeRef(latitude: Double): String = if (latitude >= 0.0) "N" else "S"

    fun longitudeRef(longitude: Double): String = if (longitude >= 0.0) "E" else "W"
}
