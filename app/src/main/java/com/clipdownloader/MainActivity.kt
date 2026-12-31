package com.clipdownloader

import android.Manifest
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.ProcessLifecycleOwner
import androidx.recyclerview.widget.LinearLayoutManager
import com.clipdownloader.databinding.ActivityMainBinding
import com.google.android.material.color.MaterialColors
import com.clipdownloader.databinding.ItemPlatformChannelBinding
import com.clipdownloader.download.CommentArchiveQueue
import com.clipdownloader.download.DownloadManager
import com.clipdownloader.download.DouyinWebCookieSeeder
import com.clipdownloader.download.PlatformParser
import com.clipdownloader.model.CommentGuard
import com.clipdownloader.model.DownloadBatchState
import com.clipdownloader.model.DownloadRecord
import com.clipdownloader.model.LibraryGroups
import com.clipdownloader.model.LibraryWorks
import com.clipdownloader.model.Platform
import com.clipdownloader.model.SavedProfile
import com.clipdownloader.model.SavedProfiles
import java.io.File
import com.clipdownloader.util.AppearanceManager
import com.clipdownloader.util.DownloadRecordStore
import com.clipdownloader.util.FileActions
import com.clipdownloader.util.PreferencesManager
import com.clipdownloader.util.SavedProfileStore
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class MainActivity : AppCompatActivity() {

    private lateinit var binding: ActivityMainBinding
    private lateinit var prefs: PreferencesManager

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private val downloadManager: DownloadManager by lazy { DownloadManager.get(this) }
    private val recordStore: DownloadRecordStore by lazy { DownloadRecordStore.get(this) }
    private val savedProfileStore: SavedProfileStore by lazy { SavedProfileStore.get(this) }

    private lateinit var downloadsAdapter: DownloadsAdapter
    private lateinit var profileAdapter: DownloadsAdapter
    private lateinit var savedProfilesAdapter: SavedProfilesAdapter
    private lateinit var libraryAdapter: LibraryAdapter
    private lateinit var libraryAuthorAdapter: LibraryAuthorAdapter
    /** 作品库当前的全量作品（刷新时更新），视图切换与搜索只在内存里过滤，不重新扫磁盘 */
    private var libraryAllWorks: List<LibraryWorks.Work> = emptyList()
    /** 作品库视图：true = 按博主（默认），false = 全部作品平铺 */
    private var libraryByAuthor: Boolean = true
    private var libraryQuery: String = ""
    /** 非 null 时只看这一位博主（从按博主视图点进来） */
    private var libraryAuthorFilter: LibraryGroups.Author? = null
    /** 主页 ID → 抖音号（来自「已下载的博主」），作品库博主行上显示、搜索用；刷新作品库时重算 */
    private var libraryHandles: Map<String, String> = emptyMap()
    /** 主页 ID → 博主当前的名字（来自「已下载的博主」）：博主刚改名还没发新作品时，作品库的组名也跟着变 */
    private var libraryAuthorNames: Map<String, String> = emptyMap()

    /** 作品库上次归并时的输入签名：记录与批次都没变就不重新扫磁盘 */
    private var libraryInputSignature = ""
    private var libraryJob: kotlinx.coroutines.Job? = null

    private var batchListener: ((List<DownloadBatchState>) -> Unit)? = null
    private var recordListener: ((List<DownloadRecord>) -> Unit)? = null
    private var savedProfilesListener: ((List<SavedProfile>) -> Unit)? = null
    private var commentDoneListener: ((com.clipdownloader.download.CommentArchiveQueue.CompletionEvent) -> Unit)? = null

    /** 后台补齐评论：作品库顶部的进度条 + 设置页的状态说明都跟着它刷新 */
    private var commentBackfill: com.clipdownloader.download.CommentBackfill? = null
    private var backfillListener: (() -> Unit)? = null

    /** 评论队列的状态变化（进行到第几页、在等什么）：作品库顶部那行状态要跟着变 */
    private var commentStateListener: (() -> Unit)? = null
    private var backfillRenderPosted = false

    /** 本次进程内是否已弹过通知权限申请（避免每次 onResume 都弹） */
    private var notifPermissionPrompted = false

    private companion object {
        const val UI_REFRESH_MS = 600L

        /** savedInstanceState 键：「通知弹窗后待弹媒体授权」标志 */
        const val KEY_PENDING_STORAGE_PROMPT = "pending_storage_prompt"

        /**
         * 列表刷新合并粒度：进度通知(200ms)、批量心跳(500ms)、页面轮询(600ms)、
         * 记录写入等多个刷新源全部汇聚到 scheduleListRefresh()，实际刷新最多
         * 5 次/秒，避免主线程被全量重绑淹没导致卡顿
         */
        const val LIST_REFRESH_MIN_INTERVAL_MS = 200L

        /** 短链展开用 UA（抖音要移动端，其余桌面端） */
        const val MOBILE_UA = "Mozilla/5.0 (Linux; Android 13; SM-S908B) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/112.0.0.0 Mobile Safari/537.36"
        const val DESKTOP_UA = "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/124.0.0.0 Safari/537.36"

        /** 当前所在 Tab：切主题等操作会重建 Activity，用类变量记住避免跳回首页 */
        var currentTabId: Int = R.id.nav_home
    }

    /** 首页解析结果（勾选下载用） */
    private val pickAdapter = MediaPickAdapter()
    private var homeParsedPlatform: com.clipdownloader.model.Platform? = null
    private var homeParsedText: String = ""

    /** 「主页下载」栏解析状态（汇总+画质滑块+下载用） */
    private var profileWorks: List<com.clipdownloader.model.ParsedMedia> = emptyList()
    private var profileLabels: List<String> = emptyList()
    private var profileSelectedLabel: String? = null
    private var profileAuthor: String = ""
    private var profileAvatar: String = ""
    private var profilePlatform: com.clipdownloader.model.Platform? = null
    private var profileId: String = ""
    private var profileText: String = ""
    private var profileTotalWorks: Int = 0
    private var profileSuccessWorks: Int = 0
    private var profileSkippedWorks: Int = 0
    private var profileFetchComplete: Boolean = false
    /**
     * 一次解析里按博主分组的待下载结果（一次粘贴多个主页链接时会有多组）。
     * 下载时**按博主分别入队**：每个博主仍是独立批次，子目录、已保存博主、评论批量闸门的行为
     * 与逐个粘贴完全一致。单链接时也只有一组。
     */
    private var profileGroups: List<ProfileDownloadGroup> = emptyList()
    /** 解析过程中被跳过的非主页链接 / 失败的博主，解析完成后明确列出来，不静默丢弃 */
    private var profileParseIssues: List<String> = emptyList()

    /** 一个博主解析完成后待下载的作品与元信息 */
    private data class ProfileDownloadGroup(
        val platform: Platform,
        val profileId: String,
        val canonicalUrl: String,
        val author: String,
        val avatar: String,
        val works: List<com.clipdownloader.model.ParsedMedia>,
        val successWorks: Int,
        val totalWorks: Int,
        val fetchComplete: Boolean,
        val guestLimited: Boolean = false,
        /** 解析时查到的博主身份（昵称 / 抖音号 / uid），下载时写进已保存博主 */
        val identity: SavedProfiles.Identity = SavedProfiles.Identity("", "", "")
    )
    @Volatile private var profileParsing = false
    private var activeRefreshProfileKey: String? = null
    private var batchRefreshJob: kotlinx.coroutines.Job? = null

    /** 首页解析进度监听（解析期间显示通道状态，onDestroy 兜底移除） */
    private var parseProgressListener: ((String) -> Unit)? = null

    /**
     * 已经触发过自动下载的剪贴板内容（持久化，避免同一条链接反复下载）。
     * 只在「真正从其他 App 切回 / 冷启动」时检查一次剪贴板，
     * 通知栏下拉上滑等瞬时焦点变化不会触发。
     */
    private val consumedClips = mutableSetOf<String>()

    /** 标记：App 刚从后台回到前台，需要做一次剪贴板检查（onStart 置位，检查后置 false） */
    private var pendingClipboardCheck = false

    /** 首次启动串行授权：通知弹窗结束后接着弹媒体授权 */
    private var pendingStoragePrompt = false

    /**
     * 进程级前后台观察者。必须存字段并在 onDestroy 移除——
     * ProcessLifecycleOwner 与进程同寿，匿名注册不移除的话，
     * 每次 Activity 重建（切主题/旋转）就泄漏一个完整 Activity 实例
     */
    private val processObserver = object : DefaultLifecycleObserver {
        override fun onStart(owner: LifecycleOwner) {
            pendingClipboardCheck = true
        }
    }

    private val notificationPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        if (!granted) {
            Toast.makeText(this, "通知权限被拒绝，下载完成时不会有提醒", Toast.LENGTH_LONG).show()
        }
        refreshPermissionStatus()
        if (pendingStoragePrompt) {
            pendingStoragePrompt = false
            requestStoragePermissions()
        }
    }

    private val storagePermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { results ->
        if (results.values.any { !it }) {
            Toast.makeText(this, "需要存储权限才能保存文件", Toast.LENGTH_LONG).show()
        }
        // 授权结果返回后立刻刷新设置页状态
        refreshPermissionStatus()
    }

    /** 迁移时系统删除确认框的返回：用户可能全选 / 部分勾选 / 取消，统一按「公共目录还剩什么」如实汇报 */
    private val leftoverDeleteLauncher = registerForActivityResult(
        ActivityResultContracts.StartIntentSenderForResult()
    ) { _ -> onLeftoverDeleteFinished() }

    /** 应用锁设置 / 验证流程的结果回调：按最终偏好刷新开关与说明文案 */
    private val lockLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { _ ->
        if (::binding.isInitialized) {
            val s = binding.viewSettings
            val enabled = prefs.isAppLockEnabled()
            if (s.switchAppLock.isChecked != enabled) s.switchAppLock.isChecked = enabled
            refreshAppLockUi()
        }
    }

    override fun attachBaseContext(newBase: android.content.Context) {
        super.attachBaseContext(AppearanceManager.wrap(newBase))
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // 外观：色板 / 纯黑必须在视图 inflate 之前叠加（AppCompat 在 onCreate 里会重设主题）
        AppearanceManager.applyToActivity(this)
        binding = ActivityMainBinding.inflate(layoutInflater)
        setContentView(binding.root)

        // 恢复「通知弹窗后待弹媒体授权」标志：权限弹窗期间旋转/切主题重建时，
        // 新实例 pendingStoragePrompt 默认 false 会让首次串行授权静默中断
        pendingStoragePrompt = savedInstanceState?.getBoolean(KEY_PENDING_STORAGE_PROMPT) ?: false

        prefs = PreferencesManager(this)
        consumedClips.addAll(prefs.getConsumedClips())

        // 作品库的适配器要先建好：底部导航恢复到「作品库」页签时会立刻刷新它
        setupLibrary()
        // 评论补齐过程中每完成一个任务就刷新作品库的「评 N」角标。
        // 8 路并行时小作品一个接一个完成，每次都强刷会把界面线程刷爆（点击要等好几秒才响应），
        // 所以合并成最多每 2 秒刷一次
        commentDoneListener = { event ->
            if (event.archive != null) {
                uiHandler.removeCallbacks(libraryRefreshAfterComments)
                uiHandler.postDelayed(libraryRefreshAfterComments, 2000L)
            }
        }
        com.clipdownloader.download.CommentArchiveQueue.get(this)
            .addCompletionListener(commentDoneListener!!)
        // 后台补齐评论（下载后把所有没评论的作品排队慢速补齐）；监听等设置页建好后再挂
        commentBackfill = com.clipdownloader.download.CommentBackfill.get(this)
        setupBottomNav()
        setupHome()
        setupDownloads()
        setupProfileDownloads()
        setupSettings()
        backfillListener = { scheduleBackfillRender() }
        commentBackfill?.addListener(backfillListener!!)
        commentStateListener = { scheduleBackfillRender() }
        com.clipdownloader.download.CommentArchiveQueue.get(this).addStateListener(commentStateListener!!)
        requestPermissions()

        // 监听进程级前后台切换：只在真正从后台回到前台时标记一次剪贴板检查，
        // 通知栏下拉/上滑、Dialog 关闭等瞬时焦点变化不会置位
        ProcessLifecycleOwner.get().lifecycle.addObserver(processObserver)
        // 冷启动也算一次前台进入
        pendingClipboardCheck = true

        // 分享入口（ShareActivity）带 EXTRA_TEXT 过来时处理
        handleShareIntent(intent)
    }

    // ==================== 底部导航 ====================

    private fun setupBottomNav() {
        binding.bottomNav.setOnItemSelectedListener { item ->
            currentTabId = item.itemId
            when (item.itemId) {
                R.id.nav_home -> showTab(binding.viewHome.root, "剪贴板下载器", "")
                R.id.nav_downloads -> {
                    showTab(binding.viewDownloads.root, "下载", "查看进度与记录")
                    refreshDownloadsList()
                }
                R.id.nav_profile -> {
                    showTab(binding.viewProfile.root, "主页下载", "博主作品批量下载")
                    refreshDownloadsList()
                }
                R.id.nav_library -> {
                    showTab(binding.viewLibrary.root, "作品库", "按博主浏览已下载的作品，可搜索")
                    refreshLibrary(force = true)
                }
                R.id.nav_settings -> showTab(binding.viewSettings.root, "设置", "基础配置与平台管理")
            }
            true
        }
        // 恢复上次所在 Tab（切主题重建后停留在原页面，而不是跳回首页）
        if (currentTabId != binding.bottomNav.selectedItemId) {
            binding.bottomNav.selectedItemId = currentTabId // 触发 listener 完成切换
        } else {
            showTab(binding.viewHome.root, "剪贴板下载器", "")
        }
    }

    private fun showTab(view: View, title: String, subtitle: String) {
        val targets = listOf(
            binding.viewHome.root,
            binding.viewDownloads.root,
            binding.viewProfile.root,
            binding.viewLibrary.root,
            binding.viewSettings.root
        )
        val incoming = view
        val useSlide = prefs.getTabAnimation() == 1
        targets.forEach { target ->
            if (target === incoming) {
                if (target.visibility != View.VISIBLE) {
                    target.alpha = 0f
                    target.visibility = View.VISIBLE
                    if (useSlide) {
                        target.translationX = dp(24f).toFloat()
                        target.animate().alpha(1f).translationX(0f)
                            .setDuration(220L)
                            .setInterpolator(android.view.animation.DecelerateInterpolator())
                            .start()
                    } else {
                        target.animate().alpha(1f)
                            .setDuration(180L)
                            .start()
                    }
                }
            } else {
                target.animate().cancel()
                target.alpha = 1f
                target.translationX = 0f
                target.visibility = View.GONE
            }
        }
        binding.toolbar.title = title
        binding.toolbar.subtitle = subtitle
    }

    // ==================== 首页 ====================

    private fun setupHome() {
        binding.viewHome.btnPaste.setOnClickListener {
            try {
                val text = readClipboard()
                if (text.isNullOrBlank()) {
                    Toast.makeText(this, "剪贴板为空", Toast.LENGTH_SHORT).show()
                } else {
                    binding.viewHome.editLink.setText(text)
                    binding.viewHome.editLink.setSelection(text.length)
                    Toast.makeText(this, "已读取剪贴板内容", Toast.LENGTH_SHORT).show()
                }
            } catch (e: Exception) {
                // Android 12+ 偶发窗口失焦时读取剪贴板抛 SecurityException
                Toast.makeText(this, "读取剪贴板失败：${e.message}", Toast.LENGTH_LONG).show()
            }
        }

        // 解析：只解析不下载，结果显示在下方列表里供勾选
        binding.viewHome.btnParse.setOnClickListener {
            val text = binding.viewHome.editLink.text?.toString()?.trim().orEmpty()
            if (text.isEmpty()) {
                Toast.makeText(this, "请先粘贴分享链接或文本", Toast.LENGTH_SHORT).show()
                return@setOnClickListener
            }
            parseAndShowInline(text)
        }

        // 下载：下载勾选中的解析结果（视频直链已按当前所选画质替换）
        binding.viewHome.btnDownload.setOnClickListener {
            val selected = pickAdapter.getChecked()
            if (selected.isEmpty()) {
                Toast.makeText(this, "请先点「解析」，并勾选要下载的作品", Toast.LENGTH_SHORT).show()
                return@setOnClickListener
            }
            Toast.makeText(this, "开始下载 ${selected.size} 个媒体", Toast.LENGTH_SHORT).show()
            binding.bottomNav.selectedItemId = R.id.nav_downloads
            downloadManager.enqueueMediaList(
                selected,
                homeParsedPlatform ?: com.clipdownloader.model.Platform.OTHER,
                homeParsedText
            )
            refreshDownloadsList()
        }

        // 全选/全不选（作品级）
        binding.viewHome.btnParsedAll.setOnClickListener {
            pickAdapter.setAll(pickAdapter.checkedGroupCount() != pickAdapter.groupCount())
        }
        // 音乐条目默认勾不勾，跟设置里的「保存图集背景音乐」走
        pickAdapter.musicCheckedByDefault = { prefs.isSaveBgm() }

        binding.viewHome.recyclerParsed.layoutManager = LinearLayoutManager(this)
        binding.viewHome.recyclerParsed.adapter = pickAdapter
        binding.viewHome.recyclerParsed.isNestedScrollingEnabled = false

        // 首次进入顺手把剪贴板里东西填到输入框（不自动下载，让用户确认）
        val cached = readClipboard()
        if (!cached.isNullOrBlank() && PlatformParser.extractUrl(cached) != null) {
            binding.viewHome.editLink.setText(cached)
        }
    }

    private fun readClipboard(): String? {
        return try {
            val cm = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
            val clip = cm.primaryClip ?: return null
            if (clip.itemCount <= 0) return null
            clip.getItemAt(0)?.coerceToText(this)?.toString()?.trim()
        } catch (e: Exception) {
            null
        }
    }

    /**
     * 解析并把结果显示在首页内嵌列表里供勾选下载（手动粘贴 / 分享面板进来共用）。
     * 分享进来的链接先填进输入框，再走和点「解析」完全一样的流程，不弹窗。
     */
    private fun parseAndShowInline(text: String) {
        scope.launch {
            val platform = withContext(Dispatchers.IO) { PlatformParser.detectPlatform(text) }
            if (platform == null) {
                Toast.makeText(this@MainActivity, "未识别到支持的平台链接", Toast.LENGTH_SHORT).show()
                return@launch
            }
            Toast.makeText(this@MainActivity, "正在解析 ${platform.displayName} 链接…", Toast.LENGTH_SHORT).show()

            // 解析状态行：显示每个解析通道的尝试与结果（保留最近几条）
            val statusLines = ArrayDeque<String>()
            binding.viewHome.tvParseStatus.visibility = View.VISIBLE
            binding.viewHome.tvParseStatus.text = "开始解析…"
            val listener: (String) -> Unit = { line ->
                statusLines.addLast(line)
                while (statusLines.size > 8) statusLines.removeFirst()
                binding.viewHome.tvParseStatus.text = statusLines.joinToString("\n")
            }
            downloadManager.addParseProgressListener(listener)
            parseProgressListener = listener
            val media = withContext(Dispatchers.IO) {
                try {
                    downloadManager.parseOnce(text, platform, withQualities = true)
                } catch (e: Exception) {
                    com.clipdownloader.util.LogFile.e("MainActivity", "parseOnce 异常", e)
                    emptyList()
                }
            }
            downloadManager.removeParseProgressListener(listener)
            com.clipdownloader.util.LogFile.d("MainActivity", "首页解析返回：${media.size} 个媒体")
            if (media.isEmpty()) {
                val err = downloadManager.lastParseError
                if (err.isNotBlank()) {
                    android.app.AlertDialog.Builder(this@MainActivity)
                        .setTitle("解析失败 · 通道明细")
                        .setMessage(err)
                        .setPositiveButton("知道了", null)
                        .show()
                } else {
                    Toast.makeText(this@MainActivity, "解析失败，未能获取媒体", Toast.LENGTH_LONG).show()
                }
                return@launch
            }
            homeParsedPlatform = platform
            homeParsedText = text
            pickAdapter.submitList(media)
            setupQualitySlider(media)
            binding.viewHome.cardParsed.visibility = View.VISIBLE
            binding.viewHome.tvParsedTitle.text =
                "解析到 ${pickAdapter.groupCount()} 个作品 · 共 ${media.size} 个媒体 · 勾选要下载的"
        }
    }

    /**
     * 画质选择滑块：选项 = 本次解析全部视频画质档标签并集（高度升序，左低右高），
     * 默认最高档；切换时各作品左上角体积与媒体行画质/体积即时跟随。
     * 单档/无画质信息时隐藏滑块，视频按各自最高档下载。
     */
    private fun setupQualitySlider(media: List<com.clipdownloader.model.ParsedMedia>) {
        val h = binding.viewHome
        val labels = media.flatMap { it.qualities }.map { it.label }
            .distinct()
            .sortedBy { com.clipdownloader.model.MediaQuality.heightOf(it) }
        if (labels.size < 2) {
            h.layoutQuality.visibility = View.GONE
            pickAdapter.setSelectedQuality(null)
            return
        }
        h.layoutQuality.visibility = View.VISIBLE
        h.sliderQuality.clearOnChangeListeners()
        h.sliderQuality.valueFrom = 0f
        h.sliderQuality.valueTo = (labels.size - 1).toFloat()
        h.sliderQuality.value = (labels.size - 1).toFloat()
        h.sliderQuality.setLabelFormatter { idx -> labels[idx.toInt()] }
        h.tvQualityLabel.text = labels.last()
        pickAdapter.setSelectedQuality(labels.last())
        h.sliderQuality.addOnChangeListener { _, value, _ ->
            val label = labels[value.toInt()]
            h.tvQualityLabel.text = label
            pickAdapter.setSelectedQuality(label)
        }
    }

    /**
     * 处理一条分享/剪贴板文本：
     * - 博主主页链接 → 一律转到「主页下载」栏目粘贴框解析（主页视频只在那里下载）
     * - 普通作品 + preview=false（剪贴板自动）→ 直接全量下载
     * - 普通作品 + preview=true（分享面板）→ 首页填入输入框解析勾选
     */
    fun startDownload(text: String, preview: Boolean = false) {
        scope.launch {
            val platform = withContext(Dispatchers.IO) {
                PlatformParser.detectPlatform(text)
            }
            if (platform == null) {
                Toast.makeText(this@MainActivity, "未识别到支持的平台链接", Toast.LENGTH_SHORT).show()
                return@launch
            }
            // 博主主页链接 → 「主页下载」栏目（粘贴框解析后手动下载）。
            // 主页短链（v.douyin.com 等）要先跟随重定向才能识别，否则会被当成单个作品
            val profile = withContext(Dispatchers.IO) {
                PlatformParser.detectProfile(text)
                    ?: if (PlatformParser.extractUrl(text)?.let { PlatformParser.isShortLink(it) } == true) {
                        resolveProfileLink(text)
                    } else {
                        null
                    }
            }
            if (profile != null && profile.first == platform) {
                binding.bottomNav.selectedItemId = R.id.nav_profile
                binding.viewProfile.editProfileLink.setText(text)
                binding.viewProfile.editProfileLink.setSelection(text.length)
                parseAndShowProfile(text)
                return@launch
            }

            if (!preview) {
                // 自动路径：直接全量下载
                Toast.makeText(this@MainActivity, "开始解析 ${platform.displayName} 链接…", Toast.LENGTH_SHORT).show()
                binding.bottomNav.selectedItemId = R.id.nav_downloads
                downloadManager.enqueue(text, platform)
                runOnUiThread { refreshDownloadsList() }
                return@launch
            }

            // 手动路径（分享进来）：回到首页，把链接填进输入框，内嵌列表勾选，不弹窗
            binding.bottomNav.selectedItemId = R.id.nav_home
            binding.viewHome.editLink.setText(text)
            binding.viewHome.editLink.setSelection(text.length)
            parseAndShowInline(text)
        }
    }

    // ==================== 分享入口 ====================

    private fun handleShareIntent(intent: Intent?) {
        if (intent?.action != Intent.ACTION_SEND) return
        val text = intent.getStringExtra(Intent.EXTRA_TEXT)
            ?: intent.getCharSequenceExtra(Intent.EXTRA_TEXT)?.toString()
            ?: return
        if (text.isBlank()) return
        // 消费掉这个 intent：旋转/切主题导致 Activity 重建时 onCreate 会再次拿到
        // 同一个 ACTION_SEND，不清掉会重复解析、冲掉用户已勾选的状态
        intent.action = null
        scope.launch {
            startDownload(text.trim(), preview = true)
        }
    }

    override fun onNewIntent(intent: Intent?) {
        super.onNewIntent(intent)
        handleShareIntent(intent)
    }

    // ==================== 下载页 ====================

    private fun setupDownloads() {
        downloadsAdapter = DownloadsAdapter(
            onCancel = { batch -> downloadManager.cancelBatch(batch.batchId) },
            onRemoveBatch = { batch ->
                downloadManager.removeBatch(batch.batchId)
                refreshDownloadsList()
            },
            onRemoveRecord = { record ->
                recordStore.remove(record.batchId)
                // 同批次的已完成条目一并移除，避免记录删除后批次条目重新顶上来
                downloadManager.removeBatch(record.batchId)
                refreshDownloadsList()
            },
            onOpenFile = { path -> openFile(path) },
            onOpenFolder = { path -> openFolder(path) },
            onRedownload = { record -> showRedownloadDialog(record) }
        )

        binding.viewDownloads.recyclerDownloads.layoutManager = LinearLayoutManager(this)
        binding.viewDownloads.recyclerDownloads.adapter = downloadsAdapter
        // 批量条→历史记录条换绑、插入删除时关闭交叉淡入动画，
        // 否则条目切换看起来在反复闪烁
        (binding.viewDownloads.recyclerDownloads.itemAnimator as? androidx.recyclerview.widget.DefaultItemAnimator)
            ?.supportsChangeAnimations = false

        batchListener = { _ ->
            runOnUiThread { scheduleListRefresh() }
        }
        downloadManager.addBatchListener(batchListener!!)

        recordListener = { runOnUiThread { scheduleListRefresh() } }
        recordStore.addListener(recordListener!!)

        // 只清普通下载记录（主页下载记录在「主页下载」栏目里单独清）
        binding.viewDownloads.btnClearHistory.setOnClickListener {
            recordStore.getRecords().filter { !it.isProfile }.forEach { recordStore.remove(it.batchId) }
            downloadManager.getBatches().filter { !it.isActive && !it.isProfile }
                .forEach { downloadManager.removeBatch(it.batchId) }
            refreshDownloadsList()
            Toast.makeText(this, "已清空历史记录", Toast.LENGTH_SHORT).show()
        }

        // 只清普通下载里失败的记录与批次
        binding.viewDownloads.btnClearFailed.setOnClickListener {
            val failed = recordStore.getRecords().filter { !it.isProfile && !it.success }
            if (failed.isEmpty()) {
                Toast.makeText(this, "没有失败记录", Toast.LENGTH_SHORT).show()
                return@setOnClickListener
            }
            failed.forEach { recordStore.remove(it.batchId) }
            downloadManager.getBatches().filter { !it.isActive && !it.isProfile }
                .filter { b -> failed.any { it.batchId == b.batchId } }
                .forEach { downloadManager.removeBatch(it.batchId) }
            refreshDownloadsList()
            Toast.makeText(this, "已清除 ${failed.size} 条失败记录", Toast.LENGTH_SHORT).show()
        }
    }

    /** 「主页下载」栏目：粘贴框解析（共N/成功M/总大小+画质滑块）→ 下载；下方含「已下载的博主」快捷拉新与历史记录 */
    private fun setupProfileDownloads() {
        // 首次升级自动把历史主页下载记录迁移到「已下载的博主」（仅执行一次，用户移出的不会复活）
        savedProfileStore.seedFromRecordsIfFirstRun(recordStore.getRecords())

        savedProfilesAdapter = SavedProfilesAdapter(
            onRefresh = { profile -> refreshSavedProfile(profile, forceFullScan = false) },
            onFullRescan = { profile -> refreshSavedProfile(profile, forceFullScan = true) },
            onManualParse = { profile ->
                val url = profile.profileUrl
                binding.viewProfile.editProfileLink.setText(url)
                binding.viewProfile.editProfileLink.setSelection(url.length)
                binding.viewProfile.scrollProfile.smoothScrollTo(0, 0)
                parseAndShowProfile(url)
            },
            onRemove = { profile ->
                savedProfileStore.remove(profile.key)
                Toast.makeText(this, "已移出 ${profile.author.ifBlank { profile.profileId }}", Toast.LENGTH_SHORT).show()
            },
            onCopyLink = { profile ->
                val cm = getSystemService(Context.CLIPBOARD_SERVICE) as android.content.ClipboardManager
                cm.setPrimaryClip(android.content.ClipData.newPlainText("主页链接", profile.profileUrl))
                Toast.makeText(this, "已复制 ${profile.author.ifBlank { profile.profileId }} 的主页链接", Toast.LENGTH_SHORT).show()
            }
        )
        binding.viewProfile.recyclerSavedProfiles.layoutManager = LinearLayoutManager(this)
        binding.viewProfile.recyclerSavedProfiles.adapter = savedProfilesAdapter
        (binding.viewProfile.recyclerSavedProfiles.itemAnimator as? androidx.recyclerview.widget.DefaultItemAnimator)
            ?.supportsChangeAnimations = false
        binding.viewProfile.btnRefreshAllProfiles.setOnClickListener { startOrStopRefreshAllProfiles() }

        savedProfilesListener = { list ->
            savedProfilesAdapter.submitList(list)
            binding.viewProfile.cardSavedProfiles.visibility =
                if (list.isEmpty()) View.GONE else View.VISIBLE
            binding.viewProfile.tvSavedProfilesTitle.text =
                if (list.isEmpty()) "已下载的博主" else "已下载的博主 · ${list.size}"
            syncProfileRefreshUi()
        }
        savedProfileStore.addListener(savedProfilesListener!!)

        profileAdapter = DownloadsAdapter(
            onCancel = { batch -> downloadManager.cancelBatch(batch.batchId) },
            onRemoveBatch = { batch ->
                downloadManager.removeBatch(batch.batchId)
                refreshDownloadsList()
            },
            onRemoveRecord = { record ->
                recordStore.remove(record.batchId)
                downloadManager.removeBatch(record.batchId)
                refreshDownloadsList()
            },
            onOpenFile = { path -> openFile(path) },
            onOpenFolder = { path -> openFolder(path) },
            onRedownload = { record -> showRedownloadDialog(record) },
            onRefreshProfile = { record -> refreshFromHistoryRecord(record) }
        )

        binding.viewProfile.recyclerDownloads.layoutManager = LinearLayoutManager(this)
        binding.viewProfile.recyclerDownloads.adapter = profileAdapter
        (binding.viewProfile.recyclerDownloads.itemAnimator as? androidx.recyclerview.widget.DefaultItemAnimator)
            ?.supportsChangeAnimations = false

        // 剪贴板填入
        binding.viewProfile.btnProfilePaste.setOnClickListener {
            try {
                val text = readClipboard()
                if (text.isNullOrBlank()) {
                    Toast.makeText(this, "剪贴板为空", Toast.LENGTH_SHORT).show()
                } else {
                    binding.viewProfile.editProfileLink.setText(text)
                    binding.viewProfile.editProfileLink.setSelection(text.length)
                    Toast.makeText(this, "已读取剪贴板内容", Toast.LENGTH_SHORT).show()
                }
            } catch (e: Exception) {
                Toast.makeText(this, "读取剪贴板失败：${e.message}", Toast.LENGTH_LONG).show()
            }
        }

        // 解析：拉主页作品列表 + 逐作解析（带画质档与体积），显示汇总与滑块
        binding.viewProfile.btnProfileParse.setOnClickListener {
            val text = binding.viewProfile.editProfileLink.text?.toString()?.trim().orEmpty()
            if (text.isEmpty()) {
                Toast.makeText(this, "请先粘贴博主主页链接", Toast.LENGTH_SHORT).show()
                return@setOnClickListener
            }
            parseAndShowProfile(text)
        }

        // 下载：按当前所选画质下载全部解析成功的作品。多个博主时**按博主分别入队**，
        // 每个博主仍是独立批次（子目录、已保存博主、评论批量闸门的行为与逐个粘贴一致），
        // 批次与批次之间留随机间隔，避免同时起多个下载
        binding.viewProfile.btnProfileDownload.setOnClickListener {
            val groups = profileGroups
            if (groups.isEmpty()) {
                Toast.makeText(this, "请先点「解析」获取主页作品", Toast.LENGTH_SHORT).show()
                return@setOnClickListener
            }
            val selected = profileSelectedLabel
            val totalWorks = groups.sumOf { it.works.size }
            val who = if (groups.size == 1) groups[0].author else "${groups.size} 位博主"
            Toast.makeText(this, "开始下载 $who 的 $totalWorks 个作品", Toast.LENGTH_SHORT).show()
            scope.launch {
                for ((idx, g) in groups.withIndex()) {
                    val works = g.works.map { MediaPickAdapter.applyQuality(it, selected) }
                    val newCount = g.successWorks
                    val canMarkComplete = g.fetchComplete
                    val savedKey = SavedProfiles.keyOf(g.platform, g.profileId, g.canonicalUrl)
                    savedProfileStore.upsert(
                        SavedProfiles.withIdentity(
                            SavedProfile(
                                platform = g.platform,
                                profileId = g.profileId,
                                profileUrl = g.canonicalUrl,
                                author = g.author,
                                avatarUrl = g.avatar,
                                lastCheckedAt = System.currentTimeMillis(),
                                lastTotalWorks = g.totalWorks,
                                completeFetch = false,
                                lastStatus = "下载中（新增 ${g.works.size} 个）"
                            ),
                            savedProfileStore.findByKey(savedKey),
                            g.identity
                        )
                    )
                    downloadManager.enqueueProfileWorks(
                        works, g.platform, g.canonicalUrl, g.author, g.avatar, profileId = g.profileId
                    ) { allOk ->
                        if (allOk && canMarkComplete) {
                            savedProfileStore.markCompleteFetch(savedKey, "最近新增 $newCount 个")
                        } else if (allOk) {
                            savedProfileStore.updateStatus(savedKey, "最近新增 $newCount 个")
                        } else {
                            savedProfileStore.resetCompleteFetch(savedKey, "上次下载未全部成功")
                        }
                    }
                    // 博主与博主之间留随机间隔：不把多个主页的下载叠在一起
                    if (idx < groups.lastIndex) {
                        kotlinx.coroutines.delay(CommentGuard.jitterMs(2500L, 4500L))
                    }
                }
            }
            refreshDownloadsList()
        }

        // 抖音登录态：游客只能拿到博主的最新作品，登录后作品接口才允许翻页
        binding.viewProfile.btnDouyinLogin.setOnClickListener {
            if (DouyinWebCookieSeeder.isLoggedIn(DouyinWebCookieSeeder.currentCookie())) {
                android.app.AlertDialog.Builder(this)
                    .setTitle("退出抖音登录")
                    .setMessage("退出后只能以游客身份获取抖音博主的最新作品，确定退出？")
                    .setNegativeButton("取消", null)
                    .setPositiveButton("退出") { _, _ ->
                        DouyinWebCookieSeeder.clear(this) {
                            Toast.makeText(this, "已退出抖音登录", Toast.LENGTH_SHORT).show()
                            refreshDouyinLoginButton()
                        }
                    }
                    .show()
            } else {
                DouyinLoginDialog.show(this) { refreshDouyinLoginButton() }
            }
        }
        refreshDouyinLoginButton()

        // 强制重下入参（forceRedownload/overwriteExisting）只由设置页两个开关 +
        // 记录卡片「重下」按钮驱动；主页下载栏不设独立强制重下入口

        binding.viewProfile.btnClearHistory.setOnClickListener {
            recordStore.getRecords().filter { it.isProfile }.forEach { recordStore.remove(it.batchId) }
            downloadManager.getBatches().filter { !it.isActive && it.isProfile }
                .forEach { downloadManager.removeBatch(it.batchId) }
            refreshDownloadsList()
            Toast.makeText(this, "已清空主页下载记录", Toast.LENGTH_SHORT).show()
        }

        // 只清主页下载里失败的记录与批次
        binding.viewProfile.btnClearFailed.setOnClickListener {
            val failed = recordStore.getRecords().filter { it.isProfile && !it.success }
            if (failed.isEmpty()) {
                Toast.makeText(this, "没有失败记录", Toast.LENGTH_SHORT).show()
                return@setOnClickListener
            }
            failed.forEach { recordStore.remove(it.batchId) }
            downloadManager.getBatches().filter { !it.isActive && it.isProfile }
                .filter { b -> failed.any { it.batchId == b.batchId } }
                .forEach { downloadManager.removeBatch(it.batchId) }
            refreshDownloadsList()
            Toast.makeText(this, "已清除 ${failed.size} 条失败记录", Toast.LENGTH_SHORT).show()
        }
    }

    /** 抖音登录入口按钮文案随登录态变化 */
    private fun refreshDouyinLoginButton() {
        binding.viewProfile.btnDouyinLogin.text =
            if (DouyinWebCookieSeeder.isLoggedIn(DouyinWebCookieSeeder.currentCookie())) "已登录抖音 · 退出登录"
            else "登录抖音（获取全部作品）"
    }

    /** 记录卡片「重下」（仅失败记录显示）：直接重新解析下载，覆盖与否由设置开关决定，不弹窗 */
    private fun showRedownloadDialog(record: DownloadRecord) {
        downloadManager.enqueueRedownload(record)
        refreshDownloadsList()
    }

    /**
     * 「主页下载」栏解析主页链接：支持 B站 / 抖音 / 快手（含 b23.tv、v.douyin.com、
     * v.kuaishou.com 等短链，自动展开）。拉作品列表（跳过已下载的），补齐直链与体积，
     * 完成后显示「共N/成功M/总大小」与画质滑块。
     *
     * 支持一次粘贴**多个**主页链接（换行 / 空格 / 逗号分隔的整段分享文案都能拆开）。
     * 为避免风控：链接展开、主页列表拉取、逐作解析全部**串行**，相邻请求之间留随机间隔，
     * 总请求数与逐个粘贴完全相同；某个博主失败或某个链接不是主页，不影响其余的，最后统一列出。
     */
    private fun parseAndShowProfile(text: String) {
        if (profileParsing || batchRefreshJob?.isActive == true) {
            Toast.makeText(this, "正在解析主页作品，请稍候", Toast.LENGTH_SHORT).show()
            return
        }
        scope.launch {
            val h = binding.viewProfile
            h.tvProfileStatus.visibility = View.VISIBLE
            h.tvProfileStatus.text = "正在识别主页链接…"

            // 1) 拆出全部链接；短链逐个串行展开（每个之间随机停顿），不做并发
            val urls = PlatformParser.extractUrls(text)
            if (urls.isEmpty()) {
                h.tvProfileStatus.text = "未识别到链接"
                Toast.makeText(this@MainActivity, "未识别到博主主页链接（支持 B站 / 抖音 / 快手的主页地址或分享短链）", Toast.LENGTH_LONG).show()
                return@launch
            }
            profileParsing = true
            syncProfileRefreshUi()
            val issues = mutableListOf<String>()
            // key = 平台:主页ID；value = (平台, 主页ID, 规范主页地址)
            val resolved = LinkedHashMap<String, Triple<Platform, String, String>>()
            for ((idx, url) in urls.withIndex()) {
                h.tvProfileStatus.text =
                    if (urls.size > 1) "正在识别主页链接 ${idx + 1}/${urls.size}…（共 ${urls.size} 个）"
                    else "正在识别主页链接…"
                val profile = withContext(Dispatchers.IO) { resolveProfileLink(url) }
                if (profile == null) {
                    // 不是主页（单作品链接、已失效短链或别的网站）：记下来，最后统一提示
                    issues.add("第 ${idx + 1} 个不是主页链接或已失效，已跳过：${shortenUrl(url)}")
                } else {
                    val key = SavedProfiles.keyOf(profile.first, profile.second, "")
                    if (resolved.containsKey(key)) {
                        // 同一个博主贴了两遍只解析一次
                        issues.add("第 ${idx + 1} 个与前面的链接是同一个博主，已合并")
                    } else {
                        val canonical = SavedProfiles.canonicalUrl(profile.first, profile.second)
                        resolved[key] = Triple(profile.first, profile.second, canonical.ifBlank { url })
                    }
                }
                // 短链展开之间留随机间隔（最后一个之后不用等）
                if (idx < urls.lastIndex && PlatformParser.isShortLink(url)) {
                    kotlinx.coroutines.delay(CommentGuard.jitterMs(800L, 1600L))
                }
            }
            if (resolved.isEmpty()) {
                profileParsing = false
                syncProfileRefreshUi()
                h.tvProfileStatus.text = issues.joinToString("\n").ifBlank { "未识别到博主主页链接" }
                Toast.makeText(
                    this@MainActivity,
                    "粘贴的 ${urls.size} 个链接里没有可用的主页链接（支持 B站 / 抖音 / 快手的主页地址或分享短链）",
                    Toast.LENGTH_LONG
                ).show()
                return@launch
            }

            // 状态行：解析计数 + 最近几条通道明细
            val statusLines = ArrayDeque<String>()
            fun renderStatus(counter: String?) {
                h.tvProfileStatus.text = buildString {
                    counter?.let { append(it).append('\n') }
                    statusLines.takeLast(4).forEach { append(it).append('\n') }
                }.trim()
            }
            val listener: (String) -> Unit = { line ->
                statusLines.addLast(line)
                while (statusLines.size > 8) statusLines.removeFirst()
                renderStatus(null)
            }
            downloadManager.addParseProgressListener(listener)

            val doneIds = prefs.getBloggerDone()
            val existingMarkers = withContext(Dispatchers.IO) { downloadManager.existingMarkers() }
            val groups = mutableListOf<ProfileDownloadGroup>()
            var totalWorksAll = 0
            var skippedWorksAll = 0
            try {
                // 2) 博主逐个拉列表：串行 + 随机间隔，单个失败不连坐
                for ((idx, entry) in resolved.entries.withIndex()) {
                    val (platform, resolvedId, canonicalUrl) = entry.value
                    val label = if (resolved.size > 1) "[${idx + 1}/${resolved.size}] " else ""
                    renderStatus("正在获取 ${label}${platform.displayName} 主页作品列表…")
                    val fetched = fetchProfileListing(platform, resolvedId, isWorkKnown = null) { msg ->
                        renderStatus(label + msg)
                    }
                    val listing = fetched.listing
                    if (listing == null) {
                        val hint = fetched.error.ifBlank { "接口风控，请稍后重试或更换网络" }
                        issues.add("${shortenUrl(canonicalUrl)}：获取${platform.displayName}主页列表失败（$hint）")
                        continue
                    }

                    // 增量：跳过已下载过的作品（记录 + 本地文件夹双保险）
                    val todo = listing.videos.filter {
                        it.mediaId !in doneIds && downloadManager.workMarkerOf(it) !in existingMarkers
                    }
                    val workCount = listing.videos.map { profileWorkKeyOf(it) }.distinct().size
                    totalWorksAll += maxOf(listing.total, workCount)
                    skippedWorksAll += workCount - todo.map { profileWorkKeyOf(it) }.distinct().size
                    val fetchComplete = !listing.guestLimited && !listing.truncated
                    val guestLimited = platform == Platform.DOUYIN && listing.guestLimited
                    // 第一次把博主存进列表时就记下抖音号，之后才能发现他改号
                    val identity = douyinIdentity(platform, resolvedId, listing.author, listing.authorUid)

                    // 这个博主没有新作品：记入已保存博主，不进入待下载列表
                    if (todo.isEmpty()) {
                        val guestHint = if (guestLimited) "·游客" else ""
                        savedProfileStore.upsert(
                            SavedProfiles.withIdentity(
                                SavedProfile(
                                    platform = platform,
                                    profileId = resolvedId,
                                    profileUrl = canonicalUrl,
                                    author = listing.author,
                                    avatarUrl = listing.avatar,
                                    lastCheckedAt = System.currentTimeMillis(),
                                    lastTotalWorks = maxOf(listing.total, workCount),
                                    completeFetch = fetchComplete,
                                    lastStatus = "已是最新$guestHint"
                                ),
                                savedProfileStore.findByKey(SavedProfiles.keyOf(platform, resolvedId, canonicalUrl)),
                                identity
                            )
                        )
                        issues.add("${listing.author}：没有新作品（已下载 $workCount 个）")
                        continue
                    }

                    renderStatus("${label}${listing.author}：解析作品 0/${todo.size}")
                    // 逐作补齐：列表已带直链的直接用；缺直链的走 DownloadManager.parseProfileWorks
                    //（该平台全部可用通道轮换 + 失败自动重试 + 风控指数退避，串行推进）
                    val (expandedList, successCount) = downloadManager.parseProfileWorks(todo, platform) { attempted, ok, total ->
                        scope.launch { renderStatus("${label}${listing.author}：解析作品 $attempted/$total · 成功 $ok") }
                    }
                    // 有直链但缺体积的（快手 photoUrl 等）并行 HEAD 探测补齐
                    val works = withContext(Dispatchers.IO) { downloadManager.probeSizes(expandedList) }
                    if (works.isEmpty()) {
                        issues.add("${listing.author}：${todo.size} 个作品全部解析失败")
                        continue
                    }
                    groups.add(
                        ProfileDownloadGroup(
                            platform = platform,
                            profileId = resolvedId,
                            canonicalUrl = canonicalUrl,
                            author = listing.author,
                            avatar = listing.avatar,
                            works = works,
                            successWorks = successCount,
                            totalWorks = maxOf(listing.total, workCount),
                            fetchComplete = fetchComplete,
                            guestLimited = guestLimited,
                            identity = identity
                        )
                    )
                    // 博主与博主之间留随机间隔，避免连续拉多个主页触发风控
                    if (idx < resolved.size - 1) {
                        renderStatus("防风控间隔等待中…")
                        kotlinx.coroutines.delay(CommentGuard.jitterMs(2500L, 4500L))
                    }
                }
            } finally {
                downloadManager.removeParseProgressListener(listener)
            }

            // 3) 汇总结果（单链接时只有一组，行为与之前一致）
            profileGroups = groups
            profileParseIssues = issues
            profileWorks = groups.flatMap { it.works }
            profileSuccessWorks = groups.sumOf { it.successWorks }
            profileTotalWorks = totalWorksAll
            profileSkippedWorks = skippedWorksAll
            val first = groups.firstOrNull()
            profilePlatform = first?.platform
            profileId = first?.profileId.orEmpty()
            profileText = first?.canonicalUrl.orEmpty()
            profileAuthor = first?.author.orEmpty()
            profileAvatar = first?.avatar.orEmpty()
            profileFetchComplete = groups.isNotEmpty() && groups.all { it.fetchComplete }
            val issueText = buildString {
                if (issues.isNotEmpty()) {
                    append(issues.take(6).joinToString("\n"))
                    if (issues.size > 6) append("\n…另有 ").append(issues.size - 6).append(" 条")
                }
            }

            if (groups.isEmpty()) {
                h.cardProfileResult.visibility = View.GONE
                h.tvProfileStatus.text =
                    if (issueText.isBlank()) "没有可下载的新作品" else "没有可下载的新作品\n$issueText"
                profileParsing = false
                syncProfileRefreshUi()
                if (issues.isNotEmpty()) Toast.makeText(this@MainActivity, issues.first(), Toast.LENGTH_LONG).show()
                return@launch
            }

            // 画质滑块（跨博主汇总所有画质档；与首页一致：左低右高，默认最高档）
            profileLabels = profileWorks.flatMap { it.qualities }.map { it.label }
                .distinct()
                .sortedBy { com.clipdownloader.model.MediaQuality.heightOf(it) }
            profileSelectedLabel = profileLabels.lastOrNull()
            if (profileLabels.size >= 2) {
                h.layoutProfileQuality.visibility = View.VISIBLE
                h.sliderProfileQuality.clearOnChangeListeners()
                h.sliderProfileQuality.valueFrom = 0f
                h.sliderProfileQuality.valueTo = (profileLabels.size - 1).toFloat()
                h.sliderProfileQuality.value = (profileLabels.size - 1).toFloat()
                h.sliderProfileQuality.setLabelFormatter { idx -> profileLabels[idx.toInt()] }
                h.tvProfileQualityLabel.text = profileLabels.last()
                h.sliderProfileQuality.addOnChangeListener { _, value, _ ->
                    profileSelectedLabel = profileLabels[value.toInt()]
                    h.tvProfileQualityLabel.text = profileSelectedLabel
                    refreshProfileSummary()
                }
            } else {
                h.layoutProfileQuality.visibility = View.GONE
            }
            h.cardProfileResult.visibility = View.VISIBLE
            h.tvProfileStatus.text = buildString {
                if (groups.size == 1) {
                    append("解析完成 · ").append(groups[0].author)
                } else {
                    append("解析完成 · ").append(groups.size).append(" 位博主：")
                        .append(groups.joinToString("、") { it.author })
                }
                if (groups.any { it.guestLimited }) {
                    append("\n（抖音游客身份仅含最新作品；点「登录抖音」后重新解析可获取全部）")
                }
                // 被跳过的链接 / 失败的博主 / 没有新作品的博主：明确列出来，不静默丢弃
                if (issueText.isNotBlank()) append('\n').append(issueText)
            }.trim()
            profileParsing = false
            syncProfileRefreshUi()
            refreshProfileSummary()
        }
    }

    /** 提示里用的链接短展示：去掉协议，过长截断 */
    private fun shortenUrl(url: String): String {
        val s = url.removePrefix("https://").removePrefix("http://").trimEnd('/')
        return if (s.length > 42) s.take(42) + "…" else s
    }

    /** 同步主页解析 / 单条拉新 / 全部拉新相关的按钮禁用与加载状态 */
    private fun syncProfileRefreshUi() {
        val h = binding.viewProfile
        val batchRunning = batchRefreshJob?.isActive == true
        val busy = profileParsing || batchRunning
        h.btnProfileParse.isEnabled = !busy
        h.btnRefreshAllProfiles.text = if (batchRunning) "停止" else "全部拉新"
        h.btnRefreshAllProfiles.isEnabled = batchRunning || !profileParsing
        if (::savedProfilesAdapter.isInitialized) {
            savedProfilesAdapter.setRefreshState(activeRefreshProfileKey, busy)
        }
    }

    /** 从历史主页下载记录卡片点「拉新」：优先匹配已保存条目（保留 completeFetch 等状态），否则按记录构造 */
    private fun refreshFromHistoryRecord(record: DownloadRecord) {
        val id = record.mediaId.trim().ifBlank {
            SavedProfiles.extractProfileId(record.platform, record.shareText)
        }
        val url = SavedProfiles.canonicalUrl(record.platform, id).ifBlank { record.shareText.trim() }
        if (url.isBlank()) {
            Toast.makeText(this, "该记录缺少主页链接，无法拉新", Toast.LENGTH_SHORT).show()
            return
        }
        val key = SavedProfiles.keyOf(record.platform, id, url)
        val profile = savedProfileStore.findByKey(key) ?: SavedProfile(
            platform = record.platform,
            profileId = id,
            profileUrl = url,
            author = record.title.trim(),
            avatarUrl = record.avatarUrl.trim(),
            lastCheckedAt = record.timestamp,
            completeFetch = false
        )
        refreshSavedProfile(profile, forceFullScan = false)
    }

    /** 单博主一键拉新：增量跳过已下载，发现新作品直接按最高画质自动加入下载 */
    private fun refreshSavedProfile(profile: SavedProfile, forceFullScan: Boolean) {
        if (profileParsing || batchRefreshJob?.isActive == true) {
            Toast.makeText(this, "正在拉取主页更新，请稍候", Toast.LENGTH_SHORT).show()
            return
        }
        scope.launch {
            profileParsing = true
            activeRefreshProfileKey = profile.key
            syncProfileRefreshUi()
            val h = binding.viewProfile
            h.tvProfileStatus.visibility = View.VISIBLE
            try {
                val label = profile.author.ifBlank { profile.profileId.ifBlank { profile.platform.displayName } }
                h.tvProfileStatus.text = if (forceFullScan) "正在全量扫描 ${label}…" else "正在拉取 ${label} 的最新作品…"
                when (val outcome = executeProfileRefresh(profile, forceFullScan) { msg ->
                    h.tvProfileStatus.text = "${label}：$msg"
                }) {
                    is ProfileRefreshOutcome.UpToDate -> {
                        val guestHint = if (outcome.guestLimited) "（游客仅查最新一页，登录抖音可查全量）" else ""
                        h.tvProfileStatus.text = "${outcome.author}：已是最新，没有新作品$guestHint" + changeSuffix(outcome.change)
                        Toast.makeText(this@MainActivity, "${outcome.author}：已是最新，没有新作品", Toast.LENGTH_SHORT).show()
                        toastIdentityChange(outcome.author, outcome.change)
                    }
                    is ProfileRefreshOutcome.NewWorks -> {
                        val guestHint = if (outcome.guestLimited) "（游客仅含首页）" else ""
                        h.tvProfileStatus.text = "${outcome.author}：发现 ${outcome.newCount} 个新作品，已按最高画质开始下载$guestHint" +
                            changeSuffix(outcome.change)
                        toastIdentityChange(outcome.author, outcome.change)
                        Toast.makeText(
                            this@MainActivity,
                            "${outcome.author}：发现 ${outcome.newCount} 个新作品，开始下载",
                            Toast.LENGTH_SHORT
                        ).show()
                    }
                    is ProfileRefreshOutcome.Failed -> {
                        h.tvProfileStatus.text = "${label} 拉新失败：${outcome.reason}"
                        Toast.makeText(this@MainActivity, "${label} 拉新失败：${outcome.reason}", Toast.LENGTH_LONG).show()
                    }
                }
            } finally {
                activeRefreshProfileKey = null
                profileParsing = false
                syncProfileRefreshUi()
            }
        }
    }

    /** 一键串行检查所有已保存博主，有新作品自动按最高画质开下；运行中再点则停止 */
    private fun startOrStopRefreshAllProfiles() {
        if (batchRefreshJob?.isActive == true) {
            batchRefreshJob?.cancel()
            return
        }
        if (profileParsing) {
            Toast.makeText(this, "当前正在解析主页，请稍候", Toast.LENGTH_SHORT).show()
            return
        }
        val targets = savedProfileStore.getProfiles()
        if (targets.isEmpty()) return

        val h = binding.viewProfile
        h.tvBatchRefreshStatus.visibility = View.VISIBLE
        batchRefreshJob = scope.launch {
            profileParsing = true
            syncProfileRefreshUi()
            var checked = 0
            var updatedBloggers = 0
            var totalNewWorks = 0
            var failed = 0
            // 这次发现改了抖音号 / 昵称的博主
            val changed = mutableListOf<String>()
            try {
                for ((idx, profile) in targets.withIndex()) {
                    val label = profile.author.ifBlank { profile.profileId.ifBlank { profile.platform.displayName } }
                    activeRefreshProfileKey = profile.key
                    syncProfileRefreshUi()
                    h.tvBatchRefreshStatus.text = "正在拉新 (${idx + 1}/${targets.size})：$label…"
                    when (val outcome = executeProfileRefresh(profile, forceFullScan = false) { msg ->
                        h.tvBatchRefreshStatus.text = "正在拉新 (${idx + 1}/${targets.size}) $label：$msg"
                    }) {
                        is ProfileRefreshOutcome.UpToDate -> {
                            checked++
                            if (outcome.change.any) {
                                changed.add(outcome.author)
                                toastIdentityChange(outcome.author, outcome.change)
                            }
                        }
                        is ProfileRefreshOutcome.NewWorks -> {
                            checked++
                            updatedBloggers++
                            totalNewWorks += outcome.newCount
                            if (outcome.change.any) {
                                changed.add(outcome.author)
                                toastIdentityChange(outcome.author, outcome.change)
                            }
                        }
                        is ProfileRefreshOutcome.Failed -> {
                            checked++
                            failed++
                        }
                    }
                    if (idx < targets.lastIndex) {
                        // 博主之间留短暂间隔，降低连续翻页触发风控的概率
                        kotlinx.coroutines.delay(1200L)
                    }
                }
                val summary = buildString {
                    append("全部拉新完成：检查 $checked 位")
                    if (totalNewWorks > 0) append(" · 新增 $totalNewWorks 个作品（$updatedBloggers 位博主已开始下载）")
                    else if (failed == 0) append(" · 均已是最新")
                    if (failed > 0) append(" · 失败 $failed 位")
                    if (changed.isNotEmpty()) {
                        append(" · ").append(changed.size).append(" 位改了抖音号或昵称（")
                            .append(changed.joinToString("、")).append("）")
                    }
                }
                h.tvBatchRefreshStatus.text = summary
                Toast.makeText(this@MainActivity, summary, Toast.LENGTH_LONG).show()
            } catch (e: CancellationException) {
                val summary = buildString {
                    append("已停止全部拉新（已检查 $checked/${targets.size} 位")
                    if (totalNewWorks > 0) append("，新增 $totalNewWorks 个作品")
                    append("）")
                }
                h.tvBatchRefreshStatus.text = summary
                Toast.makeText(this@MainActivity, summary, Toast.LENGTH_SHORT).show()
                throw e
            } finally {
                activeRefreshProfileKey = null
                profileParsing = false
                batchRefreshJob = null
                syncProfileRefreshUi()
            }
        }
    }

    /** 单博主一键拉新核心逻辑（单点拉新与「全部拉新」共用） */
    private suspend fun executeProfileRefresh(
        profile: SavedProfile,
        forceFullScan: Boolean,
        onStatus: (String) -> Unit
    ): ProfileRefreshOutcome {
        val resolved: Pair<Platform, String> = if (profile.profileId.isNotBlank()) {
            profile.platform to profile.profileId
        } else {
            onStatus("正在展开主页链接…")
            withContext(Dispatchers.IO) { resolveProfileLink(profile.profileUrl) }
                ?: run {
                    savedProfileStore.updateStatus(profile.key, "主页链接无法识别")
                    return ProfileRefreshOutcome.Failed("主页链接无法识别")
                }
        }
        val platform = resolved.first
        val resolvedId = resolved.second
        val canonicalUrl = SavedProfiles.canonicalUrl(platform, resolvedId).ifBlank { profile.profileUrl }
        val newKey = SavedProfiles.keyOf(platform, resolvedId, canonicalUrl)
        val replacedKey = if (newKey != profile.key) profile.key else null

        val doneIds = prefs.getBloggerDone()
        val existingMarkers = withContext(Dispatchers.IO) { downloadManager.existingMarkers() }
        val allowEarlyStop = profile.completeFetch && !forceFullScan
        val isWorkKnown: ((String) -> Boolean)? = if (allowEarlyStop) {
            { mediaId ->
                mediaId.isNotBlank() && (
                    mediaId in doneIds ||
                        downloadManager.workMarkerOf(platform, mediaId) in existingMarkers
                )
            }
        } else null

        onStatus("正在拉取主页列表…")
        val fetched = fetchProfileListing(platform, resolvedId, isWorkKnown, onStatus)
        val listing = fetched.listing ?: run {
            var reason = fetched.error.ifBlank { "接口风控，请稍后重试" }
            // 抖音：列表拉不到时看一眼账号还在不在。不在就是注销 / 封禁，不是风控，更不是博主改了号
            //（2026-12-24 实测：博主改抖音号后 sec_uid 不变，列表照常返回）
            val gone = platform == Platform.DOUYIN &&
                withContext(Dispatchers.IO) {
                    com.clipdownloader.download.DouyinUserInfo().fetch(resolvedId)
                } is com.clipdownloader.download.DouyinUserInfo.Result.NotFound
            if (gone) reason = "该抖音账号已注销或被封禁，原主页链接已失效"
            savedProfileStore.updateStatus(profile.key, "拉新失败")
            return ProfileRefreshOutcome.Failed(reason)
        }

        val todo = listing.videos.filter {
            it.mediaId !in doneIds && downloadManager.workMarkerOf(it) !in existingMarkers
        }
        val workCount = listing.videos.map { profileWorkKeyOf(it) }.distinct().size
        val now = System.currentTimeMillis()
        val canMarkComplete = !listing.guestLimited && !listing.truncated &&
            (!listing.earlyStopped || profile.completeFetch)
        val author = listing.author.ifBlank { profile.author.ifBlank { resolvedId } }

        // 博主身份：抖音再查一次公开资料接口拿当前抖音号（作品列表接口不给），和库里原来的比对，
        // 发现「改号 / 改名」就告诉用户。查不到只当作「这次不知道」，不算变化
        val identity = douyinIdentity(platform, resolvedId, author, listing.authorUid)
        val before = savedProfileStore.findByKey(profile.key)

        /** 这一次要保存的博主记录：带上身份字段，以及和原来比对出的变化 */
        fun saved(status: String, complete: Boolean): Pair<SavedProfile, SavedProfiles.Change> =
            SavedProfiles.applyIdentity(
                SavedProfile(
                    platform = platform,
                    profileId = resolvedId,
                    profileUrl = canonicalUrl,
                    author = author,
                    avatarUrl = listing.avatar,
                    lastCheckedAt = now,
                    lastTotalWorks = maxOf(listing.total, workCount),
                    completeFetch = complete,
                    lastStatus = status
                ),
                before,
                identity,
                now
            )

        if (todo.isEmpty()) {
            val guestHint = if (platform == Platform.DOUYIN && listing.guestLimited) "·游客" else ""
            val (upToDate, change) = saved("已是最新$guestHint", canMarkComplete)
            savedProfileStore.upsert(
                upToDate, replacedKey = replacedKey, preserveLargerTotal = listing.earlyStopped
            )
            return ProfileRefreshOutcome.UpToDate(author, listing.guestLimited, change)
        }

        onStatus("解析新作品 0/${todo.size}")
        val (expanded, successCount) = downloadManager.parseProfileWorks(todo, platform) { attempted, ok, total ->
            scope.launch { onStatus("解析新作品 $attempted/$total · 成功 $ok") }
        }
        if (expanded.isEmpty()) {
            savedProfileStore.upsert(
                saved("新作品解析失败", profile.completeFetch).first,
                replacedKey = replacedKey,
                preserveLargerTotal = listing.earlyStopped
            )
            return ProfileRefreshOutcome.Failed("发现新作品但解析全部失败")
        }

        // 一键拉新默认取每个作品的最高画质（pickQuality(m, null) 返回画质档首项即最高档）
        val bestWorks = expanded.map { MediaPickAdapter.applyQuality(it, null) }
        val newWorkCount = if (successCount > 0) successCount
        else bestWorks.map { profileWorkKeyOf(it) }.distinct().size

        val (pending, change) = saved("新增 $newWorkCount 个 · 下载中", profile.completeFetch)
        savedProfileStore.upsert(
            pending, replacedKey = replacedKey, preserveLargerTotal = listing.earlyStopped
        )

        downloadManager.enqueueProfileWorks(
            bestWorks, platform, canonicalUrl, author, listing.avatar, profileId = resolvedId
        ) { allOk ->
            if (allOk && canMarkComplete) {
                savedProfileStore.markCompleteFetch(newKey, "新增 $newWorkCount 个 · 已完成")
            } else if (allOk) {
                savedProfileStore.updateStatus(newKey, "新增 $newWorkCount 个 · 已完成")
            } else {
                savedProfileStore.resetCompleteFetch(newKey, "新增 $newWorkCount 个 · 部分失败")
            }
        }
        refreshDownloadsList()
        return ProfileRefreshOutcome.NewWorks(author, newWorkCount, listing.guestLimited, change)
    }

    /**
     * 这位博主当前的身份。抖音要再查一次公开资料接口才拿得到抖音号（作品列表接口不给）；
     * 查不到时抖音号为空，调用方只当作「这次不知道」，不会把它当成变化
     */
    private suspend fun douyinIdentity(
        platform: Platform,
        profileId: String,
        author: String,
        authorUid: String
    ): SavedProfiles.Identity = if (platform != Platform.DOUYIN) {
        SavedProfiles.Identity(author, "", authorUid)
    } else {
        val handle = withContext(Dispatchers.IO) {
            (com.clipdownloader.download.DouyinUserInfo().fetch(profileId)
                as? com.clipdownloader.download.DouyinUserInfo.Result.Found)?.info?.handle.orEmpty()
        }
        SavedProfiles.Identity(author, handle, authorUid)
    }

    /**
     * 状态行里跟在结果后面的变化说明，如「 ｜ 抖音号 A → B（主页链接不变，拉新照常）」；没变化为空串。
     * 实测博主改抖音号后 sec_uid 不变，拉新照常，所以这里顺带把结论告诉用户
     */
    private fun changeSuffix(change: SavedProfiles.Change?): String =
        if (change != null && change.any) " ｜ ${change.describe()}（主页链接不变，拉新照常）" else ""

    /** 发现博主改了抖音号 / 改名：长提示一次，只说变化本身（状态行里有完整说明）。 */
    private fun toastIdentityChange(author: String, change: SavedProfiles.Change?) {
        if (change == null || !change.any) return
        Toast.makeText(this, "$author：${change.describe()}", Toast.LENGTH_LONG).show()
    }

    /** 拉取三平台主页列表（含 3 次退避重试与可选增量早停） */
    private suspend fun fetchProfileListing(
        platform: Platform,
        profileId: String,
        isWorkKnown: ((String) -> Boolean)?,
        onStatus: (String) -> Unit
    ): ProfileFetchResult {
        var listing: ProfileListing? = null
        var lastError = ""
        for (attempt in 1..3) {
            listing = withContext(Dispatchers.IO) {
                when (platform) {
                    Platform.BILIBILI -> {
                        val p = com.clipdownloader.download.BilibiliUserParser()
                        p.listVideos(profileId, isWorkKnown = isWorkKnown)?.let {
                            ProfileListing(
                                it.author, it.avatar, it.total, it.videos,
                                earlyStopped = p.earlyStopped,
                                truncated = p.truncated
                            )
                        }
                    }
                    Platform.DOUYIN -> {
                        // 抖音通道需要 Activity 创建 WebView 取网页身份（游客或登录 cookie）
                        val p = com.clipdownloader.download.DouyinUserParser()
                        val r = p.listVideos(profileId, activity = this@MainActivity, isWorkKnown = isWorkKnown)
                        if (r == null && p.lastError.isNotBlank()) lastError = p.lastError
                        r?.let {
                            ProfileListing(
                                it.author, it.avatar, it.total, it.works,
                                guestLimited = p.guestLimited,
                                earlyStopped = p.earlyStopped,
                                truncated = p.truncated,
                                authorUid = p.authorUid
                            )
                        }
                    }
                    Platform.KUAISHOU -> {
                        val p = com.clipdownloader.download.KuaishouUserParser()
                        val r = p.listVideos(profileId, isWorkKnown = isWorkKnown)
                        if (r == null && p.lastError.isNotBlank()) lastError = p.lastError
                        r?.let {
                            ProfileListing(
                                it.author, it.avatar, it.total, it.works,
                                earlyStopped = p.earlyStopped,
                                truncated = p.truncated
                            )
                        }
                    }
                    else -> null
                }
            }
            // 列表里每个作品的 ID 都登记下来（作品标识 → 作品 ID）：下载记录被清、旧作品迁进私有空间之后，
            // 靠这份登记表仍然认得出它们、能补评论。拉一次主页列表就顺带把最近的作品重新对上 ID
            listing?.videos?.takeIf { it.isNotEmpty() }?.let { videos ->
                val registry = com.clipdownloader.util.WorkIdRegistry.get(this@MainActivity)
                withContext(Dispatchers.IO) {
                    registry.registerAll(videos.map { downloadManager.workMarkerOf(it) to it.mediaId })
                }
                // 列表里可能有刚重新认出 ID 的旧作品（没有新作品可下载、不会走下载完成那条路）：立刻重算一次待补清单
                com.clipdownloader.download.CommentBackfill.get(this@MainActivity).requestScan()
            }
            if (listing != null) break
            if (attempt < 3) {
                val waitMs = attempt * 3000L
                onStatus("列表拉取失败，${waitMs / 1000}s 后重试（${attempt + 1}/3）")
                kotlinx.coroutines.delay(waitMs)
            }
        }
        return ProfileFetchResult(listing, lastError)
    }

    /** 作品去重键：实况图在列表里拆成「图片 + 视频」两个条目，统计作品数需按作品去重 */
    private fun profileWorkKeyOf(m: com.clipdownloader.model.ParsedMedia): String =
        m.mediaId.ifBlank { m.rawShareText.ifBlank { m.title } }

    /** 「主页下载」栏解析结果（三平台统一结构） */
    private data class ProfileListing(
        val author: String,
        val avatar: String,
        val total: Int,
        val videos: List<com.clipdownloader.model.ParsedMedia>,
        val guestLimited: Boolean = false,
        val earlyStopped: Boolean = false,
        val truncated: Boolean = false,
        /** 博主的数字 uid（只有抖音桌面站作品接口给） */
        val authorUid: String = ""
    )

    private data class ProfileFetchResult(
        val listing: ProfileListing?,
        val error: String = ""
    )

    private sealed class ProfileRefreshOutcome {
        data class UpToDate(
            val author: String,
            val guestLimited: Boolean,
            /** 这次拉新发现的改号 / 改名；没变化则 [SavedProfiles.Change.any] 为 false */
            val change: SavedProfiles.Change = SavedProfiles.Change()
        ) : ProfileRefreshOutcome()

        data class NewWorks(
            val author: String,
            val newCount: Int,
            val guestLimited: Boolean,
            val change: SavedProfiles.Change = SavedProfiles.Change()
        ) : ProfileRefreshOutcome()
        data class Failed(val reason: String) : ProfileRefreshOutcome()
    }

    /**
     * 主页链接识别：先直接匹配；未命中则跟随分享短链重定向（b23.tv /
     * v.douyin.com / v.kuaishou.com 等，最多 5 跳），每一跳 URL 都尝试匹配。
     */
    private suspend fun resolveProfileLink(text: String): Pair<com.clipdownloader.model.Platform, String>? {
        PlatformParser.detectProfile(text)?.let { return it }
        var url = PlatformParser.extractUrl(text) ?: return null
        val noRedirect = okhttp3.OkHttpClient.Builder()
            .followRedirects(false)
            .followSslRedirects(false)
            .connectTimeout(10, java.util.concurrent.TimeUnit.SECONDS)
            .readTimeout(10, java.util.concurrent.TimeUnit.SECONDS)
            .build()
        repeat(5) {
            val next = withContext(Dispatchers.IO) {
                try {
                    val ua = if (url.contains("douyin.com")) MOBILE_UA else DESKTOP_UA
                    noRedirect.newCall(
                        okhttp3.Request.Builder().url(url).header("User-Agent", ua).build()
                    ).execute().use { resp ->
                        when {
                            resp.code in 300..399 -> resp.header("Location")
                            resp.isSuccessful -> resp.request.url.toString() // 已是最终页
                            else -> null
                        }
                    }
                } catch (_: Exception) {
                    null
                }
            } ?: return null
            PlatformParser.detectProfile(next)?.let { return it }
            if (next == url) return null
            url = next
        }
        return null
    }

    /** 主页下载栏汇总行：博主数/共N/成功M/跳过K/总大小（总大小随所选画质实时变化） */
    private fun refreshProfileSummary() {
        if (profileWorks.isEmpty()) return
        val h = binding.viewProfile
        var total = 0L
        var hasUnknown = false
        profileWorks.forEach { m ->
            val sz = MediaPickAdapter.displaySize(m, profileSelectedLabel)
            if (sz > 0) total += sz else hasUnknown = true
        }
        val skipped = if (profileSkippedWorks > 0) " · 已下载过 $profileSkippedWorks" else ""
        // 待下载的博主数：多链接一次解析多位博主时明确标出，避免把多位博主的合计误读成一个人的作品数
        val bloggers = if (profileGroups.size > 1) "${profileGroups.size} 位博主待下载 · " else ""
        h.tvProfileSummary.text =
            "${bloggers}共 ${profileTotalWorks} 个作品$skipped · 解析成功 ${profileSuccessWorks} · " +
                "总大小 ${if (hasUnknown) "≥ " else ""}${DownloadsAdapter.formatBytes(total)}"
    }

    private fun refreshDownloadsList() {
        if (!::downloadsAdapter.isInitialized) return
        try {
            refreshDownloadsListInner()
        } catch (e: Exception) {
            // 任何隐藏异常只记日志，不能中断轮询链路（否则列表/统计从此不再刷新）
            com.clipdownloader.util.LogFile.e("MainActivity", "刷新下载列表异常", e)
        }
    }

    private fun refreshDownloadsListInner() {
        val batches = downloadManager.getBatches()
        val records = recordStore.getRecords()

        // 按「主页下载」标记把批量与记录拆到各自栏目
        fun buildItems(profile: Boolean): MutableList<Any> {
            val items = mutableListOf<Any>()
            val activeIds = batches.filter { it.isActive && it.isProfile == profile }
                .map { it.batchId }.toSet()
            batches.filter { it.isProfile == profile && (it.isActive || records.none { r -> r.batchId == it.batchId }) }
                .forEach { items.add(it) }
            records.filter { it.isProfile == profile && it.batchId !in activeIds }
                .forEach { items.add(it) }
            return items
        }

        val items = buildItems(false)
        val profileItems = buildItems(true)
        if (::downloadsAdapter.isInitialized) downloadsAdapter.setItems(items)
        if (::profileAdapter.isInitialized) profileAdapter.setItems(profileItems)

        // 「下载」栏目
        val hasItems = items.isNotEmpty()
        binding.viewDownloads.recyclerDownloads.visibility = if (hasItems) View.VISIBLE else View.GONE
        binding.viewDownloads.layoutEmpty.visibility = if (hasItems) View.GONE else View.VISIBLE
        binding.viewDownloads.btnClearHistory.visibility =
            if (records.any { !it.isProfile }) View.VISIBLE else View.GONE

        val active = batches.count { !it.isProfile && it.isActive }
        val done = records.count { !it.isProfile && it.success }
        binding.viewDownloads.tvSummary.text = when {
            active > 0 -> "下载中 $active 个 · 已完成 $done 个"
            done > 0 -> "已完成 $done 个下载"
            else -> "暂无下载记录"
        }

        // 「主页下载」栏目
        val hasProfileItems = profileItems.isNotEmpty()
        binding.viewProfile.recyclerDownloads.visibility = if (hasProfileItems) View.VISIBLE else View.GONE
        binding.viewProfile.layoutEmpty.visibility = if (hasProfileItems) View.GONE else View.VISIBLE
        binding.viewProfile.btnClearHistory.visibility =
            if (records.any { it.isProfile }) View.VISIBLE else View.GONE

        val pActive = batches.count { it.isProfile && it.isActive }
        val pDone = records.count { it.isProfile && it.success }
        binding.viewProfile.tvSummary.text = when {
            pActive > 0 -> "主页下载中 $pActive 个 · 已完成 $pDone 个"
            pDone > 0 -> "已完成 $pDone 个主页下载"
            else -> "暂无主页下载记录"
        }

        // 作品库跟着记录与批次变化刷新（输入没变时内部直接跳过）
        refreshLibrary(force = false)
    }

    /** 打开已下载的文件（相册 / 播放器），实现在 [com.clipdownloader.util.FileActions] */
    private fun openFile(path: String) = FileActions.open(this, path)

    /** 打开文件所在的文件夹，实现在 [com.clipdownloader.util.FileActions] */
    private fun openFolder(path: String) = FileActions.openFolder(this, path)

    // ==================== 作品库 ====================

    /** 「作品库」栏目：已下载的作品按封面卡片墙排列，点开进作品详情 */
    private fun setupLibrary() {
        val openWork: (LibraryWorks.Work) -> Unit = { WorkDetailActivity.start(this, it.token) }
        libraryAdapter = LibraryAdapter(onOpen = openWork)
        libraryAuthorAdapter = LibraryAuthorAdapter(
            onOpenWork = openWork,
            onOpenAuthor = { a ->
                libraryAuthorFilter = a
                renderLibrary()
            }
        )
        binding.viewLibrary.recyclerLibrary.layoutManager =
            androidx.recyclerview.widget.GridLayoutManager(this, 2)
        binding.viewLibrary.recyclerLibrary.adapter = libraryAdapter
        (binding.viewLibrary.recyclerLibrary.itemAnimator as? androidx.recyclerview.widget.DefaultItemAnimator)
            ?.supportsChangeAnimations = false
        // 按博主视图是另一个 RecyclerView（一行一位博主，内部横向滑封面），与卡片墙叠放、按视图切换显隐
        binding.viewLibrary.recyclerLibraryAuthor.layoutManager = androidx.recyclerview.widget.LinearLayoutManager(this)
        binding.viewLibrary.recyclerLibraryAuthor.adapter = libraryAuthorAdapter
        (binding.viewLibrary.recyclerLibraryAuthor.itemAnimator as? androidx.recyclerview.widget.DefaultItemAnimator)
            ?.supportsChangeAnimations = false

        val l = binding.viewLibrary
        l.toggleLibraryView.addOnButtonCheckedListener { _, checkedId, isChecked ->
            if (!isChecked) return@addOnButtonCheckedListener
            libraryByAuthor = checkedId == R.id.btn_library_by_author
            // 切视图时退出「只看某位博主」，回到完整列表
            libraryAuthorFilter = null
            renderLibrary()
        }
        l.editLibrarySearch.addTextChangedListener(object : android.text.TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) = Unit
            override fun afterTextChanged(s: android.text.Editable?) {
                val q = s?.toString().orEmpty()
                if (q == libraryQuery) return
                libraryQuery = q
                // 输入搜索时退出「只看某位博主」，让搜索范围回到全部
                if (libraryAuthorFilter != null && q.isNotBlank()) libraryAuthorFilter = null
                renderLibrary()
            }
        })
        l.btnLibraryBack.setOnClickListener {
            libraryAuthorFilter = null
            renderLibrary()
        }
        // 补齐进度条右边的按钮：暂停 / 继续后台补齐评论
        l.btnLibraryBackfillToggle.setOnClickListener {
            val bf = commentBackfill ?: return@setOnClickListener
            if (bf.progress.paused) bf.resume() else bf.pause()
        }
    }

    /**
     * 按当前视图 / 搜索词 / 博主过滤渲染作品库。数据来自 [libraryAllWorks]（刷新时填好），这里不扫磁盘。
     * - 按博主：`LibraryGroups.group` 归并成博主行；搜索词同时匹配博主名和作品文案
     * - 全部：沿用两列卡片墙
     * - 只看某位博主：卡片墙 + 顶部「‹ 全部博主」
     */
    private fun renderLibrary() {
        if (!::libraryAdapter.isInitialized) return
        val l = binding.viewLibrary
        val author = libraryAuthorFilter
        if (author != null) {
            // 某位博主的全部作品：用卡片墙，顶部给返回入口
            val works = if (libraryQuery.isBlank()) author.works else {
                com.clipdownloader.model.LibraryGroups.group(author.works, libraryQuery).authors.firstOrNull()?.works.orEmpty()
            }
            l.layoutLibraryAuthorHeader.visibility = View.VISIBLE
            l.tvLibraryAuthorTitle.text = "${author.displayName} 的 ${works.size} 个作品" +
                if (author.handle.isBlank()) "" else " ｜ 抖音号 ${author.handle}"
            l.recyclerLibrary.visibility = if (works.isEmpty()) View.GONE else View.VISIBLE
            l.recyclerLibraryAuthor.visibility = View.GONE
            // 只在作品库真的为空时显示空态；搜索无结果由汇总行的「没有匹配…」说明
            l.layoutLibraryEmpty.visibility = if (libraryAllWorks.isEmpty()) View.VISIBLE else View.GONE
            libraryAdapter.submit(works)
            l.tvLibrarySummary.text = "${author.platform.displayName} · ${author.works.size} 个作品" +
                if (author.previousNames.isEmpty()) "" else " · 曾用名 ${author.previousNames.joinToString("、")}"
            return
        }
        l.layoutLibraryAuthorHeader.visibility = View.GONE
        if (libraryByAuthor) {
            val result = com.clipdownloader.model.LibraryGroups.group(libraryAllWorks, libraryQuery, libraryHandles, libraryAuthorNames)
            l.recyclerLibrary.visibility = View.GONE
            l.recyclerLibraryAuthor.visibility = if (result.isEmpty) View.GONE else View.VISIBLE
            l.layoutLibraryEmpty.visibility = if (libraryAllWorks.isEmpty()) View.VISIBLE else View.GONE
            libraryAuthorAdapter.submit(result.authors)
            l.tvLibrarySummary.text = when {
                result.isEmpty && libraryQuery.isNotBlank() -> "没有匹配「${libraryQuery.take(20)}」的博主或作品"
                else -> "${result.authors.size} 位博主 · ${result.workCount} 个作品"
            }
        } else {
            val works = if (libraryQuery.isBlank()) libraryAllWorks else {
                com.clipdownloader.model.LibraryGroups.group(libraryAllWorks, libraryQuery, libraryHandles, libraryAuthorNames)
                    .authors.flatMap { it.works }
                    .sortedByDescending { it.publishTimeMs }
            }
            l.recyclerLibrary.visibility = if (works.isEmpty()) View.GONE else View.VISIBLE
            l.recyclerLibraryAuthor.visibility = View.GONE
            // 只在作品库真的为空时显示空态；搜索无结果由汇总行的「没有匹配…」说明
            l.layoutLibraryEmpty.visibility = if (libraryAllWorks.isEmpty()) View.VISIBLE else View.GONE
            libraryAdapter.submit(works)
            l.tvLibrarySummary.text = when {
                works.isEmpty() && libraryQuery.isNotBlank() -> "没有匹配「${libraryQuery.take(20)}」的作品"
                else -> "共 ${works.size} 个作品 · ${works.sumOf { it.files.size }} 个文件"
            }
        }
    }

    /**
     * 重新归并作品库。归并要扫作品目录（补上记录里没登记的封面等文件），放到 IO 线程；
     * 下载页的轮询刷新也会调到这里，所以记录与批次都没变、也不是刚切到这个页签时直接跳过。
     *
     * @param force 刚切到「作品库」页签：不管签名都重新归并（用户可能在文件管理器里动过文件）
     */
    private fun refreshLibrary(force: Boolean) {
        if (!::libraryAdapter.isInitialized) return
        // 已保存的博主也计入签名：拉新发现改号 / 改名后，博主行上的抖音号、曾用名要跟着变
        val signature = recordStore.getRecords().joinToString(",") { "${it.batchId}:${it.itemCount}" } +
            "|" + downloadManager.getBatches().joinToString(",") { "${it.batchId}:${it.phase}" } +
            "|" + savedProfileStore.getProfiles().joinToString(",") { "${it.profileId}:${it.handle}:${it.author}" }
        if (!force && signature == libraryInputSignature) return
        libraryInputSignature = signature
        libraryJob?.cancel()
        libraryJob = scope.launch {
            val works = withContext(Dispatchers.IO) {
                LibraryWorks.build(
                    recordStore.getRecords(),
                    listOf(prefs.privateVaultDir(this@MainActivity), File(prefs.getPublicSavePath())),
                    // 博主目录登记表：记录被清空的作品也按所在目录认回博主名下
                    com.clipdownloader.util.AuthorDirRegistry.get(this@MainActivity).idByFolder()
                )
            }
            // 这位博主的作品列表要跟着磁盘刷新（评论数、新下载的作品），不能停留在点进来那一刻的快照
            libraryAllWorks = works
            val savedProfiles = savedProfileStore.getProfiles()
            libraryHandles = savedProfiles
                .filter { it.profileId.isNotBlank() && it.handle.isNotBlank() }
                .associate { it.profileId to it.handle }
            libraryAuthorNames = savedProfiles
                .filter { it.profileId.isNotBlank() && it.author.isNotBlank() }
                .associate { it.profileId to it.author }
            libraryAuthorFilter?.let { old ->
                com.clipdownloader.model.LibraryGroups.group(works, handles = libraryHandles, currentNames = libraryAuthorNames)
                    .authors.firstOrNull { it.key == old.key }
            }?.let { libraryAuthorFilter = it }
            renderLibrary()
        }
    }

    // ==================== 后台补齐评论 ====================

    /** 评论补齐完成后的作品库刷新（合并执行，见 [commentDoneListener]） */
    private val libraryRefreshAfterComments = Runnable {
        if (!isFinishing && !isDestroyed) refreshLibrary(force = true)
    }

    /** 队列状态、待补数量一变就刷新作品库顶部那行；同一帧内的多次通知合并成一次 */
    private val backfillRender = Runnable {
        backfillRenderPosted = false
        renderBackfill()
        refreshPaceStatus()
    }

    private fun scheduleBackfillRender() {
        if (backfillRenderPosted) return
        backfillRenderPosted = true
        uiHandler.post(backfillRender)
    }

    /** 作品库顶部的补齐进度：还有作品没补完时显示，右边可以暂停 / 继续 */
    private fun renderBackfill() {
        val bf = commentBackfill ?: return
        val p = bf.progress
        val l = binding.viewLibrary
        val show = !p.isEmpty || p.skipped > 0 || p.unlinked > 0
        l.layoutLibraryBackfill.visibility = if (show) View.VISIBLE else View.GONE
        if (!show) return
        val status = com.clipdownloader.download.CommentArchiveQueue.get(this).backfillStatusText()
        l.tvLibraryBackfill.text = buildString {
            append(
                when {
                    p.isEmpty -> "评论已补齐"
                    p.paused -> "评论补齐已暂停"
                    else -> "后台补齐评论中"
                }
            )
            val parts = listOfNotNull(
                if (p.mainPending > 0) "主评还差 ${p.mainPending} 个作品" else null,
                if (p.repliesPending > 0) "回复还差 ${p.repliesPending} 个作品" else null
            )
            if (parts.isNotEmpty()) append("：").append(parts.joinToString(" · "))
            if (p.skipped > 0) append("\n另有 ${p.skipped} 个作品多次失败已跳过（点开作品手动拉取可重试）")
            if (p.unlinked > 0) {
                append("\n另有 ${p.unlinked} 个旧作品认不出抖音 ID，补不了（对该博主「拉新」一次可重新认出最近的作品）")
            }
            if (status.isNotBlank()) append("\n").append(status)
        }
        l.btnLibraryBackfillToggle.visibility = if (p.isEmpty) View.GONE else View.VISIBLE
        l.btnLibraryBackfillToggle.text = if (p.paused) "继续" else "暂停"
        refreshCommentBackfillSummary()
    }

    /** 设置页「后台自动补齐评论」下面的状态说明 */
    private fun refreshCommentBackfillSummary() {
        if (!::binding.isInitialized) return
        val s = binding.viewSettings
        val p = commentBackfill?.progress ?: com.clipdownloader.download.CommentBackfill.Progress()
        val saveOn = prefs.isSaveComments()
        val enabled = prefs.isCommentBackfillEnabled()
        s.switchCommentBackfill.isEnabled = saveOn
        s.tvCommentBackfill.text = when {
            !saveOn -> "「下载时同时保存评论」已关闭，不会自动补齐"
            !enabled -> "已关闭：只有点开作品的「评论」页签时才会拉取"
            p.isEmpty && p.skipped == 0 && p.unlinked == 0 -> "全部作品的评论都已补齐"
            p.isEmpty -> "能认出的作品评论都已补齐；另有 ${p.skipped + p.unlinked} 个暂时补不了（作品库顶部有说明）"
            else -> buildString {
                append(if (p.paused) "已暂停" else "正在后台慢速补齐").append("：")
                append(
                    listOfNotNull(
                        if (p.mainPending > 0) "主评还差 ${p.mainPending} 个" else null,
                        if (p.repliesPending > 0) "回复还差 ${p.repliesPending} 个" else null
                    ).joinToString(" · ").ifBlank { "没有待补的作品" }
                )
                if (p.skipped > 0) append("，${p.skipped} 个多次失败已跳过")
                append("（作品库顶部可暂停 / 继续）")
            }
        }
        refreshCommentBatterySummary()
        refreshSpeedSettings()
    }

    /** 设置页「补齐速度」和自适应细项的文字 */
    private fun refreshSpeedSettings() {
        if (!::binding.isInitialized) return
        val s = binding.viewSettings
        val adaptive = prefs.getCommentBackfillSpeed() == PreferencesManager.BACKFILL_SPEED_ADAPTIVE
        s.tvCommentSpeed.text = if (adaptive) {
            "自适应：从慢起步，连续不出风控信号就自动提速（推荐）"
        } else {
            "稳：固定慢速，一次一个请求，作品之间停 20–40 秒"
        }
        s.layoutCommentSpeedFine.visibility = if (adaptive) View.VISIBLE else View.GONE
        if (!adaptive) return
        val streams = prefs.getCommentBackfillMaxStreams()
        s.tvCommentStreams.text = "最多 $streams 路" + when {
            streams == 1 -> "（等于串行）"
            streams == 8 -> "（实测用的就是它）"
            else -> "（比实测保守）"
        }
        val delay = prefs.getCommentBackfillMinDelayMs()
        s.tvCommentMinDelay.text = "$delay 毫秒" + if (delay == 150L) "（标准：每路约每秒 2 次）" else "（保守：每一路大约慢一半）"
        val every = prefs.getCommentBackfillSpeedUpEvery()
        s.tvCommentSpeedup.text = "每连续 $every 次正常返回提一档" + if (every == 80) "（标准）" else "（谨慎：爬升慢得多）"
        refreshPaceStatus()
    }

    /** 设置页「当前节奏」：现在几路、间隔多少、本次发了多少请求、出没出过风控信号 */
    private fun refreshPaceStatus() {
        if (!::binding.isInitialized) return
        val v = binding.viewSettings
        if (v.layoutCommentSpeedFine.visibility != View.VISIBLE) return
        val st = com.clipdownloader.download.CommentArchiveQueue.get(this).paceStatus()
        val pace = if (!st.adaptive) "稳档，串行" else "${st.streams} 路（最多 ${st.maxStreams} 路），单路间隔约 ${st.delayMs} 毫秒"
        v.tvCommentPaceStatus.text = "当前：$pace · 本次已发 ${st.requests} 次请求 · " +
            (if (st.riskSignals > 0) "出现过 ${st.riskSignals} 次风控信号" else "没有出现风控信号")
    }

    /** 设置页「熄屏时也继续补齐」的状态说明 */
    private fun refreshCommentBatterySummary() {
        if (!::binding.isInitialized) return
        val s = binding.viewSettings
        val ok = com.clipdownloader.download.CommentBackfillService.isIgnoringBatteryOptimizations(this)
        s.tvCommentBattery.text = if (ok) {
            "已允许「不受电池优化影响」：熄屏后也会接着补（补齐时通知栏有一条常驻通知）"
        } else {
            "补齐时通知栏会有一条常驻通知。手机熄屏久了系统会限制后台联网，请允许本应用「不受电池优化影响」；" +
                "部分手机还要在系统设置里允许本应用后台运行"
        }
        s.tvCommentBatteryAction.text = if (ok) "已允许" else "去设置 ›"
    }

    /** 弹系统的「不受电池优化影响」确认框（系统不支持时退回到电池优化列表页） */
    private fun requestIgnoreBatteryOptimizations() {
        val pm = getSystemService(Context.POWER_SERVICE) as android.os.PowerManager
        if (pm.isIgnoringBatteryOptimizations(packageName)) {
            Toast.makeText(this, "已经允许过了", Toast.LENGTH_SHORT).show()
            return
        }
        try {
            startActivity(
                Intent(
                    android.provider.Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS,
                    android.net.Uri.parse("package:$packageName")
                )
            )
        } catch (e: Exception) {
            try {
                startActivity(Intent(android.provider.Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS))
            } catch (e2: Exception) {
                Toast.makeText(this, "打不开系统设置，请手动到电池设置里允许本应用后台运行", Toast.LENGTH_LONG).show()
            }
        }
    }

    // ==================== 设置页 ====================

    /** 隐私与安全分区的统计文案（公共目录 / 私有空间各有多少作品、占用多大） */
    private fun refreshStorageSummary() {
        val s = binding.viewSettings
        s.settingSavePath.tvSettingSummary.text = if (prefs.isPrivateVaultEnabled()) {
            "应用私有空间（相册、文件管理器与其他 App 不可见）"
        } else {
            prefs.getPublicSavePath()
        }
        scope.launch {
            val (vaultMedia, vaultBytes) = withContext(Dispatchers.IO) {
                com.clipdownloader.model.StorageVault.statsOf(prefs.privateVaultDir(this@MainActivity))
            }
            val (pubMedia, pubBytes) = withContext(Dispatchers.IO) {
                com.clipdownloader.model.StorageVault.statsOf(File(prefs.getPublicSavePath()))
            }
            if (isFinishing || isDestroyed) return@launch
            s.tvExportVaultSummary.text = if (vaultMedia > 0) {
                "私有空间内 $vaultMedia 个媒体文件 · ${DownloadsAdapter.formatBytes(vaultBytes)}"
            } else "私有空间暂无作品"
            s.tvMigrateVaultSummary.text = if (pubMedia > 0) {
                "公共目录内 $pubMedia 个媒体文件 · ${DownloadsAdapter.formatBytes(pubBytes)}（迁移后相册里将不再可见）"
            } else "公共目录暂无作品"
            s.layoutMigrateVault.isEnabled = pubMedia > 0
            s.layoutExportVault.isEnabled = vaultMedia > 0
        }
    }

    /**
     * 把公共 `Download/ClipDownloader` 里的全部作品迁入私有空间，并重写历史记录路径、撤销相册索引。
     *
     * 流程：复制到私有空间 → 尝试删除公共目录原件 → 删不掉的（系统不允许 App 删除非自己创建的共享文件）
     * 弹系统删除确认框（`MediaStore.createDeleteRequest`）由用户授权 → 仍有残留则如实告知。
     */
    private var pendingLeftoverDelete: List<File> = emptyList()

    private fun migratePublicToVault() {
        val publicRoot = File(prefs.getPublicSavePath())
        val vaultRoot = prefs.privateVaultDir(this)
        android.app.AlertDialog.Builder(this)
            .setTitle("迁移到应用私有空间")
            .setMessage(
                "将把公共目录中的全部作品（含评论与配图）移动到应用私有空间，并从系统相册移除。\n\n" +
                    "迁移后相册、文件管理器、微信选图与 USB 均不可见；卸载 App 或清除数据会一并清空，重要内容请先导出备份。\n\n确定迁移吗？"
            )
            .setPositiveButton("迁移") { _, _ ->
                binding.viewSettings.layoutMigrateVault.isEnabled = false
                scope.launch {
                    val res = withContext(Dispatchers.IO) {
                        com.clipdownloader.model.StorageVault.migrateAll(publicRoot, vaultRoot)
                    }
                    recordStore.remapPaths(res.pathMap)
                    FileActions.removeFromMediaStore(this@MainActivity, res.deletedPublicFiles)
                    libraryInputSignature = ""
                    refreshDownloadsList()
                    refreshStorageSummary()
                    if (res.movedFiles == 0) {
                        Toast.makeText(this@MainActivity, "没有可迁移的文件", Toast.LENGTH_SHORT).show()
                        return@launch
                    }
                    if (res.leftoverSourceFiles.isNotEmpty()) {
                        // 原件删不掉：交给系统确认框，让用户授权删除
                        pendingLeftoverDelete = res.leftoverSourceFiles
                        val sender = FileActions.deleteRequestOf(
                            this@MainActivity,
                            res.leftoverSourceFiles.map { it.absolutePath }
                        )
                        if (sender != null) {
                            leftoverDeleteLauncher.launch(androidx.activity.result.IntentSenderRequest.Builder(sender).build())
                        } else {
                            onLeftoverDeleteFinished()
                        }
                    } else {
                        Toast.makeText(
                            this@MainActivity,
                            "已迁移 ${res.movedFiles} 个文件到私有空间" + if (res.failedFiles > 0) "，${res.failedFiles} 个失败" else "",
                            Toast.LENGTH_LONG
                        ).show()
                    }
                }
            }
            .setNegativeButton("取消", null)
            .show()
    }

    /** 系统删除确认框返回（或无法创建）后：核对公共目录是否已清空，如实汇报结果 */
    private fun onLeftoverDeleteFinished() {
        val leftover = pendingLeftoverDelete
        pendingLeftoverDelete = emptyList()
        scope.launch {
            val stillThere = withContext(Dispatchers.IO) { leftover.filter { it.exists() } }
            libraryInputSignature = ""
            refreshDownloadsList()
            refreshStorageSummary()
            when {
                stillThere.isEmpty() -> Toast.makeText(
                    this@MainActivity, "迁移完成：原件已从公共目录删除，相册中不再可见", Toast.LENGTH_LONG
                ).show()
                // 用户在系统弹窗里取消了，或系统不允许删：必须明说，不能让用户误以为已经隐藏
                else -> android.app.AlertDialog.Builder(this@MainActivity)
                    .setTitle("作品已复制到私有空间，但原件未能全部删除")
                    .setMessage(
                        "还有 ${stillThere.size} 个文件留在公共 Download 目录，相册和文件管理器里仍然看得到。\n\n" +
                            "这是系统的限制：App 不能删除不是自己创建的共享文件。\n\n" +
                            "你可以：\n" +
                            "1. 在系统弹窗里确认删除（如果刚才取消了，可再点一次「迁移」）；\n" +
                            "2. 用文件管理器手动删除 Download/ClipDownloader 文件夹——私有空间里的副本不受影响。"
                    )
                    .setPositiveButton("知道了", null)
                    .show()
            }
        }
    }

    /** 把私有空间全部作品复制到公共 Download 目录（卸载前备份） */
    private fun exportVaultToPublic() {
        val publicRoot = File(prefs.getPublicSavePath())
        val vaultRoot = prefs.privateVaultDir(this)
        scope.launch {
            val res = withContext(Dispatchers.IO) {
                com.clipdownloader.model.StorageVault.exportAll(vaultRoot, publicRoot)
            }
            FileActions.scanPublicMedia(this@MainActivity, res.exportedMediaFiles)
            refreshStorageSummary()
            if (res.movedFiles > 0) {
                Toast.makeText(
                    this@MainActivity,
                    "已导出 ${res.movedFiles} 个文件到 ${publicRoot.absolutePath}（相册可见）",
                    Toast.LENGTH_LONG
                ).show()
            } else {
                Toast.makeText(this@MainActivity, "私有空间暂无可导出的作品", Toast.LENGTH_SHORT).show()
            }
        }
    }

    /** 应用锁开关的联动刷新（密码 / 指纹行可见性） */
    private fun refreshAppLockUi() {
        val s = binding.viewSettings
        val enabled = prefs.isAppLockEnabled()
        val bioAvailable = com.clipdownloader.util.PrivacyLockManager.canUseBiometric(this)
        s.layoutChangePin.visibility = if (enabled) View.VISIBLE else View.GONE
        s.layoutBiometricLock.visibility = if (enabled && bioAvailable) View.VISIBLE else View.GONE
        s.tvAppLockSummary.text = when {
            !enabled -> "打开 App 或从后台切回时需要验证，未开启"
            bioAvailable -> "已开启：打开 App 或从后台切回时需验证密码或指纹"
            else -> "已开启：打开 App 或从后台切回时需输入应用密码"
        }
    }

    // ==================== 外观设置（对齐 FlClash） ====================

    /** 外观改动后重建界面让新主题生效（色板 / 纯黑 / 文字缩放都要在 inflate 前应用） */
    private fun recreateForAppearance() {
        recreate()
    }

    private fun setupAppearance() {
        val s = binding.viewSettings
        val am = com.clipdownloader.util.AppearanceManager

        // ---- 主题色：跟随系统动态取色 + 8 个预置色 ----
        fun buildSwatches() {
            s.containerPrimaryColors.removeAllViews()
            val size = dp(34f)
            val margin = dp(8f)
            val current = prefs.getPrimaryColor()

            fun addSwatch(color: Int, label: String) {
                val ctx = this
                val holder = android.widget.FrameLayout(ctx)
                val lp = android.widget.LinearLayout.LayoutParams(size, size)
                lp.marginEnd = margin
                holder.layoutParams = lp

                val dot = View(ctx)
                val dlp = android.widget.FrameLayout.LayoutParams(size, size)
                dot.layoutParams = dlp
                val bg = android.graphics.drawable.GradientDrawable()
                bg.shape = android.graphics.drawable.GradientDrawable.OVAL
                bg.setColor(if (color == am.COLOR_DYNAMIC) 0xFF8E8E93.toInt() else color)
                if (color == current) {
                    bg.setStroke(dp(3f), MaterialColors.getColor(ctx, com.google.android.material.R.attr.colorPrimary, 0xFFF44847.toInt()))
                } else {
                    bg.setStroke(dp(1f), 0x33000000)
                }
                dot.background = bg
                holder.addView(dot)

                if (color == am.COLOR_DYNAMIC) {
                    val tv = TextView(ctx)
                    tv.text = "自动"
                    tv.textSize = 10f
                    tv.gravity = android.view.Gravity.CENTER
                    tv.setTextColor(android.graphics.Color.WHITE)
                    val tlp = android.widget.FrameLayout.LayoutParams(size, size)
                    tv.layoutParams = tlp
                    holder.addView(tv)
                }

                holder.contentDescription = label
                holder.setOnClickListener {
                    if (prefs.getPrimaryColor() == color) return@setOnClickListener
                    prefs.setPrimaryColor(color)
                    buildSwatches()
                    recreateForAppearance()
                }
                s.containerPrimaryColors.addView(holder)
            }

            addSwatch(am.COLOR_DYNAMIC, "跟随系统动态取色")
            PreferencesManager.PRESET_PRIMARY_COLORS.forEachIndexed { i, c ->
                addSwatch(c, "主题色 ${i + 1}")
            }
        }
        buildSwatches()

        // ---- 色彩风格 ----
        fun refreshColorStyle() {
            s.tvColorStyleValue.text = am.COLOR_STYLE_LABELS[prefs.getColorStyle()]
        }
        refreshColorStyle()
        s.layoutColorStyle.setOnClickListener {
            val cur = prefs.getColorStyle()
            android.app.AlertDialog.Builder(this)
                .setTitle("色彩风格")
                .setSingleChoiceItems(am.COLOR_STYLE_LABELS, cur) { dialog, which ->
                    prefs.setColorStyle(which)
                    refreshColorStyle()
                    dialog.dismiss()
                    recreateForAppearance()
                }
                .setNegativeButton("取消", null)
                .show()
        }

        // ---- 纯黑模式 ----
        s.switchPureBlack.isChecked = prefs.isPureBlack()
        s.switchPureBlack.setOnCheckedChangeListener { _, checked ->
            if (checked == prefs.isPureBlack()) return@setOnCheckedChangeListener
            prefs.setPureBlack(checked)
            recreateForAppearance()
        }

        // ---- 悬浮导航栏 ----
        s.switchFloatingNav.isChecked = prefs.isFloatingNavigationBar()
        s.switchFloatingNav.setOnCheckedChangeListener { _, checked ->
            prefs.setFloatingNavigationBar(checked)
            applyNavigationBarStyle()
        }

        // ---- 标签页动画 ----
        fun refreshTabAnimation() {
            s.tvTabAnimationValue.text = am.TAB_ANIMATION_LABELS[prefs.getTabAnimation()]
        }
        refreshTabAnimation()
        s.layoutTabAnimation.setOnClickListener {
            val cur = prefs.getTabAnimation()
            android.app.AlertDialog.Builder(this)
                .setTitle("标签页动画")
                .setSingleChoiceItems(am.TAB_ANIMATION_LABELS, cur) { dialog, which ->
                    prefs.setTabAnimation(which)
                    refreshTabAnimation()
                    dialog.dismiss()
                }
                .setNegativeButton("取消", null)
                .show()
        }

        // ---- 列表样式 ----
        fun refreshListStyle() {
            s.tvListStyleValue.text = am.LIST_STYLE_LABELS[prefs.getListStyle()]
        }
        refreshListStyle()
        s.layoutListStyle.setOnClickListener {
            val cur = prefs.getListStyle()
            android.app.AlertDialog.Builder(this)
                .setTitle("列表样式")
                .setSingleChoiceItems(am.LIST_STYLE_LABELS, cur) { dialog, which ->
                    prefs.setListStyle(which)
                    refreshListStyle()
                    dialog.dismiss()
                    applyListAppearance()
                }
                .setNegativeButton("取消", null)
                .show()
        }

        // ---- 填充前缀图标 ----
        s.switchFilledIcons.isChecked = prefs.isFilledPrefixIcons()
        s.switchFilledIcons.setOnCheckedChangeListener { _, checked ->
            prefs.setFilledPrefixIcons(checked)
            applyListAppearance()
        }

        // ---- 文字缩放 ----
        fun refreshTextScale() {
            val enabled = prefs.isTextScaleEnabled()
            s.switchTextScale.isChecked = enabled
            s.layoutTextScale.visibility = if (enabled) View.VISIBLE else View.GONE
            val scale = prefs.getTextScale()
            // Slider 要求取值落在 valueFrom + n*stepSize 上，否则会抛异常：先吸附到最近的档位
            val snapped = (Math.round((scale - 0.8f) / 0.05f) * 0.05f + 0.8f).coerceIn(0.8f, 1.4f)
            s.sliderTextScale.value = snapped
            s.tvTextScaleValue.text = "${Math.round(scale * 100)}%"
        }
        refreshTextScale()
        s.switchTextScale.setOnCheckedChangeListener { _, checked ->
            prefs.setTextScaleEnabled(checked)
            refreshTextScale()
            recreateForAppearance()
        }
        s.sliderTextScale.addOnChangeListener { _, value, fromUser ->
            if (!fromUser) return@addOnChangeListener
            prefs.setTextScale(value)
            s.tvTextScaleValue.text = "${Math.round(value * 100)}%"
        }
        s.sliderTextScale.addOnSliderTouchListener(object : com.google.android.material.slider.Slider.OnSliderTouchListener {
            override fun onStartTrackingTouch(slider: com.google.android.material.slider.Slider) = Unit
            override fun onStopTrackingTouch(slider: com.google.android.material.slider.Slider) {
                recreateForAppearance()
            }
        })

        // 首次进入时把外观套到界面上
        applyNavigationBarStyle()
        applyListAppearance()
    }

    /** 底部导航栏：悬浮（圆角胶囊 + 外边距）或停靠（贴底全宽） */
    private fun applyNavigationBarStyle() {
        val nav = binding.bottomNav
        val floating = prefs.isFloatingNavigationBar()
        val lp = nav.layoutParams
        if (lp is ViewGroup.MarginLayoutParams) {
            val m = if (floating) dp(16f) else 0
            lp.leftMargin = m
            lp.rightMargin = m
            lp.bottomMargin = if (floating) dp(12f) else 0
            nav.layoutParams = lp
        }
        nav.setBackgroundResource(if (floating) R.drawable.bg_fl_nav else 0)
        nav.elevation = if (floating) dp(6f).toFloat() else 0f
        binding.contentContainer.setPadding(
            binding.contentContainer.paddingLeft,
            binding.contentContainer.paddingTop,
            binding.contentContainer.paddingRight,
            dp(if (floating) 104f else 80f)
        )
    }

    /** 给各页的分组列表套上 FlClash 外观（列表样式 + 填充前缀图标） */
    private fun applyListAppearance() {
        val segmented = prefs.getListStyle() == com.clipdownloader.util.FlListStyler.LIST_SEGMENTED
        val filled = prefs.isFilledPrefixIcons()
        val roots = listOf(
            binding.viewSettings.root,
            binding.viewHome.root,
            binding.viewDownloads.root,
            binding.viewProfile.root,
            binding.viewLibrary.root
        )
        roots.forEach { root ->
            com.clipdownloader.util.FlListStyler.apply(root, segmented, filled)
            com.clipdownloader.util.FlListStyler.applyPrefixIcons(root, filled)
        }
    }

    private fun dp(value: Float): Int =
        android.util.TypedValue.applyDimension(
            android.util.TypedValue.COMPLEX_UNIT_DIP, value, resources.displayMetrics
        ).toInt()

    private fun setupSettings() {
        val s = binding.viewSettings

        // 保存路径（私有空间不可见于系统，仅展示模式与统计；公共目录保持原样）
        refreshStorageSummary()
        s.settingSavePath.tvSettingTitle.text = "保存位置"
        s.settingSavePath.root.setOnClickListener {
            Toast.makeText(this, prefs.getPublicSavePath(), Toast.LENGTH_SHORT).show()
        }

        // 仅 WiFi 下载
        s.switchWifiOnly.isChecked = prefs.isWifiOnly()

        // ===== 隐私与安全 =====
        // 应用私有空间存储（默认开启）
        s.switchPrivateVault.isChecked = prefs.isPrivateVaultEnabled()
        s.switchPrivateVault.setOnCheckedChangeListener { _, checked ->
            if (checked == prefs.isPrivateVaultEnabled()) return@setOnCheckedChangeListener
            if (!checked) {
                // 关闭私有空间：回落公共目录，并提示已有作品仍在私有空间
                android.app.AlertDialog.Builder(this)
                    .setTitle("改用公共目录存储？")
                    .setMessage(
                        "关闭后新下载的作品会保存到公共 Download 目录，相册、文件管理器和微信选图都能看到。\n\n" +
                            "已保存在私有空间里的作品不受影响，可在作品详情里逐个「导出到相册 / Download」。\n\n确定关闭私有空间吗？"
                    )
                    .setPositiveButton("关闭") { _, _ -> prefs.setPrivateVaultEnabled(false) }
                    .setNegativeButton("取消") { _, _ -> s.switchPrivateVault.isChecked = true }
                    .show()
            } else {
                prefs.setPrivateVaultEnabled(true)
            }
            refreshStorageSummary()
        }
        s.layoutMigrateVault.setOnClickListener { migratePublicToVault() }
        s.layoutExportVault.setOnClickListener { exportVaultToPublic() }

        // 应用锁
        refreshAppLockUi()
        s.switchAppLock.isChecked = prefs.isAppLockEnabled()
        s.switchAppLock.setOnCheckedChangeListener { _, checked ->
            if (checked == prefs.isAppLockEnabled()) return@setOnCheckedChangeListener
            if (checked) {
                lockLauncher.launch(LockActivity.intent(this, LockActivity.MODE_SETUP))
            } else {
                lockLauncher.launch(LockActivity.intent(this, LockActivity.MODE_VERIFY_DISABLE))
            }
        }
        s.layoutChangePin.setOnClickListener {
            lockLauncher.launch(LockActivity.intent(this, LockActivity.MODE_CHANGE_VERIFY))
        }
        s.switchBiometricLock.isChecked = prefs.isBiometricUnlockEnabled()
        s.switchBiometricLock.setOnCheckedChangeListener { _, checked ->
            prefs.setBiometricUnlockEnabled(checked)
        }

        // 防截屏与后台遮罩
        s.switchScreenSecure.isChecked = prefs.isScreenSecureEnabled()
        s.switchScreenSecure.setOnCheckedChangeListener { _, checked ->
            prefs.setScreenSecureEnabled(checked)
            com.clipdownloader.util.PrivacyLockManager.applySecureFlag(this)
        }

        // 通知栏隐藏作品标题
        s.switchNotificationPrivate.isChecked = prefs.isNotificationPrivate()
        s.switchNotificationPrivate.setOnCheckedChangeListener { _, checked ->
            prefs.setNotificationPrivate(checked)
        }

        // 打开时自动读剪贴板
        s.switchAutoClipboard.isChecked = prefs.isAutoReadClipboardOnLaunch()
        s.switchAutoClipboard.setOnCheckedChangeListener { _, checked ->
            prefs.setAutoReadClipboardOnLaunch(checked)
            if (!checked) {
                consumedClips.clear()
                prefs.clearConsumedClips()  // 清消费记录（持久化 + 内存），方便切换后重新触发
            }
        }

        // 下载完成通知
        s.switchNotify.isChecked = prefs.isShowDownloadResult()
        s.switchNotify.setOnCheckedChangeListener { _, checked ->
            prefs.setShowDownloadResult(checked)
        }

        // 重复视频重新下载：开=遇到本地已有的重复作品重新下载（此时才显示「覆盖旧文件」开关）；
        // 关=跳过不下载。覆盖开=删旧文件与旧记录，关=另存新文件
        fun refreshRedownloadSwitches() {
            s.layoutRedownloadOverwrite.visibility =
                if (prefs.isRedownloadDuplicates()) View.VISIBLE else View.GONE
        }
        s.switchRedownloadDuplicates.isChecked = prefs.isRedownloadDuplicates()
        s.switchRedownloadDuplicates.setOnCheckedChangeListener { _, checked ->
            prefs.setRedownloadDuplicates(checked)
            refreshRedownloadSwitches()
        }
        s.switchRedownloadOverwrite.isChecked = prefs.isRedownloadOverwrite()
        s.switchRedownloadOverwrite.setOnCheckedChangeListener { _, checked ->
            prefs.setRedownloadOverwrite(checked)
        }
        refreshRedownloadSwitches()

        // 主题切换（跟随系统 / 浅色 / 深色）
        val themeMode = prefs.getThemeMode()
        (when (themeMode) {
            1 -> s.btnThemeLight; 2 -> s.btnThemeDark; else -> s.btnThemeSystem
        }).isChecked = true
        fun setThemeModeChecked(mode: Int) {
            s.btnThemeSystem.isChecked = mode == 0
            s.btnThemeLight.isChecked = mode == 1
            s.btnThemeDark.isChecked = mode == 2
        }
        s.themeToggleGroup.addOnButtonCheckedListener { _, checkedId, isChecked ->
            if (!isChecked) return@addOnButtonCheckedListener
            val mode = when (checkedId) {
                R.id.btn_theme_light -> 1
                R.id.btn_theme_dark -> 2
                else -> 0
            }
            prefs.setThemeMode(mode)
            setThemeModeChecked(mode)
            com.clipdownloader.App.applyTheme(mode)
        }

        // 保存到平台独立文件夹
        s.switchPlatformMaster.isChecked = prefs.isPlatformFoldersEnabled()
        s.switchPlatformMaster.setOnCheckedChangeListener { _, checked ->
            prefs.setPlatformFoldersEnabled(checked)
        }

        // 图集背景音乐（默认不存）
        s.switchSaveBgm.isChecked = prefs.isSaveBgm()
        s.switchSaveBgm.setOnCheckedChangeListener { _, checked ->
            prefs.setSaveBgm(checked)
        }

        // 抖音作品评论与回复保存（默认开；下载后由后台补齐队列慢速补全，详情页可手动更新）
        s.switchSaveComments.isChecked = prefs.isSaveComments()
        s.switchSaveComments.setOnCheckedChangeListener { _, checked ->
            prefs.setSaveComments(checked)
            if (!checked) {
                com.clipdownloader.download.CommentArchiveQueue.get(this).cancelPendingAuto()
            }
            commentBackfill?.refresh()
            refreshCommentBackfillSummary()
        }

        // 后台自动补齐评论（默认开）：下载完成后所有还没评论的作品排队慢速补，不用一个个点开
        s.switchCommentBackfill.isChecked = prefs.isCommentBackfillEnabled()
        s.switchCommentBackfill.setOnCheckedChangeListener { _, checked ->
            prefs.setCommentBackfillEnabled(checked)
            if (!checked) {
                com.clipdownloader.download.CommentArchiveQueue.get(this).cancelPendingBackfill()
            }
            commentBackfill?.refresh()
            refreshCommentBackfillSummary()
        }
        refreshCommentBackfillSummary()

        // 熄屏时继续补齐：手机熄屏久了系统会限制后台联网，请用户允许本应用「不受电池优化影响」
        s.layoutCommentBattery.setOnClickListener { requestIgnoreBatteryOptimizations() }

        // 补齐速度：稳 / 自适应，以及自适应的三个细项（最多几路、单路最快间隔、观察期）。
        // 默认值就是实测两万多轮请求零风控的那一组；往保守调只是慢一些
        fun pick(title: String, labels: List<String>, current: Int, onPick: (Int) -> Unit) {
            android.app.AlertDialog.Builder(this)
                .setTitle(title)
                .setSingleChoiceItems(labels.toTypedArray(), current) { dialog, which ->
                    onPick(which)
                    refreshSpeedSettings()
                    dialog.dismiss()
                }
                .setNegativeButton("取消", null)
                .show()
        }
        val speedOptions = intArrayOf(
            PreferencesManager.BACKFILL_SPEED_STEADY, PreferencesManager.BACKFILL_SPEED_ADAPTIVE
        )
        s.layoutCommentSpeed.setOnClickListener {
            pick(
                "补齐速度",
                listOf(
                    "稳：固定慢速，一次一个请求，作品之间停 20–40 秒（10 万条评论约 39 小时）",
                    "自适应：从慢起步，连续不出风控信号就自动提速到最多 8 路（10 万条评论约 1 个半小时）"
                ),
                speedOptions.indexOf(prefs.getCommentBackfillSpeed()).let { if (it >= 0) it else 1 }
            ) { which ->
                prefs.setCommentBackfillSpeed(speedOptions[which])
                commentBackfill?.refresh()
            }
        }
        s.layoutCommentStreams.setOnClickListener {
            val opts = com.clipdownloader.model.CommentGuard.BACKFILL_STREAM_OPTIONS
            pick(
                "自适应最多同时几路",
                opts.map { if (it == 1) "1 路（等于串行）" else if (it == 8) "8 路（实测用的就是它）" else "$it 路" },
                opts.indexOf(prefs.getCommentBackfillMaxStreams()).let { if (it >= 0) it else opts.lastIndex }
            ) { which -> prefs.setCommentBackfillMaxStreams(opts[which]) }
        }
        s.layoutCommentMinDelay.setOnClickListener {
            val opts = com.clipdownloader.model.CommentGuard.BACKFILL_MIN_DELAY_OPTIONS
            pick(
                "单路最快请求间隔",
                opts.map { if (it == 150L) "150 毫秒（标准，实测用的就是它）" else "$it 毫秒（保守，每一路大约慢一半）" },
                opts.indexOf(prefs.getCommentBackfillMinDelayMs()).let { if (it >= 0) it else 0 }
            ) { which -> prefs.setCommentBackfillMinDelayMs(opts[which]) }
        }
        s.layoutCommentSpeedup.setOnClickListener {
            val opts = com.clipdownloader.model.CommentGuard.BACKFILL_SPEEDUP_OPTIONS
            pick(
                "提速前的观察期",
                opts.map { if (it == 80) "每连续 80 次正常返回提一档（标准）" else "每连续 $it 次才提一档（谨慎，爬到最快要慢得多）" },
                opts.indexOf(prefs.getCommentBackfillSpeedUpEvery()).let { if (it >= 0) it else 0 }
            ) { which -> prefs.setCommentBackfillSpeedUpEvery(opts[which]) }
        }
        fun refreshCommentLimitSummary() {
            val lim = prefs.getCommentLimit()
            val rep = com.clipdownloader.model.CommentGuard.maxRepliesPerThread(lim)
            val threads = com.clipdownloader.model.CommentGuard.maxReplyThreads(lim)
            s.tvCommentLimit.text = if (lim == com.clipdownloader.model.CommentGuard.LIMIT_ALL) {
                "全部：抖音给多少存多少（主评一直翻到抖音说没有更多，每个楼的回复也翻到底）"
            } else {
                "${lim} 条主评（最多展 ${threads} 楼 · 每楼 ${rep} 条回复）"
            }
        }
        refreshCommentLimitSummary()
        s.layoutCommentLimit.setOnClickListener {
            val all = com.clipdownloader.model.CommentGuard.LIMIT_ALL
            val options = intArrayOf(all, 50, 100, 300, 1000)
            val labels = arrayOf(
                "全部（抖音给多少存多少 · 推荐）",
                "50 条主评（最多展 15 楼 · 每楼 20 条回复）",
                "100 条主评（最多展 25 楼 · 每楼 20 条回复）",
                "300 条主评（最多展 40 楼 · 每楼 30 条回复）",
                "1000 条主评（最多展 60 楼 · 每楼 50 条回复）"
            )
            val cur = options.indexOf(prefs.getCommentLimit()).let { if (it >= 0) it else 0 }
            android.app.AlertDialog.Builder(this)
                .setTitle("单作品评论抓取上限")
                .setSingleChoiceItems(labels, cur) { dialog, which ->
                    prefs.setCommentLimit(options[which])
                    refreshCommentLimitSummary()
                    // 上限变了：已经存过评论的作品由后台补齐自动补到新的范围
                    commentBackfill?.refresh()
                    dialog.dismiss()
                }
                .setNegativeButton("取消", null)
                .show()
        }

        // 微博解析端开关（仅首选通道=本地解析时显示）：开=PC 端，关=移动端
        s.switchWeiboEndpoint.isChecked = prefs.isWeiboPcEndpoint()
        s.switchWeiboEndpoint.setOnCheckedChangeListener { _, checked ->
            prefs.setWeiboPcEndpoint(checked)
        }

        // 首选解析通道：每个平台独立下拉（本地解析 / iiiLab / 云端通道）
        refreshAllChannelSpinners()

        // 云解析通道统一管理（独立设置行：新增/删除/编辑支持平台）
        s.btnManageChannels.setOnClickListener { showChannelEditor() }

        // 权限管理
        s.btnGrantNotification.setOnClickListener {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                notifPermissionPrompted = true
                notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
            } else {
                Toast.makeText(this, "当前系统版本无需通知权限", Toast.LENGTH_SHORT).show()
            }
        }
        s.btnGrantMedia.setOnClickListener {
            requestStoragePermissions()
        }

        // 导出日志：直接以纯文字分享，用于排查本地与云端解析失败原因
        s.btnExportLog.setOnClickListener { exportLog() }

        // 清除日志：清空日志文件（导出旁，带确认）
        s.btnClearLog.setOnClickListener {
            android.app.AlertDialog.Builder(this)
                .setTitle("清除日志")
                .setMessage("确定清空全部日志？清除后无法恢复。")
                .setPositiveButton("清除") { _, _ ->
                    com.clipdownloader.util.LogFile.clear()
                    Toast.makeText(this, "日志已清空", Toast.LENGTH_SHORT).show()
                }
                .setNegativeButton("取消", null)
                .show()
        }

        // 版本号跟随构建版本（build.gradle versionName），不再写死
        s.tvAppVersion.text = "ClipDownloader v${BuildConfig.VERSION_NAME}"

        // ==================== 外观（对齐 FlClash 主题页） ====================
        setupAppearance()


        refreshPermissionStatus()
    }

    /** 把日志文本通过系统分享面板直接以纯文字导出（不发 .txt 附件，排查解析失败用） */
    private fun exportLog() {
        scope.launch {
            val text = withContext(Dispatchers.IO) { com.clipdownloader.util.LogFile.getLogText() }
            try {
                // 只走 EXTRA_TEXT 纯文字：带 EXTRA_STREAM 时微信等会把分享当成文件附件发 .txt；
                // 超长时截断保留最近部分，避免撑爆 Binder 缓冲（TransactionTooLargeException）
                val maxChars = 100_000
                val share = if (text.length > maxChars)
                    "（日志过长，已截断为最近部分）\n" + text.takeLast(maxChars)
                else text
                val intent = Intent(Intent.ACTION_SEND).apply {
                    type = "text/plain"
                    putExtra(Intent.EXTRA_SUBJECT, "ClipDownloader 日志")
                    putExtra(Intent.EXTRA_TEXT, share)
                }
                startActivity(Intent.createChooser(intent, "导出日志"))
            } catch (e: Exception) {
                Toast.makeText(this@MainActivity, "导出日志失败：${e.message}", Toast.LENGTH_LONG).show()
            }
        }
    }

    // ==================== 首选解析通道下拉（每个平台独立一个，按支持通道装配） ====================

    private fun spinnerPickListener(values: List<String>, onPick: (String) -> Unit) =
        object : android.widget.AdapterView.OnItemSelectedListener {
            override fun onItemSelected(
                parent: android.widget.AdapterView<*>?, view: View?, position: Int, id: Long
            ) {
                if (position in values.indices) onPick(values[position])
            }

            override fun onNothingSelected(parent: android.widget.AdapterView<*>?) {}
        }

    /** 按平台重建全部首选解析通道下拉（国内 5+其他 + 海外 6+其他） */
    private fun refreshAllChannelSpinners() {
        binding.viewSettings.containerDomesticChannels.removeAllViews()
        binding.viewSettings.containerOverseasChannels.removeAllViews()
        for (platform in Platform.values()) {
            if (platform == Platform.OTHER) continue
            val key = platform.name.lowercase()
            val localLabel = when {
                key !in PreferencesManager.LOCAL_CAPABLE_KEYS -> null
                platform == Platform.TIKTOK -> "本地（tikwm）"
                platform == Platform.YOUTUBE -> "本地（InnerTube）"
                else -> "本地解析"
            }
            val summary = when (platform) {
                Platform.TIKTOK -> "本地=tikwm 免费接口；选中的通道优先，失败自动回落其余通道"
                Platform.YOUTUBE -> "本地=手机直连 InnerTube（含 PO token）；选中的通道优先，失败回落其余通道"
                Platform.INSTAGRAM, Platform.TWITTER, Platform.FACEBOOK, Platform.PINTEREST ->
                    "选中的通道优先，失败回落 iiiLab 与其他云端通道"
                else -> "选中的通道优先，失败自动回落其余通道（本地解析兜底）"
            }
            val container = if (platform.isOverseas)
                binding.viewSettings.containerOverseasChannels
            else
                binding.viewSettings.containerDomesticChannels
            container.addView(buildPlatformChannelRow(platform.displayName, key, localLabel, summary))
        }
        // 未知链接兜底（识别不出的平台按 OTHER 走国外调度，国内其他首选仅云端通道参与）
        binding.viewSettings.containerDomesticChannels.addView(
            buildPlatformChannelRow(
                "国内其他", PreferencesManager.ChannelPlatforms.DOMESTIC_OTHER, null,
                "无法识别的国内链接首选通道，失败自动回落其余通道"
            )
        )
        binding.viewSettings.containerOverseasChannels.addView(
            buildPlatformChannelRow(
                "国外其他", PreferencesManager.ChannelPlatforms.OVERSEAS_OTHER, null,
                "无法识别的国外链接首选通道，失败回落 iiiLab 与其他云端通道"
            )
        )
        refreshWeiboEndpointVisibility()
    }

    /**
     * 平台通道下拉：固定项（本地解析[仅本地支持的平台]/iiiLab，按勾选过滤）
     * + 支持该平台 key 的云端通道（url 为值，名字为显示）
     */
    private fun buildPlatformChannelRow(
        title: String,
        key: String,
        localLabel: String?,
        summary: String
    ): View {
        val row = ItemPlatformChannelBinding.inflate(layoutInflater)
        row.tvPlatformChannelTitle.text = title
        row.tvPlatformChannelSummary.text = summary

        val fixed = buildList {
            if (localLabel != null) add("local" to localLabel)
            if (key in prefs.getIiiLabPlatforms()) add("iiilab" to "iiiLab")
        }
        val channels = prefs.getCloudChannels().filter { it.platforms.isEmpty() || key in it.platforms }
        val values = fixed.map { it.first } + channels.map { it.url }
        val labels = fixed.map { it.second } + channels.map { channelLabel(it) }
        row.spinnerPlatformChannel.adapter = android.widget.ArrayAdapter(
            this, android.R.layout.simple_spinner_dropdown_item, labels
        )
        row.spinnerPlatformChannel.setSelection(
            values.indexOfFirst { it == prefs.getPlatformChannel(key) }.coerceAtLeast(0), false
        )
        row.spinnerPlatformChannel.onItemSelectedListener =
            spinnerPickListener(values) {
                prefs.setPlatformChannel(key, it)
                // 微博选回本地解析时需立刻恢复「微博解析端」开关行
                if (key == "weibo") refreshWeiboEndpointVisibility()
            }
        return row.root
    }

    /** 微博解析端行：仅微博首选通道=本地解析时显示 */
    private fun refreshWeiboEndpointVisibility() {
        binding.viewSettings.layoutWeiboEndpoint.visibility =
            if (prefs.getPlatformChannel("weibo") == PreferencesManager.CHANNEL_LOCAL)
                View.VISIBLE else View.GONE
    }

    private fun channelLabel(c: PreferencesManager.CloudChannel): String {
        return c.name.ifBlank {
            try { java.net.URI(c.url).host ?: c.url.take(40) } catch (_: Exception) { c.url.take(40) }
        }
    }

    /** 云解析通道统一管理：列表（点击编辑 / 删除）+「新增通道」弹窗（通道信息+支持平台） */
    private fun showChannelEditor() {
        val ctx = this
        val channels = prefs.getCloudChannels().toMutableList()
        val container = android.widget.LinearLayout(ctx).apply {
            orientation = android.widget.LinearLayout.VERTICAL
            setPadding(40, 24, 40, 24)
        }
        val scroll = android.widget.ScrollView(ctx)
        val listLayout = android.widget.LinearLayout(ctx).apply {
            orientation = android.widget.LinearLayout.VERTICAL
        }

        fun rebuild() {
            listLayout.removeAllViews()
            // 内置通道：iiiLab（协议内置，地址不可改；支持平台可配置，点击编辑）
            listLayout.addView(android.widget.LinearLayout(ctx).apply {
                orientation = android.widget.LinearLayout.VERTICAL
                setPadding(0, 12, 0, 12)
                isClickable = true
                setOnClickListener { showIiiLabPlatformsDialog { rebuild() } }
                addView(android.widget.TextView(ctx).apply {
                    text = "iiiLab（内置）"
                    textSize = 14f
                    setTextColor(android.graphics.Color.parseColor("#FF1B6EF3"))
                })
                addView(android.widget.TextView(ctx).apply {
                    val set = prefs.getIiiLabPlatforms()
                    text = "支持：" + when {
                        set.isEmpty() -> "无（已全部停用）"
                        else -> set.joinToString(" · ") { PreferencesManager.ChannelPlatforms.labelOf(it) }
                    }
                    textSize = 11f
                    setTextColor(0xFF666666.toInt())
                })
            })
            channels.forEachIndexed { i, c ->
                val item = android.widget.LinearLayout(ctx).apply {
                    orientation = android.widget.LinearLayout.VERTICAL
                    setPadding(0, 12, 0, 12)
                    isClickable = true
                    // 点击条目 → 编辑通道信息与支持平台
                    setOnClickListener {
                        showChannelFormDialog(c) { updated ->
                            channels[i] = updated
                            rebuild()
                        }
                    }
                }
                val head = android.widget.LinearLayout(ctx).apply {
                    orientation = android.widget.LinearLayout.HORIZONTAL
                    gravity = android.view.Gravity.CENTER_VERTICAL
                }
                head.addView(android.widget.TextView(ctx).apply {
                    text = channelLabel(c)
                    textSize = 14f
                    setTextColor(android.graphics.Color.parseColor("#FF1B6EF3"))
                    layoutParams = android.widget.LinearLayout.LayoutParams(
                        0, android.view.ViewGroup.LayoutParams.WRAP_CONTENT, 1f
                    )
                })
                head.addView(android.widget.Button(ctx).apply {
                    text = "删除"
                    textSize = 12f
                    setOnClickListener {
                        channels.removeAt(i)
                        rebuild()
                    }
                })
                item.addView(head)
                item.addView(android.widget.TextView(ctx).apply {
                    text = "支持：${PreferencesManager.ChannelPlatforms.summary(c.platforms)}"
                    textSize = 11f
                    setTextColor(0xFF666666.toInt())
                })
                item.addView(android.widget.TextView(ctx).apply {
                    text = c.url
                    textSize = 10f
                    setTextColor(0xFF888888.toInt())
                    maxLines = 2
                })
                listLayout.addView(item)
            }
            if (channels.isEmpty()) {
                listLayout.addView(android.widget.TextView(ctx).apply {
                    text = "暂无通道（保存后将恢复默认）"
                    textSize = 12f
                    setTextColor(0xFF888888.toInt())
                })
            }
        }
        rebuild()

        val btnAdd = android.widget.Button(ctx).apply {
            text = "新增通道"
            setOnClickListener {
                showChannelFormDialog(null) { ch ->
                    channels.add(ch)
                    rebuild()
                }
            }
        }
        container.addView(listLayout)
        container.addView(btnAdd)
        scroll.addView(container)

        fun refreshAllChannelSpinners() = this@MainActivity.refreshAllChannelSpinners()

        android.app.AlertDialog.Builder(this)
            .setTitle("云解析通道（国内/国外统一管理）")
            .setView(scroll)
            .setPositiveButton("保存") { _, _ ->
                if (channels.isEmpty()) {
                    Toast.makeText(this, "至少保留一个通道，已恢复默认", Toast.LENGTH_SHORT).show()
                }
                prefs.setCloudChannels(channels)
                refreshAllChannelSpinners()
            }
            .setNeutralButton("恢复默认") { _, _ ->
                prefs.setCloudChannels(emptyList())
                refreshAllChannelSpinners()
            }
            .setNegativeButton("取消", null)
            .show()
    }

    /**
     * 平台勾选区（全选 + 国内/国外分组 + 两个「其他」），加到 root 里。
     * 返回 (全选框, key→勾选框)；勾选状态由调用方初始化。
     */
    private fun addPlatformCheckboxes(
        root: android.widget.LinearLayout
    ): Pair<android.widget.CheckBox, LinkedHashMap<String, android.widget.CheckBox>> {
        val ctx = this
        fun header(title: String) = android.widget.TextView(ctx).apply {
            text = title
            textSize = 13f
            setTextColor(android.graphics.Color.parseColor("#FF1B6EF3"))
            setPadding(0, 16, 0, 4)
        }
        val allCheck = android.widget.CheckBox(ctx).apply { text = "支持平台：全选" }
        val boxes = LinkedHashMap<String, android.widget.CheckBox>()
        fun addOption(key: String, label: String) {
            android.widget.CheckBox(ctx).apply {
                text = label
                boxes[key] = this
                root.addView(this)
            }
        }

        root.addView(allCheck)
        root.addView(header("国内平台"))
        PreferencesManager.ChannelPlatforms.DOMESTIC.forEach { (k, v) -> addOption(k, v) }
        addOption(PreferencesManager.ChannelPlatforms.DOMESTIC_OTHER, "国内其他")
        root.addView(header("国外平台"))
        PreferencesManager.ChannelPlatforms.OVERSEAS.forEach { (k, v) -> addOption(k, v) }
        addOption(PreferencesManager.ChannelPlatforms.OVERSEAS_OTHER, "国外其他")

        // 全选用 Click 监听：程序设置 isChecked（单项联动刷新全选态）不会触发它，
        // 避免「取消一个单项 → 全选被置否 → 全选监听又清空所有项」的回环。
        // 注意必须先把目标值取出再用：循环里设置单项会触发单项监听器改写
        // allCheck.isChecked（中途有未勾选项时被置 false），若循环内每次重读
        // allCheck.isChecked，第二个起的单项就会被错误地设为 false（点全选只多选一个）。
        allCheck.setOnClickListener {
            val target = allCheck.isChecked
            boxes.values.forEach { cb -> cb.isChecked = target }
        }
        boxes.values.forEach { cb ->
            cb.setOnCheckedChangeListener { _, _ ->
                allCheck.isChecked = boxes.values.all { it.isChecked }
            }
        }
        return allCheck to boxes
    }

    /** iiiLab 内置通道：设置支持平台（国内+国外都可选；保存后立即生效并刷新下拉） */
    private fun showIiiLabPlatformsDialog(onSaved: () -> Unit) {
        val ctx = this
        val root = android.widget.LinearLayout(ctx).apply {
            orientation = android.widget.LinearLayout.VERTICAL
            setPadding(40, 24, 40, 24)
        }
        root.addView(android.widget.TextView(ctx).apply {
            text = "iiiLab 是内置解析通道（协议内置、地址不可改）。勾选的平台才会走 iiiLab；" +
                "全部取消 = 所有平台停用 iiiLab。保存后立即生效。"
            textSize = 11f
            setTextColor(0xFF888888.toInt())
            setPadding(0, 0, 0, 8)
        })
        val (allCheck, boxes) = addPlatformCheckboxes(root)
        val current = prefs.getIiiLabPlatforms()
        boxes.forEach { (k, cb) -> cb.isChecked = k in current }
        allCheck.isChecked = boxes.values.all { it.isChecked }

        val scroll = android.widget.ScrollView(ctx).apply { addView(root) }
        android.app.AlertDialog.Builder(this)
            .setTitle("iiiLab（内置）· 支持平台")
            .setView(scroll)
            .setPositiveButton("保存") { _, _ ->
                prefs.setIiiLabPlatforms(boxes.filterValues { it.isChecked }.keys)
                refreshAllChannelSpinners()
                onSaved()
            }
            .setNegativeButton("取消", null)
            .show()
    }

    /** 通道信息表单弹窗（新增/编辑共用）：名称、地址、支持平台勾选（全选 + 国内/国外分组 + 其他） */
    private fun showChannelFormDialog(
        initial: PreferencesManager.CloudChannel?,
        onSave: (PreferencesManager.CloudChannel) -> Unit
    ) {
        val ctx = this
        val root = android.widget.LinearLayout(ctx).apply {
            orientation = android.widget.LinearLayout.VERTICAL
            setPadding(40, 24, 40, 24)
        }
        val inputName = android.widget.EditText(ctx).apply {
            hint = "名称（可选，如：MaxHelper）"
            isSingleLine = true
            initial?.name?.takeIf { it.isNotBlank() }?.let { setText(it) }
        }
        val inputUrl = android.widget.EditText(ctx).apply {
            hint = "https://your-api/parse （以 ?url= 拼接分享链接）"
            isSingleLine = true
            initial?.url?.let { setText(it) }
        }
        root.addView(inputName)
        root.addView(inputUrl)

        val (allCheck, boxes) = addPlatformCheckboxes(root)
        // 初始勾选：编辑按已有配置（空集=旧数据视为全选）；新增默认全选
        val selected = initial?.platforms?.takeIf { it.isNotEmpty() }
        boxes.forEach { (k, cb) -> cb.isChecked = selected?.let { k in it } ?: true }
        allCheck.isChecked = boxes.values.all { it.isChecked }

        val scroll = android.widget.ScrollView(ctx).apply { addView(root) }

        android.app.AlertDialog.Builder(this)
            .setTitle(if (initial == null) "新增云解析通道" else "编辑云解析通道")
            .setView(scroll)
            .setPositiveButton("确定") { _, _ ->
                val url = inputUrl.text?.toString()?.trim().orEmpty()
                if (!url.startsWith("http")) {
                    Toast.makeText(this, "未保存：地址需以 http 开头", Toast.LENGTH_LONG).show()
                    return@setPositiveButton
                }
                val name = inputName.text?.toString()?.trim().orEmpty().ifBlank {
                    try { java.net.URI(url).host ?: url.take(20) } catch (_: Exception) { url.take(20) }
                }
                onSave(
                    PreferencesManager.CloudChannel(
                        name = name,
                        url = url,
                        note = initial?.note ?: "自定义通道",
                        platforms = boxes.filterValues { it.isChecked }.keys
                    )
                )
            }
            .setNegativeButton("取消", null)
            .show()
    }

    private fun refreshPermissionStatus() {
        val s = binding.viewSettings
        val notifGranted = Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU ||
            ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED
        s.tvNotificationStatus.text = if (notifGranted) "已授予" else "未授予"
        s.tvMediaStatus.text = if (hasStoragePermission()) "已授予" else "未授予（无法保存文件）"
    }

    private fun hasStoragePermission(): Boolean {
        return when {
            Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU ->
                ContextCompat.checkSelfPermission(this, Manifest.permission.READ_MEDIA_IMAGES) == PackageManager.PERMISSION_GRANTED &&
                    ContextCompat.checkSelfPermission(this, Manifest.permission.READ_MEDIA_VIDEO) == PackageManager.PERMISSION_GRANTED
            Build.VERSION.SDK_INT > Build.VERSION_CODES.Q ->
                true // Android 11+ 分区存储，无需显式申请
            Build.VERSION.SDK_INT == Build.VERSION_CODES.Q ->
                // Android 10：requestLegacyExternalStorage 仍需 WRITE_EXTERNAL_STORAGE，
                // 与 requestStoragePermissions() 的申请列表保持一致，不能一律报已授予
                ContextCompat.checkSelfPermission(this, Manifest.permission.WRITE_EXTERNAL_STORAGE) == PackageManager.PERMISSION_GRANTED
            else ->
                ContextCompat.checkSelfPermission(this, Manifest.permission.WRITE_EXTERNAL_STORAGE) == PackageManager.PERMISSION_GRANTED
        }
    }

    /** 首次启动：先弹通知权限，结果回来后再弹媒体权限（串行，避免两个弹窗叠一起） */
    private fun requestPermissions() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            if (ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS)
                != PackageManager.PERMISSION_GRANTED) {
                notifPermissionPrompted = true
                pendingStoragePrompt = true
                notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
                // 媒体权限等通知弹窗结果回来后由 launcher 回调拉起
                return
            }
        }
        requestStoragePermissions()
    }

    /** 申请媒体/存储权限（设置页「授权」按钮与首次启动共用） */
    private fun requestStoragePermissions() {
        val storagePerms = mutableListOf<String>()
        if (Build.VERSION.SDK_INT <= Build.VERSION_CODES.Q) {
            storagePerms.add(Manifest.permission.WRITE_EXTERNAL_STORAGE)
        }
        if (Build.VERSION.SDK_INT <= Build.VERSION_CODES.P) {
            storagePerms.add(Manifest.permission.READ_EXTERNAL_STORAGE)
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            storagePerms.add(Manifest.permission.READ_MEDIA_IMAGES)
            storagePerms.add(Manifest.permission.READ_MEDIA_VIDEO)
        }
        if (storagePerms.isNotEmpty()) {
            val toRequest = storagePerms.filter {
                ContextCompat.checkSelfPermission(this, it) != PackageManager.PERMISSION_GRANTED
            }
            if (toRequest.isNotEmpty()) {
                storagePermissionLauncher.launch(toRequest.toTypedArray())
            }
        }
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        // 只在「真正从后台回到前台」后的第一次获焦时检查剪贴板。
        // pendingClipboardCheck 由 ProcessLifecycleOwner.onStart（前台进入）/ 冷启动置位，
        // 通知栏下拉上滑、Dialog 开关等瞬时焦点变化不会置位，因此不会重复触发下载。
        // Android 12+ 要求 App 拥有输入焦点才能 getPrimaryClip()，所以读剪贴板放在获焦回调里。
        // 走合并刷新：弹窗开关、下拉通知栏等焦点变化很频繁，直接全量刷新会闪
        if (::binding.isInitialized && hasFocus) scheduleListRefresh()
        // 应用仍处于锁定态时，绝不读剪贴板（避免未解锁就自动下载暴露内容）
        if (hasFocus && pendingClipboardCheck && !com.clipdownloader.util.PrivacyLockManager.isLocked(this)) {
            pendingClipboardCheck = false
            autoDownloadFromClipboard()
        }
    }

    override fun onResume() {
        super.onResume()
        if (::binding.isInitialized) {
            refreshPermissionStatus()
            // 从系统的电池优化确认框回来，刷新「熄屏时也继续补齐」的状态
            refreshCommentBatterySummary()
            // 从设置改过应用锁 / 防截屏后回到前台，立即按最新偏好重打标记
            com.clipdownloader.util.PrivacyLockManager.applySecureFlag(this)
            // 仍处于锁定态时不做剪贴板自动下载等任何内容操作，由 App.ActivityLifecycleCallbacks 统一拉起锁屏
            if (com.clipdownloader.util.PrivacyLockManager.isLocked(this)) {
                return
            }
        }
        // 刚从作品详情 / 相册 / 分享面板回来：磁盘上的文件可能变了而记录没变，作品库要重新归并
        libraryInputSignature = ""
        refreshDownloadsList()
        // 兜底：下载在 IO 协程推进，事件通知万一丢失也能靠轮询保证列表实时
        uiHandler.removeCallbacks(uiRefreshRunnable)
        uiHandler.postDelayed(uiRefreshRunnable, UI_REFRESH_MS)
    }

    override fun onPause() {
        super.onPause()
        uiHandler.removeCallbacks(uiRefreshRunnable)
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putBoolean(KEY_PENDING_STORAGE_PROMPT, pendingStoragePrompt)
    }

    private val uiHandler = android.os.Handler(android.os.Looper.getMainLooper())

    private var listRefreshScheduled = false

    /** 合并刷新请求：200ms 内多次触发只执行一次，执行时读取最新状态（不会用旧快照） */
    private fun scheduleListRefresh() {
        if (listRefreshScheduled) return
        listRefreshScheduled = true
        uiHandler.postDelayed({
            listRefreshScheduled = false
            refreshDownloadsList()
        }, LIST_REFRESH_MIN_INTERVAL_MS)
    }

    private val uiRefreshRunnable = object : Runnable {
        override fun run() {
            if (::binding.isInitialized) scheduleListRefresh()
            uiHandler.postDelayed(this, UI_REFRESH_MS)
        }
    }

    private fun autoDownloadFromClipboard() {
        if (!prefs.isAutoReadClipboardOnLaunch()) return
        val text = readClipboard() ?: return
        if (text.isBlank()) return
        if (consumedClips.contains(text)) return
        PlatformParser.extractUrl(text) ?: return
        // 记录已消费（内存 + 持久化），同一条链接不会重复自动下载
        consumedClips.add(text)
        prefs.addConsumedClip(text)
        Toast.makeText(this, "检测到剪贴板有链接，自动开始下载", Toast.LENGTH_SHORT).show()
        startDownload(text)
    }

    override fun onDestroy() {
        super.onDestroy()
        // 进程级 observer 必须移除：它与进程同寿，不移除每次重建泄漏一个 Activity
        ProcessLifecycleOwner.get().lifecycle.removeObserver(processObserver)
        // 清掉已 post 的延迟任务，销毁后不再触碰 binding
        uiHandler.removeCallbacksAndMessages(null)
        scope.cancel()
        parseProgressListener?.let { downloadManager.removeParseProgressListener(it) }
        batchListener?.let { downloadManager.removeBatchListener(it) }
        recordListener?.let { recordStore.removeListener(it) }
        savedProfilesListener?.let { savedProfileStore.removeListener(it) }
        commentDoneListener?.let {
            com.clipdownloader.download.CommentArchiveQueue.get(this).removeCompletionListener(it)
        }
        backfillListener?.let { commentBackfill?.removeListener(it) }
        commentStateListener?.let {
            com.clipdownloader.download.CommentArchiveQueue.get(this).removeStateListener(it)
        }
        uiHandler.removeCallbacks(backfillRender)
    }
}
