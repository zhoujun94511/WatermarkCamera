package com.workstamp.camera.data

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.net.Uri
import androidx.exifinterface.media.ExifInterface
import androidx.test.platform.app.InstrumentationRegistry
import com.workstamp.camera.data.repository.PhotoRepository
import com.workstamp.camera.model.CoordinateSystem
import com.workstamp.camera.model.LocationInfo
import com.workstamp.camera.utils.DateTimeUtils
import com.workstamp.camera.utils.ExifHelper
import com.workstamp.camera.watermark.WatermarkBitmapProcessor
import com.workstamp.camera.watermark.WatermarkConfig
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.io.FileOutputStream
import kotlin.math.abs

/**
 * 真机 MediaStore 原子保存、EXIF 时间/方向/GPS 回读及同秒连拍防冲突集成测试。
 */
class PhotoRepositoryInstrumentedTest {

    @Test
    fun saveWatermarkedPhoto_writesValidExifAndPublishesToMediaStore(): Unit = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val repo = PhotoRepository(context)
        val processor = WatermarkBitmapProcessor()
        val tempDir = File(context.cacheDir, "repo_test").apply { mkdirs() }
        val rawFile = File(tempDir, "raw.jpg")
        val wmFile = File(tempDir, "wm.jpg")
        val createdUris = mutableListOf<Uri>()

        try {
            // 构造 1440×1080 + EXIF ROTATE_90 原始照片，归正后应为 1080×1440
            val bmp = Bitmap.createBitmap(1440, 1080, Bitmap.Config.ARGB_8888)
            Canvas(bmp).drawColor(Color.rgb(80, 95, 110))
            FileOutputStream(rawFile).use { bmp.compress(Bitmap.CompressFormat.JPEG, 90, it) }
            bmp.recycle()
            ExifInterface(rawFile.absolutePath).apply {
                setAttribute(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_ROTATE_90.toString())
                saveAttributes()
            }

            val takenAtMs = System.currentTimeMillis()
            val expectedExifTime = DateTimeUtils.formatExifDateTime(takenAtMs)
            val location = LocationInfo(
                latitude = 39.9348,
                longitude = 116.4224,
                accuracy = 12f,
                address = "示例市 · 示例小区",
                timestamp = takenAtMs,
                coordinateSystem = CoordinateSystem.WGS_84,
                isValid = true,
            )

            val processed = processor.process(
                sourceFile = rawFile,
                outputFile = wmFile,
                config = WatermarkConfig(
                    timeText = DateTimeUtils.formatTime(takenAtMs, true),
                    dateWeekdayText = DateTimeUtils.formatDateAndWeekday(takenAtMs, true, true),
                    locationText = location.address,
                ),
            )
            assertEquals(1080, processed.width)
            assertEquals(1440, processed.height)

            ExifHelper.writeExif(processed.outputFile, takenAtMs, location)

            // 连续同秒保存两张，验证不覆盖
            val saved1 = repo.saveWatermarkedPhoto(processed.outputFile, takenAtMs, processed.width, processed.height)
            createdUris += saved1.uri
            val saved2 = repo.saveWatermarkedPhoto(processed.outputFile, takenAtMs, processed.width, processed.height)
            createdUris += saved2.uri

            assertNotEquals("Same-second burst must not overwrite filename", saved1.displayName, saved2.displayName)

            // 查询本应用相册目录，必须能查到两张已发布照片
            val appPhotos = repo.queryAppPhotos()
            assertTrue("Saved photo 1 not found in Pictures/水印相机/", appPhotos.any { it.uri == saved1.uri })
            assertTrue("Saved photo 2 not found in Pictures/水印相机/", appPhotos.any { it.uri == saved2.uri })

            // 回读 MediaStore 中保存的 EXIF 信息
            context.contentResolver.openInputStream(saved1.uri).use { stream ->
                assertNotNull("Unable to open saved MediaStore Uri", stream)
                val readExif = ExifInterface(stream!!)
                assertEquals(
                    ExifInterface.ORIENTATION_NORMAL,
                    readExif.getAttributeInt(ExifInterface.TAG_ORIENTATION, -1),
                )
                assertEquals(expectedExifTime, readExif.getAttribute(ExifInterface.TAG_DATETIME_ORIGINAL))
                val latLong = readExif.latLong
                assertNotNull("Expected GPS latLong in saved EXIF", latLong)
                assertTrue(abs(latLong!![0] - 39.9348) < 0.0005)
                assertTrue(abs(latLong[1] - 116.4224) < 0.0005)
            }
        } finally {
            createdUris.forEach { repo.deletePhoto(it) }
            rawFile.delete()
            wmFile.delete()
        }
    }
}
