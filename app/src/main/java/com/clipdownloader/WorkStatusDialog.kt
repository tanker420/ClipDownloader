package com.clipdownloader

import android.content.Context
import android.graphics.Typeface
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.style.ForegroundColorSpan
import android.text.style.StyleSpan
import android.view.Gravity
import android.view.View
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.appcompat.app.AlertDialog
import com.clipdownloader.model.Platform
import com.clipdownloader.model.PublishTime
import com.clipdownloader.model.WorkStatus
import com.clipdownloader.util.ThumbLoader
import com.google.android.material.color.MaterialColors

/**
 * 「这批下载里每个作品的状态」明细弹窗：一行一个作品，标出 成功 / 已存在 / 失败 / 部分失败 与失败原因。
 * 解决「解析出 44 个作品，下载卡片却显示 296 个文件，不知道哪个作品坏了」的问题。
 * 失败的作品排在最前面，方便直接看到出问题的。
 */
object WorkStatusDialog {

    fun show(context: Context, summary: WorkStatus.Summary, batchTitle: String, onOpenFile: (String) -> Unit) {
        val ctx = context
        val primary = MaterialColors.getColor(ctx, com.google.android.material.R.attr.colorPrimary, 0)
        val onSurface = MaterialColors.getColor(ctx, com.google.android.material.R.attr.colorOnSurface, 0)
        val onVariant = MaterialColors.getColor(ctx, com.google.android.material.R.attr.colorOnSurfaceVariant, 0)
        val errorColor = ctx.getColor(R.color.error)

        val root = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(ctx, 20), dp(ctx, 8), dp(ctx, 20), dp(ctx, 4))
        }

        root.addView(TextView(ctx).apply {
            text = WorkStatus.summaryText(summary)
            textSize = 13f
            setTextColor(onVariant)
            setPadding(0, 0, 0, dp(ctx, 8))
        })

        if (!summary.hasDetail) {
            root.addView(TextView(ctx).apply {
                text = "这条记录是旧版本下载的，当时没有记下每个文件属于哪个作品，只能显示总数。新下载的记录可以逐个作品查看。"
                textSize = 12f
                setTextColor(onVariant)
                setPadding(0, 0, 0, dp(ctx, 8))
            })
        }

        // 失败 / 部分失败排前面，其余按原顺序
        val ordered = summary.works.sortedBy { w ->
            when (w.state) {
                WorkStatus.State.FAILED -> 0
                WorkStatus.State.PARTIAL -> 1
                else -> 2
            }
        }
        ordered.forEach { w ->
            val row = LinearLayout(ctx).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(0, dp(ctx, 8), 0, dp(ctx, 8))
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply {
                    setMargins(0, 0, 0, dp(ctx, 2))
                }
            }

            val head = SpannableStringBuilder()
            val stateText = w.label
            head.append(stateText)
            val stateColor = when (w.state) {
                WorkStatus.State.SUCCESS -> primary
                WorkStatus.State.SKIPPED -> onVariant
                else -> errorColor
            }
            head.setSpan(ForegroundColorSpan(stateColor), 0, stateText.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            head.setSpan(StyleSpan(Typeface.BOLD), 0, stateText.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            head.append("  ")
            val nameStart = head.length
            head.append(w.title.ifBlank { "（无文案）" })
            head.setSpan(StyleSpan(Typeface.BOLD), nameStart, head.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)

            row.addView(TextView(ctx).apply {
                text = head
                textSize = 14f
                setTextColor(onSurface)
                maxLines = 2
                ellipsize = android.text.TextUtils.TruncateAt.END
            })

            val meta = mutableListOf<String>()
            if (w.itemCount > 1) meta.add("${w.itemCount} 个文件")
            if (w.skippedCount > 0) meta.add("已存在 ${w.skippedCount}")
            if (w.failedCount > 0) meta.add("失败 ${w.failedCount}")
            if (w.author.isNotBlank()) meta.add(w.author)
            PublishTime.dateText(w.publishTimeMs).takeIf { it.isNotBlank() }?.let { meta.add(it) }
            if (meta.isNotEmpty()) {
                row.addView(TextView(ctx).apply {
                    text = meta.joinToString(" · ")
                    textSize = 12f
                    setTextColor(onVariant)
                })
            }
            if (w.error.isNotBlank()) {
                row.addView(TextView(ctx).apply {
                    text = w.error
                    textSize = 12f
                    setTextColor(errorColor)
                    maxLines = 3
                    ellipsize = android.text.TextUtils.TruncateAt.END
                })
            }
            // 有落盘文件的作品：点一下直接打开第一个文件
            if (w.filePath.isNotBlank()) {
                row.addView(TextView(ctx).apply {
                    text = "打开"
                    textSize = 12f
                    setTextColor(primary)
                    gravity = Gravity.END
                    setOnClickListener { onOpenFile(w.filePath) }
                    setPadding(0, dp(ctx, 4), 0, 0)
                })
            }
            root.addView(row)
        }

        val scroll = ScrollView(ctx).apply {
            addView(root)
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT
            )
        }
        AlertDialog.Builder(ctx)
            .setTitle(batchTitle.ifBlank { "每个作品的状态" })
            .setView(scroll)
            .setPositiveButton("关闭", null)
            .show()
    }

    private fun dp(ctx: Context, v: Int): Int =
        (v * ctx.resources.displayMetrics.density).toInt()
}
