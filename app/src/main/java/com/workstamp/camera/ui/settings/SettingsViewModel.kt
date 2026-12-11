package com.workstamp.camera.ui.settings

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.workstamp.camera.WatermarkCameraApplication
import com.workstamp.camera.data.repository.SettingsRepository
import com.workstamp.camera.model.AppSettings
import com.workstamp.camera.model.FontScaleLevel
import com.workstamp.camera.model.ImageQualityLevel
import com.workstamp.camera.model.ThemeMode
import com.workstamp.camera.model.WatermarkPosition
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch

/**
 * 设置页 ViewModel：读写 DataStore 持久化设置。
 */
class SettingsViewModel(application: Application) : AndroidViewModel(application) {

    private val settingsRepository = (application as WatermarkCameraApplication).settingsRepository

    val settings: StateFlow<AppSettings> = settingsRepository.settings

    fun setThemeMode(mode: ThemeMode) {
        settingsRepository.cacheThemeModeSync(mode)
        SettingsRepository.applyThemeMode(mode)
        viewModelScope.launch {
            settingsRepository.setThemeMode(mode)
        }
    }

    fun setFontScale(level: FontScaleLevel) {
        // 先同步写入冷启动镜像缓存，确保调用方立即 recreate() 不出现协程时序竞态
        settingsRepository.cacheFontScaleSync(level)
        viewModelScope.launch {
            settingsRepository.setFontScale(level)
        }
    }

    fun setShowGridLines(enabled: Boolean) {
        viewModelScope.launch {
            settingsRepository.setShowGridLines(enabled)
        }
    }

    fun setWatermarkPosition(position: WatermarkPosition) {
        viewModelScope.launch {
            settingsRepository.setWatermarkPosition(position)
        }
    }

    fun setShowDate(enabled: Boolean) {
        viewModelScope.launch {
            settingsRepository.setShowDate(enabled)
        }
    }

    fun setShowWeekday(enabled: Boolean) {
        viewModelScope.launch {
            settingsRepository.setShowWeekday(enabled)
        }
    }

    fun setUse24HourFormat(enabled: Boolean) {
        viewModelScope.launch {
            settingsRepository.setUse24HourFormat(enabled)
        }
    }

    fun toggleImageQuality() {
        val next = if (settings.value.imageQuality == ImageQualityLevel.HIGH) {
            ImageQualityLevel.STANDARD
        } else {
            ImageQualityLevel.HIGH
        }
        viewModelScope.launch {
            settingsRepository.setImageQuality(next)
        }
    }
}
