package com.workstamp.camera.ui.gallery

import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.RecyclerView
import com.workstamp.camera.R
import com.workstamp.camera.databinding.ItemGalleryHeaderBinding
import com.workstamp.camera.databinding.ItemGalleryPhotoBinding
import com.workstamp.camera.model.PhotoInfo
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

/**
 * 按日期分组的系统相册网格适配器（支持 DiffUtil 局部刷新、点击预览、多选勾选与长按进入多选）。
 */
class PhotoAdapter(
    private val scope: CoroutineScope,
    private val onPhotoClick: (PhotoInfo) -> Unit,
    private val onPhotoLongClick: (PhotoInfo) -> Unit,
) : RecyclerView.Adapter<RecyclerView.ViewHolder>() {

    private var items: List<GalleryItem> = emptyList()
    private var selectionMode: Boolean = false
    private var selectedIds: Set<Long> = emptySet()

    fun submitState(
        newItems: List<GalleryItem>,
        isSelectionMode: Boolean,
        newSelectedIds: Set<Long>,
    ) {
        val oldItems = items
        val oldSelectionMode = selectionMode
        val oldSelectedIds = selectedIds

        val diffResult = DiffUtil.calculateDiff(
            object : DiffUtil.Callback() {
                override fun getOldListSize(): Int = oldItems.size
                override fun getNewListSize(): Int = newItems.size

                override fun areItemsTheSame(oldItemPosition: Int, newItemPosition: Int): Boolean {
                    val o = oldItems[oldItemPosition]
                    val n = newItems[newItemPosition]
                    return when {
                        o is GalleryItem.DateHeader && n is GalleryItem.DateHeader -> o.title == n.title
                        o is GalleryItem.PhotoTile && n is GalleryItem.PhotoTile -> o.photo.id == n.photo.id
                        else -> false
                    }
                }

                override fun areContentsTheSame(oldItemPosition: Int, newItemPosition: Int): Boolean {
                    val o = oldItems[oldItemPosition]
                    val n = newItems[newItemPosition]
                    return when {
                        o is GalleryItem.DateHeader && n is GalleryItem.DateHeader -> o.title == n.title
                        o is GalleryItem.PhotoTile && n is GalleryItem.PhotoTile -> {
                            val id = o.photo.id
                            o.photo == n.photo &&
                                oldSelectionMode == isSelectionMode &&
                                (id in oldSelectedIds) == (id in newSelectedIds)
                        }
                        else -> false
                    }
                }

                override fun getChangePayload(oldItemPosition: Int, newItemPosition: Int): Any? {
                    val o = oldItems[oldItemPosition]
                    val n = newItems[newItemPosition]
                    if (o is GalleryItem.PhotoTile && n is GalleryItem.PhotoTile && o.photo == n.photo) {
                        return PAYLOAD_SELECTION
                    }
                    return null
                }
            },
        )

        items = newItems
        selectionMode = isSelectionMode
        selectedIds = newSelectedIds
        diffResult.dispatchUpdatesTo(this)
    }

    fun isHeader(position: Int): Boolean =
        position in items.indices && items[position] is GalleryItem.DateHeader

    override fun getItemCount(): Int = items.size

    override fun getItemViewType(position: Int): Int = when (items[position]) {
        is GalleryItem.DateHeader -> TYPE_HEADER
        is GalleryItem.PhotoTile -> TYPE_PHOTO
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): RecyclerView.ViewHolder {
        val inflater = LayoutInflater.from(parent.context)
        return when (viewType) {
            TYPE_HEADER -> HeaderViewHolder(ItemGalleryHeaderBinding.inflate(inflater, parent, false))
            else -> PhotoViewHolder(ItemGalleryPhotoBinding.inflate(inflater, parent, false))
        }
    }

    override fun onBindViewHolder(holder: RecyclerView.ViewHolder, position: Int) {
        when (val item = items[position]) {
            is GalleryItem.DateHeader -> (holder as HeaderViewHolder).bind(item.title)
            is GalleryItem.PhotoTile -> (holder as PhotoViewHolder).bind(
                photo = item.photo,
                inSelectionMode = selectionMode,
                isSelected = item.photo.id in selectedIds,
            )
        }
    }

    override fun onBindViewHolder(
        holder: RecyclerView.ViewHolder,
        position: Int,
        payloads: MutableList<Any>,
    ) {
        if (payloads.contains(PAYLOAD_SELECTION) && holder is PhotoViewHolder) {
            val tile = items.getOrNull(position) as? GalleryItem.PhotoTile
            if (tile != null) {
                holder.bindSelection(
                    inSelectionMode = selectionMode,
                    isSelected = tile.photo.id in selectedIds,
                )
                return
            }
        }
        super.onBindViewHolder(holder, position, payloads)
    }

    override fun onViewRecycled(holder: RecyclerView.ViewHolder) {
        super.onViewRecycled(holder)
        if (holder is PhotoViewHolder) {
            holder.cancelLoad()
        }
    }

    private class HeaderViewHolder(
        private val binding: ItemGalleryHeaderBinding,
    ) : RecyclerView.ViewHolder(binding.root) {
        fun bind(title: String) {
            binding.tvDateHeader.text = title
        }
    }

    private inner class PhotoViewHolder(
        private val binding: ItemGalleryPhotoBinding,
    ) : RecyclerView.ViewHolder(binding.root) {

        private var loadJob: Job? = null
        private var boundPhotoId: Long = -1L

        fun bind(
            photo: PhotoInfo,
            inSelectionMode: Boolean,
            isSelected: Boolean,
        ) {
            cancelLoad()
            boundPhotoId = photo.id

            binding.root.setOnClickListener { onPhotoClick(photo) }
            binding.root.setOnLongClickListener {
                onPhotoLongClick(photo)
                true
            }

            bindSelection(inSelectionMode, isSelected)

            val cached = PhotoThumbnailLoader.getCached(photo.id)
            if (cached != null) {
                binding.ivThumb.setImageBitmap(cached)
                return
            }

            binding.ivThumb.setImageDrawable(null)
            val resolver = binding.root.context.contentResolver
            loadJob = scope.launch {
                val bmp = PhotoThumbnailLoader.loadThumbnail(resolver, photo.id, photo.uri)
                if (boundPhotoId == photo.id && bmp != null && !bmp.isRecycled) {
                    binding.ivThumb.setImageBitmap(bmp)
                }
            }
        }

        fun bindSelection(inSelectionMode: Boolean, isSelected: Boolean) {
            if (inSelectionMode) {
                binding.selectBadge.visibility = View.VISIBLE
                binding.selectBadge.setBackgroundResource(
                    if (isSelected) R.drawable.bg_select_checked else R.drawable.bg_select_unchecked,
                )
                binding.ivSelectCheck.visibility = if (isSelected) View.VISIBLE else View.GONE
                binding.viewSelectedScrim.visibility = if (isSelected) View.VISIBLE else View.GONE
            } else {
                binding.selectBadge.visibility = View.GONE
                binding.ivSelectCheck.visibility = View.GONE
                binding.viewSelectedScrim.visibility = View.GONE
            }
        }

        fun cancelLoad() {
            loadJob?.cancel()
            loadJob = null
        }
    }

    private companion object {
        const val TYPE_HEADER = 0
        const val TYPE_PHOTO = 1
        const val PAYLOAD_SELECTION = "selection"
    }
}
