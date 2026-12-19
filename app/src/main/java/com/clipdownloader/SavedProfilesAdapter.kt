package com.clipdownloader

import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.PopupMenu
import androidx.recyclerview.widget.RecyclerView
import com.clipdownloader.databinding.ItemSavedProfileBinding
import com.clipdownloader.model.SavedProfile
import com.clipdownloader.util.ThumbLoader
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * 「主页下载」页的已保存博主列表：
 * 点「拉新」直接增量拉取最新作品并按最高画质自动下载；
 * 点右侧「⋮」或长按可手动解析（选画质）、全量重新扫描、移出列表。
 */
class SavedProfilesAdapter(
    private val onRefresh: (SavedProfile) -> Unit,
    private val onFullRescan: (SavedProfile) -> Unit,
    private val onManualParse: (SavedProfile) -> Unit,
    private val onRemove: (SavedProfile) -> Unit
) : RecyclerView.Adapter<SavedProfilesAdapter.VH>() {

    private val items = mutableListOf<SavedProfile>()
    private var activeKey: String? = null
    private var busy: Boolean = false

    class VH(val binding: ItemSavedProfileBinding) : RecyclerView.ViewHolder(binding.root)

    fun submitList(newItems: List<SavedProfile>) {
        items.clear()
        items.addAll(newItems)
        notifyDataSetChanged()
    }

    fun setRefreshState(activeKey: String?, busy: Boolean) {
        if (this.activeKey == activeKey && this.busy == busy) return
        this.activeKey = activeKey
        this.busy = busy
        notifyDataSetChanged()
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): VH {
        val binding = ItemSavedProfileBinding.inflate(
            LayoutInflater.from(parent.context), parent, false
        )
        return VH(binding)
    }

    override fun getItemCount(): Int = items.size

    override fun onBindViewHolder(holder: VH, position: Int) {
        val profile = items[position]
        val b = holder.binding

        b.tvPlatform.text = profile.platform.displayName
        b.tvAuthor.text = profile.author.ifBlank {
            profile.profileId.ifBlank { profile.profileUrl }
        }
        b.tvSubtitle.text = subtitleOf(profile)
        ThumbLoader.load(b.imgAvatar, profile.avatarUrl.ifBlank { null }, null, profile.platform)

        val isCurrent = activeKey == profile.key
        b.btnRefresh.text = if (isCurrent) "拉新中…" else "拉新"
        b.btnRefresh.isEnabled = !busy
        b.btnRefresh.setOnClickListener { onRefresh(profile) }

        val showMenu: (View) -> Unit = { anchor ->
            val popup = PopupMenu(anchor.context, anchor)
            popup.menu.add(0, MENU_MANUAL, 0, "手动解析（可选画质）")
            popup.menu.add(0, MENU_FULL_RESCAN, 1, "全量重新扫描")
            popup.menu.add(0, MENU_REMOVE, 2, "移出列表")
            popup.setOnMenuItemClickListener { item ->
                when (item.itemId) {
                    MENU_MANUAL -> { onManualParse(profile); true }
                    MENU_FULL_RESCAN -> { onFullRescan(profile); true }
                    MENU_REMOVE -> { onRemove(profile); true }
                    else -> false
                }
            }
            popup.show()
        }
        b.btnMore.isEnabled = !isCurrent
        b.btnMore.setOnClickListener(showMenu)
        b.root.setOnClickListener { if (!busy) onRefresh(profile) }
        b.root.setOnLongClickListener {
            if (!isCurrent) showMenu(b.btnMore)
            true
        }
    }

    private fun subtitleOf(profile: SavedProfile): String {
        val parts = mutableListOf<String>()
        if (profile.lastCheckedAt > 0L) {
            parts.add(TIME_FMT.format(Date(profile.lastCheckedAt)))
        }
        if (profile.lastStatus.isNotBlank()) {
            parts.add(profile.lastStatus)
        } else if (profile.lastTotalWorks > 0) {
            parts.add("共 ${profile.lastTotalWorks} 个作品")
        }
        if (parts.isEmpty()) return profile.profileId.ifBlank { profile.profileUrl }
        return parts.joinToString(" · ")
    }

    companion object {
        private const val MENU_MANUAL = 1
        private const val MENU_FULL_RESCAN = 2
        private const val MENU_REMOVE = 3
        private val TIME_FMT = SimpleDateFormat("MM-dd HH:mm", Locale.getDefault())
    }
}
