package com.clipdownloader

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.graphics.Typeface
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.style.ForegroundColorSpan
import android.text.style.StyleSpan
import android.util.TypedValue
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.recyclerview.widget.RecyclerView
import com.clipdownloader.databinding.ItemCommentBinding
import com.clipdownloader.model.Platform
import com.clipdownloader.model.WorkComments
import com.clipdownloader.util.ThumbLoader
import com.google.android.material.R as MaterialR
import com.google.android.material.card.MaterialCardView
import com.google.android.material.color.MaterialColors
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * 作品详情页「评论」Tab 的列表适配器：
 * - 一级评论：头像、昵称、作者/置顶/作者赞过角标、时间与 IP 属地、点赞数、正文、配图/贴纸；
 * - 二级回复（楼中楼）：默认展示前 2 条，超出折叠为「展开其余 N 条回复」，点击原地展开/收起；
 * - 配图与贴纸优先读本地 `comments_media/` 文件，点击用系统查看器打开大图；长按正文复制评论。
 */
class CommentsAdapter(
    private val onOpenMedia: (File) -> Unit
) : RecyclerView.Adapter<CommentsAdapter.VH>() {

    private var items: List<WorkComments.Comment> = emptyList()
    private var workDir: File = File("")
    private var platform: Platform = Platform.DOUYIN
    private val expandedIds = HashSet<String>()

    class VH(val binding: ItemCommentBinding) : RecyclerView.ViewHolder(binding.root)

    fun submit(list: List<WorkComments.Comment>, dir: File, platform: Platform) {
        this.items = list
        this.workDir = dir
        this.platform = platform
        notifyDataSetChanged()
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): VH =
        VH(ItemCommentBinding.inflate(LayoutInflater.from(parent.context), parent, false))

    override fun getItemCount(): Int = items.size

    override fun onBindViewHolder(holder: VH, position: Int) {
        val c = items[position]
        val b = holder.binding
        val ctx = b.root.context

        b.tvUser.text = c.userName.ifBlank { "匿名用户" }
        b.tvTagAuthor.visibility = if (c.isAuthor) View.VISIBLE else View.GONE
        b.tvTagPinned.visibility = if (c.isPinned) View.VISIBLE else View.GONE
        b.tvTagLiked.visibility = if (c.authorLiked) View.VISIBLE else View.GONE

        b.tvMeta.text = metaText(c.createTimeMs, c.ipLabel)
        b.tvMeta.visibility = if (b.tvMeta.text.isBlank()) View.GONE else View.VISIBLE

        if (c.likeCount > 0) {
            b.tvLikes.visibility = View.VISIBLE
            b.tvLikes.text = "赞 ${WorkComments.formatCount(c.likeCount)}"
        } else {
            b.tvLikes.visibility = View.GONE
        }

        ThumbLoader.load(b.imgAvatar, c.avatarUrl.ifBlank { null }, null, platform)

        if (c.text.isNotBlank()) {
            b.tvText.visibility = View.VISIBLE
            b.tvText.text = c.text
            b.tvText.setOnLongClickListener {
                copyText(ctx, c.text)
                true
            }
        } else {
            b.tvText.visibility = View.GONE
        }

        bindMediaStrip(b.layoutMedia, c.media)
        bindReplies(b.layoutReplies, c)
    }

    private fun bindMediaStrip(container: LinearLayout, media: List<WorkComments.CommentMedia>) {
        container.removeAllViews()
        if (media.isEmpty()) {
            container.visibility = View.GONE
            return
        }
        container.visibility = View.VISIBLE
        val ctx = container.context
        val gap = dp(ctx, 6)
        media.take(4).forEachIndexed { idx, m ->
            val sizePx = dp(ctx, if (m.isSticker) 76 else 92)
            val card = MaterialCardView(ctx).apply {
                layoutParams = LinearLayout.LayoutParams(sizePx, sizePx).apply {
                    if (idx > 0) marginStart = gap
                }
                radius = dp(ctx, 8).toFloat()
                cardElevation = 0f
            }
            val iv = ImageView(ctx).apply {
                layoutParams = ViewGroup.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.MATCH_PARENT
                )
                scaleType = if (m.isSticker) ImageView.ScaleType.FIT_CENTER else ImageView.ScaleType.CENTER_CROP
            }
            val localFile = WorkComments.resolveMediaFile(workDir, m.localPath)
            ThumbLoader.load(iv, m.url.ifBlank { null }, localFile?.absolutePath, platform)
            if (localFile != null) {
                card.setOnClickListener { onOpenMedia(localFile) }
            }
            card.addView(iv)
            container.addView(card)
        }
    }

    private fun bindReplies(container: LinearLayout, comment: WorkComments.Comment) {
        container.removeAllViews()
        val replies = comment.replies
        if (replies.isEmpty()) {
            if (comment.replyTotal > 0) {
                container.visibility = View.VISIBLE
                val hint = TextView(container.context).apply {
                    text = "平台显示共 ${comment.replyTotal} 条回复（当前未拉取）"
                    textSize = 12f
                    setTextColor(MaterialColors.getColor(this, MaterialR.attr.colorOnSurfaceVariant))
                }
                container.addView(hint)
            } else {
                container.visibility = View.GONE
            }
            return
        }
        container.visibility = View.VISIBLE
        val ctx = container.context
        val expanded = comment.id in expandedIds
        val shown = if (expanded || replies.size <= COLLAPSED_REPLY_COUNT) replies
        else replies.take(COLLAPSED_REPLY_COUNT)

        val primaryColor = MaterialColors.getColor(container, MaterialR.attr.colorPrimary)
        val onSurface = MaterialColors.getColor(container, MaterialR.attr.colorOnSurface)
        val onVariant = MaterialColors.getColor(container, MaterialR.attr.colorOnSurfaceVariant)

        shown.forEachIndexed { idx, r ->
            val row = LinearLayout(ctx).apply {
                orientation = LinearLayout.VERTICAL
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply {
                    if (idx > 0) topMargin = dp(ctx, 8)
                }
            }

            // 回复正文行：昵称 [作者] 回复 某人：正文
            val sb = SpannableStringBuilder()
            val nameStart = sb.length
            sb.append(r.userName.ifBlank { "匿名用户" })
            sb.setSpan(StyleSpan(Typeface.BOLD), nameStart, sb.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            if (r.isAuthor) {
                val tagStart = sb.length
                sb.append(" [作者]")
                sb.setSpan(ForegroundColorSpan(primaryColor), tagStart, sb.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            }
            if (r.replyToUser.isNotBlank()) {
                val toStart = sb.length
                sb.append(" 回复 ${r.replyToUser}")
                sb.setSpan(ForegroundColorSpan(onVariant), toStart, sb.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            }
            if (r.text.isNotBlank()) {
                sb.append("：").append(r.text)
            }

            val tvBody = TextView(ctx).apply {
                text = sb
                textSize = 13f
                setTextColor(onSurface)
                setLineSpacing(dp(ctx, 2).toFloat(), 1f)
                if (r.text.isNotBlank()) {
                    setOnLongClickListener {
                        copyText(ctx, r.text)
                        true
                    }
                }
            }
            row.addView(tvBody)

            // 回复副信息（时间 · IP · 赞 N）
            val rMeta = listOfNotNull(
                metaText(r.createTimeMs, r.ipLabel).takeIf { it.isNotBlank() },
                if (r.likeCount > 0) "赞 ${WorkComments.formatCount(r.likeCount)}" else null
            ).joinToString(" · ")
            if (rMeta.isNotBlank()) {
                val tvMeta = TextView(ctx).apply {
                    text = rMeta
                    textSize = 11f
                    setTextColor(onVariant)
                    layoutParams = LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.WRAP_CONTENT
                    ).apply { topMargin = dp(ctx, 2) }
                }
                row.addView(tvMeta)
            }

            // 回复也可能带配图或贴纸
            if (r.media.isNotEmpty()) {
                val strip = LinearLayout(ctx).apply {
                    orientation = LinearLayout.HORIZONTAL
                    layoutParams = LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.WRAP_CONTENT
                    ).apply { topMargin = dp(ctx, 4) }
                }
                bindMediaStrip(strip, r.media)
                row.addView(strip)
            }

            container.addView(row)
        }

        // 折叠/展开按钮
        if (replies.size > COLLAPSED_REPLY_COUNT) {
            val toggle = TextView(ctx).apply {
                text = if (expanded) "收起回复 ▴" else "展开其余 ${replies.size - COLLAPSED_REPLY_COUNT} 条回复 ▾"
                textSize = 12f
                setTypeface(null, Typeface.BOLD)
                setTextColor(primaryColor)
                setPadding(0, dp(ctx, 8), dp(ctx, 8), dp(ctx, 2))
                setOnClickListener {
                    if (expanded) expandedIds.remove(comment.id) else expandedIds.add(comment.id)
                    val pos = items.indexOfFirst { it.id == comment.id }
                    if (pos >= 0) notifyItemChanged(pos) else notifyDataSetChanged()
                }
            }
            container.addView(toggle)
        }
        if (comment.replyTotal > replies.size && (expanded || replies.size <= COLLAPSED_REPLY_COUNT)) {
            val note = TextView(ctx).apply {
                text = "平台共 ${comment.replyTotal} 条回复，已保存 ${replies.size} 条"
                textSize = 11f
                setTextColor(onVariant)
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply { topMargin = dp(ctx, 4) }
            }
            container.addView(note)
        }
    }

    private fun metaText(timeMs: Long, ipLabel: String): String = listOfNotNull(
        if (timeMs > 0L) TIME_FMT.format(Date(timeMs)) else null,
        ipLabel.takeIf { it.isNotBlank() }
    ).joinToString(" · ")

    private fun copyText(ctx: Context, text: String) {
        val cm = ctx.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager ?: return
        cm.setPrimaryClip(ClipData.newPlainText("comment", text))
        Toast.makeText(ctx, "已复制评论", Toast.LENGTH_SHORT).show()
    }

    private fun dp(ctx: Context, v: Int): Int =
        TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v.toFloat(), ctx.resources.displayMetrics).toInt()

    companion object {
        private const val COLLAPSED_REPLY_COUNT = 2
        private val TIME_FMT = SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.getDefault())
    }
}
