package com.workstamp.camera.ui.gallery

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.workstamp.camera.WatermarkCameraApplication
import com.workstamp.camera.data.repository.MediaStoreChangeTracker
import com.workstamp.camera.model.PhotoInfo
import com.workstamp.camera.utils.DateTimeUtils
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.concurrent.atomic.AtomicLong

/**
 * 相册日期分组列表项。
 */
sealed interface GalleryItem {
    data class DateHeader(val title: String) : GalleryItem
    data class PhotoTile(val photo: PhotoInfo) : GalleryItem
}

/**
 * 请求代号闸门：每次发起请求领取新代号，结果回来时只有最新代号才允许落地。
 */
internal class LatestResultGate {
    private val seq = AtomicLong(0L)

    fun next(): Long = seq.incrementAndGet()

    fun isLatest(token: Long): Boolean = token == seq.get()
}

data class GalleryUiState(
    val isLoading: Boolean = true,
    val items: List<GalleryItem> = emptyList(),
    val photos: List<PhotoInfo> = emptyList(),
    val totalCount: Int = 0,
    val isSelectionMode: Boolean = false,
    val selectedIds: Set<Long> = emptySet(),
) {
    val selectedCount: Int get() = selectedIds.size
    val isAllSelected: Boolean get() = totalCount > 0 && selectedIds.size == totalCount
}

/**
 * 相册页面 ViewModel：读取系统 MediaStore 全部照片并按拍摄日期倒序分组，支持多选管理。
 */
class GalleryViewModel(application: Application) : AndroidViewModel(application) {

    private val photoRepository = (application as WatermarkCameraApplication).photoRepository

    private val _uiState = MutableStateFlow(GalleryUiState())
    val uiState: StateFlow<GalleryUiState> = _uiState.asStateFlow()

    private var loadJob: Job? = null
    private val loadGate = LatestResultGate()
    private var syncedMediaVersion: Long = MediaStoreChangeTracker.NEVER_SYNCED

    /** 仅在系统相册自上次加载后发生变化时才重新查询（onResume 使用）。 */
    fun loadPhotosIfChanged() {
        if (MediaStoreChangeTracker.hasChangedSince(syncedMediaVersion)) {
            loadPhotos()
        }
    }

    /**
     * 强制重新加载。新请求会取消旧请求，并以请求代号兜底丢弃迟到的旧结果，保证只采用最后一次加载。
     */
    fun loadPhotos() {
        loadJob?.cancel()
        val token = loadGate.next()
        val versionAtStart = MediaStoreChangeTracker.currentVersion()
        loadJob = viewModelScope.launch {
            _uiState.update { it.copy(isLoading = true) }
            val photos = photoRepository.queryAllSystemPhotos()
            val items = withContext(Dispatchers.Default) { groupPhotosByDate(photos) }
            if (!loadGate.isLatest(token)) return@launch
            syncedMediaVersion = versionAtStart
            val validIds = photos.mapTo(HashSet(photos.size)) { it.id }
            _uiState.update { prev ->
                val keptSelection = prev.selectedIds.filterTo(HashSet()) { it in validIds }
                prev.copy(
                    isLoading = false,
                    items = items,
                    photos = photos,
                    totalCount = photos.size,
                    selectedIds = keptSelection,
                    isSelectionMode = prev.isSelectionMode && photos.isNotEmpty(),
                )
            }
        }
    }

    fun enterSelectionMode(initialPhotoId: Long? = null) {
        _uiState.update { prev ->
            if (prev.photos.isEmpty()) return@update prev
            val nextSelection = if (initialPhotoId != null) {
                prev.selectedIds + initialPhotoId
            } else {
                prev.selectedIds
            }
            prev.copy(isSelectionMode = true, selectedIds = nextSelection)
        }
    }

    fun exitSelectionMode() {
        _uiState.update { it.copy(isSelectionMode = false, selectedIds = emptySet()) }
    }

    fun toggleSelect(photoId: Long) {
        _uiState.update { prev ->
            val next = if (photoId in prev.selectedIds) {
                prev.selectedIds - photoId
            } else {
                prev.selectedIds + photoId
            }
            prev.copy(selectedIds = next)
        }
    }

    fun toggleSelectAll() {
        _uiState.update { prev ->
            val next = if (prev.isAllSelected) {
                emptySet()
            } else {
                prev.photos.mapTo(HashSet(prev.photos.size)) { it.id }
            }
            prev.copy(selectedIds = next)
        }
    }

    fun getSelectedPhotos(): List<PhotoInfo> {
        val state = _uiState.value
        return state.photos.filter { it.id in state.selectedIds }
    }

    companion object {
        /**
         * 将照片列表按拍摄时间倒序排列并按自然日分组（纯函数，便于 JVM 单元测试）。
         */
        fun groupPhotosByDate(photos: List<PhotoInfo>): List<GalleryItem> {
            if (photos.isEmpty()) return emptyList()
            val sorted = photos.sortedWith(
                compareByDescending<PhotoInfo> { it.sortTimestampMs }
                    .thenByDescending { it.id },
            )
            val result = mutableListOf<GalleryItem>()
            var lastDateKey: String? = null
            for (photo in sorted) {
                val ts = photo.sortTimestampMs
                val dateKey = DateTimeUtils.formatDate(ts)
                if (dateKey != lastDateKey) {
                    lastDateKey = dateKey
                    val headerTitle = DateTimeUtils.formatDateAndWeekday(ts, showDate = true, showWeekday = true)
                    result += GalleryItem.DateHeader(headerTitle)
                }
                result += GalleryItem.PhotoTile(photo)
            }
            return result
        }
    }
}
