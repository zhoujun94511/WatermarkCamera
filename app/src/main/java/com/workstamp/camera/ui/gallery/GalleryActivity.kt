package com.workstamp.camera.ui.gallery

import android.app.Activity
import android.app.RecoverableSecurityException
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.MediaStore
import android.view.View
import androidx.activity.OnBackPressedCallback
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import androidx.recyclerview.widget.GridLayoutManager
import com.workstamp.camera.R
import com.workstamp.camera.WatermarkCameraApplication
import com.workstamp.camera.databinding.ActivityGalleryBinding
import com.workstamp.camera.ui.base.FontScaleActivity
import com.workstamp.camera.ui.common.AppToast
import com.workstamp.camera.ui.common.DeleteConfirmDialog
import com.workstamp.camera.ui.common.LegacyDeleteAccess
import com.workstamp.camera.ui.common.ManageMediaAccess
import com.workstamp.camera.ui.preview.PhotoPreviewActivity
import com.workstamp.camera.utils.PermissionUtils
import kotlinx.coroutines.launch
import java.util.ArrayDeque

/**
 * 系统相册页面：
 * - 读取系统 MediaStore 全部照片并按日期分组；
 * - 支持多选（顶部「选择」按钮或长按任意照片）进行批量分享与批量删除；
 * - 点击任意照片进入支持左右滑动翻页的大图预览。
 */
class GalleryActivity : FontScaleActivity() {

    private lateinit var binding: ActivityGalleryBinding
    private val viewModel: GalleryViewModel by viewModels()
    private lateinit var adapter: PhotoAdapter
    private var requestedMediaPermissionOnce = false
    private val pendingApi29DeleteQueue = ArrayDeque<Uri>()
    private var activeApi29RecoverUri: Uri? = null
    private var api29DeletedCount: Int = 0
    private var lastMediaPermissionKey: String? = null
    private val manageMediaAccess = ManageMediaAccess(this)
    private val legacyDeleteAccess = LegacyDeleteAccess(this)

    private val mediaPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions(),
    ) {
        updatePartialAccessBanner()
        viewModel.loadPhotos()
    }

    private val batchDeleteLauncher = registerForActivityResult(
        ActivityResultContracts.StartIntentSenderForResult(),
    ) { result ->
        if (result.resultCode == Activity.RESULT_OK) {
            viewModel.exitSelectionMode()
            viewModel.loadPhotos()
        }
    }

    private val api29RecoverableDeleteLauncher = registerForActivityResult(
        ActivityResultContracts.StartIntentSenderForResult(),
    ) { result ->
        val uri = activeApi29RecoverUri
        activeApi29RecoverUri = null
        lifecycleScope.launch {
            if (result.resultCode == Activity.RESULT_OK && uri != null) {
                val repo = (application as WatermarkCameraApplication).photoRepository
                if (runCatching { repo.deletePhoto(uri) }.getOrDefault(false)) {
                    api29DeletedCount++
                }
            }
            processApi29DeleteQueue()
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // Android 10 逐张授权删除期间页面可能重建，恢复队列与当前授权中的照片，避免用户已同意却没删
        savedInstanceState?.let { state ->
            activeApi29RecoverUri = state.getString(STATE_ACTIVE_RECOVER_URI)?.let(Uri::parse)
            state.getStringArrayList(STATE_DELETE_QUEUE)?.forEach { pendingApi29DeleteQueue.addLast(Uri.parse(it)) }
            api29DeletedCount = state.getInt(STATE_DELETED_COUNT, 0)
        }
        binding = ActivityGalleryBinding.inflate(layoutInflater)
        setContentView(binding.root)
        applySystemBarInsets(topView = binding.galleryTopBar, bottomView = binding.selectionBottomBar)
        // 非多选模式 selectionBottomBar 为 GONE，需为列表本身叠加底部手势条安全区内边距
        applyBottomSystemBarInset(binding.rvPhotos)

        binding.btnBack.setOnClickListener {
            if (viewModel.uiState.value.isSelectionMode) {
                viewModel.exitSelectionMode()
            } else {
                finish()
            }
        }

        binding.btnSelectMode.setOnClickListener {
            if (viewModel.uiState.value.isSelectionMode) {
                viewModel.exitSelectionMode()
            } else {
                viewModel.enterSelectionMode()
            }
        }

        binding.btnSelectAll.setOnClickListener {
            viewModel.toggleSelectAll()
        }

        binding.btnBatchShare.setOnClickListener { shareSelectedPhotos() }
        binding.btnBatchDelete.setOnClickListener { deleteSelectedPhotos() }
        binding.btnManageMediaAccess.setOnClickListener {
            mediaPermissionLauncher.launch(PermissionUtils.requiredMediaReadPermissions())
        }

        onBackPressedDispatcher.addCallback(
            this,
            object : OnBackPressedCallback(true) {
                override fun handleOnBackPressed() {
                    if (viewModel.uiState.value.isSelectionMode) {
                        viewModel.exitSelectionMode()
                    } else {
                        isEnabled = false
                        onBackPressedDispatcher.onBackPressed()
                    }
                }
            },
        )

        adapter = PhotoAdapter(
            scope = lifecycleScope,
            onPhotoClick = { photo ->
                if (viewModel.uiState.value.isSelectionMode) {
                    viewModel.toggleSelect(photo.id)
                } else {
                    val intent = Intent(this, PhotoPreviewActivity::class.java).apply {
                        putExtra(PhotoPreviewActivity.EXTRA_PHOTO_URI, photo.uri.toString())
                        putExtra(PhotoPreviewActivity.EXTRA_PHOTO_NAME, photo.displayName)
                        putExtra(PhotoPreviewActivity.EXTRA_PHOTO_TAKEN_MS, photo.sortTimestampMs)
                    }
                    startActivity(intent)
                }
            },
            onPhotoLongClick = { photo ->
                if (!viewModel.uiState.value.isSelectionMode) {
                    viewModel.enterSelectionMode(initialPhotoId = photo.id)
                } else {
                    viewModel.toggleSelect(photo.id)
                }
            },
        )

        val gridLayoutManager = GridLayoutManager(this, GRID_COLUMNS).apply {
            spanSizeLookup = object : GridLayoutManager.SpanSizeLookup() {
                override fun getSpanSize(position: Int): Int =
                    if (adapter.isHeader(position)) GRID_COLUMNS else 1
            }
        }
        binding.rvPhotos.layoutManager = gridLayoutManager
        binding.rvPhotos.adapter = adapter

        observeState()
    }

    override fun onResume() {
        super.onResume()
        if (!PermissionUtils.hasMediaReadPermission(this) && !requestedMediaPermissionOnce) {
            requestedMediaPermissionOnce = true
            mediaPermissionLauncher.launch(PermissionUtils.requiredMediaReadPermissions())
        }
        updatePartialAccessBanner()
        // 媒体权限范围变化（如从系统设置授予/改为部分访问）不会触发 MediaStore 通知，需强制刷新
        val permissionKey = "${PermissionUtils.hasMediaReadPermission(this)}|${PermissionUtils.isPartialMediaAccess(this)}"
        if (permissionKey != lastMediaPermissionKey) {
            lastMediaPermissionKey = permissionKey
            viewModel.loadPhotos()
        } else {
            viewModel.loadPhotosIfChanged()
        }
    }

    private fun updatePartialAccessBanner() {
        binding.partialAccessBanner.visibility =
            if (PermissionUtils.isPartialMediaAccess(this)) View.VISIBLE else View.GONE
    }

    private fun observeState() {
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                viewModel.uiState.collect { state ->
                    adapter.submitState(
                        newItems = state.items,
                        isSelectionMode = state.isSelectionMode,
                        newSelectedIds = state.selectedIds,
                    )

                    if (state.isSelectionMode) {
                        binding.tvGalleryTitle.text = resources.getQuantityString(R.plurals.gallery_selected_count, state.selectedCount, state.selectedCount)
                        binding.btnSelectAll.visibility = View.VISIBLE
                        binding.btnSelectAll.text = if (state.isAllSelected) {
                            getString(R.string.gallery_deselect_all)
                        } else {
                            getString(R.string.gallery_select_all)
                        }
                        binding.btnSelectMode.text = getString(R.string.common_cancel)
                        binding.selectionBottomBar.visibility = View.VISIBLE
                    } else {
                        binding.tvGalleryTitle.text = if (state.totalCount > 0) {
                            resources.getQuantityString(R.plurals.gallery_title_count, state.totalCount, state.totalCount)
                        } else {
                            getString(R.string.gallery_title)
                        }
                        binding.btnSelectAll.visibility = View.GONE
                        binding.btnSelectMode.visibility = if (state.totalCount > 0) View.VISIBLE else View.GONE
                        binding.btnSelectMode.text = getString(R.string.gallery_select)
                        binding.selectionBottomBar.visibility = View.GONE
                    }

                    binding.emptyStateContainer.visibility =
                        if (!state.isLoading && state.items.isEmpty()) View.VISIBLE else View.GONE
                }
            }
        }
    }

    private fun shareSelectedPhotos() {
        val selected = viewModel.getSelectedPhotos()
        if (selected.isEmpty()) {
            AppToast.show(this, getString(R.string.gallery_select_none_hint), AppToast.Type.WARNING, bottomExtraDp = 96)
            return
        }
        val uris = ArrayList<Uri>(selected.map { it.uri })
        val intent = if (uris.size == 1) {
            Intent(Intent.ACTION_SEND).apply {
                type = "image/*"
                putExtra(Intent.EXTRA_STREAM, uris[0])
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
        } else {
            Intent(Intent.ACTION_SEND_MULTIPLE).apply {
                type = "image/*"
                putParcelableArrayListExtra(Intent.EXTRA_STREAM, uris)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
        }
        runCatching {
            startActivity(Intent.createChooser(intent, getString(R.string.preview_share_chooser)))
        }.onFailure {
            AppToast.show(this, getString(R.string.preview_share_failed), AppToast.Type.WARNING, bottomExtraDp = 96)
        }
    }

    private fun deleteSelectedPhotos() {
        val selected = viewModel.getSelectedPhotos()
        if (selected.isEmpty()) {
            AppToast.show(this, getString(R.string.gallery_select_none_hint), AppToast.Type.WARNING, bottomExtraDp = 96)
            return
        }
        val uris = selected.map { it.uri }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            // 规则同大图预览：应用内确认为主，已开启「媒体管理」时系统请求静默通过，拒绝引导后只走系统确认
            val repo = (application as WatermarkCameraApplication).photoRepository
            lifecycleScope.launch {
                when {
                    repo.allOwnedByApp(uris) ->
                        DeleteConfirmDialog.show(this@GalleryActivity, uris.size) { deleteOwnedPhotos(uris) }
                    manageMediaAccess.isGranted() ->
                        DeleteConfirmDialog.show(this@GalleryActivity, uris.size) { launchSystemDeleteRequest(uris) }
                    manageMediaAccess.shouldOfferGuide() ->
                        DeleteConfirmDialog.show(this@GalleryActivity, uris.size) {
                            manageMediaAccess.offerGuide { launchSystemDeleteRequest(uris) }
                        }
                    else -> launchSystemDeleteRequest(uris)
                }
            }
            return
        }

        DeleteConfirmDialog.show(this, uris.size) {
            legacyDeleteAccess.runWithAccess {
                pendingApi29DeleteQueue.clear()
                pendingApi29DeleteQueue.addAll(uris)
                api29DeletedCount = 0
                lifecycleScope.launch {
                    processApi29DeleteQueue()
                }
            }
        }
    }

    private fun launchSystemDeleteRequest(uris: List<Uri>) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return
        val pi = MediaStore.createDeleteRequest(contentResolver, uris)
        batchDeleteLauncher.launch(IntentSenderRequest.Builder(pi.intentSender).build())
    }

    private fun deleteOwnedPhotos(uris: List<Uri>) {
        val repo = (application as WatermarkCameraApplication).photoRepository
        lifecycleScope.launch {
            val denied = mutableListOf<Uri>()
            var deletedCount = 0
            for (uri in uris) {
                try {
                    if (repo.deletePhoto(uri)) deletedCount++
                } catch (_: SecurityException) {
                    denied += uri
                }
            }
            if (denied.isNotEmpty()) {
                // 归属在确认期间发生变化（极少见），剩余条目交给系统授权
                launchSystemDeleteRequest(denied)
                return@launch
            }
            viewModel.exitSelectionMode()
            viewModel.loadPhotos()
            if (deletedCount <= 0) {
                AppToast.show(this@GalleryActivity, getString(R.string.preview_delete_failed), AppToast.Type.ERROR)
            }
        }
    }

    private suspend fun processApi29DeleteQueue() {
        val repo = (application as WatermarkCameraApplication).photoRepository
        while (pendingApi29DeleteQueue.isNotEmpty()) {
            val uri = pendingApi29DeleteQueue.removeFirst()
            try {
                if (repo.deletePhoto(uri)) {
                    api29DeletedCount++
                }
            } catch (se: SecurityException) {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q && se is RecoverableSecurityException) {
                    activeApi29RecoverUri = uri
                    val req = IntentSenderRequest.Builder(se.userAction.actionIntent.intentSender).build()
                    api29RecoverableDeleteLauncher.launch(req)
                    return
                }
            }
        }
        viewModel.exitSelectionMode()
        viewModel.loadPhotos()
        if (api29DeletedCount <= 0) {
            AppToast.show(this@GalleryActivity, getString(R.string.preview_delete_failed), AppToast.Type.ERROR)
        }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        activeApi29RecoverUri?.let { outState.putString(STATE_ACTIVE_RECOVER_URI, it.toString()) }
        outState.putStringArrayList(STATE_DELETE_QUEUE, ArrayList(pendingApi29DeleteQueue.map(Uri::toString)))
        outState.putInt(STATE_DELETED_COUNT, api29DeletedCount)
    }

    private companion object {
        const val GRID_COLUMNS = 3
        const val STATE_ACTIVE_RECOVER_URI = "state_active_recover_uri"
        const val STATE_DELETE_QUEUE = "state_delete_queue"
        const val STATE_DELETED_COUNT = "state_deleted_count"
    }
}
