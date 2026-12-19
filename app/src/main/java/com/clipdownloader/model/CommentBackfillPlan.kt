package com.clipdownloader.model

/**
 * 后台补齐评论的计划（纯 Kotlin、无 Android 依赖，附单元测试）：
 * 决定「哪些作品现在该补主评、哪些该补回复」。
 *
 * 分两个阶段：先把所有作品的**主评**补齐（翻到接口说没有更多为止，或到用户设的上限），主评全部补完之后，
 * 再给还有楼层没展开的作品补楼中楼**回复**（每个有回复的楼层都翻到底为止）。
 * 同一时刻只推进一个阶段，请求量可预期。
 *
 * 旧版本存的档案没有「主评已翻到底」「楼层回复已翻到底」的标记，所以升级后会被当作还需要补：
 * 先把主评重新翻一遍（合并进旧档案，已有的评论不丢），再把所有楼的回复补齐。
 * 用户把上限调大了，按小上限抓过的档案同样会再翻一遍补到新范围。
 *
 * 可中断可续传：计划每次按磁盘现状重算（作品有没有档案、哪些还没翻到底），所以关掉 App、
 * 重启手机都不需要保存「任务列表」，下次重算就能接着补。
 */
object CommentBackfillPlan {

    /** 同一个作品连续失败这么多次就不再自动补（手动拉取成功后会清零，重新参与） */
    const val MAX_ATTEMPTS = 2

    data class Item(
        val token: String,
        val platform: Platform,
        /** 作品目录里是否已有 comments.json */
        val hasArchive: Boolean,
        /** 有档案但主评没抓完（被风控 / 网络异常打断） */
        val mainPending: Boolean = false,
        /** 有档案、且主评列表已经翻到底过（接口说没有更多，或到了当时的上限）。旧版本的档案没有这个标记 */
        val mainDone: Boolean = false,
        /** 上次抓主评时用的上限（[CommentGuard.LIMIT_ALL] = 不限） */
        val mainLimit: Int = CommentGuard.LIMIT_ALL,
        /** 有档案，但还有楼层的回复没翻到底 */
        val repliesPending: Boolean = false,
        val failCount: Int,
        val publishTimeMs: Long = 0L
    )

    data class Plan(
        /** 要补主评的作品（按发布时间新 → 旧） */
        val mainTokens: List<String>,
        /** 要补回复的作品（按发布时间新 → 旧）；只有主评没有待补时才会有内容 */
        val replyTokens: List<String>
    ) {
        val isEmpty: Boolean get() = mainTokens.isEmpty() && replyTokens.isEmpty()
    }

    /** 「不限」在比较时当作无穷大 */
    private fun capOf(limit: Int): Int = if (limit == CommentGuard.LIMIT_ALL) Int.MAX_VALUE else limit

    /**
     * @param currentLimit 现在设置的单作品主评上限（[CommentGuard.LIMIT_ALL] = 不限）
     */
    fun plan(items: List<Item>, currentLimit: Int = CommentGuard.LIMIT_ALL): Plan {
        val newestFirst = compareByDescending<Item> { it.publishTimeMs }.thenBy { it.token }
        val candidates = items.filter {
            it.platform == Platform.DOUYIN && it.token.isNotBlank() && it.failCount < MAX_ATTEMPTS
        }
        // 没有档案、主评被打断、旧档案从没翻到底、或者当时是按更小的上限抓的：都要补主评
        val main = candidates.filter {
            !it.hasArchive || it.mainPending || !it.mainDone || capOf(it.mainLimit) < capOf(currentLimit)
        }.sortedWith(newestFirst).map { it.token }
        if (main.isNotEmpty()) return Plan(main, emptyList())
        val replies = candidates
            .filter { it.hasArchive && it.repliesPending }
            .sortedWith(newestFirst)
            .map { it.token }
        return Plan(emptyList(), replies)
    }
}
