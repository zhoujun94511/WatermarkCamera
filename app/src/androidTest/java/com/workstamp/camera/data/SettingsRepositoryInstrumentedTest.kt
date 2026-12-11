package com.workstamp.camera.data

import androidx.test.platform.app.InstrumentationRegistry
import com.workstamp.camera.data.repository.SettingsRepository
import com.workstamp.camera.model.FontScaleLevel
import com.workstamp.camera.model.ImageQualityLevel
import com.workstamp.camera.model.WatermarkPosition
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test

/**
 * 真机 Jetpack DataStore 设置持久化集成测试。
 */
class SettingsRepositoryInstrumentedTest {

    @Test
    fun settingsRepository_persistsAllSettingsAndFontScaleSyncCache(): Unit = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val repo = SettingsRepository(context)
        val original = repo.settingsFlow.first()

        try {
            repo.setFontScale(FontScaleLevel.EXTRA_LARGE)
            repo.setWatermarkPosition(WatermarkPosition.TOP_LEFT)
            repo.setShowDate(false)
            repo.setShowWeekday(false)
            repo.setUse24HourFormat(false)
            repo.setImageQuality(ImageQualityLevel.STANDARD)

            val saved = repo.settingsFlow.first()
            assertEquals(FontScaleLevel.EXTRA_LARGE, saved.fontScale)
            assertEquals(FontScaleLevel.EXTRA_LARGE, SettingsRepository.readFontScaleForBaseContext(context))
            assertEquals(WatermarkPosition.TOP_LEFT, saved.watermarkPosition)
            assertFalse(saved.showDate)
            assertFalse(saved.showWeekday)
            assertFalse(saved.use24HourFormat)
            assertEquals(ImageQualityLevel.STANDARD, saved.imageQuality)
        } finally {
            repo.setFontScale(original.fontScale)
            repo.setWatermarkPosition(original.watermarkPosition)
            repo.setShowDate(original.showDate)
            repo.setShowWeekday(original.showWeekday)
            repo.setUse24HourFormat(original.use24HourFormat)
            repo.setImageQuality(original.imageQuality)
        }
    }
}
