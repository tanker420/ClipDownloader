package com.clipdownloader.download

import android.content.Context
import android.os.Handler
import android.os.Looper
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.ProcessLifecycleOwner
import com.clipdownloader.model.CommentBackfillPlan
import com.clipdownloader.model.CommentGuard
import com.clipdownloader.model.LibraryWorks
import com.clipdownloader.model.Platform
import com.clipdownloader.model.WorkComments
import com.clipdownloader.util.DownloadRecordStore
import com.clipdownloader.util.LogFile
import com.clipdownloader.util.PreferencesManager
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.io.File
import java.util.concurrent.CopyOnWriteArrayList

/**
 * 后台补齐评论的驱动器（进程内单例）：算出「哪些作品还没有评论」，交给 [CommentArchiveQueue] 慢速补。
 *
 * 取代了以前「主页批量超过 5 个作品就整个跳过」的做法——不再需要一个个点开作品：
 * - 计划每次按磁盘现状重算（见 [CommentBackfillPlan]），关掉 App、重启手机都能接着补；
 * - 触发时机：App 启动 / 回到前台、下载完成、队列空闲、每个补齐任务结束；
 * - 熔断冷却期间不入队，冷却结束后自动重算；
 * - 同一个作品连续 [CommentBackfillPlan.MAX_ATTEMPTS] 次没有进展就不再自动补
 *   （网络异常不算）；手动拉取成功后清零；被跳过的作品数显示在界面上；
 * - 用户可以暂停 / 继续；关掉「后台补齐」开关或总开关则清空。
 */
class CommentBackfill private constructor(context: Context) {

    data class Progress(
        /** 还没有评论档案、或主评没抓完的作品数 */
        val mainPending: Int = 0,
        /** 有档案但回复还没补的作品数 */
        val repliesPending: Int = 0,
        /** 多次没有进展、已不再自动补的抖音作品数 */
        val skipped: Int = 0,
        /** 认不出抖音 ID、没法补评论的抖音作品数（下载记录没了的旧作品） */
        val unlinked: Int = 0,
        val paused: Boolean = false
    ) {
        val isEmpty: Boolean get() = mainPending == 0 && repliesPending == 0
    }

    private val appContext = context.applicationContext
    private val prefs = PreferencesManager(appContext)
    private val queue = CommentArchiveQueue.get(appContext)
    private val recordStore = DownloadRecordStore.get(appContext)
    private val downloadManager = DownloadManager.get(appContext)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val mainHandler = Handler(Looper.getMainLooper())
    private val listeners = CopyOnWriteArrayList<() -> Unit>()

    @Volatile var progress = Progress()
        private set

    @Volatile private var scanning = false
    @Volatile private var scanAgain = false
    private var rescanJob: Job? = null

    companion object {
        private const val TAG = "CommentBackfill"
        private val ID_REGEX = Regex("\\d{6,}")
        @Volatile private var instance: CommentBackfill? = null

        fun get(context: Context): CommentBackfill =
            instance ?: synchronized(this) {
                instance ?: CommentBackfill(context.applicationContext).also { instance = it; it.start() }
            }
    }

    private fun start() {
        // 队列把任务跑空了：重算一次（主评补完 → 开始补回复；或有新下载的作品）
        queue.onIdle = { requestScan() }
        queue.addCompletionListener { ev ->
            val before = prefs.getCommentFailCount(ev.workToken)
            val after = when {
                // 断网 / 超时不算作品的失败
                ev.networkError -> before
                // 后台补齐跑了一次却没把这个阶段补完：记一次没有进展
                ev.isBackfill && !ev.completed -> before + 1
                // 抓完了 / 用户手动拉取成功：清零，之前被跳过的作品重新参与自动补齐
                else -> 0
            }
            if (after != before) prefs.setCommentFailCount(ev.workToken, after)
            if (ev.isBackfill) requestScan()
        }
        // 回到前台：接着补（退到后台时排队的任务在等着）
        ProcessLifecycleOwner.get().lifecycle.addObserver(object : DefaultLifecycleObserver {
            override fun onStart(owner: LifecycleOwner) {
                requestScan()
            }
        })
    }

    /** 重新计算待补清单并入队。短时间内多次调用会合并成一次。 */
    fun requestScan() {
        synchronized(this) {
            if (scanning) {
                scanAgain = true
                return
            }
            scanning = true
        }
        scope.launch {
            try {
                scan()
            } catch (e: Exception) {
                LogFile.w(TAG, "补齐评论扫描异常: ${e.message}")
            } finally {
                val again = synchronized(this@CommentBackfill) {
                    scanning = false
                    scanAgain.also { scanAgain = false }
                }
                if (again) requestScan()
            }
        }
    }

    /** 等价于 [requestScan]；给设置页开关用，名字更直白 */
    fun refresh() = requestScan()

    fun pause() {
        prefs.setCommentBackfillPaused(true)
        queue.cancelPendingBackfill()
        CommentBackfillService.stop(appContext)
        publish(progress.copy(paused = true))
    }

    fun resume() {
        prefs.setCommentBackfillPaused(false)
        publish(progress.copy(paused = false))
        requestScan()
    }

    fun addListener(listener: () -> Unit) {
        listeners.add(listener)
        listener()
    }

    fun removeListener(listener: () -> Unit) {
        listeners.remove(listener)
    }

    private fun scan() {
        rescanJob?.cancel()
        if (!prefs.isSaveComments() || !prefs.isCommentBackfillEnabled()) {
            publish(Progress())
            CommentBackfillService.stop(appContext)
            return
        }
        val works = LibraryWorks.build(
            recordStore.getRecords(),
            listOf(prefs.privateVaultDir(appContext), File(prefs.getPublicSavePath()))
        )
        // 抖音作品 ID：记录里的作品 ID 优先；老作品从「已下载作品 ID」反查。
        // 一次建好 标识 → ID 的映射，避免每个作品都把上千个 ID 哈希一遍
        val idByToken = HashMap<String, String>()
        prefs.getBloggerDone().forEach { id ->
            if (ID_REGEX.matches(id)) idByToken[downloadManager.workMarkerOf(Platform.DOUYIN, id)] = id
        }
        val meta = HashMap<String, Pair<LibraryWorks.Work, String>>()
        val items = ArrayList<CommentBackfillPlan.Item>()
        var unlinked = 0
        val registry = com.clipdownloader.util.WorkIdRegistry.get(appContext)
        for (w in works) {
            if (w.platform != Platform.DOUYIN || w.dir.isBlank() || w.token.isBlank()) continue
            // 最早版本的平铺作品没有作品文件夹，评论无处可放：不补，也不算进「认不出 ID」
            if (w.isLegacyFlat) continue
            // 作品 ID：记录里的 → ID 登记表 → 「已下载作品 ID」反查
            val id = w.mediaId.trim().takeIf { ID_REGEX.matches(it) }
                ?: registry.lookup(w.token)?.takeIf { ID_REGEX.matches(it) }
                ?: idByToken[w.token]
            if (id == null) {
                // 认不出抖音 ID（记录没了、拉主页列表时也没再见过）：补不了，如实报给界面
                unlinked++
                continue
            }
            val archive = WorkComments.load(File(w.dir))
            meta[w.token] = w to id
            items.add(
                CommentBackfillPlan.Item(
                    token = w.token,
                    platform = w.platform,
                    hasArchive = archive != null,
                    mainPending = archive?.mainPending == true,
                    mainDone = archive?.mainDone == true,
                    mainLimit = archive?.mainLimit ?: CommentGuard.LIMIT_ALL,
                    // 档案上标了「回复待补」，或者还有楼层的回复没翻到底（旧版本的档案都属于后者）
                    repliesPending = archive != null &&
                        (archive.repliesPending || archive.pendingReplyThreads() > 0),
                    failCount = prefs.getCommentFailCount(w.token),
                    publishTimeMs = w.publishTimeMs
                )
            )
        }
        val plan = CommentBackfillPlan.plan(items, currentLimit = prefs.getCommentLimit())
        val skipped = items.count { it.failCount >= CommentBackfillPlan.MAX_ATTEMPTS }
        val paused = prefs.isCommentBackfillPaused()
        publish(Progress(plan.mainTokens.size, plan.replyTokens.size, skipped, unlinked, paused))
        LogFile.d(
            TAG,
            "补齐评论：主评待补 ${plan.mainTokens.size}，回复待补 ${plan.replyTokens.size}，" +
                "已跳过 $skipped，认不出 ID $unlinked" +
                if (paused || plan.isEmpty) "" else {
                    val mainPhase = plan.mainTokens.isNotEmpty()
                    "，入队 ${plan.mainTokens.size + plan.replyTokens.size}（${if (mainPhase) "主评" else "回复"}阶段）"
                }
        )
        if (plan.isEmpty || paused) {
            // 没有待补的作品，或用户暂停了：常驻通知的前台服务停掉
            CommentBackfillService.stop(appContext)
            return
        }
        // 有待补的作品：让前台服务跟着跑，App 退到后台、熄屏之后也能接着补
        CommentBackfillService.start(
            appContext,
            notificationText(mainPending = plan.mainTokens.size, repliesPending = plan.replyTokens.size)
        )

        // 熔断冷却期间不入队：等冷却结束后重算
        val cooldown = queue.circuitBreaker.remainingCooldownMs()
        if (cooldown > 0L) {
            scheduleRescan(cooldown + 3000L)
            return
        }

        val mainPhase = plan.mainTokens.isNotEmpty()
        val tokens = if (mainPhase) plan.mainTokens else plan.replyTokens
        val phase = if (mainPhase) DouyinCommentFetcher.Phase.MAIN else DouyinCommentFetcher.Phase.REPLIES
        var enqueued = 0
        for (token in tokens) {
            val (w, id) = meta[token] ?: continue
            queue.enqueue(
                CommentArchiveQueue.Task(
                    awemeId = id,
                    workToken = token,
                    workDir = File(w.dir),
                    workTitle = w.title,
                    workAuthor = w.author,
                    isAuto = true,
                    phase = phase,
                    isBackfill = true
                )
            )
            enqueued++
        }
        LogFile.d(TAG, "本次入队 $enqueued 个")
    }

    /** 常驻通知上的文字：只有进度数字，不出现作品标题或文案 */
    private fun notificationText(mainPending: Int, repliesPending: Int): String = buildString {
        append("评论补齐中")
        val parts = listOfNotNull(
            if (mainPending > 0) "主评还差 $mainPending 个作品" else null,
            if (repliesPending > 0) "回复还差 $repliesPending 个作品" else null
        )
        if (parts.isNotEmpty()) append("：").append(parts.joinToString(" · "))
    }

    private fun scheduleRescan(delayMs: Long) {
        rescanJob?.cancel()
        rescanJob = scope.launch {
            delay(delayMs)
            requestScan()
        }
    }

    private fun publish(p: Progress) {
        if (p == progress) return
        progress = p
        mainHandler.post { listeners.forEach { it() } }
    }
}
