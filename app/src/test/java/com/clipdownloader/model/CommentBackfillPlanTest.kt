package com.clipdownloader.model

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 后台补齐评论的计划（[CommentBackfillPlan]）单元测试。
 */
class CommentBackfillPlanTest {

    private fun item(
        token: String,
        hasArchive: Boolean = false,
        mainPending: Boolean = false,
        // 默认：有档案就算主评翻到底过（旧版本的档案要显式写 mainDone = false）
        mainDone: Boolean = hasArchive,
        mainLimit: Int = CommentGuard.LIMIT_ALL,
        repliesPending: Boolean = false,
        failCount: Int = 0,
        publish: Long = 0L,
        platform: Platform = Platform.DOUYIN
    ) = CommentBackfillPlan.Item(
        token, platform, hasArchive, mainPending, mainDone, mainLimit, repliesPending, failCount, publish
    )

    @Test
    fun plan_mainCommentsFirst_repliesOnlyAfterMainBacklogIsEmpty() {
        // 2 个作品没评论、2 个只抓了主评、1 个已完整
        val items = listOf(
            item("a", publish = 1L),
            item("b", publish = 9L),
            item("c", hasArchive = true, repliesPending = true, publish = 5L),
            item("d", hasArchive = true, repliesPending = true, publish = 7L),
            item("e", hasArchive = true)
        )
        val mainFirst = CommentBackfillPlan.plan(items)
        assertEquals(listOf("b", "a"), mainFirst.mainTokens)
        assertTrue(mainFirst.replyTokens.isEmpty())

        // 主评都补完了（都已有档案）→ 才轮到回复，同样按发布时间新 → 旧
        val after = CommentBackfillPlan.plan(
            listOf(
                item("a", hasArchive = true, repliesPending = true, publish = 1L),
                item("b", hasArchive = true, publish = 9L),
                item("c", hasArchive = true, repliesPending = true, publish = 5L),
                item("d", hasArchive = true, repliesPending = true, publish = 7L),
                item("e", hasArchive = true)
            )
        )
        assertTrue(after.mainTokens.isEmpty())
        assertEquals(listOf("d", "c", "a"), after.replyTokens)
    }

    @Test
    fun plan_partialMainArchiveIsTreatedAsMissingMain() {
        // 主评被风控打断的作品：已经有档案，但仍算「主评待补」，优先于回复阶段
        val plan = CommentBackfillPlan.plan(
            listOf(
                item("partial", hasArchive = true, mainPending = true, repliesPending = true, publish = 3L),
                item("replies", hasArchive = true, repliesPending = true, publish = 8L),
                item("done", hasArchive = true)
            )
        )
        assertEquals(listOf("partial"), plan.mainTokens)
        assertTrue(plan.replyTokens.isEmpty())

        // 主评补完（mainPending 清掉）后：它进入回复阶段
        val later = CommentBackfillPlan.plan(
            listOf(
                item("partial", hasArchive = true, repliesPending = true, publish = 3L),
                item("replies", hasArchive = true, repliesPending = true, publish = 8L),
                item("done", hasArchive = true)
            )
        )
        assertTrue(later.mainTokens.isEmpty())
        assertEquals(listOf("replies", "partial"), later.replyTokens)
    }

    @Test
    fun plan_oldArchivesWithoutMainDoneAreToppedUpBeforeReplies() {
        // 旧版本存的档案没有「主评已翻到底」的标记：先把主评重新翻一遍，排在回复阶段之前
        val old = CommentBackfillPlan.plan(
            listOf(
                item("old", hasArchive = true, mainDone = false, repliesPending = true, publish = 5L),
                item("new", hasArchive = true, repliesPending = true, publish = 9L)
            )
        )
        assertEquals(listOf("old"), old.mainTokens)
        assertTrue(old.replyTokens.isEmpty())

        // 主评补过之后：两个都进入回复阶段，同样按发布时间新 → 旧
        val after = CommentBackfillPlan.plan(
            listOf(
                item("old", hasArchive = true, repliesPending = true, publish = 5L),
                item("new", hasArchive = true, repliesPending = true, publish = 9L)
            )
        )
        assertTrue(after.mainTokens.isEmpty())
        assertEquals(listOf("new", "old"), after.replyTokens)
    }

    @Test
    fun plan_raisingTheLimitRefetchesMainCommentsOfArchivesFetchedUnderASmallerCap() {
        val capped = listOf(item("capped", hasArchive = true, mainLimit = 100, publish = 1L))
        val unlimited = listOf(item("full", hasArchive = true, mainLimit = CommentGuard.LIMIT_ALL, publish = 1L))

        // 上限没变：不用动。上限从 100 调到 300：要再翻一遍
        assertTrue(CommentBackfillPlan.plan(capped, currentLimit = 100).isEmpty)
        assertEquals(listOf("capped"), CommentBackfillPlan.plan(capped, currentLimit = 300).mainTokens)
        // 按「不限」抓过的档案：不管上限调到多少都不用再翻（不限已经是全部）
        assertTrue(CommentBackfillPlan.plan(unlimited, currentLimit = 1000).isEmpty)
    }

    @Test
    fun plan_skipsFailedTwice_nonDouyinAndCompleteArchives() {
        val items = listOf(
            item("failed1", failCount = 2),
            item("failed2", failCount = 5, hasArchive = true, repliesPending = true),
            item("once", failCount = 1),                       // 只失败过一次：仍然补
            item("bili", platform = Platform.BILIBILI),        // B站不支持评论
            item("complete", hasArchive = true)                // 已完整：没有待补
        )
        val plan = CommentBackfillPlan.plan(items)
        assertEquals(listOf("once"), plan.mainTokens)
        assertTrue(plan.replyTokens.isEmpty())
    }

    @Test
    fun plan_emptyWhenNothingToDo() {
        assertTrue(CommentBackfillPlan.plan(emptyList()).isEmpty)
        assertTrue(
            CommentBackfillPlan.plan(listOf(item("a", hasArchive = true), item("b", hasArchive = true))).isEmpty
        )
    }
}
