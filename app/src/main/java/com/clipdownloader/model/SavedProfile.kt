package com.clipdownloader.model

/**
 * 已下载过的博主主页（供「主页下载」一键复用与增量拉新）。
 *
 * 唯一标识由 [key] 决定：有规范 [profileId] 时按 `平台 + profileId` 去重，
 * 老记录尚未展开短链时暂以 `平台 + 原始链接` 兜底，首次拉新展开后自动升级并合并。
 */
data class SavedProfile(
    val platform: Platform,
    /** 规范主页 ID：抖音 sec_uid / B站 mid / 快手 userId；老记录未展开短链时可为空 */
    val profileId: String = "",
    /** 可直接拉取的主页地址（有 profileId 时优先存规范长链，否则保留原 shareText） */
    val profileUrl: String,
    val author: String = "",
    val avatarUrl: String = "",
    /** 最近一次解析/下载/查新时间（毫秒） */
    val lastCheckedAt: Long = 0L,
    /** 最近一次已知的博主总作品数（0 = 未知；增量早停不拿局部页数覆盖更大的全量数） */
    val lastTotalWorks: Int = 0,
    /**
     * 该博主是否已有过一次完整拉取并顺利完成（未受抖音游客登录墙截断、未中途失败/取消）。
     * 仅在 true 时，增量拉新才启用「连续整页均已下载则提前停页」，
     * 防止游客转登录或上次中途取消后漏掉旧作品。
     */
    val completeFetch: Boolean = false,
    /** 最近一次拉新/下载的状态摘要（供列表副文案直观展示） */
    val lastStatus: String = ""
) {
    val key: String
        get() = SavedProfiles.keyOf(platform, profileId, profileUrl)
}

/**
 * 已保存博主主页的纯 Kotlin 归并、规范化、老记录迁移与增量早停判据（无 Android 依赖，附单测）。
 */
object SavedProfiles {

    private val DOUYIN_USER_REGEX = Regex("douyin\\.com/user/(MS4w[A-Za-z0-9_-]+)")
    private val DOUYIN_SHARE_REGEX = Regex("iesdouyin\\.com/share/user/([A-Za-z0-9._-]+)")
    private val BILI_SPACE_REGEX = Regex("(?:space|m)\\.bilibili\\.com/(?:space/)?(\\d+)")
    private val KUAISHOU_PROFILE_REGEX = Regex("kuaishou\\.com/profile/([A-Za-z0-9_-]+)")
    private val KUAISHOU_FW_REGEX = Regex("chenzhongtech\\.com/fw/user/([A-Za-z0-9_.-]+)")

    /** 构造规范主页 URL（无短链失效风险，可直接被 PlatformParser.detectProfile 识别） */
    fun canonicalUrl(platform: Platform, profileId: String): String {
        val id = profileId.trim()
        if (id.isEmpty()) return ""
        return when (platform) {
            Platform.DOUYIN -> "https://www.douyin.com/user/$id"
            Platform.BILIBILI -> "https://space.bilibili.com/$id"
            Platform.KUAISHOU -> "https://www.kuaishou.com/profile/$id"
            else -> ""
        }
    }

    /** 唯一键：有规范 profileId 用 `PLATFORM:id`，否则退回 `PLATFORM:raw:url` */
    fun keyOf(platform: Platform, profileId: String, fallbackUrl: String): String {
        val id = profileId.trim()
        return if (id.isNotEmpty()) "${platform.name}:$id"
        else "${platform.name}:raw:${fallbackUrl.trim()}"
    }

    /** 从任意链接或分享文本提取规范主页 ID（与 PlatformParser.detectProfile 规则一致） */
    fun extractProfileId(platform: Platform, text: String): String {
        val raw = text.trim()
        if (raw.isEmpty()) return ""
        return when (platform) {
            Platform.DOUYIN -> DOUYIN_USER_REGEX.find(raw)?.groupValues?.get(1)
                ?: DOUYIN_SHARE_REGEX.find(raw)?.groupValues?.get(1)
                ?: ""
            Platform.BILIBILI -> BILI_SPACE_REGEX.find(raw)?.groupValues?.get(1) ?: ""
            Platform.KUAISHOU -> KUAISHOU_PROFILE_REGEX.find(raw)?.groupValues?.get(1)
                ?: KUAISHOU_FW_REGEX.find(raw)?.groupValues?.get(1)
                ?: ""
            else -> ""
        }
    }

    /**
     * 插入或更新一个博主：
     * - 按 [SavedProfile.key]（以及可选的 [replacedKey]，用于短链记录展开后升级为规范键）去重；
     * - 保留旧条目里已有的昵称/头像/全量作品数（新数据为空或 0 时不把好数据盖掉）；
     * - 若本次是提前停页的局部拉取（[preserveLargerTotal] = true），总作品数取两者较大值；
     * - 按 [SavedProfile.lastCheckedAt] 降序排列。
     */
    fun upsert(
        list: List<SavedProfile>,
        incoming: SavedProfile,
        replacedKey: String? = null,
        preserveLargerTotal: Boolean = false
    ): List<SavedProfile> {
        val targetKeys = buildSet {
            add(incoming.key)
            if (!replacedKey.isNullOrBlank()) add(replacedKey)
        }
        val existing = list.firstOrNull { it.key in targetKeys }
        val normalizedId = incoming.profileId.trim().ifBlank { existing?.profileId.orEmpty() }
        val normalizedUrl = canonicalUrl(incoming.platform, normalizedId)
            .ifBlank { incoming.profileUrl.trim() }
            .ifBlank { existing?.profileUrl.orEmpty() }
        val total = when {
            incoming.lastTotalWorks <= 0 -> existing?.lastTotalWorks ?: 0
            preserveLargerTotal -> maxOf(incoming.lastTotalWorks, existing?.lastTotalWorks ?: 0)
            else -> incoming.lastTotalWorks
        }
        val merged = SavedProfile(
            platform = incoming.platform,
            profileId = normalizedId,
            profileUrl = normalizedUrl,
            author = incoming.author.trim().ifBlank { existing?.author.orEmpty() },
            avatarUrl = incoming.avatarUrl.trim().ifBlank { existing?.avatarUrl.orEmpty() },
            lastCheckedAt = if (incoming.lastCheckedAt > 0L) incoming.lastCheckedAt
            else existing?.lastCheckedAt ?: 0L,
            lastTotalWorks = total,
            completeFetch = incoming.completeFetch || (existing?.completeFetch == true),
            lastStatus = incoming.lastStatus.ifBlank { existing?.lastStatus.orEmpty() }
        )
        val remaining = list.filterNot { it.key in targetKeys || it.key == merged.key }
        return (listOf(merged) + remaining).sortedByDescending { it.lastCheckedAt }
    }

    /**
     * 从历史下载记录（仅 `isProfile == true`）一次性迁移出「已下载的博主」。
     * 同一博主的多条批次记录自动合并；迁移条目默认 `completeFetch = false`（保守策略：
     * 不假定历史批次曾完整拉完，首次拉新走一次全量后自动开启早停）。
     */
    fun migrateFromRecords(records: List<DownloadRecord>): List<SavedProfile> {
        var result = emptyList<SavedProfile>()
        // 从旧到新依次 upsert，让最新记录的昵称/头像/时间戳覆盖更早批次
        records
            .filter { it.isProfile }
            .sortedBy { it.timestamp }
            .forEach { rec ->
                val id = rec.mediaId.trim().ifBlank { extractProfileId(rec.platform, rec.shareText) }
                val url = canonicalUrl(rec.platform, id).ifBlank { rec.shareText.trim() }
                if (url.isBlank()) return@forEach
                val profile = SavedProfile(
                    platform = rec.platform,
                    profileId = id,
                    profileUrl = url,
                    author = rec.title.trim(),
                    avatarUrl = rec.avatarUrl.trim(),
                    lastCheckedAt = rec.timestamp,
                    lastTotalWorks = 0,
                    completeFetch = false,
                    lastStatus = ""
                )
                result = upsert(result, profile)
            }
        return result
    }

    /**
     * 增量拉新分页早停判据：
     * 当前页拉回的作品 ID 列表非空、且**本页每一个作品都已下载过**时，说明已跨过上次断点
     * （即便首页前几条有置顶旧作品，只要发过任何 1 条新作品，本页就会出现未知 ID 而不会误停）。
     */
    fun shouldStopAfterPage(pageWorkIds: List<String>, isKnown: (String) -> Boolean): Boolean {
        val valid = pageWorkIds.filter { it.isNotBlank() }
        return valid.isNotEmpty() && valid.all(isKnown)
    }
}
