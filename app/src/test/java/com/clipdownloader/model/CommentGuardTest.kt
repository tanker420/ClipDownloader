package com.clipdownloader.model

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.random.Random

/**
 * 评论防风控策略与熔断状态机（[CommentGuard]）单元测试。
 */
class CommentGuardTest {

    @Test
    fun jitterMs_alwaysWithinBounds() {
        val rng = Random(42)
        repeat(50) {
            val v = CommentGuard.jitterMs(900L, 1600L, rng)
            assertTrue("got $v", v in 900L..1600L)
        }
        assertEquals(500L, CommentGuard.jitterMs(500L, 500L, rng))
        assertEquals(500L, CommentGuard.jitterMs(500L, 300L, rng))
    }

    @Test
    fun paceDelays_stayWithinTheirBounds_andBackfillIsSlower() {
        val rng = Random(7)
        repeat(60) {
            val page = CommentGuard.pageDelayMs(CommentGuard.Pace.NORMAL, rng)
            val reply = CommentGuard.replyDelayMs(CommentGuard.Pace.NORMAL, rng)
            val gap = CommentGuard.workGapMs(CommentGuard.Pace.NORMAL, rng)
            assertTrue(page in CommentGuard.PAGE_DELAY_MIN_MS..CommentGuard.PAGE_DELAY_MAX_MS)
            assertTrue(reply in CommentGuard.REPLY_DELAY_MIN_MS..CommentGuard.REPLY_DELAY_MAX_MS)
            assertTrue(gap in CommentGuard.WORK_GAP_MIN_MS..CommentGuard.WORK_GAP_MAX_MS)

            val bPage = CommentGuard.pageDelayMs(CommentGuard.Pace.BACKFILL, rng)
            val bReply = CommentGuard.replyDelayMs(CommentGuard.Pace.BACKFILL, rng)
            val bGap = CommentGuard.workGapMs(CommentGuard.Pace.BACKFILL, rng)
            assertTrue(bPage in CommentGuard.BACKFILL_PAGE_DELAY_MIN_MS..CommentGuard.BACKFILL_PAGE_DELAY_MAX_MS)
            assertTrue(bReply in CommentGuard.BACKFILL_REPLY_DELAY_MIN_MS..CommentGuard.BACKFILL_REPLY_DELAY_MAX_MS)
            assertTrue(bGap in CommentGuard.BACKFILL_WORK_GAP_MIN_MS..CommentGuard.BACKFILL_WORK_GAP_MAX_MS)
        }
        // 后台补齐的每一个间隔下限都不低于常规节奏的上限（慢节奏确实更慢）
        assertTrue(CommentGuard.BACKFILL_PAGE_DELAY_MIN_MS >= CommentGuard.PAGE_DELAY_MAX_MS)
        assertTrue(CommentGuard.BACKFILL_REPLY_DELAY_MIN_MS >= CommentGuard.REPLY_DELAY_MAX_MS)
        // 作品之间至少停 20 秒
        assertEquals(20_000L, CommentGuard.BACKFILL_WORK_GAP_MIN_MS)
    }

    @Test
    fun selectReplyThreads_prioritizesPinnedThenLikesAndCapsCount() {
        val candidates = listOf(
            CommentGuard.ReplyCandidate("c1", isPinned = false, likeCount = 10, replyTotal = 3, orderIndex = 0),
            CommentGuard.ReplyCandidate("c2", isPinned = false, likeCount = 500, replyTotal = 5, orderIndex = 1),
            CommentGuard.ReplyCandidate("c3", isPinned = true, likeCount = 1, replyTotal = 2, orderIndex = 2),
            CommentGuard.ReplyCandidate("c4", isPinned = false, likeCount = 100, replyTotal = 0, orderIndex = 3),
            CommentGuard.ReplyCandidate("c5", isPinned = false, likeCount = 100, replyTotal = 4, orderIndex = 4)
        )
        assertEquals(listOf("c3", "c2", "c5"), CommentGuard.selectReplyThreads(candidates, maxThreads = 3))
        assertEquals(emptyList<String>(), CommentGuard.selectReplyThreads(candidates, maxThreads = 0))
    }

    @Test
    fun waitBeforeNextWork_keepsGapAcrossProcessRestarts() {
        val gap = 30_000L
        // 这个进程里刚抓完上一个作品：一律隔满
        assertEquals(gap, CommentGuard.waitBeforeNextWork(gap, 60_000L, previousTaskInProcess = true))
        // 重启后：距上次请求 10 秒 → 再等 20 秒；已经过了 45 秒 → 不用等
        assertEquals(20_000L, CommentGuard.waitBeforeNextWork(gap, 10_000L, previousTaskInProcess = false))
        assertEquals(0L, CommentGuard.waitBeforeNextWork(gap, 45_000L, previousTaskInProcess = false))
        // 不知道上次什么时候请求的 → 不等；系统时间被往回拨 → 按最坏情况隔满
        assertEquals(0L, CommentGuard.waitBeforeNextWork(gap, null, previousTaskInProcess = false))
        assertEquals(gap, CommentGuard.waitBeforeNextWork(gap, -3_600_000L, previousTaskInProcess = false))
    }

    @Test
    fun backfillNetworkSuspend_growsOnConsecutiveFailures_andCapsAtTenMinutes() {
        // 一次瞬时网络抖动只等 30 秒；连续失败逐次翻倍；最长 10 分钟
        assertEquals(30_000L, CommentGuard.backfillNetworkSuspendMs(1))
        assertEquals(60_000L, CommentGuard.backfillNetworkSuspendMs(2))
        assertEquals(120_000L, CommentGuard.backfillNetworkSuspendMs(3))
        assertEquals(480_000L, CommentGuard.backfillNetworkSuspendMs(5))
        assertEquals(600_000L, CommentGuard.backfillNetworkSuspendMs(6))
        assertEquals(600_000L, CommentGuard.backfillNetworkSuspendMs(50))
        assertEquals(30_000L, CommentGuard.backfillNetworkSuspendMs(0))
    }

    @Test
    fun limits_unlimitedWhenSetToAll() {
        assertEquals(Int.MAX_VALUE, CommentGuard.maxReplyThreads(CommentGuard.LIMIT_ALL))
        assertEquals(Int.MAX_VALUE, CommentGuard.maxRepliesPerThread(CommentGuard.LIMIT_ALL))
        // 选了具体条数时仍有配套的楼层 / 回复上限
        assertEquals(25, CommentGuard.maxReplyThreads(100))
        assertEquals(20, CommentGuard.maxRepliesPerThread(100))
        // 不限时不裁掉任何楼层
        val many = (1..300).map { CommentGuard.ReplyCandidate("c$it", false, it.toLong(), 1, it) }
        assertEquals(300, CommentGuard.selectReplyThreads(many, CommentGuard.maxReplyThreads(CommentGuard.LIMIT_ALL)).size)
    }

    @Test
    fun isRiskResponse_identifiesHttpAndEmptyBodySignals() {
        assertTrue(CommentGuard.isRiskResponse(403, hasValidJson = false, statusCode = -1))
        assertTrue(CommentGuard.isRiskResponse(429, hasValidJson = false, statusCode = -1))
        assertTrue(CommentGuard.isRiskResponse(200, hasValidJson = false, statusCode = -1))
        assertTrue(CommentGuard.isRiskResponse(200, hasValidJson = true, statusCode = 2154))
        assertFalse(CommentGuard.isRiskResponse(200, hasValidJson = true, statusCode = 0))
        // 纯断网/超时（httpCode=-1）不算风控熔断，避免无网误熔断 15 分钟
        assertFalse(CommentGuard.isRiskResponse(-1, hasValidJson = false, statusCode = -1))
    }

    @Test
    fun circuitBreaker_tripsAfterConsecutiveRisksAndExpiresAfterCooldown() {
        var now = 1_000_000L
        val cb = CommentGuard.CircuitBreaker(tripThreshold = 2, cooldownMs = 60_000L) { now }

        assertFalse(cb.isInCooldown())
        // 第 1 次风控：未达阈值
        assertFalse(cb.recordRisk("HTTP 200 空体"))
        assertFalse(cb.isInCooldown())
        // 第 2 次连续风控：熔断
        assertTrue(cb.recordRisk("HTTP 403"))
        assertTrue(cb.isInCooldown())
        assertEquals(60_000L, cb.remainingCooldownMs())
        assertTrue(cb.cooldownSummary().contains("1 分钟"))

        // 冷却未过仍处于冷却中
        now += 30_000L
        assertTrue(cb.isInCooldown())

        // 冷却期过自动解除
        now += 30_001L
        assertFalse(cb.isInCooldown())
        assertEquals("", cb.cooldownSummary())

        // 成功响应重置计数
        assertFalse(cb.recordRisk("空体"))
        cb.recordSuccess()
        assertFalse(cb.recordRisk("空体"))
        assertFalse(cb.isInCooldown())
    }
}
