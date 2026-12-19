package com.clipdownloader.download

import android.app.Activity
import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import com.clipdownloader.App
import com.clipdownloader.model.CommentGuard
import com.clipdownloader.model.WorkComments
import com.clipdownloader.util.LogFile
import com.clipdownloader.util.PreferencesManager
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import java.io.File
import java.lang.ref.WeakReference
import java.util.concurrent.CopyOnWriteArrayList

/**
 * 全局串行评论抓取队列（进程内单例）：
 * - 全应用同一时刻最多只抓 1 个抖音作品的评论，避免「后台自动归档 + 详情页手点」并发撞风控；
 * - 按 `workToken` 自动去重：详情页打开正在后台抓的作品时直接复用到同一进度，不发第二份请求；
 * - 用户在详情页触发的交互任务插队到队首；后台任务排在其后，作品之间留随机冷却；
 * - 共享 [CommentGuard.CircuitBreaker]：触发风控熔断后立刻清空剩余后台排队并冷却 15 分钟；
 * - 后台补齐任务（[Task.isBackfill]）用更慢的节奏，App 在前台、或补齐评论的前台服务（[CommentBackfillService]）在跑时进行，
 *   遇到网络异常时暂停一段时间再试（不记为作品失败）；
 * - 每次进度更新与任务结束通过主线程监听器回推给 `WorkDetailActivity` 与 `MainActivity`。
 */
class CommentArchiveQueue private constructor(context: Context) {

    data class Task(
        val awemeId: String,
        val workToken: String,
        val workDir: File,
        val workTitle: String = "",
        val workAuthor: String = "",
        /** true = 后台自动触发（严格遵守冷却期、熔断时清空）；false = 用户在详情页显式点按 */
        val isAuto: Boolean = true,
        /** 抓哪些：一次抓全 / 只抓主评 / 只补回复 */
        val phase: DouyinCommentFetcher.Phase = DouyinCommentFetcher.Phase.FULL,
        /** true = 后台补齐任务：慢节奏、App 在前台或前台服务在跑时才进行、网络异常时暂停而不是记失败 */
        val isBackfill: Boolean = false,
        /** 后台补齐任务的批次号：暂停 / 关闭开关时批次号加一，之前排队的补齐任务全部作废 */
        val backfillGen: Int = 0,
        val activityRef: WeakReference<Activity>? = null
    )

    /** 单个作品的当前队列状态（供作品详情页实时渲染） */
    data class WorkState(
        val active: Boolean = false,
        val queuedPosition: Int = 0, // >0 表示排在队里第几位
        val progress: String = "",
        val lastError: String = ""
    )

    data class CompletionEvent(
        val workToken: String,
        val archive: WorkComments.Archive?,
        val downloadedImages: Int,
        val error: String,
        val isAuto: Boolean,
        val riskTripped: Boolean,
        val isBackfill: Boolean = false,
        val networkError: Boolean = false,
        /** 这次任务把它负责的阶段抓完了（主评补完 / 回复补完 / 一次抓全） */
        val completed: Boolean = false
    )

    private val appContext = context.applicationContext
    private val prefs = PreferencesManager(appContext)
    private val workerScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val mainHandler = Handler(Looper.getMainLooper())
    private val fetcher = DouyinCommentFetcher()

    /** 全应用共享的抖音评论风控熔断器 */
    val circuitBreaker = CommentGuard.CircuitBreaker()

    /** 队列把任务跑空时回调（在工作线程）：后台补齐的驱动器据此重算待补清单 */
    @Volatile var onIdle: (() -> Unit)? = null

    private val lock = Any()
    private val pending = ArrayDeque<Task>()
    private var activeTask: Task? = null
    private var activeProgress: String = ""
    private var workerRunning = false

    /** 后台补齐因网络异常暂停到的时刻（elapsedRealtime 毫秒） */
    @Volatile private var backfillSuspendUntilElapsed = 0L

    /** 后台补齐连续遇到网络异常的次数（成功一次清零），决定下次暂停多久 */
    private var networkFailStreak = 0

    /** 后台补齐批次号：暂停 / 关闭开关时加一，之前排队的补齐任务（[Task.backfillGen] 不同）作废 */
    private var backfillCancelGeneration = 0

    /** 有用户任务插队时发一个信号，把正在等待的后台补齐任务叫醒来让路 */
    private val wakeSignal = MutableSharedFlow<Unit>(extraBufferCapacity = 1, onBufferOverflow = BufferOverflow.DROP_OLDEST)

    /** 后台补齐当前为什么没在跑（风控冷却 / 网络异常 / App 在后台）；空串 = 正常进行 */
    @Volatile var backfillHoldReason: String = ""
        private set

    private val stateListeners = CopyOnWriteArrayList<() -> Unit>()
    private val completionListeners = CopyOnWriteArrayList<(CompletionEvent) -> Unit>()

    companion object {
        private const val TAG = "CommentArchiveQueue"
        @Volatile private var instance: CommentArchiveQueue? = null

        fun get(context: Context): CommentArchiveQueue =
            instance ?: synchronized(this) {
                instance ?: CommentArchiveQueue(context).also { instance = it }
            }
    }

    /**
     * 入队一个评论抓取任务。
     *
     * @return 不能入队的原因（如 `"正在拉取该作品评论"` / `"触发风控冷却…"`），null 表示已入队
     */
    fun enqueue(task: Task): String? {
        if (task.awemeId.isBlank()) return "缺少抖音作品 ID"
        if (task.isAuto && circuitBreaker.isInCooldown()) {
            val msg = circuitBreaker.cooldownSummary()
            LogFile.w(TAG, "跳过自动抓评（熔断冷却中）aweme=${task.awemeId}：$msg")
            return msg
        }
        synchronized(lock) {
            if (activeTask?.workToken == task.workToken || activeTask?.awemeId == task.awemeId) {
                return "正在拉取该作品评论"
            }
            val dupIdx = pending.indexOfFirst { it.workToken == task.workToken || it.awemeId == task.awemeId }
            if (dupIdx >= 0) {
                // 点了正在后台排队补齐的作品（手动拉取 / 切到它的「评论」页）：用新任务顶替——
                // 提到队首、一次抓全、常规节奏，不用等后台慢慢排到它
                if (!task.isBackfill) {
                    val existing = pending.removeAt(dupIdx)
                    pending.addFirst(
                        task.copy(
                            workTitle = task.workTitle.ifBlank { existing.workTitle },
                            workAuthor = task.workAuthor.ifBlank { existing.workAuthor }
                        )
                    )
                    wakeSignal.tryEmit(Unit)
                }
                return null
            }
            if (!task.isAuto) {
                // 用户显式点「拉取/更新评论」插队到最前并放行一次探测
                circuitBreaker.allowManualProbe()
                pending.addFirst(task)
            } else if (task.isBackfill) {
                pending.addLast(task.copy(backfillGen = backfillCancelGeneration))
            } else {
                // 刚下载完的自动归档、切到「评论」页的自动补拉：都排在后台补齐任务前面
                pending.addFirst(task)
            }
            if (!workerRunning) {
                workerRunning = true
                startWorkerLocked()
            }
            // 叫醒正在等待的后台补齐任务，让它发现自己该让路
            if (!task.isBackfill) wakeSignal.tryEmit(Unit)
        }
        notifyStateChanged()
        return null
    }

    /** 清空所有尚未开始的后台自动任务（用户关开关或触发熔断时调用） */
    fun cancelPendingAuto(): Int {
        val removed: Int
        synchronized(lock) {
            val before = pending.size
            pending.removeAll { it.isAuto }
            removed = before - pending.size
        }
        if (removed > 0) notifyStateChanged()
        return removed
    }

    /** 清空尚未开始的后台补齐任务（用户暂停 / 关闭开关时调用）：连同正在等待条件的那个一起作废 */
    fun cancelPendingBackfill(): Int {
        val removed: Int
        synchronized(lock) {
            val before = pending.size
            pending.removeAll { it.isBackfill }
            removed = before - pending.size
            backfillCancelGeneration++
        }
        wakeSignal.tryEmit(Unit)
        if (removed > 0) notifyStateChanged()
        return removed
    }

    /** 后台补齐当前的状态文案（界面显示用）；空串 = 没有在等什么 */
    fun backfillStatusText(): String {
        val task = synchronized(lock) { activeTask }
        return when {
            task == null -> ""
            backfillHoldReason.isNotBlank() -> backfillHoldReason
            task.isBackfill -> synchronized(lock) { activeProgress }
            else -> ""
        }
    }

    /** 是否有后台补齐任务正在跑（不是在等待条件） */
    fun isBackfillTaskRunning(): Boolean =
        backfillHoldReason.isBlank() && synchronized(lock) { activeTask?.isBackfill == true }

    /** 叫醒正在等待的后台补齐任务，让它立刻重新看一眼条件是否满足（比如常驻通知的服务起来了） */
    fun wakeBackfill() {
        wakeSignal.tryEmit(Unit)
    }

    /** 查询指定作品当前是否正在拉取或排队中 */
    fun stateOf(workToken: String): WorkState {
        synchronized(lock) {
            if (activeTask?.workToken == workToken) {
                return WorkState(
                    active = true,
                    progress = activeProgress.ifBlank { "正在拉取抖音评论…" }
                )
            }
            val idx = pending.indexOfFirst { it.workToken == workToken }
            if (idx >= 0) {
                return WorkState(
                    active = false,
                    queuedPosition = idx + 1,
                    progress = "排队等待保存评论（前方 ${idx + 1} 个作品）…"
                )
            }
            return WorkState()
        }
    }

    fun addStateListener(listener: () -> Unit) {
        stateListeners.add(listener)
    }

    fun removeStateListener(listener: () -> Unit) {
        stateListeners.remove(listener)
    }

    fun addCompletionListener(listener: (CompletionEvent) -> Unit) {
        completionListeners.add(listener)
    }

    fun removeCompletionListener(listener: (CompletionEvent) -> Unit) {
        completionListeners.remove(listener)
    }

    private fun startWorkerLocked() {
        workerScope.launch {
            var completedCount = 0
            while (true) {
                val task = synchronized(lock) {
                    val next = pending.removeFirstOrNull()
                    if (next == null) {
                        activeTask = null
                        activeProgress = ""
                        workerRunning = false
                        null
                    } else {
                        activeTask = next
                        activeProgress = when {
                            next.isBackfill -> "后台补齐评论…"
                            next.isAuto -> "后台正在自动保存评论…"
                            else -> "正在拉取抖音评论…"
                        }
                        next
                    }
                }
                if (task == null) {
                    notifyStateChanged()
                    try {
                        onIdle?.invoke()
                    } catch (e: Exception) {
                        LogFile.w(TAG, "队列空闲回调异常: ${e.message}")
                    }
                    break
                }

                // 后台补齐：只在 App 前台、不在冷却 / 网络暂停期、（开了仅 WiFi 时）连着 WiFi 才进行。
                // 等待期间被暂停 / 关闭 → 作废；来了用户任务 → 排回队尾让路；作品目录已删 → 跳过
                if (task.isBackfill) {
                    val cancelled = !awaitBackfillReady(task)
                    val yieldToUser = !cancelled && synchronized(lock) { pending.any { !it.isBackfill } }
                    val dirGone = !cancelled && !yieldToUser && !task.workDir.isDirectory
                    if (cancelled || yieldToUser || dirGone) {
                        LogFile.d(
                            TAG,
                            "后台补齐任务跳过 aweme=${task.awemeId}" +
                                "（已取消=$cancelled，给用户任务让路=$yieldToUser，作品目录不在=$dirGone）"
                        )
                        synchronized(lock) {
                            activeTask = null
                            activeProgress = ""
                            if (yieldToUser) pending.addLast(task)
                        }
                        continue
                    }
                }
                if (task.isAuto && circuitBreaker.isInCooldown()) {
                    val dropped = cancelPendingAuto()
                    LogFile.w(TAG, "熔断生效，放弃 aweme=${task.awemeId} 及后续 $dropped 个自动抓评任务")
                    synchronized(lock) {
                        activeTask = null
                        activeProgress = ""
                    }
                    notifyStateChanged()
                    continue
                }

                // 两个作品之间留随机防风控间隔（后台补齐的间隔长得多）。上一次请求的时刻记在设置里，
                // 进程被杀掉重启之后同样要隔够
                run {
                    val backfill = task.isBackfill
                    val gap = CommentGuard.workGapMs(if (backfill) CommentGuard.Pace.BACKFILL else CommentGuard.Pace.NORMAL)
                    val lastAt = prefs.getCommentLastRequestAt()
                    val wait = CommentGuard.waitBeforeNextWork(
                        gapMs = gap,
                        sinceLastRequestMs = if (lastAt > 0L) System.currentTimeMillis() - lastAt else null,
                        previousTaskInProcess = completedCount > 0
                    )
                    if (wait > 0L) {
                        synchronized(lock) {
                            activeProgress = if (backfill) "后台补齐评论：防风控间隔等待中…" else "防风控间隔等待中…"
                        }
                        notifyStateChanged()
                        delay(wait)
                    }
                }

                notifyStateChanged()
                val limit = prefs.getCommentLimit()
                val pace = if (task.isBackfill) CommentGuard.Pace.BACKFILL else CommentGuard.Pace.NORMAL
                val prefix = when {
                    task.isBackfill -> "后台补齐评论："
                    task.isAuto -> "自动保存评论："
                    else -> ""
                }
                val res = try {
                    fetcher.fetchAndSave(
                        awemeId = task.awemeId,
                        workToken = task.workToken,
                        workDir = task.workDir,
                        workTitle = task.workTitle,
                        workAuthor = task.workAuthor,
                        maxComments = limit,
                        maxRepliesPerComment = CommentGuard.maxRepliesPerThread(limit),
                        maxReplyThreads = CommentGuard.maxReplyThreads(limit),
                        phase = task.phase,
                        pace = pace,
                        activity = task.activityRef?.get(),
                        circuitBreaker = circuitBreaker,
                        onRequestSent = { prefs.setCommentLastRequestAt(System.currentTimeMillis()) },
                        // 后台补齐只补回复的一轮有额度：评论多的作品分几轮补，不长时间占着队列
                        maxReplyRequestsThisSession = if (task.isBackfill) {
                            CommentGuard.BACKFILL_REPLY_REQUESTS_PER_SESSION
                        } else Int.MAX_VALUE,
                        onProgress = { msg ->
                            synchronized(lock) {
                                if (activeTask?.workToken == task.workToken) activeProgress = prefix + msg
                            }
                            notifyStateChanged()
                        }
                    )
                } catch (e: Exception) {
                    LogFile.w(TAG, "评论队列执行异常 aweme=${task.awemeId}: ${e.message}")
                    DouyinCommentFetcher.FetchResult(null, error = "拉取评论异常：${e.javaClass.simpleName}")
                }

                if (task.isBackfill) {
                    if (res.networkError) {
                        // 网络异常不算风控、不算作品失败：先等 30 秒再试，连续失败逐次翻倍（最长 10 分钟）
                        networkFailStreak++
                        val suspendMs = CommentGuard.backfillNetworkSuspendMs(networkFailStreak)
                        backfillSuspendUntilElapsed = SystemClock.elapsedRealtime() + suspendMs
                        LogFile.w(TAG, "补齐评论遇到网络异常（连续第 $networkFailStreak 次），${suspendMs / 1000} 秒后再试")
                    } else {
                        networkFailStreak = 0
                    }
                }
                if (res.riskTripped) {
                    val dropped = cancelPendingAuto()
                    LogFile.w(TAG, "触发抖音评论风控熔断，已取消后续 $dropped 个自动抓评任务")
                }

                // 这个任务负责的部分是否正常做完（抓取器判定：被打断的会留着「待补」标记，
                // 只补回复的一轮额度用完提前收尾也算做完）
                val completed = res.archive != null && res.completed
                completedCount++
                synchronized(lock) {
                    activeTask = null
                    activeProgress = ""
                }
                notifyStateChanged()
                notifyCompleted(
                    CompletionEvent(
                        workToken = task.workToken,
                        archive = res.archive,
                        downloadedImages = res.downloadedImages,
                        error = res.error,
                        isAuto = task.isAuto,
                        riskTripped = res.riskTripped,
                        isBackfill = task.isBackfill,
                        networkError = res.networkError,
                        completed = completed
                    )
                )
            }
        }
    }

    /**
     * 后台补齐任务开始前等待条件满足：App 在前台（或补齐评论的前台服务在跑）、不在熔断冷却、不在网络异常暂停期、
     * （开了「仅 WiFi 下载」时）连着 WiFi。等待期间把原因写到 [backfillHoldReason] 供界面显示。
     *
     * @return true = 条件已满足，可以开始；false = 等待期间补齐被暂停 / 关闭，这个任务作废
     */
    private suspend fun awaitBackfillReady(task: Task): Boolean {
        while (true) {
            val cooldown = circuitBreaker.remainingCooldownMs()
            val suspended = backfillSuspendUntilElapsed - SystemClock.elapsedRealtime()
            // App 在前台，或者补齐评论的前台服务（常驻通知）在跑：都算可以继续
            val foreground = App.isForeground() || CommentBackfillService.isRunning
            val wifiOk = !prefs.isWifiOnly() || isConnectedWifi()
            val cancelled = synchronized(lock) { task.backfillGen != backfillCancelGeneration }
            val ready = cooldown <= 0L && suspended <= 0L && foreground && wifiOk
            if (ready || cancelled) {
                backfillHoldReason = ""
                return !cancelled
            }
            backfillHoldReason = when {
                cooldown > 0L ->
                    "补齐评论：触发了风控保护，约 ${((cooldown + 59_999L) / 60_000L)} 分钟后自动继续"
                suspended >= 60_000L ->
                    "补齐评论：网络不可用，约 ${((suspended + 59_999L) / 60_000L)} 分钟后自动重试"
                suspended > 0L ->
                    "补齐评论：网络不可用，约 ${((suspended + 999L) / 1_000L).coerceAtLeast(1L)} 秒后自动重试"
                !wifiOk -> "补齐评论：等连上 WiFi 后继续（已开启「仅 WiFi 下载」）"
                else -> "补齐评论：等 App 回到前台后继续"
            }
            notifyStateChanged()
            // 等条件变化（用户插队、暂停会发信号），最多 30 秒复查一次（回到前台靠这里发现）
            withTimeoutOrNull(30_000L) { wakeSignal.first() }
        }
    }

    private fun isConnectedWifi(): Boolean {
        return try {
            val cm = appContext.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
            val network = cm.activeNetwork ?: return false
            val caps = cm.getNetworkCapabilities(network) ?: return false
            caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)
        } catch (_: Exception) {
            true // 判断不了就不拦
        }
    }

    private fun notifyStateChanged() {
        mainHandler.post { stateListeners.forEach { it() } }
    }

    private fun notifyCompleted(event: CompletionEvent) {
        mainHandler.post { completionListeners.forEach { it(event) } }
    }
}
