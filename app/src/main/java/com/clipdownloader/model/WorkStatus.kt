package com.clipdownloader.model

/**
 * 把一条下载记录（可能包含几十个作品、上百个媒体条目）聚合回**作品维度**的状态，
 * 供下载卡片显示「N 个作品 · 成功 a · 已存在 b · 失败 c」以及展开后的逐作品明细。
 * 纯 Kotlin、无 Android 依赖，附单元测试。
 *
 * 条目 → 作品的归并键优先用 [DownloadRecord.itemWorkKeys]（新下载的记录都有）；
 * 旧记录没有这个字段时退回按 [DownloadRecord.itemMediaIds] / [DownloadRecord.itemTitles] 归并，
 * 再不行就整体当作 1 个作品（只给总数，给不出明细——旧记录按约定不深究）。
 */
object WorkStatus {

    /** 一个作品在本批下载里的状态 */
    enum class State { SUCCESS, SKIPPED, FAILED, PARTIAL }

    /** 聚合后的一个作品 */
    data class Item(
        val key: String,
        val title: String,
        val author: String,
        val state: State,
        /** 这个作品包含的条目数 */
        val itemCount: Int,
        val okCount: Int,
        val skippedCount: Int,
        val failedCount: Int,
        /** 第一个失败条目的错误原因（没有失败为空） */
        val error: String,
        /** 第一个成功 / 已存在条目的本地路径（点击打开；没有落盘为空） */
        val filePath: String,
        val coverUrl: String,
        val publishTimeMs: Long
    ) {
        val label: String
            get() = when (state) {
                State.SUCCESS -> "成功"
                State.SKIPPED -> "已存在"
                State.FAILED -> "失败"
                // 部分成功：图集里有的图下好了、有的没有
                State.PARTIAL -> "部分失败"
            }
    }

    data class Summary(
        val works: List<Item>,
        /** 媒体条目总数（与下载进度条同一个维度） */
        val totalItems: Int,
        val okItems: Int,
        val skippedItems: Int,
        val failedItems: Int,
        /** 是否拿得出逐作品明细（旧记录没有作品归属信息时为 false） */
        val hasDetail: Boolean
    ) {
        val workCount: Int get() = works.size
        /** 整个作品的条目全部失败 */
        val failedWorks: Int get() = works.count { it.state == State.FAILED }
        /** 作品里有的文件下好了、有的没有（如图集缺了一张） */
        val partialWorks: Int get() = works.count { it.state == State.PARTIAL }
        /** 有问题的作品数（失败 + 部分失败），用来决定要不要显示明细入口 */
        val problemWorks: Int get() = failedWorks + partialWorks
        val okWorks: Int get() = works.count { it.state == State.SUCCESS }
        val skippedWorks: Int get() = works.count { it.state == State.SKIPPED }
    }

    fun summarize(record: DownloadRecord): Summary {
        val n = maxOf(
            record.filePaths.size, record.itemErrors.size, record.itemSkipped.size,
            record.itemTitles.size, record.itemWorkKeys.size, record.itemMediaIds.size
        )
        if (n == 0) {
            // 没有任何逐条目信息的旧记录：整体当 1 个作品
            return Summary(
                works = listOf(
                    Item(
                        key = record.batchId.toString(), title = record.title, author = "",
                        state = if (record.success) State.SUCCESS else State.FAILED,
                        itemCount = record.itemCount.coerceAtLeast(1),
                        okCount = record.okCount ?: record.itemCount,
                        skippedCount = record.skippedCount,
                        failedCount = if (record.success) 0 else record.itemCount.coerceAtLeast(1),
                        error = record.error.orEmpty(), filePath = record.filePath,
                        coverUrl = record.coverUrl, publishTimeMs = record.publishTimeMs
                    )
                ),
                totalItems = record.itemCount, okItems = record.okCount ?: record.itemCount,
                skippedItems = record.skippedCount,
                failedItems = if (record.success) 0 else record.itemCount,
                hasDetail = false
            )
        }

        val hasKeys = record.itemWorkKeys.size >= n
        class Acc {
            var title = ""
            var author = ""
            var ok = 0
            var skipped = 0
            var failed = 0
            var error = ""
            var path = ""
            var cover = ""
            var publish = 0L
            var count = 0
        }
        val order = ArrayList<String>()
        val acc = LinkedHashMap<String, Acc>()
        for (i in 0 until n) {
            val key = when {
                hasKeys -> record.itemWorkKeys[i].ifBlank { "#$i" }
                // 旧记录兜底：按作品 ID 或文案归并，能把图集条目大致聚合回作品
                record.itemMediaIds.getOrNull(i)?.isNotBlank() == true -> "id:" + record.itemMediaIds[i]
                record.itemTitles.getOrNull(i)?.isNotBlank() == true -> "t:" + record.itemTitles[i]
                else -> "#$i"
            }
            val a = acc.getOrPut(key) {
                order.add(key); Acc()
            }
            a.count++
            if (a.title.isBlank()) a.title = record.itemTitles.getOrNull(i).orEmpty()
            if (a.author.isBlank()) a.author = record.itemAuthors.getOrNull(i).orEmpty()
            val skipped = record.itemSkipped.getOrNull(i) == true
            val err = record.itemErrors.getOrNull(i)
            val path = record.filePaths.getOrNull(i).orEmpty()
            when {
                !skipped && !err.isNullOrBlank() -> {
                    a.failed++
                    if (a.error.isBlank()) a.error = err
                }
                skipped -> a.skipped++
                else -> a.ok++
            }
            if (a.path.isBlank() && path.isNotBlank()) a.path = path
            if (a.cover.isBlank()) a.cover = record.coverUrls.getOrNull(i).orEmpty()
            if (a.publish == 0L) a.publish = record.publishTimes.getOrNull(i) ?: 0L
        }
        val works = order.map { k ->
            val a = acc.getValue(k)
            val state = when {
                a.failed > 0 && a.ok + a.skipped > 0 -> State.PARTIAL
                a.failed > 0 -> State.FAILED
                a.ok > 0 -> State.SUCCESS
                else -> State.SKIPPED
            }
            Item(
                key = k, title = a.title, author = a.author, state = state,
                itemCount = a.count, okCount = a.ok, skippedCount = a.skipped, failedCount = a.failed,
                error = a.error, filePath = a.path, coverUrl = a.cover, publishTimeMs = a.publish
            )
        }
        return Summary(
            works = works,
            totalItems = n,
            okItems = works.sumOf { it.okCount },
            skippedItems = works.sumOf { it.skippedCount },
            failedItems = works.sumOf { it.failedCount },
            hasDetail = hasKeys
        )
    }

    /** 下载卡片上的统计文案（作品维度）：「44 个作品 · 成功 41 · 失败 3」 */
    fun summaryText(s: Summary, includeItems: Boolean = true): String = buildString {
        append("${s.workCount} 个作品")
        val parts = mutableListOf<String>()
        if (s.okWorks > 0) parts.add("成功 ${s.okWorks}")
        if (s.skippedWorks > 0) parts.add("已存在 ${s.skippedWorks}")
        if (s.partialWorks > 0) parts.add("部分失败 ${s.partialWorks}")
        if (s.failedWorks > 0) parts.add("失败 ${s.failedWorks}")
        if (parts.isNotEmpty()) append(" · ").append(parts.joinToString(" · "))
        if (includeItems) append("（共 ${s.totalItems} 个文件）")
    }
}
