package com.clipdownloader.util

import android.content.Context
import android.graphics.Color
import android.util.TypedValue
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import com.clipdownloader.R
import com.google.android.material.card.MaterialCardView
import com.google.android.material.divider.MaterialDivider

/**
 * 运行时列表样式器：把现有的「标题 + MaterialCardView + 行 + Divider」结构
 * 重塑成 FlClash / prism_ui 的分组列表外观。
 *
 * 只改视觉属性（圆角、背景、内边距、间距、前缀图标），不动任何 ID 与控件类型，
 * 因此不会破坏 viewBinding 与既有点击逻辑。
 *
 * 两种列表样式：
 * - [LIST_DIVIDED]   分隔线：整组一张大圆角卡片，行间用分隔线
 * - [LIST_SEGMENTED] 分段卡片：组容器透明，每行独立圆角卡片并留间距
 */
object FlListStyler {

    const val LIST_DIVIDED = 0
    const val LIST_SEGMENTED = 1

    private const val TAG_BADGE = "fl_badge"

    /** 标题文字 → 前缀图标。命中的行才会加底板图标，避免给未知行硬塞图标 */
    private val ICON_BY_TITLE: Map<String, Int> = mapOf(
        "打开时自动读剪贴板" to R.drawable.ic_fl_paste,
        "主题" to R.drawable.ic_fl_sun,
        "保存位置" to R.drawable.ic_fl_folder,
        "仅 WiFi 下载" to R.drawable.ic_fl_wifi,
        "下载完成通知" to R.drawable.ic_fl_bell,
        "重复视频重新下载" to R.drawable.ic_fl_refresh,
        "重下时覆盖旧文件" to R.drawable.ic_fl_refresh,
        "应用私有空间存储" to R.drawable.ic_fl_shield,
        "应用锁" to R.drawable.ic_fl_lock,
        "修改 PIN 码" to R.drawable.ic_fl_key,
        "生物识别解锁" to R.drawable.ic_fl_fingerprint,
        "防截屏与后台遮罩" to R.drawable.ic_fl_eye,
        "通知栏隐藏作品标题" to R.drawable.ic_fl_bell,
        "保存到平台独立文件夹" to R.drawable.ic_fl_folder,
        "图集背景音乐" to R.drawable.ic_fl_music,
        "抖音作品评论与回复" to R.drawable.ic_fl_comment,
        "微博解析端" to R.drawable.ic_fl_globe,
        "主题色" to R.drawable.ic_fl_palette,
        "色彩风格" to R.drawable.ic_fl_contrast,
        "纯黑模式" to R.drawable.ic_fl_contrast,
        "导航栏样式" to R.drawable.ic_fl_navbar,
        "标签页动画" to R.drawable.ic_fl_motion,
        "列表样式" to R.drawable.ic_fl_list,
        "填充前缀图标" to R.drawable.ic_fl_grid,
        "文字缩放" to R.drawable.ic_fl_textsize,
        "下载" to R.drawable.ic_fl_download,
        "速度" to R.drawable.ic_fl_speed,
        "电池" to R.drawable.ic_fl_battery,
        "关于" to R.drawable.ic_fl_info,
        "日志" to R.drawable.ic_fl_log
    )

    /**
     * 给一棵视图树套上 FlClash 列表外观。可重复调用（已处理过的节点带 tag，不会重复加工）。
     *
     * @param segmented 是否分段卡片样式
     * @param filledIcons 是否给行加 30dp 底板前缀图标
     */
    fun apply(root: View?, segmented: Boolean, filledIcons: Boolean) {
        if (root == null) return
        walk(root, segmented, filledIcons)
    }

    private fun walk(view: View, segmented: Boolean, filledIcons: Boolean) {
        if (view is MaterialCardView) {
            styleGroup(view, segmented)
        }
        if (view is ViewGroup) {
            for (i in 0 until view.childCount) {
                walk(view.getChildAt(i), segmented, filledIcons)
            }
        }
    }

    /** 分组容器：圆角 26dp、去阴影、去描边；分段样式下背景透明，由各行自己带底 */
    private fun styleGroup(card: MaterialCardView, segmented: Boolean) {
        if (card.getTag(R.id.fl_tag_group) == true) return
        card.setTag(R.id.fl_tag_group, true)

        val radius = dp(card.context, 26f)
        card.radius = radius.toFloat()
        card.cardElevation = 0f
        card.strokeWidth = 0
        card.setCardBackgroundColor(
            if (segmented) Color.TRANSPARENT
            else themeColor(card.context, com.google.android.material.R.attr.colorSurface, Color.WHITE)
        )

        // 组内容器：去掉原有内边距，改由行自己控制
        val inner = card.getChildAt(0)
        if (inner is LinearLayout) {
            inner.setPadding(0, 0, 0, 0)
            for (i in 0 until inner.childCount) {
                styleRow(inner.getChildAt(i), segmented)
            }
        }
    }

    /** 行：统一最小高度与内边距；分段样式下加独立圆角底与上下间距 */
    private fun styleRow(child: View, segmented: Boolean) {
        if (child is MaterialDivider) {
            // 分段样式不需要分隔线
            child.visibility = if (segmented) View.GONE else View.VISIBLE
            if (!segmented) {
                child.dividerColor = themeColor(
                    child.context,
                    com.google.android.material.R.attr.colorOutlineVariant,
                    0x1A000000
                )
                child.dividerInsetStart = dp(child.context, 16f)
                child.dividerInsetEnd = 0
            }
            return
        }
        if (child !is LinearLayout) return
        if (child.getTag(R.id.fl_tag_row) == true) return
        child.setTag(R.id.fl_tag_row, true)

        val ctx = child.context
        val h = dp(ctx, 16f)
        val v = dp(ctx, 14f)
        child.setPadding(h, v, h, v)
        child.minimumHeight = dp(ctx, 44f)

        if (segmented) {
            child.setBackgroundResource(R.drawable.bg_fl_row)
            val lp = child.layoutParams
            if (lp is ViewGroup.MarginLayoutParams) {
                lp.topMargin = dp(ctx, 3f)
                lp.bottomMargin = dp(ctx, 3f)
                child.layoutParams = lp
            }
        }
    }

    /**
     * 给行加 30dp 圆角底板的前缀图标。
     * 需在 [apply] 之后调用；按行标题文字匹配图标。
     */
    fun applyPrefixIcons(root: View?, filled: Boolean) {
        if (root == null) return
        walkRows(root) { row ->
            val existing = row.findViewWithTag<View>(TAG_BADGE)
            if (!filled) {
                existing?.let { (it.parent as? ViewGroup)?.removeView(it) }
                return@walkRows
            }
            if (existing != null) return@walkRows
            val title = findTitle(row) ?: return@walkRows
            val icon = ICON_BY_TITLE[title] ?: return@walkRows
            addBadge(row, icon)
        }
    }

    private fun walkRows(view: View, block: (LinearLayout) -> Unit) {
        if (view is MaterialCardView) {
            val inner = view.getChildAt(0)
            if (inner is LinearLayout) {
                for (i in 0 until inner.childCount) {
                    val c = inner.getChildAt(i)
                    if (c is LinearLayout) block(c)
                }
            }
        }
        if (view is ViewGroup) {
            for (i in 0 until view.childCount) walkRows(view.getChildAt(i), block)
        }
    }

    /** 行内第一段竖排文字里的第一个 TextView 视为标题 */
    private fun findTitle(row: LinearLayout): String? {
        for (i in 0 until row.childCount) {
            val c = row.getChildAt(i)
            if (c is TextView) return c.text?.toString()?.trim()
            if (c is LinearLayout) {
                for (j in 0 until c.childCount) {
                    val t = c.getChildAt(j)
                    if (t is TextView) return t.text?.toString()?.trim()
                }
            }
        }
        return null
    }

    private fun addBadge(row: LinearLayout, iconRes: Int) {
        val ctx = row.context
        val size = dp(ctx, 30f)
        val iv = ImageView(ctx)
        iv.tag = TAG_BADGE
        iv.setImageResource(iconRes)
        iv.setBackgroundResource(R.drawable.bg_fl_badge)
        val pad = dp(ctx, 5f)
        iv.setPadding(pad, pad, pad, pad)
        iv.scaleType = ImageView.ScaleType.FIT_CENTER
        iv.setColorFilter(themeColor(ctx, com.google.android.material.R.attr.colorPrimary, Color.GRAY))
        val lp = LinearLayout.LayoutParams(size, size)
        lp.marginEnd = dp(ctx, 12f)
        row.addView(iv, 0, lp)
    }

    private fun themeColor(ctx: Context, attr: Int, fallback: Int): Int {
        val tv = TypedValue()
        return if (ctx.theme.resolveAttribute(attr, tv, true)) {
            if (tv.resourceId != 0) ctx.getColor(tv.resourceId) else tv.data
        } else fallback
    }

    private fun dp(ctx: Context, value: Float): Int =
        TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, value, ctx.resources.displayMetrics)
            .toInt() + 0
}
