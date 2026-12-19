package com.clipdownloader

import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import androidx.recyclerview.widget.RecyclerView
import com.clipdownloader.databinding.ItemLibraryWorkBinding
import com.clipdownloader.model.LibraryWorks
import com.clipdownloader.model.PublishTime
import com.clipdownloader.util.ThumbLoader

/**
 * 「按博主」视图里，每位博主下面横向滑动的作品封面。
 * 复用作品卡片的布局，但压成窄条（只露出封面和一行文案），点一下进作品详情。
 */
class AuthorWorksAdapter(
    private val onOpen: (LibraryWorks.Work) -> Unit
) : RecyclerView.Adapter<AuthorWorksAdapter.VH>() {

    private var works: List<LibraryWorks.Work> = emptyList()

    init {
        setHasStableIds(true)
    }

    class VH(val binding: ItemLibraryWorkBinding) : RecyclerView.ViewHolder(binding.root)

    fun submit(list: List<LibraryWorks.Work>) {
        works = list
        notifyDataSetChanged()
    }

    /** 每行最多露出这么多张封面，其余点「全部 ›」进这位博主的作品列表看 */
    private val maxShown: Int = 12

    override fun getItemId(position: Int): Long = works[position].token.hashCode().toLong()

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): VH {
        val b = ItemLibraryWorkBinding.inflate(LayoutInflater.from(parent.context), parent, false)
        // 横向窄卡：宽度固定 112dp，封面保持正方形
        val w = (112 * parent.resources.displayMetrics.density).toInt()
        b.root.layoutParams = androidx.recyclerview.widget.RecyclerView.LayoutParams(
            w, ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply {
            marginStart = (4 * parent.resources.displayMetrics.density).toInt()
            marginEnd = (4 * parent.resources.displayMetrics.density).toInt()
        }
        return VH(b)
    }

    override fun getItemCount(): Int = works.size.coerceAtMost(maxShown)

    override fun onBindViewHolder(holder: VH, position: Int) {
        val work = works[position]
        val b = holder.binding
        b.tvTitle.text = work.title.ifBlank { "作品" }
        b.tvTitle.maxLines = 1
        b.tvType.text = "${work.platform.displayName} · ${work.typeLabel}"
        // 窄卡不显示文件数（整行都是这位博主的作品，文件数在这里没有信息量）
        b.tvFiles.visibility = View.GONE
        if (work.commentCount > 0) {
            b.tvComments.visibility = View.VISIBLE
            b.tvComments.text = "评 ${com.clipdownloader.model.WorkComments.formatCount(work.commentCount.toLong())}"
        } else {
            b.tvComments.visibility = View.GONE
        }
        // 窄卡只留发布日期，作者名在这一行是多余的（整行都是这位博主）
        b.tvMeta.text = PublishTime.dateText(work.publishTimeMs).ifBlank { work.platform.displayName }
        if (work.coverPath.isBlank()) {
            b.imgCover.setTag(R.id.tag_cover_url, null)
            b.imgCover.scaleType = ImageView.ScaleType.CENTER_INSIDE
            b.imgCover.setImageResource(R.drawable.ic_music)
        } else {
            b.imgCover.scaleType = ImageView.ScaleType.CENTER_CROP
            ThumbLoader.load(b.imgCover, work.coverUrl, work.coverPath, work.platform)
        }
        b.root.setOnClickListener { onOpen(work) }
    }
}
