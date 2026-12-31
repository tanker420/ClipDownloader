package com.clipdownloader

import android.content.ContentUris
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.provider.MediaStore
import android.text.Editable
import android.text.TextWatcher
import android.view.LayoutInflater
import android.view.MenuItem
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.Toast
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.appcompat.content.res.AppCompatResources
import androidx.core.graphics.drawable.DrawableCompat
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.DefaultItemAnimator
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.clipdownloader.databinding.ActivityWorkDetailBinding
import com.clipdownloader.databinding.ItemWorkFileBinding
import com.clipdownloader.download.CommentArchiveQueue
import com.clipdownloader.download.DownloadManager
import com.clipdownloader.model.DownloadRecord
import com.clipdownloader.model.LibraryWorks
import com.clipdownloader.model.Platform
import com.clipdownloader.model.PublishTime
import com.clipdownloader.model.WorkComments
import com.clipdownloader.model.WorkLayout
import com.clipdownloader.util.AppearanceManager
import com.clipdownloader.util.DownloadRecordStore
import com.clipdownloader.util.FileActions
import com.clipdownloader.util.PreferencesManager
import com.clipdownloader.util.ThumbLoader
import com.google.android.material.R as MaterialR
import com.google.android.material.color.MaterialColors
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import androidx.core.view.updateLayoutParams
import java.io.File
import java.lang.ref.WeakReference
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * 作品详情：作品库里点开一个作品后，查看文案、作者、发布日期、所在目录，
 * 下方以「文件 / 评论」双 Tab 展示该作品的全部媒体文件以及已保存的评论与楼中楼回复。
 *
 * 评论抓取统一经全局串行队列 [CommentArchiveQueue]：
 * - 若后台已在自动拉取当前作品，直接复用同一进度并实时回显，拉完自动刷新，不发重复请求；
 * - 若本地尚未存过评论且开启了自动保存评论，切到「评论」页签时自动按防风控规则补拉一次；
 * - 点文件打开，长按分享或删除；右上角菜单可删除整个作品（连同评论文件与评论配图目录）。
 */
class WorkDetailActivity : AppCompatActivity() {

    private lateinit var binding: ActivityWorkDetailBinding
    private val recordStore by lazy { DownloadRecordStore.get(this) }
    private val downloadManager by lazy { DownloadManager.get(this) }
    private val commentQueue by lazy { CommentArchiveQueue.get(this) }
    private val prefs by lazy { PreferencesManager(this) }
    private val vaultRoot by lazy { prefs.privateVaultDir(this) }
    private val publicRoot by lazy { File(prefs.getPublicSavePath()) }
    private fun allRoots(): List<File> = listOf(vaultRoot, publicRoot).distinctBy { it.absolutePath }

    private val filesAdapter = WorkFilesAdapter(
        onOpen = { FileActions.open(this, it.path) },
        onMore = { item -> showFileMenu(item) }
    )
    private val commentsAdapter = CommentsAdapter(
        onOpenMedia = { file -> FileActions.open(this, file.absolutePath) }
    )

    private var work: LibraryWorks.Work? = null
    /** 这个作品的抖音作品 ID（拉评论要用）；null = 认不出（记录已清空 / 旧作品），在 [reload] 里解析一次 */
    private var awemeId: String? = null
    private var commentsArchive: WorkComments.Archive? = null
    private var sortByHot: Boolean = true
    private var authorOnly: Boolean = false
    private var searchQuery: String = ""
    /** 本次打开详情页是否已自动尝试过补拉评论（防止空评论/失败时反复自动重拉） */
    private var autoFetchTriedOnOpen: Boolean = false
    private var lastFetchError: String = ""

    private val recordListener: (List<DownloadRecord>) -> Unit = { reload() }
    private val queueStateListener: () -> Unit = {
        if (!isFinishing && !isDestroyed) renderComments(refreshList = false)
    }
    private val queueCompletionListener: (CommentArchiveQueue.CompletionEvent) -> Unit = { ev ->
        val w = work
        if (!isFinishing && !isDestroyed && w != null && ev.workToken == w.token) {
            if (ev.archive != null) {
                lastFetchError = if (ev.riskTripped) ev.error else ""
                commentsArchive = ev.archive
                bind(w.copy(commentCount = ev.archive.savedItemCount()))
                if (!ev.isAuto) {
                    val imgHint = if (ev.downloadedImages > 0) "，配图 ${ev.downloadedImages} 张" else ""
                    val msg = if (ev.riskTripped) {
                        "已保存 ${ev.archive.savedItemCount()} 条评论$imgHint（后续触发风控保护已暂停）"
                    } else {
                        "已保存 ${ev.archive.savedItemCount()} 条评论$imgHint"
                    }
                    Toast.makeText(this, msg, Toast.LENGTH_SHORT).show()
                }
            } else if (ev.error.isNotBlank()) {
                lastFetchError = ev.error
                if (!ev.isAuto) {
                    Toast.makeText(this, ev.error, Toast.LENGTH_LONG).show()
                }
            }
            renderComments()
        }
    }

    /** 等系统删除确认框返回后要收尾的那一批文件，以及删完后要做的事（参数：真正删掉的文件数） */
    private var pendingDelete: List<String> = emptyList()
    private var pendingDeleteCommentsDir: File? = null
    private var pendingDeleteDone: ((Int) -> Unit)? = null

    private val deleteConsentLauncher =
        registerForActivityResult(ActivityResultContracts.StartIntentSenderForResult()) {
            val paths = pendingDelete
            val cDir = pendingDeleteCommentsDir
            val done = pendingDeleteDone
            pendingDelete = emptyList()
            pendingDeleteCommentsDir = null
            pendingDeleteDone = null
            finishDelete(paths, cDir, done)
        }

    override fun attachBaseContext(newBase: android.content.Context) {
        super.attachBaseContext(AppearanceManager.wrap(newBase))
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // 外观：色板 / 纯黑必须在视图 inflate 之前叠加（AppCompat 在 onCreate 里会重设主题）
        AppearanceManager.applyToActivity(this)
        binding = ActivityWorkDetailBinding.inflate(layoutInflater)
        setContentView(binding.root)

        binding.toolbar.title = "作品"
        AppCompatResources.getDrawable(this, androidx.appcompat.R.drawable.abc_ic_ab_back_material)?.let {
            val wrapped = DrawableCompat.wrap(it.mutate())
            DrawableCompat.setTint(
                wrapped, MaterialColors.getColor(binding.toolbar, MaterialR.attr.colorOnSurface)
            )
            binding.toolbar.navigationIcon = wrapped
        }
        binding.toolbar.setNavigationOnClickListener { finish() }
        binding.toolbar.inflateMenu(R.menu.menu_work_detail)
        binding.toolbar.setOnMenuItemClickListener { onMenuItemSelected(it) }

        binding.recyclerFiles.layoutManager = GridLayoutManager(this, 2)
        binding.recyclerFiles.adapter = filesAdapter
        (binding.recyclerFiles.itemAnimator as? DefaultItemAnimator)?.supportsChangeAnimations = false

        binding.recyclerComments.layoutManager = LinearLayoutManager(this)
        binding.recyclerComments.adapter = commentsAdapter
        (binding.recyclerComments.itemAnimator as? DefaultItemAnimator)?.supportsChangeAnimations = false

        binding.btnOpenFolder.setOnClickListener {
            work?.let { FileActions.openFolder(this, it.dir) }
        }
        binding.btnExportWork.setOnClickListener {
            exportCurrentWork()
        }

        // 双 Tab 切换：文件 / 评论；切到评论时若开启自动保存且本地尚无档案，自动低频补拉一次
        binding.tabWorkDetail.addOnButtonCheckedListener { _, checkedId, isChecked ->
            if (!isChecked) return@addOnButtonCheckedListener
            val showComments = checkedId == R.id.btn_tab_comments
            binding.layoutTabFiles.visibility = if (showComments) View.GONE else View.VISIBLE
            binding.layoutTabComments.visibility = if (showComments) View.VISIBLE else View.GONE
            if (showComments) {
                fitCommentsListHeight()
                maybeAutoFetchComments()
            }
        }

        // 评论工具条：排序、仅看作者、搜索、拉取/更新、分享
        binding.btnCommentSort.setOnClickListener {
            sortByHot = !sortByHot
            binding.btnCommentSort.text = if (sortByHot) "按热度 ▾" else "按时间 ▾"
            renderComments()
        }
        binding.btnCommentAuthor.setOnClickListener {
            authorOnly = !authorOnly
            binding.btnCommentAuthor.text = if (authorOnly) "✓ 仅看作者" else "仅看作者"
            renderComments()
        }
        binding.editCommentSearch.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) = Unit
            override fun afterTextChanged(s: Editable?) {
                searchQuery = s?.toString().orEmpty()
                renderComments()
            }
        })
        binding.btnCommentFetch.setOnClickListener { fetchComments(isAuto = false) }
        binding.btnCommentsEmptyFetch.setOnClickListener { fetchComments(isAuto = false) }
        binding.btnCommentShare.setOnClickListener { shareComments() }
    }

    override fun onStart() {
        super.onStart()
        recordStore.addListener(recordListener)
        commentQueue.addStateListener(queueStateListener)
        commentQueue.addCompletionListener(queueCompletionListener)
    }

    override fun onStop() {
        super.onStop()
        recordStore.removeListener(recordListener)
        commentQueue.removeStateListener(queueStateListener)
        commentQueue.removeCompletionListener(queueCompletionListener)
    }

    /** 从下载记录与磁盘重新归并出这个作品并读取其评论档案；记录一变就会走到这里 */
    private fun reload() {
        val token = intent.getStringExtra(EXTRA_TOKEN).orEmpty()
        lifecycleScope.launch {
            // 评论特别多的作品（上万条）在内存小的手机上可能装不下：提示一下，不能让 App 崩溃
            var outOfMemory = false
            val pair = withContext(Dispatchers.IO) {
                val current = LibraryWorks.build(recordStore.getRecords(), allRoots())
                    .firstOrNull { it.token == token }
                val archive = try {
                    current?.dir?.takeIf { it.isNotBlank() }?.let { WorkComments.load(File(it)) }
                } catch (e: OutOfMemoryError) {
                    outOfMemory = true
                    null
                }
                current to archive
            }
            if (isFinishing || isDestroyed) return@launch
            val current = pair.first
            if (current == null) {
                finish()
                return@launch
            }
            if (outOfMemory) {
                lastFetchError = "内存不足，这个作品的评论太多，本机打不开评论列表（文件里的评论都还在）"
            }
            work = current
            awemeId = downloadManager.resolveDouyinAwemeId(current)
            commentsArchive = pair.second
            bind(current)
            renderComments()
            if (binding.tabWorkDetail.checkedButtonId == R.id.btn_tab_comments) {
                fitCommentsListHeight()
                maybeAutoFetchComments()
            }
        }
    }

    /**
     * 评论列表放在整页的滚动容器里。评论可能有几千条，列表不能「有多高铺多高」——
     * 那样系统会一次性把全部条目都铺出来（实测九千多条评论时界面直接卡死）。
     * 所以给它正好一屏的高度，让它自己滚动；上面的标题区照常跟着整页滚。
     */
    private fun fitCommentsListHeight() {
        val viewport = binding.scrollDetail.height.takeIf { it > 0 }
            ?: (resources.displayMetrics.heightPixels - binding.toolbar.height)
        binding.recyclerComments.updateLayoutParams { height = viewport }
    }

    private fun bind(w: LibraryWorks.Work) {
        val title = w.title.ifBlank { "作品" }
        binding.toolbar.title = title
        binding.tvDetailTitle.text = title
        val date = PublishTime.dateText(w.publishTimeMs)
        val savedComments = commentsArchive?.savedItemCount() ?: w.commentCount
        binding.tvDetailMeta.text = listOf(
            w.platform.displayName,
            w.author,
            if (date.isBlank()) "" else "发布 $date",
            "${w.files.size} 个文件",
            if (savedComments > 0) "$savedComments 条评论" else ""
        ).filter { it.isNotBlank() }.joinToString(" · ")
        val inVault = com.clipdownloader.model.StorageVault.isInside(w.dir, vaultRoot)
        binding.tvDetailDir.text = if (inVault) {
            "应用私有空间（系统相册与文件管理器不可见）"
        } else w.dir
        binding.btnOpenFolder.visibility = if (inVault) View.GONE else View.VISIBLE
        binding.btnExportWork.visibility = if (inVault) View.VISIBLE else View.GONE
        binding.btnTabFiles.text = "文件（${w.files.size}）"
        binding.btnTabComments.text = if (savedComments > 0) "评论（$savedComments）" else "评论"
        filesAdapter.submit(w.files, w.platform)
    }

    // ==================== 评论展示与拉取 ====================

    /** 切到「评论」Tab 且本地还没有存档时，若开关开启且未处风控冷却期，自动补拉一次 */
    private fun maybeAutoFetchComments() {
        val w = work ?: return
        if (autoFetchTriedOnOpen) return
        if (w.platform != Platform.DOUYIN) return
        if (!prefs.isSaveComments()) return
        if (commentsArchive != null) return
        val qState = commentQueue.stateOf(w.token)
        // 正在拉取：直接复用进度。排在后台补齐队列里：下面照常入队，队列会把这个任务提到队首立即拉
        if (qState.active) return
        if (commentQueue.circuitBreaker.isInCooldown()) return
        val awemeId = this.awemeId ?: return

        autoFetchTriedOnOpen = true
        fetchComments(isAuto = true)
    }

    /**
     * 渲染评论页。
     * @param refreshList 是否重排列表。队列进度每变一次都会走到这里，几千条评论时重排一次不便宜：
     *        进度变化只刷新按钮和状态文字（[refreshList] = false），搜索 / 排序 / 抓取完成才重排
     */
    private fun renderComments(refreshList: Boolean = true) {
        val w = work ?: return
        val archive = commentsArchive
        val isDouyin = w.platform == Platform.DOUYIN
        // 认不出抖音 ID 的作品（记录已清空 / 旧作品）没法拉评论：不给「拉取」入口，空态里说明原因
        val canFetch = isDouyin && awemeId != null
        val hasComments = archive != null && archive.comments.isNotEmpty()
        val qState = commentQueue.stateOf(w.token)
        val busy = qState.active || qState.queuedPosition > 0
        val cooldownText = commentQueue.circuitBreaker.cooldownSummary()

        binding.cardCommentToolbar.visibility = if (isDouyin || hasComments) View.VISIBLE else View.GONE
        binding.btnCommentFetch.visibility = if (canFetch) View.VISIBLE else View.GONE
        binding.btnCommentFetch.isEnabled = !busy
        binding.btnCommentFetch.text = when {
            qState.active -> "拉取中…"
            qState.queuedPosition > 0 -> "排队中…"
            hasComments -> "更新评论"
            else -> "拉取评论"
        }
        binding.btnCommentShare.visibility = if (hasComments) View.VISIBLE else View.GONE
        binding.inputCommentSearch.visibility = if (hasComments) View.VISIBLE else View.GONE
        binding.btnCommentSort.visibility = if (hasComments) View.VISIBLE else View.GONE
        binding.btnCommentAuthor.visibility = if (hasComments) View.VISIBLE else View.GONE

        when {
            busy -> {
                binding.tvCommentsStatus.visibility = View.VISIBLE
                binding.tvCommentsStatus.text = qState.progress
            }
            lastFetchError.isNotBlank() && !hasComments -> {
                binding.tvCommentsStatus.visibility = View.VISIBLE
                binding.tvCommentsStatus.text = lastFetchError
            }
            archive != null -> {
                val timeText = if (archive.fetchedAt > 0L) TIME_FMT.format(Date(archive.fetchedAt)) else ""
                val mediaCnt = archive.savedMediaCount()
                binding.tvCommentsStatus.visibility = View.VISIBLE
                binding.tvCommentsStatus.text = buildString {
                    append("已保存 ${archive.comments.size} 条主评 / 共 ${archive.savedItemCount()} 条含回复")
                    if (archive.totalCount > 0) append("（平台共 ${WorkComments.formatCount(archive.totalCount.toLong())}）")
                    if (mediaCnt > 0) append(" · 配图 $mediaCnt 张")
                    if (timeText.isNotBlank()) append(" · 更新于 $timeText")
                    // 被打断 / 还没翻到底的部分由后台补齐接着补
                    val threadsLeft = archive.pendingReplyThreads()
                    if (archive.mainPending || archive.repliesPending || threadsLeft > 0) {
                        val waiting = listOfNotNull(
                            if (archive.mainPending) "主评还没抓完" else null,
                            if (archive.repliesPending || threadsLeft > 0) {
                                if (threadsLeft > 0) "还有 $threadsLeft 个楼层的回复没抓" else "楼中楼回复还没抓"
                            } else null
                        ).joinToString("、")
                        append("\n$waiting，后台会慢慢补齐（点「更新评论」可立即拉）")
                    }
                    if (lastFetchError.isNotBlank()) append("\n$lastFetchError")
                }
            }
            cooldownText.isNotBlank() && isDouyin -> {
                binding.tvCommentsStatus.visibility = View.VISIBLE
                binding.tvCommentsStatus.text = "$cooldownText（点「拉取评论」可手动重试）"
            }
            else -> {
                binding.tvCommentsStatus.visibility = View.GONE
            }
        }

        if (!hasComments) {
            commentsAdapter.submit(emptyList(), File(w.dir), w.platform)
            binding.recyclerComments.visibility = View.GONE
            binding.layoutCommentsEmpty.visibility = View.VISIBLE
            binding.tvCommentsEmptyHint.text = when {
                !isDouyin -> "当前版本仅支持自动抓取抖音作品的评论"
                busy -> qState.progress
                archive != null -> "该作品暂无评论"
                w.isLegacyFlat -> LEGACY_FLAT_HINT
                !canFetch -> NO_AWEME_ID_HINT
                cooldownText.isNotBlank() -> "$cooldownText\n你可以稍后再试，或手动点下方按钮重试"
                else -> "还没有保存评论\n拉取后会自动在作品文件夹生成 comments.json、comments.txt 与评论配图"
            }
            binding.btnCommentsEmptyFetch.visibility = if (canFetch) View.VISIBLE else View.GONE
            binding.btnCommentsEmptyFetch.isEnabled = !busy
            binding.btnCommentsEmptyFetch.text = when {
                qState.active -> "正在拉取评论…"
                qState.queuedPosition > 0 -> "排队等待拉取…"
                else -> "立即拉取抖音评论"
            }
            return
        }

        // 列表已经在显示、这次只是队列状态变了：评论内容和搜索条件都没变，不用重排
        if (!refreshList && binding.recyclerComments.visibility == View.VISIBLE) return

        val filtered = WorkComments.filterAndSort(
            archive!!.comments,
            sortByHot = sortByHot,
            authorOnly = authorOnly,
            query = searchQuery
        )
        if (filtered.isEmpty()) {
            commentsAdapter.submit(emptyList(), File(w.dir), w.platform)
            binding.recyclerComments.visibility = View.GONE
            binding.layoutCommentsEmpty.visibility = View.VISIBLE
            binding.tvCommentsEmptyHint.text = "没有匹配的评论"
            binding.btnCommentsEmptyFetch.visibility = View.GONE
        } else {
            binding.layoutCommentsEmpty.visibility = View.GONE
            binding.recyclerComments.visibility = View.VISIBLE
            commentsAdapter.submit(filtered, File(w.dir), w.platform)
        }
    }

    private fun fetchComments(isAuto: Boolean) {
        val w = work ?: return
        if (w.platform != Platform.DOUYIN) {
            if (!isAuto) Toast.makeText(this, "当前仅支持抓取抖音作品的评论", Toast.LENGTH_SHORT).show()
            return
        }
        val awemeId = this.awemeId
        if (awemeId.isNullOrBlank()) {
            // 认不出作品 ID：原因和办法已经写在空态里（见 renderComments），不用再弹提示
            return
        }
        lastFetchError = ""
        val notice = commentQueue.enqueue(
            CommentArchiveQueue.Task(
                awemeId = awemeId,
                workToken = w.token,
                workDir = File(w.dir),
                workTitle = w.title,
                workAuthor = w.author,
                isAuto = isAuto,
                activityRef = WeakReference(this)
            )
        )
        if (!notice.isNullOrBlank() && !isAuto) {
            Toast.makeText(this, notice, Toast.LENGTH_SHORT).show()
        }
        renderComments()
    }

    /** 把私有空间里的当前作品（含评论与配图）复制导出到公共 Download 目录并刷新相册 */
    private fun exportCurrentWork() {
        val w = work ?: return
        val dir = File(w.dir)
        binding.btnExportWork.isEnabled = false
        lifecycleScope.launch {
            try {
                val res = withContext(Dispatchers.IO) {
                    com.clipdownloader.model.StorageVault.exportWorkDir(dir, vaultRoot, publicRoot)
                }
                if (res.movedFiles > 0) {
                    FileActions.scanPublicMedia(this@WorkDetailActivity, res.exportedMediaFiles)
                    Toast.makeText(
                        this@WorkDetailActivity,
                        "已导出 ${res.movedFiles} 个文件到 Download/ClipDownloader（相册已刷新）",
                        Toast.LENGTH_LONG
                    ).show()
                } else {
                    Toast.makeText(this@WorkDetailActivity, "导出失败，未找到可导出的文件", Toast.LENGTH_SHORT).show()
                }
            } finally {
                if (!isFinishing && !isDestroyed) binding.btnExportWork.isEnabled = true
            }
        }
    }

    private fun shareComments() {
        val w = work ?: return
        val archive = commentsArchive ?: return
        val dir = File(w.dir)
        val txt = WorkComments.txtFile(dir)
        lifecycleScope.launch {
            withContext(Dispatchers.IO) {
                if (!txt.exists()) WorkComments.save(dir, archive)
            }
            if (!isFinishing && !isDestroyed) {
                FileActions.share(this@WorkDetailActivity, txt.absolutePath)
            }
        }
    }

    // ==================== 删除 ====================

    private fun deleteFiles(paths: List<String>, commentsDirToClean: File? = null, done: (Int) -> Unit) {
        if (paths.isEmpty()) {
            done(0)
            return
        }
        lifecycleScope.launch {
            val denied = withContext(Dispatchers.IO) { paths.filter { !File(it).delete() && File(it).exists() } }
            if (denied.isEmpty()) {
                finishDelete(paths, commentsDirToClean, done)
                return@launch
            }
            val sender = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) deleteRequestOf(denied) else null
            if (sender == null) {
                android.app.AlertDialog.Builder(this@WorkDetailActivity)
                    .setTitle("有 ${denied.size} 个文件无法删除")
                    .setMessage(
                        "清除过应用数据之后，或者文件不是本应用下载的，系统就不再允许本应用直接删除它们" +
                            "（仍然可以查看和打开）。请用系统的文件管理器删除。"
                    )
                    .setPositiveButton("知道了", null)
                    .show()
                finishDelete(paths, null, null)
                reload()
            } else {
                pendingDelete = paths
                pendingDeleteCommentsDir = commentsDirToClean
                pendingDeleteDone = done
                deleteConsentLauncher.launch(IntentSenderRequest.Builder(sender).build())
            }
        }
    }

    private fun finishDelete(paths: List<String>, commentsDirToClean: File?, done: ((Int) -> Unit)?) {
        lifecycleScope.launch {
            val count = withContext(Dispatchers.IO) {
                val gone = paths.filter { !File(it).exists() }
                dropFromRecords(gone.toSet())
                if (commentsDirToClean != null && gone.size == paths.size) {
                    WorkComments.deleteAll(commentsDirToClean)
                }
                gone.mapNotNull { File(it).parentFile }.distinct().forEach { dir ->
                    if (WorkLayout.tokenOf(dir.name) != null && dir.list()?.isEmpty() == true) dir.delete()
                }
                gone.size
            }
            done?.invoke(count)
        }
    }

    private fun deleteRequestOf(paths: List<String>): android.content.IntentSender? =
        FileActions.deleteRequestOf(this, paths)

    private fun dropFromRecords(paths: Set<String>) {
        if (paths.isEmpty()) return
        recordStore.getRecords().forEach { old ->
            if (old.filePaths.any { it in paths }) recordStore.withoutPaths(old, paths)
        }
    }

    // ==================== 单个文件 ====================

    private fun showFileMenu(item: LibraryWorks.Item) {
        android.app.AlertDialog.Builder(this)
            .setTitle(item.label)
            .setItems(arrayOf("打开", "导出到相册 / Download", "分享", "删除这个文件")) { _, which ->
                when (which) {
                    0 -> FileActions.open(this, item.path)
                    1 -> lifecycleScope.launch {
                        val out = withContext(Dispatchers.IO) {
                            com.clipdownloader.model.StorageVault.exportSingleFile(File(item.path), vaultRoot, publicRoot)
                        }
                        if (out != null) {
                            FileActions.scanPublicMedia(this@WorkDetailActivity, listOf(out))
                            Toast.makeText(this@WorkDetailActivity, "已导出到 ${out.name}", Toast.LENGTH_SHORT).show()
                        } else {
                            Toast.makeText(this@WorkDetailActivity, "导出失败", Toast.LENGTH_SHORT).show()
                        }
                    }
                    2 -> FileActions.share(this, item.path)
                    3 -> confirm(
                        "删除文件",
                        "删除「${item.name}」？对应的下载记录一并移除，删除后无法恢复。"
                    ) {
                        deleteFiles(listOf(item.path)) { count ->
                            if (count > 0) {
                                Toast.makeText(this, "已删除 ${item.name}", Toast.LENGTH_SHORT).show()
                            }
                            reload()
                        }
                    }
                }
            }
            .show()
    }

    // ==================== 整个作品 ====================

    private fun onMenuItemSelected(item: MenuItem): Boolean {
        val w = work ?: return false
        when (item.itemId) {
            R.id.action_delete_work -> {
                val hasComments = commentsArchive != null || WorkComments.jsonFile(File(w.dir)).exists()
                val commentNote = if (hasComments) "及已保存的评论" else ""
                confirm(
                    "删除作品",
                    "删除这个作品的 ${w.files.size} 个文件$commentNote？删除后无法恢复。"
                ) {
                    val paths = w.files.map { it.path }
                    deleteFiles(paths, commentsDirToClean = File(w.dir)) { count ->
                        Toast.makeText(
                            this,
                            when {
                                count == 0 -> return@deleteFiles
                                count < paths.size -> "已删除 $count 个文件，其余系统不允许本应用删除，可以用文件管理器删除"
                                else -> "已删除 $count 个文件$commentNote"
                            },
                            if (count < paths.size) Toast.LENGTH_LONG else Toast.LENGTH_SHORT
                        ).show()
                        reload()
                    }
                }
            }

            else -> return false
        }
        return true
    }

    private fun confirm(title: String, message: String, action: () -> Unit) {
        android.app.AlertDialog.Builder(this)
            .setTitle(title)
            .setMessage(message)
            .setPositiveButton("确定") { _, _ -> action() }
            .setNegativeButton("取消", null)
            .show()
    }

    companion object {
        private const val EXTRA_TOKEN = "token"
        private val TIME_FMT = SimpleDateFormat("MM-dd HH:mm", Locale.getDefault())

        /** 认不出抖音 ID 的作品：评论空态里的说明（原因 + 怎么办） */
        private const val NO_AWEME_ID_HINT = "认不出这个作品的抖音 ID，暂时没法拉评论\n" +
            "（下载记录已清空，或是旧版本下载 / 迁移进来的作品）\n" +
            "到「主页下载」对该博主点一次「拉新」，最近的作品会自动重新认出；仍认不出的需要重新下载该作品"

        /** 最早版本的平铺作品：评论空态里的说明（不支持补评论，也别建议去「拉新」——对它们没用） */
        private const val LEGACY_FLAT_HINT = "这是最早版本下载的作品：文件直接放在博主文件夹里，没有作品文件夹，" +
            "所以不支持拉取评论（文件照常可以打开、分享）"

        /** 打开某个作品的详情；[token] 是作品库里的定位键（[LibraryWorks.Work.token]） */
        fun start(context: Context, token: String) {
            context.startActivity(
                Intent(context, WorkDetailActivity::class.java).putExtra(EXTRA_TOKEN, token)
            )
        }
    }
}

/** 作品详情里的文件网格：点开打开，长按弹出分享 / 删除 */
private class WorkFilesAdapter(
    private val onOpen: (LibraryWorks.Item) -> Unit,
    private val onMore: (LibraryWorks.Item) -> Unit
) : RecyclerView.Adapter<WorkFilesAdapter.VH>() {

    private var items: List<LibraryWorks.Item> = emptyList()
    private var platform = Platform.OTHER

    init {
        setHasStableIds(true)
    }

    class VH(val binding: ItemWorkFileBinding) : RecyclerView.ViewHolder(binding.root)

    fun submit(list: List<LibraryWorks.Item>, platform: Platform) {
        if (list == items && platform == this.platform) return
        items = list
        this.platform = platform
        notifyDataSetChanged()
    }

    override fun getItemId(position: Int): Long = items[position].path.hashCode().toLong()

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): VH =
        VH(ItemWorkFileBinding.inflate(LayoutInflater.from(parent.context), parent, false))

    override fun getItemCount(): Int = items.size

    override fun onBindViewHolder(holder: VH, position: Int) {
        val item = items[position]
        val b = holder.binding
        if (item.kind == "音乐") {
            b.imgFile.setTag(R.id.tag_cover_url, null)
            b.imgFile.scaleType = ImageView.ScaleType.CENTER_INSIDE
            b.imgFile.setImageResource(R.drawable.ic_music)
        } else {
            b.imgFile.scaleType = ImageView.ScaleType.CENTER_CROP
            ThumbLoader.load(b.imgFile, null, item.path, platform)
        }
        b.tvFileType.text = item.label
        b.tvFileSize.text = if (item.sizeBytes > 0) DownloadsAdapter.formatBytes(item.sizeBytes) else ""
        b.tvFileSize.visibility = if (item.sizeBytes > 0) View.VISIBLE else View.GONE
        b.tvFileDuration.text = if (item.durationMs > 0) DownloadsAdapter.formatDuration(item.durationMs) else ""
        b.tvFileDuration.visibility = if (item.durationMs > 0) View.VISIBLE else View.GONE
        b.tvFileLabel.text = item.name
        b.root.setOnClickListener { onOpen(item) }
        b.root.setOnLongClickListener { onMore(item); true }
    }
}
