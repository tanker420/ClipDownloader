package com.clipdownloader

import android.view.LayoutInflater
import android.view.ViewGroup
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.clipdownloader.databinding.ItemLibraryAuthorBinding
import com.clipdownloader.model.LibraryGroups
import com.clipdownloader.model.PublishTime
import com.clipdownloader.util.ThumbLoader

/**
 * 作品库「按博主」视图：一位博主一行（头像 + 名字 + 作品数），下面是横向滑动的作品封面。
 * 点博主头部进入这位博主的全部作品；点某张封面直接进作品详情。
 *
 * 头像用的是这位博主第一个作品的封面——作品库里没有单独存博主头像。
 */
class LibraryAuthorAdapter(
    private val onOpenWork: (com.clipdownloader.model.LibraryWorks.Work) -> Unit,
    private val onOpenAuthor: (LibraryGroups.Author) -> Unit
) : RecyclerView.Adapter<LibraryAuthorAdapter.VH>() {

    private var authors: List<LibraryGroups.Author> = emptyList()

    init {
        setHasStableIds(true)
    }

    class VH(val binding: ItemLibraryAuthorBinding) : RecyclerView.ViewHolder(binding.root)

    fun submit(list: List<LibraryGroups.Author>) {
        if (list == authors) return
        authors = list
        notifyDataSetChanged()
    }

    override fun getItemId(position: Int): Long = authors[position].key.hashCode().toLong()

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): VH =
        VH(ItemLibraryAuthorBinding.inflate(LayoutInflater.from(parent.context), parent, false))

    override fun getItemCount(): Int = authors.size

    override fun onBindViewHolder(holder: VH, position: Int) {
        val a = authors[position]
        val b = holder.binding
        b.tvAuthorName.text = a.displayName
        val latest = PublishTime.dateText(a.latestPublishMs)
        b.tvAuthorMeta.text = buildString {
            append("${a.platform.displayName} · ${a.works.size} 个作品")
            if (a.commentCount > 0) append(" · 评论 ").append(com.clipdownloader.model.WorkComments.formatCount(a.commentCount.toLong()))
            if (latest.isNotBlank()) append(" · 最新 ").append(latest)
        }
        // 头像位：用这位博主最新作品的封面
        val cover = a.works.firstOrNull()
        if (cover != null && cover.coverPath.isNotBlank()) {
            ThumbLoader.load(b.imgAuthorAvatar, cover.coverUrl, cover.coverPath, a.platform)
        } else {
            b.imgAuthorAvatar.setImageResource(R.mipmap.ic_launcher)
        }
        b.layoutAuthorHeader.setOnClickListener { onOpenAuthor(a) }

        val inner = b.recyclerAuthorWorks
        if (inner.layoutManager == null) {
            inner.layoutManager = LinearLayoutManager(holder.itemView.context, RecyclerView.HORIZONTAL, false)
            inner.isNestedScrollingEnabled = false
            inner.adapter = AuthorWorksAdapter(onOpenWork)
            (inner.itemAnimator as? androidx.recyclerview.widget.DefaultItemAnimator)?.supportsChangeAnimations = false
        }
        (inner.adapter as AuthorWorksAdapter).submit(a.works)
    }
}
