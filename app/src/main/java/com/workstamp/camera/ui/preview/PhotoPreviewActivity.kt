package com.workstamp.camera.ui.preview

import android.app.Activity
import android.app.RecoverableSecurityException
import android.content.Intent
import android.graphics.Bitmap
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.MediaStore
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.PagerSnapHelper
import androidx.recyclerview.widget.RecyclerView
import com.workstamp.camera.R
import com.workstamp.camera.WatermarkCameraApplication
import com.workstamp.camera.data.repository.MediaStoreChangeTracker
import com.workstamp.camera.databinding.ActivityPreviewBinding
import com.workstamp.camera.databinding.ItemPreviewPageBinding
import com.workstamp.camera.model.PhotoInfo
import com.workstamp.camera.ui.base.FontScaleActivity
import com.workstamp.camera.ui.common.AppToast
import com.workstamp.camera.ui.common.DeleteConfirmDialog
import com.workstamp.camera.ui.common.LegacyDeleteAccess
import com.workstamp.camera.ui.common.ManageMediaAccess
import com.workstamp.camera.ui.gallery.GalleryActivity
import com.workstamp.camera.ui.gallery.PhotoThumbnailLoader
import com.workstamp.camera.utils.DateTimeUtils
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * 照片大图预览页面：支持左右滑动翻页查看系统相册照片、系统分享与二次确认删除。
 */
class PhotoPreviewActivity : FontScaleActivity() {

    override val useDarkSystemBars: Boolean = true

    private lateinit var binding: ActivityPreviewBinding
    private lateinit var pagerAdapter: PreviewPagerAdapter
    private lateinit var layoutManager: LinearLayoutManager
    private val snapHelper = PagerSnapHelper()

    private val photos = mutableListOf<PhotoInfo>()
    private var currentIndex: Int = 0
    private var pendingDeleteUri: Uri? = null
    private var pendingDeleteRequiresRetry: Boolean = false
    private var hasLoadedOnce: Boolean = false
    private var skipNextResumeSync: Boolean = false
    private var syncedMediaVersion: Long = MediaStoreChangeTracker.NEVER_SYNCED
    private var syncJob: Job? = null
    private var chromeVisible: Boolean = true
    private val manageMediaAccess = ManageMediaAccess(this)
    private val legacyDeleteAccess = LegacyDeleteAccess(this)

    private val systemDeleteLauncher = registerForActivityResult(
        ActivityResultContracts.StartIntentSenderForResult(),
    ) { result ->
        val uri = pendingDeleteUri
        val requiresRetry = pendingDeleteRequiresRetry
        pendingDeleteUri = null
        pendingDeleteRequiresRetry = false
        if (result.resultCode == Activity.RESULT_OK && uri != null) {
            skipNextResumeSync = true
            if (requiresRetry) {
                // Android 10 (API 29) RecoverableSecurityException 授权后需应用再次调用 delete()
                val repo = (application as WatermarkCameraApplication).photoRepository
                lifecycleScope.launch {
                    val deleted = runCatching { repo.deletePhoto(uri) }.getOrDefault(false)
                    if (deleted) {
                        removePhotoFromPager(uri)
                    } else {
                        AppToast.show(
                            this@PhotoPreviewActivity,
                            getString(R.string.preview_delete_failed),
                            AppToast.Type.ERROR,
                            bottomExtraDp = 96,
                        )
                    }
                }
            } else {
                removePhotoFromPager(uri)
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // 系统删除授权框弹出期间页面可能重建（深色模式、字号、进程回收），授权结果回来时仍需知道删的是哪张
        savedInstanceState?.let { state ->
            pendingDeleteUri = state.getString(STATE_PENDING_DELETE_URI)?.let(Uri::parse)
            pendingDeleteRequiresRetry = state.getBoolean(STATE_PENDING_DELETE_RETRY, false)
        }
        binding = ActivityPreviewBinding.inflate(layoutInflater)
        setContentView(binding.root)
        applySystemBarInsets(topView = binding.previewTopBar, bottomView = binding.previewBottomBar)

        val initialUriStr = intent.getStringExtra(EXTRA_PHOTO_URI)
        if (initialUriStr.isNullOrBlank()) {
            finish()
            return
        }
        val initialName = intent.getStringExtra(EXTRA_PHOTO_NAME).orEmpty()
        val initialTakenMs = intent.getLongExtra(EXTRA_PHOTO_TAKEN_MS, 0L)
        val showGalleryEntry = intent.getBooleanExtra(EXTRA_SHOW_GALLERY_ENTRY, false)

        setupPager()
        setChromeVisible(savedInstanceState?.getBoolean(STATE_CHROME_VISIBLE, true) ?: true, animate = false)

        binding.btnBack.setOnClickListener { finish() }
        binding.btnOpenGallery.visibility = if (showGalleryEntry) View.VISIBLE else View.INVISIBLE
        binding.btnOpenGallery.setOnClickListener {
            startActivity(Intent(this, GalleryActivity::class.java))
            finish()
        }
        binding.btnShare.setOnClickListener { shareCurrentPhoto() }
        binding.btnDelete.setOnClickListener { onDeleteClicked() }

        loadPhotosForPager(initialUriStr, initialName, initialTakenMs)
    }

    override fun onResume() {
        super.onResume()
        if (skipNextResumeSync) {
            skipNextResumeSync = false
            return
        }
        if (hasLoadedOnce && MediaStoreChangeTracker.hasChangedSince(syncedMediaVersion)) {
            syncPhotosWithMediaStore()
        }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putBoolean(STATE_CHROME_VISIBLE, chromeVisible)
        pendingDeleteUri?.let { outState.putString(STATE_PENDING_DELETE_URI, it.toString()) }
        outState.putBoolean(STATE_PENDING_DELETE_RETRY, pendingDeleteRequiresRetry)
    }

    /**
     * 沉浸式显隐：隐藏时同时收起顶部/底部浮层栏与系统状态栏、导航栏，照片占满整屏；
     * 从屏幕边缘滑动可临时唤出系统栏，单击照片恢复全部控件。
     */
    private fun setChromeVisible(visible: Boolean, animate: Boolean = true) {
        chromeVisible = visible
        WindowCompat.getInsetsController(window, window.decorView).apply {
            systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            if (visible) show(WindowInsetsCompat.Type.systemBars()) else hide(WindowInsetsCompat.Type.systemBars())
        }
        for (bar in listOf(binding.previewTopBar, binding.previewBottomBar)) {
            bar.animate().cancel()
            if (!animate) {
                bar.alpha = if (visible) 1f else 0f
                bar.visibility = if (visible) View.VISIBLE else View.INVISIBLE
                continue
            }
            if (visible) {
                bar.visibility = View.VISIBLE
                bar.animate().alpha(1f).setDuration(CHROME_FADE_MS).start()
            } else {
                bar.animate().alpha(0f).setDuration(CHROME_FADE_MS)
                    .withEndAction { if (!chromeVisible) bar.visibility = View.INVISIBLE }
                    .start()
            }
        }
    }

    private fun toggleChrome() = setChromeVisible(!chromeVisible)

    /** 翻页后把离开的页面恢复为完整显示，避免返回时仍停留在放大状态。 */
    private fun resetZoomExcept(position: Int) {
        val rv = binding.rvPreviewPager
        for (i in 0 until rv.childCount) {
            val holder = rv.getChildViewHolder(rv.getChildAt(i))
            if (holder is PreviewPageViewHolder && holder.layoutPosition != position) {
                holder.resetZoom()
            }
        }
    }

    override fun onDestroy() {
        // 主动回收当前仍附着在 RecyclerView 上的预览大图 Bitmap，降低高分图内存驻留
        for (i in 0 until binding.rvPreviewPager.childCount) {
            val child = binding.rvPreviewPager.getChildAt(i)
            val holder = binding.rvPreviewPager.getChildViewHolder(child)
            if (holder is PreviewPageViewHolder) {
                holder.recycle()
            }
        }
        binding.rvPreviewPager.adapter = null
        super.onDestroy()
    }

    /**
     * 与 MediaStore 增量同步：列表未变化时不触发任何重绑；有变化时用后台计算的 DiffUtil 局部更新，
     * 避免 notifyDataSetChanged 导致当前大图被整体重新解码。
     */
    private fun syncPhotosWithMediaStore() {
        val repo = (application as WatermarkCameraApplication).photoRepository
        val versionAtStart = MediaStoreChangeTracker.currentVersion()
        syncJob?.cancel()
        syncJob = lifecycleScope.launch {
            val fresh = repo.queryAllSystemPhotos()
            if (isFinishing || isDestroyed) return@launch
            syncedMediaVersion = versionAtStart
            if (fresh.isEmpty()) {
                photos.clear()
                pagerAdapter.notifyDataSetChanged()
                finish()
                return@launch
            }
            val oldSnapshot = photos.toList()
            if (oldSnapshot == fresh) return@launch

            val prevUri = currentPhoto()?.uriString
            val prevIndex = currentIndex
            val diff = withContext(Dispatchers.Default) {
                DiffUtil.calculateDiff(PhotoListDiff(oldSnapshot, fresh), false)
            }
            // 计算 Diff 期间若列表已被本地删除等操作改动，Diff 结果不再适用，退化为整体刷新
            val snapshotStillCurrent = photos == oldSnapshot
            photos.clear()
            photos.addAll(fresh)
            if (snapshotStillCurrent) {
                diff.dispatchUpdatesTo(pagerAdapter)
            } else {
                pagerAdapter.notifyDataSetChanged()
            }
            val keptIdx = if (prevUri != null) photos.indexOfFirst { it.uriString == prevUri } else -1
            currentIndex = if (keptIdx >= 0) keptIdx else prevIndex.coerceIn(0, photos.lastIndex)
            if (currentIndex != prevIndex || keptIdx < 0) {
                binding.rvPreviewPager.scrollToPosition(currentIndex)
            }
            updateHeaderTitle()
        }
    }

    private class PhotoListDiff(
        private val old: List<PhotoInfo>,
        private val new: List<PhotoInfo>,
    ) : DiffUtil.Callback() {
        override fun getOldListSize(): Int = old.size
        override fun getNewListSize(): Int = new.size
        override fun areItemsTheSame(oldItemPosition: Int, newItemPosition: Int): Boolean =
            old[oldItemPosition].uriString == new[newItemPosition].uriString
        override fun areContentsTheSame(oldItemPosition: Int, newItemPosition: Int): Boolean =
            old[oldItemPosition] == new[newItemPosition]
    }

    private fun setupPager() {
        layoutManager = LinearLayoutManager(this, LinearLayoutManager.HORIZONTAL, false)
        pagerAdapter = PreviewPagerAdapter()
        binding.rvPreviewPager.layoutManager = layoutManager
        binding.rvPreviewPager.adapter = pagerAdapter
        snapHelper.attachToRecyclerView(binding.rvPreviewPager)

        binding.rvPreviewPager.addOnScrollListener(
            object : RecyclerView.OnScrollListener() {
                override fun onScrollStateChanged(recyclerView: RecyclerView, newState: Int) {
                    if (newState == RecyclerView.SCROLL_STATE_IDLE) {
                        val snapView = snapHelper.findSnapView(layoutManager) ?: return
                        val pos = layoutManager.getPosition(snapView)
                        if (pos in photos.indices && pos != currentIndex) {
                            currentIndex = pos
                            updateHeaderTitle()
                            resetZoomExcept(pos)
                        }
                    }
                }
            },
        )
    }

    private fun loadPhotosForPager(initialUriStr: String, initialName: String, initialTakenMs: Long) {
        val repo = (application as WatermarkCameraApplication).photoRepository
        val versionAtStart = MediaStoreChangeTracker.currentVersion()
        lifecycleScope.launch {
            val all = repo.queryAllSystemPhotos()
            syncedMediaVersion = versionAtStart
            photos.clear()
            if (all.isNotEmpty()) {
                photos.addAll(all)
            }
            var targetIdx = photos.indexOfFirst { it.uriString == initialUriStr }
            if (targetIdx < 0) {
                val fallback = PhotoInfo(
                    id = 0L,
                    uriString = initialUriStr,
                    displayName = initialName,
                    dateTakenMs = initialTakenMs,
                    dateAddedSec = initialTakenMs / 1000L,
                    sizeBytes = 0L,
                )
                photos.add(0, fallback)
                targetIdx = 0
            }
            currentIndex = targetIdx
            hasLoadedOnce = true
            pagerAdapter.notifyDataSetChanged()
            binding.rvPreviewPager.scrollToPosition(currentIndex)
            updateHeaderTitle()
        }
    }

    private fun currentPhoto(): PhotoInfo? = photos.getOrNull(currentIndex)

    private fun updateHeaderTitle() {
        val photo = currentPhoto() ?: return
        val ts = photo.sortTimestampMs
        binding.tvPhotoTitle.text = if (ts > 0L) {
            "${DateTimeUtils.formatDate(ts)} ${DateTimeUtils.formatTime(ts, true)}"
        } else {
            photo.displayName.ifBlank { getString(R.string.gallery_title) }
        }
    }

    private fun shareCurrentPhoto() {
        val uri = currentPhoto()?.uri ?: return
        val shareIntent = Intent(Intent.ACTION_SEND).apply {
            type = "image/*"
            putExtra(Intent.EXTRA_STREAM, uri)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        runCatching {
            startActivity(Intent.createChooser(shareIntent, getString(R.string.preview_share_chooser)))
        }.onFailure {
            AppToast.show(this, getString(R.string.preview_share_failed), AppToast.Type.WARNING, bottomExtraDp = 96)
        }
    }

    /**
     * 删除确认统一使用应用内弹窗：
     * - 本应用拍摄（及 Android 8~10）：确认后直接删除；
     * - 其他应用的照片（Android 11+）：已开启「媒体管理」时系统请求静默通过；未开启则首次引导开启；
     *   用户已拒绝引导时只走系统确认框，不再叠加应用弹窗，保证始终只确认一次。
     */
    private fun onDeleteClicked() {
        val uri = currentPhoto()?.uri ?: return
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) {
            DeleteConfirmDialog.show(this, 1) { legacyDeleteAccess.runWithAccess { performDelete(uri) } }
            return
        }
        val repo = (application as WatermarkCameraApplication).photoRepository
        lifecycleScope.launch {
            when {
                repo.allOwnedByApp(listOf(uri)) ->
                    DeleteConfirmDialog.show(this@PhotoPreviewActivity, 1) { performDelete(uri) }
                manageMediaAccess.isGranted() ->
                    DeleteConfirmDialog.show(this@PhotoPreviewActivity, 1) { requestSystemDeleteIfSupported(uri) }
                manageMediaAccess.shouldOfferGuide() ->
                    DeleteConfirmDialog.show(this@PhotoPreviewActivity, 1) {
                        manageMediaAccess.offerGuide { requestSystemDeleteIfSupported(uri) }
                    }
                else -> requestSystemDeleteIfSupported(uri)
            }
        }
    }

    private fun performDelete(uri: Uri) {
        val repo = (application as WatermarkCameraApplication).photoRepository
        lifecycleScope.launch {
            try {
                val deleted = repo.deletePhoto(uri)
                if (deleted) {
                    removePhotoFromPager(uri)
                    return@launch
                }
                requestSystemDeleteIfSupported(uri)
            } catch (e: SecurityException) {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                    requestSystemDeleteIfSupported(uri)
                } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q && e is RecoverableSecurityException) {
                    pendingDeleteUri = uri
                    pendingDeleteRequiresRetry = true
                    val req = IntentSenderRequest.Builder(e.userAction.actionIntent.intentSender).build()
                    systemDeleteLauncher.launch(req)
                } else {
                    AppToast.show(
                        this@PhotoPreviewActivity,
                        getString(R.string.preview_delete_failed),
                        AppToast.Type.ERROR,
                        bottomExtraDp = 96,
                    )
                }
            }
        }
    }

    private fun requestSystemDeleteIfSupported(uri: Uri) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            pendingDeleteUri = uri
            pendingDeleteRequiresRetry = false
            val pi = MediaStore.createDeleteRequest(contentResolver, listOf(uri))
            systemDeleteLauncher.launch(IntentSenderRequest.Builder(pi.intentSender).build())
        } else {
            AppToast.show(this, getString(R.string.preview_delete_failed), AppToast.Type.ERROR, bottomExtraDp = 96)
        }
    }

    private fun removePhotoFromPager(uri: Uri?) {
        if (uri == null) return
        val idx = photos.indexOfFirst { it.uri == uri }
        if (idx >= 0) {
            photos.removeAt(idx)
            pagerAdapter.notifyItemRemoved(idx)
        }
        if (photos.isEmpty()) {
            finish()
            return
        }
        currentIndex = currentIndex.coerceIn(0, photos.lastIndex)
        binding.rvPreviewPager.scrollToPosition(currentIndex)
        updateHeaderTitle()
    }

    private inner class PreviewPagerAdapter : RecyclerView.Adapter<PreviewPageViewHolder>() {
        override fun getItemCount(): Int = photos.size

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): PreviewPageViewHolder {
            val itemBinding = ItemPreviewPageBinding.inflate(LayoutInflater.from(parent.context), parent, false)
            return PreviewPageViewHolder(itemBinding)
        }

        override fun onBindViewHolder(holder: PreviewPageViewHolder, position: Int) {
            holder.bind(photos[position])
        }

        override fun onViewRecycled(holder: PreviewPageViewHolder) {
            super.onViewRecycled(holder)
            holder.recycle()
        }
    }

    private inner class PreviewPageViewHolder(
        private val itemBinding: ItemPreviewPageBinding,
    ) : RecyclerView.ViewHolder(itemBinding.root) {

        private var loadJob: Job? = null
        private var currentBitmap: Bitmap? = null
        private var boundUri: String = ""

        init {
            itemBinding.ivPreviewPage.onSingleTap = { toggleChrome() }
        }

        fun resetZoom() = itemBinding.ivPreviewPage.resetZoom()

        fun bind(photo: PhotoInfo) {
            recycle()
            boundUri = photo.uriString
            val metrics = resources.displayMetrics
            loadJob = lifecycleScope.launch {
                val bmp = PhotoThumbnailLoader.loadPreviewBitmap(
                    resolver = contentResolver,
                    uri = photo.uri,
                    reqWidth = metrics.widthPixels,
                    reqHeight = metrics.heightPixels,
                )
                if (boundUri != photo.uriString || isFinishing || isDestroyed) {
                    bmp?.recycle()
                    return@launch
                }
                if (bmp != null) {
                    currentBitmap = bmp
                    itemBinding.ivPreviewPage.setImageBitmap(bmp)
                    itemBinding.tvPageLoadError.visibility = View.GONE
                } else {
                    itemBinding.tvPageLoadError.visibility = View.VISIBLE
                }
            }
        }

        fun recycle() {
            loadJob?.cancel()
            loadJob = null
            itemBinding.ivPreviewPage.setImageDrawable(null)
            currentBitmap?.let { if (!it.isRecycled) it.recycle() }
            currentBitmap = null
        }
    }

    companion object {
        private const val STATE_PENDING_DELETE_URI = "state_pending_delete_uri"
        private const val STATE_PENDING_DELETE_RETRY = "state_pending_delete_retry"
        const val EXTRA_PHOTO_URI = "extra_photo_uri"
        const val EXTRA_PHOTO_NAME = "extra_photo_name"
        const val EXTRA_PHOTO_TAKEN_MS = "extra_photo_taken_ms"
        const val EXTRA_SHOW_GALLERY_ENTRY = "extra_show_gallery_entry"
        private const val STATE_CHROME_VISIBLE = "state_chrome_visible"
        private const val CHROME_FADE_MS = 180L
    }
}
