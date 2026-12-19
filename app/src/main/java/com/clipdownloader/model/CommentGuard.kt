package com.clipdownloader.model

import kotlin.random.Random

/**
 * 抖音评论抓取的防风控策略与熔断状态机（纯 Kotlin、无 Android 依赖，附单元测试）。
 *
 * 原则：宁可稳、宁可少抓几页，也绝不把已登录账号或本机 IP 刷进抖音滑块风控：
 * 1. 随机抖动限速：翻页、回复、作品间均使用随机区间，避开固定节拍特征；
 *    常规节奏（[Pace.NORMAL]）用于单作品下载后立即归档与手动拉取，
 *    后台补齐（[Pace.BACKFILL]）用更慢的节奏、作品之间停得更久；
 * 2. 回复楼层软上限：爆款作品按「置顶 → 点赞高」只展开前 N 个高价值有回复楼层；
 * 3. 熔断冷却：连续 2 次风控信号（HTTP 403/429、200 空体、非 0 status_code）立刻熔断，
 *    丢弃后台排队并冷却 15 分钟；已登录态绝不反复硬撞。
 */
object CommentGuard {

    // ---- 常规节奏（毫秒）----

    /** 翻页间隔 */
    const val PAGE_DELAY_MIN_MS = 900L
    const val PAGE_DELAY_MAX_MS = 1600L

    /** 楼中楼回复请求间隔 */
    const val REPLY_DELAY_MIN_MS = 600L
    const val REPLY_DELAY_MAX_MS = 1200L

    /** 全局串行队列中，两个作品之间的间隔 */
    const val WORK_GAP_MIN_MS = 2800L
    const val WORK_GAP_MAX_MS = 4800L

    // ---- 后台补齐节奏（毫秒）：请求间隔约为常规的两倍，作品之间停 20–40 秒 ----

    const val BACKFILL_PAGE_DELAY_MIN_MS = 2000L
    const val BACKFILL_PAGE_DELAY_MAX_MS = 4000L
    const val BACKFILL_REPLY_DELAY_MIN_MS = 1200L
    const val BACKFILL_REPLY_DELAY_MAX_MS = 2400L
    const val BACKFILL_WORK_GAP_MIN_MS = 20_000L
    const val BACKFILL_WORK_GAP_MAX_MS = 40_000L

    /**
     * 后台补齐遇到网络异常（断网 / 超时 / DNS 失败）后暂停多久再试——不算风控，也不记作品失败。
     * 先等 30 秒；连续失败逐次翻倍（30 秒 → 1 分钟 → 2 分钟 → … 最长 10 分钟），成功一次就回到 30 秒。
     * 一次瞬时的 DNS 抖动不该让补齐停 10 分钟
     */
    const val BACKFILL_NETWORK_SUSPEND_MIN_MS = 30_000L
    const val BACKFILL_NETWORK_SUSPEND_MAX_MS = 10L * 60L * 1000L

    fun backfillNetworkSuspendMs(consecutiveFailures: Int): Long {
        var ms = BACKFILL_NETWORK_SUSPEND_MIN_MS
        var doubles = (consecutiveFailures - 1).coerceAtLeast(0)
        while (ms < BACKFILL_NETWORK_SUSPEND_MAX_MS && doubles-- > 0) {
            ms = minOf(ms * 2L, BACKFILL_NETWORK_SUSPEND_MAX_MS)
        }
        return ms
    }

    /** 连续多少次风控信号触发熔断 */
    const val CONSECUTIVE_RISK_TO_TRIP = 2

    /** 熔断后自动抓取暂停时长（15 分钟） */
    const val COOLDOWN_MS = 15L * 60L * 1000L

    /** 请求节奏 */
    enum class Pace {
        /** 单作品下载后立即归档、手动拉取 */
        NORMAL,
        /** 后台补齐全部作品：更慢，作品之间停得更久 */
        BACKFILL
    }

    /** 区间随机抖动延迟，保证 min <= 结果 <= max */
    fun jitterMs(minMs: Long, maxMs: Long, random: Random = Random.Default): Long {
        if (maxMs <= minMs) return minMs.coerceAtLeast(0L)
        return minMs + random.nextLong(maxMs - minMs + 1)
    }

    /**
     * 开始抓下一个作品前还要等多久。
     *
     * @param sinceLastRequestMs 距上一次向评论接口发请求过了多久；null = 不知道（这个进程里没请求过，设置里也没记录）。
     *   负数说明系统时间被往回拨过，按最坏情况处理
     * @param previousTaskInProcess 这个进程里刚抓完上一个作品（不管重启前的情况，一律隔满）
     */
    fun waitBeforeNextWork(gapMs: Long, sinceLastRequestMs: Long?, previousTaskInProcess: Boolean): Long = when {
        previousTaskInProcess -> gapMs
        sinceLastRequestMs == null -> 0L
        sinceLastRequestMs < 0L -> gapMs
        else -> (gapMs - sinceLastRequestMs).coerceAtLeast(0L)
    }

    /** 评论翻页之间的间隔 */
    fun pageDelayMs(pace: Pace, random: Random = Random.Default): Long = when (pace) {
        Pace.NORMAL -> jitterMs(PAGE_DELAY_MIN_MS, PAGE_DELAY_MAX_MS, random)
        Pace.BACKFILL -> jitterMs(BACKFILL_PAGE_DELAY_MIN_MS, BACKFILL_PAGE_DELAY_MAX_MS, random)
    }

    /** 楼中楼回复请求之间的间隔 */
    fun replyDelayMs(pace: Pace, random: Random = Random.Default): Long = when (pace) {
        Pace.NORMAL -> jitterMs(REPLY_DELAY_MIN_MS, REPLY_DELAY_MAX_MS, random)
        Pace.BACKFILL -> jitterMs(BACKFILL_REPLY_DELAY_MIN_MS, BACKFILL_REPLY_DELAY_MAX_MS, random)
    }

    /** 队列里两个作品之间的间隔 */
    fun workGapMs(pace: Pace, random: Random = Random.Default): Long = when (pace) {
        Pace.NORMAL -> jitterMs(WORK_GAP_MIN_MS, WORK_GAP_MAX_MS, random)
        Pace.BACKFILL -> jitterMs(BACKFILL_WORK_GAP_MIN_MS, BACKFILL_WORK_GAP_MAX_MS, random)
    }

    /** 「不限制」的取值：主评、展开楼数、每楼回复数都不设上限，抖音给多少存多少 */
    const val LIMIT_ALL: Int = 0

    /**
     * 安全上限（不是给用户调的，只是防止接口异常时无限翻页）：
     * 实测抖音主评列表一个作品最多给到 700 多条（见到最多 746 条；页面显示的总评论数有一部分接口取不到），
     * 一个楼的回复按 20 条一页，100 页足够翻到底。
     */
    const val MAX_MAIN_PAGES = 300
    const val MAX_REPLY_PAGES = 100

    /**
     * 后台补齐一次会话的额度：一个作品分几轮补完，不让一个评论多的作品长时间占着队列。
     * 会话额度用完时已抓的数据照常落盘，剩下的下一轮接着补。
     */
    const val BACKFILL_MAIN_PAGES_PER_SESSION = 60
    const val BACKFILL_REPLY_REQUESTS_PER_SESSION = 120

    /**
     * 根据主评上限给出每个作品最多展开多少个「有回复的楼层」，防止爆款单作品发出上百次 reply 请求；
     * [maxComments] 为 [LIMIT_ALL] 时每个有回复的楼层都展开。
     */
    fun maxReplyThreads(maxComments: Int): Int = when {
        maxComments == LIMIT_ALL -> Int.MAX_VALUE
        maxComments >= 1000 -> 60
        maxComments >= 300 -> 40
        maxComments >= 100 -> 25
        else -> 15
    }

    /**
     * 单条有回复的楼层最多拉取多少条二级回复；[maxComments] 为 [LIMIT_ALL] 时翻到底为止
     */
    fun maxRepliesPerThread(maxComments: Int): Int = when {
        maxComments == LIMIT_ALL -> Int.MAX_VALUE
        maxComments >= 1000 -> 50
        maxComments >= 300 -> 30
        else -> 20
    }

    /** 候选楼层摘要（纯数据，便于挑出最值得展开二级回复的楼层） */
    data class ReplyCandidate(
        val id: String,
        val isPinned: Boolean,
        val likeCount: Long,
        val replyTotal: Int,
        val orderIndex: Int
    )

    /**
     * 从有回复的一级评论里按「置顶 → 点赞高 → 原序」挑出最多 [maxThreads] 个楼层。
     * 常规作品（有回复楼层 ≤ maxThreads）会 100% 全部保留；爆款作品只展高价值楼层控请求量。
     */
    fun selectReplyThreads(candidates: List<ReplyCandidate>, maxThreads: Int): List<String> {
        if (maxThreads <= 0 || candidates.isEmpty()) return emptyList()
        return candidates
            .filter { it.id.isNotBlank() && it.replyTotal > 0 }
            .sortedWith(
                compareByDescending<ReplyCandidate> { it.isPinned }
                    .thenByDescending { it.likeCount }
                    .thenBy { it.orderIndex }
            )
            .take(maxThreads)
            .map { it.id }
    }

    /** 判定单次接口响应是否属于抖音风控 / 限流信号 */
    fun isRiskResponse(httpCode: Int, hasValidJson: Boolean, statusCode: Int): Boolean {
        if (httpCode == 403 || httpCode == 429) return true
        // 抖音风控最典型表现：HTTP 200 但返回空体（非 JSON），或 status_code != 0
        if (httpCode == 200 && (!hasValidJson || statusCode != 0)) return true
        return false
    }

    /**
     * 线程安全的风控熔断器：
     * - 连续收到 [tripThreshold] 次风控信号即进入 [cooldownMs] 冷却期；
     * - 任意一次成功响应立即清零连续计数与冷却态；
     * - 自动任务严格遵守冷却期，用户显式点击「拉取/更新评论」可放行一次探测。
     */
    class CircuitBreaker(
        private val tripThreshold: Int = CONSECUTIVE_RISK_TO_TRIP,
        private val cooldownMs: Long = COOLDOWN_MS,
        private val clock: () -> Long = { System.currentTimeMillis() }
    ) {
        private var consecutiveRisk = 0
        private var cooldownUntilMs = 0L
        private var lastReason = ""

        @Synchronized
        fun recordSuccess() {
            consecutiveRisk = 0
            cooldownUntilMs = 0L
            lastReason = ""
        }

        /** 记录一次风控命中；返回 true 表示刚刚触发（或已处于）熔断冷却 */
        @Synchronized
        fun recordRisk(reason: String, tripImmediately: Boolean = false): Boolean {
            val now = clock()
            // 上一次冷却期已自然结束时，开启新一轮计数窗口（手动探测仍可通过 allowManualProbe 保留单次即熔断）
            if (cooldownUntilMs > 0L && now >= cooldownUntilMs) {
                cooldownUntilMs = 0L
                consecutiveRisk = 0
            }
            lastReason = reason
            consecutiveRisk++
            if (tripImmediately || consecutiveRisk >= tripThreshold) {
                cooldownUntilMs = now + cooldownMs
                return true
            }
            return false
        }

        @Synchronized
        fun remainingCooldownMs(): Long = (cooldownUntilMs - clock()).coerceAtLeast(0L)

        @Synchronized
        fun isInCooldown(): Boolean = remainingCooldownMs() > 0L

        @Synchronized
        fun cooldownSummary(): String {
            val rem = remainingCooldownMs()
            if (rem <= 0L) return ""
            val mins = ((rem + 59_999L) / 60_000L).coerceAtLeast(1L)
            val tail = if (lastReason.isNotBlank()) "（$lastReason）" else ""
            return "触发抖音风控保护，已暂停自动抓评约 ${mins} 分钟$tail"
        }

        /** 手动点按钮强行探测前重置连续计数（不直接清掉旧原因，若仍失败会立即重新熔断） */
        @Synchronized
        fun allowManualProbe() {
            consecutiveRisk = (tripThreshold - 1).coerceAtLeast(0)
        }
    }
}
