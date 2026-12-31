package com.clipdownloader.util

import android.content.Context
import android.content.SharedPreferences
import com.clipdownloader.model.CommentGuard

class PreferencesManager(context: Context) {

    private val prefs: SharedPreferences =
        context.getSharedPreferences("settings", Context.MODE_PRIVATE)

    // === 主题模式：0=跟随系统 1=浅色 2=深色 ===
    fun getThemeMode(): Int = prefs.getInt("theme_mode", 0)
    fun setThemeMode(mode: Int) {
        prefs.edit().putInt("theme_mode", mode).apply()
    }

    // ==================== 外观设置（对齐 FlClash 的 ThemeProps / AppSettingProps） ====================

    /** 主题色种子（ARGB）。默认与 FlClash 一致：0xFFF44847。0 表示跟随系统动态取色 */
    fun getPrimaryColor(): Int = readPref("appearance_primary_color", DEFAULT_PRIMARY_COLOR) {
        prefs.getInt("appearance_primary_color", DEFAULT_PRIMARY_COLOR)
    }

    fun setPrimaryColor(color: Int) {
        prefs.edit().putInt("appearance_primary_color", color).apply()
    }

    /** 色彩风格：0=鲜明 vivid 1=着色 tinted 2=柔和 soft 3=单色 monochrome */
    fun getColorStyle(): Int = readPref("appearance_color_style", 0) {
        prefs.getInt("appearance_color_style", 0)
    }.coerceIn(0, 3)

    fun setColorStyle(style: Int) {
        prefs.edit().putInt("appearance_color_style", style.coerceIn(0, 3)).apply()
    }

    /** 纯黑模式（仅深色生效） */
    fun isPureBlack(): Boolean = readPref("appearance_pure_black", false) {
        prefs.getBoolean("appearance_pure_black", false)
    }

    fun setPureBlack(enabled: Boolean) {
        prefs.edit().putBoolean("appearance_pure_black", enabled).apply()
    }

    /** 列表样式：0=分隔线 divided 1=分段卡片 segmented */
    fun getListStyle(): Int = readPref("appearance_list_style", 0) {
        prefs.getInt("appearance_list_style", 0)
    }.coerceIn(0, 1)

    fun setListStyle(style: Int) {
        prefs.edit().putInt("appearance_list_style", style.coerceIn(0, 1)).apply()
    }

    /** 列表行前缀图标加底板 */
    fun isFilledPrefixIcons(): Boolean = readPref("appearance_filled_prefix_icons", true) {
        prefs.getBoolean("appearance_filled_prefix_icons", true)
    }

    fun setFilledPrefixIcons(enabled: Boolean) {
        prefs.edit().putBoolean("appearance_filled_prefix_icons", enabled).apply()
    }

    /** 底部导航栏悬浮（默认开，与 FlClash 一致） */
    fun isFloatingNavigationBar(): Boolean = readPref("appearance_floating_nav", true) {
        prefs.getBoolean("appearance_floating_nav", true)
    }

    fun setFloatingNavigationBar(enabled: Boolean) {
        prefs.edit().putBoolean("appearance_floating_nav", enabled).apply()
    }

    /** 标签页切换动画：0=淡入淡出 fade（默认） 1=滑动 slide */
    fun getTabAnimation(): Int = readPref("appearance_tab_animation", 0) {
        prefs.getInt("appearance_tab_animation", 0)
    }.coerceIn(0, 1)

    fun setTabAnimation(anim: Int) {
        prefs.edit().putInt("appearance_tab_animation", anim.coerceIn(0, 1)).apply()
    }

    /** 文字缩放开关与倍率（0.8 ~ 1.4） */
    fun isTextScaleEnabled(): Boolean = readPref("appearance_text_scale_enabled", false) {
        prefs.getBoolean("appearance_text_scale_enabled", false)
    }

    fun setTextScaleEnabled(enabled: Boolean) {
        prefs.edit().putBoolean("appearance_text_scale_enabled", enabled).apply()
    }

    fun getTextScale(): Float = readPref("appearance_text_scale", 1.0f) {
        prefs.getFloat("appearance_text_scale", 1.0f)
    }.coerceIn(0.8f, 1.4f)

    fun setTextScale(scale: Float) {
        prefs.edit().putFloat("appearance_text_scale", scale.coerceIn(0.8f, 1.4f)).apply()
    }

    // === 按平台独立文件夹保存（开=平台/博主子文件夹，关=全部存根目录） ===
    fun isPlatformFoldersEnabled(): Boolean = prefs.getBoolean("platform_folder_enabled", true)

    fun setPlatformFoldersEnabled(enabled: Boolean) {
        prefs.edit().putBoolean("platform_folder_enabled", enabled).apply()
    }

    // === 图集背景音乐（默认关）：关=没有逐项勾选的下载入口不下载音乐条目，首页勾选列表里默认不勾 ===
    fun isSaveBgm(): Boolean = prefs.getBoolean("save_bgm", false)

    fun setSaveBgm(enabled: Boolean) {
        prefs.edit().putBoolean("save_bgm", enabled).apply()
    }

    // === 作品评论保存（抖音）：默认开，按防风控策略自动拉取单作品/小批量评论、回复与配图 ===
    fun isSaveComments(): Boolean = prefs.getBoolean("save_comments", true)

    fun setSaveComments(enabled: Boolean) {
        prefs.edit().putBoolean("save_comments", enabled).apply()
    }

    /**
     * 单个作品评论抓取上限：[com.clipdownloader.model.CommentGuard.LIMIT_ALL]（0）= 全部，抖音给多少存多少（默认）；
     * 也可以选 50 / 100 / 300 / 1000 条主评（配套的展开楼数、每楼回复数见 [com.clipdownloader.model.CommentGuard]）。
     *
     * 旧版本的默认值是 100 条。从旧版本升上来时，如果还是 100（没改过，或者当时选的就是 100），
     * 第一次读取时迁移成「全部」；想要 100 的可以在设置里再选回去。
     */
    fun getCommentLimit(): Int {
        if (!readPref("comment_limit_migrated", false) { prefs.getBoolean("comment_limit_migrated", false) }) {
            val legacyIsDefault = prefs.contains("comment_limit") &&
                readPref("comment_limit", false) { prefs.getInt("comment_limit", 0) == 100 }
            prefs.edit()
                .putBoolean("comment_limit_migrated", true)
                .apply()
            if (legacyIsDefault) prefs.edit().putInt("comment_limit", CommentGuard.LIMIT_ALL).apply()
        }
        val v = readPref("comment_limit", CommentGuard.LIMIT_ALL) { prefs.getInt("comment_limit", CommentGuard.LIMIT_ALL) }
        return if (v == CommentGuard.LIMIT_ALL) CommentGuard.LIMIT_ALL else v.coerceIn(20, 2000)
    }

    fun setCommentLimit(limit: Int) {
        prefs.edit()
            .putInt("comment_limit", if (limit == CommentGuard.LIMIT_ALL) 0 else limit.coerceIn(20, 2000))
            .putBoolean("comment_limit_migrated", true)
            .apply()
    }

    /**
     * 后台自动补齐评论（默认开）：下载完成后，把所有还没有评论的抖音作品排队，在 App 前台慢速补齐，
     * 不再需要一个个点开作品拉评论。
     * 旧版本把「主页批量自动抓评上限」设成 0（仅单作品）的用户是明确不要批量抓评，升级后保持关闭。
     */
    fun isCommentBackfillEnabled(): Boolean {
        if (prefs.contains("comment_backfill_enabled")) {
            return readPref("comment_backfill_enabled", true) { prefs.getBoolean("comment_backfill_enabled", true) }
        }
        return readPref("comment_batch_limit", 5) { prefs.getInt("comment_batch_limit", 5) } != 0
    }

    fun setCommentBackfillEnabled(enabled: Boolean) {
        prefs.edit().putBoolean("comment_backfill_enabled", enabled).apply()
    }

    /** 用户按了「暂停」：后台补齐先停着，作品库顶部可以继续 */
    fun isCommentBackfillPaused(): Boolean =
        readPref("comment_backfill_paused", false) { prefs.getBoolean("comment_backfill_paused", false) }

    fun setCommentBackfillPaused(paused: Boolean) {
        prefs.edit().putBoolean("comment_backfill_paused", paused).apply()
    }

    // === 后台补齐评论的速度：稳（固定慢速串行）/ 自适应（从慢起步，不出风控信号就提速）。
    //     自适应的三个细项都有可选项，存进来的值不在可选项里（比如被改过）就回到默认 ===

    fun getCommentBackfillSpeed(): Int =
        readPref("comment_backfill_speed", BACKFILL_SPEED_ADAPTIVE) {
            prefs.getInt("comment_backfill_speed", BACKFILL_SPEED_ADAPTIVE)
        }.let {
            if (it == BACKFILL_SPEED_STEADY) BACKFILL_SPEED_STEADY else BACKFILL_SPEED_ADAPTIVE
        }

    fun setCommentBackfillSpeed(speed: Int) {
        prefs.edit().putInt("comment_backfill_speed", if (speed == BACKFILL_SPEED_STEADY) BACKFILL_SPEED_STEADY else BACKFILL_SPEED_ADAPTIVE).apply()
    }

    /** 自适应最多同时几路（默认 [CommentGuard.ADAPTIVE_MAX_STREAMS]） */
    fun getCommentBackfillMaxStreams(): Int =
        readPref("comment_backfill_max_streams", CommentGuard.ADAPTIVE_MAX_STREAMS) {
            prefs.getInt("comment_backfill_max_streams", CommentGuard.ADAPTIVE_MAX_STREAMS)
        }
            .takeIf { it in CommentGuard.BACKFILL_STREAM_OPTIONS } ?: CommentGuard.ADAPTIVE_MAX_STREAMS

    fun setCommentBackfillMaxStreams(streams: Int) {
        prefs.edit().putInt("comment_backfill_max_streams", streams).apply()
    }

    /** 自适应时单路最快请求间隔（毫秒，默认 [CommentGuard.ADAPTIVE_MIN_DELAY_MS]） */
    fun getCommentBackfillMinDelayMs(): Long =
        readPref("comment_backfill_min_delay_ms", CommentGuard.ADAPTIVE_MIN_DELAY_MS) {
            prefs.getLong("comment_backfill_min_delay_ms", CommentGuard.ADAPTIVE_MIN_DELAY_MS)
        }
            .takeIf { it in CommentGuard.BACKFILL_MIN_DELAY_OPTIONS } ?: CommentGuard.ADAPTIVE_MIN_DELAY_MS

    fun setCommentBackfillMinDelayMs(ms: Long) {
        prefs.edit().putLong("comment_backfill_min_delay_ms", ms).apply()
    }

    /** 自适应提速前的观察期：每连续多少次正常返回才提一档（默认 [CommentGuard.ADAPTIVE_SPEEDUP_EVERY]） */
    fun getCommentBackfillSpeedUpEvery(): Int =
        readPref("comment_backfill_speedup_every", CommentGuard.ADAPTIVE_SPEEDUP_EVERY) {
            prefs.getInt("comment_backfill_speedup_every", CommentGuard.ADAPTIVE_SPEEDUP_EVERY)
        }
            .takeIf { it in CommentGuard.BACKFILL_SPEEDUP_OPTIONS } ?: CommentGuard.ADAPTIVE_SPEEDUP_EVERY

    fun setCommentBackfillSpeedUpEvery(every: Int) {
        prefs.edit().putInt("comment_backfill_speedup_every", every).apply()
    }

    /** 某个作品后台补齐连续没有进展的次数（到 [com.clipdownloader.model.CommentBackfillPlan.MAX_ATTEMPTS] 就不再自动补） */
    fun getCommentFailCount(workToken: String): Int =
        readPref("comment_fail_$workToken", 0) { prefs.getInt("comment_fail_$workToken", 0) }

    /**
     * 容错读取：设置值的类型和预期不一致时返回默认值，而不是抛 ClassCastException。
     * 这些读取大多发生在主界面创建或补齐扫描里，抛异常会让 App 每次启动都崩。
     * （实测踩过：「单路最快请求间隔」被写成了整数，App 一启动就崩。）
     */
    private fun <T> readPref(key: String, default: T, reader: () -> T): T =
        try {
            reader()
        } catch (e: ClassCastException) {
            // 顺手把这个坏值清掉，之后读到的就是默认值
            prefs.edit().remove(key).apply()
            default
        }

    fun setCommentFailCount(workToken: String, count: Int) {
        val key = "comment_fail_$workToken"
        if (count <= 0) prefs.edit().remove(key).apply()
        else prefs.edit().putInt(key, count).apply()
    }

    /** 上一次向抖音评论接口发请求的时刻（系统时间毫秒）：进程重启后也要和它隔够防风控间隔 */
    fun getCommentLastRequestAt(): Long =
        readPref("comment_last_request_at", 0L) { prefs.getLong("comment_last_request_at", 0L) }

    fun setCommentLastRequestAt(atMs: Long) {
        prefs.edit().putLong("comment_last_request_at", atMs).apply()
    }

    // === 解析模式：本地解析（开）/ 云端解析（关，云端失败不回落本地） ===
    fun isLocalParse(): Boolean = prefs.getBoolean("local_parse", true)
    fun setLocalParse(local: Boolean) {
        prefs.edit().putBoolean("local_parse", local).apply()
    }

    // === 各平台首选解析通道：每个平台独立一个下拉（设置页） ===
    // 值：CHANNEL_LOCAL（本地解析器，仅本地支持的平台）/ "iiilab" / 云端通道 url。
    // 旧版分组配置（国内统一 domestic_channel、TikTok tiktok_channel、YouTube youtube_channel、
    // 其余海外统一 cloud_preferred_overseas）在首次读取时一次性迁移到按平台的键。

    fun getPlatformChannel(platformKey: String): String {
        migratePlatformChannelsIfNeeded()
        val def = if (platformKey in LOCAL_CAPABLE_KEYS) CHANNEL_LOCAL else "iiilab"
        return prefs.getString(KEY_PLATFORM_CHANNEL_PREFIX + platformKey, null)
            ?.takeIf { it.isNotBlank() } ?: def
    }

    fun setPlatformChannel(platformKey: String, value: String) {
        migratePlatformChannelsIfNeeded()
        prefs.edit().putString(KEY_PLATFORM_CHANNEL_PREFIX + platformKey, value).apply()
    }

    /** 旧分组配置 → 按平台键的一次性迁移（rev 递增，只补缺失的键，已写入的不覆盖） */
    private fun migratePlatformChannelsIfNeeded() {
        val rev = prefs.getInt(KEY_PLATFORM_CHANNELS_REV, 0)
        if (rev >= PLATFORM_CHANNELS_REV) return
        // rev1：国内统一 / TikTok / YouTube / 海外统一 → 按 11 个平台键拆分
        if (rev < 1) {
            // 国内：新版 domestic_channel；更早版本按旧「本地解析开关」推导
            val domestic = if (prefs.contains("domestic_channel")) {
                prefs.getString("domestic_channel", CHANNEL_LOCAL) ?: CHANNEL_LOCAL
            } else if (prefs.getBoolean("local_parse", true)) {
                CHANNEL_LOCAL
            } else {
                prefs.getString("cloud_preferred", "")?.ifBlank { null } ?: CHANNEL_LOCAL
            }
            val tiktok = prefs.getString("tiktok_channel", null)?.takeIf { it != "maxhelper" } ?: CHANNEL_LOCAL
            val youtube = prefs.getString("youtube_channel", null) ?: CHANNEL_LOCAL
            val overseas = prefs.getString("cloud_preferred_overseas", null)?.ifBlank { null } ?: "iiilab"

            val editor = prefs.edit()
            val migrated = mapOf(
                "douyin" to domestic, "kuaishou" to domestic, "bilibili" to domestic,
                "xiaohongshu" to domestic, "weibo" to domestic,
                "tiktok" to tiktok, "youtube" to youtube,
                "instagram" to overseas, "twitter" to overseas,
                "facebook" to overseas, "pinterest" to overseas
            )
            for ((key, value) in migrated) {
                if (prefs.getString(KEY_PLATFORM_CHANNEL_PREFIX + key, null) == null) {
                    editor.putString(KEY_PLATFORM_CHANNEL_PREFIX + key, value)
                }
            }
            editor.apply()
        }
        // rev2：补「国内其他/国外其他」（未知链接兜底）；旧值若是「本地解析」对未知链接无意义，回落 iiilab
        if (rev < 2) {
            fun applicable(raw: String?): String =
                raw?.takeIf { it == "iiilab" || it.startsWith("http") } ?: "iiilab"
            prefs.edit()
                .putString(KEY_PLATFORM_CHANNEL_PREFIX + "domestic_other",
                    applicable(prefs.getString("domestic_channel", null)))
                .putString(KEY_PLATFORM_CHANNEL_PREFIX + "overseas_other",
                    applicable(prefs.getString("cloud_preferred_overseas", null)))
                .apply()
        }
        prefs.edit().putInt(KEY_PLATFORM_CHANNELS_REV, PLATFORM_CHANNELS_REV).apply()
    }

    // === iiiLab 内置通道的支持平台（默认全部平台；取消勾选的平台不再走 iiiLab） ===
    fun getIiiLabPlatforms(): Set<String> =
        (prefs.getStringSet("iiilab_platforms", null)
            ?: (ChannelPlatforms.DOMESTIC.keys + ChannelPlatforms.OVERSEAS.keys +
                ChannelPlatforms.DOMESTIC_OTHER + ChannelPlatforms.OVERSEAS_OTHER)).toSet()

    fun setIiiLabPlatforms(platforms: Set<String>) {
        prefs.edit().putStringSet("iiilab_platforms", platforms).apply()
    }

    // === 云端解析通道（国内+国外统一管理，不分分组；每个通道勾选支持的平台） ===

    /** 通道支持的平台选项（key 与 Platform 枚举对应，另加两个「其他」兜底范围） */
    object ChannelPlatforms {
        const val DOMESTIC_OTHER = "domestic_other"
        const val OVERSEAS_OTHER = "overseas_other"

        val DOMESTIC = linkedMapOf(
            "douyin" to "抖音", "kuaishou" to "快手", "bilibili" to "哔哩哔哩",
            "xiaohongshu" to "小红书", "weibo" to "微博"
        )
        val OVERSEAS = linkedMapOf(
            "youtube" to "YouTube", "tiktok" to "TikTok", "instagram" to "Instagram",
            "twitter" to "Twitter/X", "facebook" to "Facebook", "pinterest" to "Pinterest"
        )

        fun labelOf(key: String): String = when (key) {
            DOMESTIC_OTHER -> "国内其他"
            OVERSEAS_OTHER -> "国外其他"
            else -> DOMESTIC[key] ?: OVERSEAS[key] ?: key
        }

        /** 通道列表里展示的支持范围摘要 */
        fun summary(platforms: Set<String>): String =
            if (platforms.isEmpty()) "全部平台（未设置）"
            else platforms.joinToString(" · ") { labelOf(it) }
    }

    data class CloudChannel(
        val name: String,
        val url: String,
        val note: String = "",
        /** 支持的平台 key 集合；空集=旧数据/未设置，视为全部支持 */
        val platforms: Set<String> = emptySet()
    )

    fun getCloudChannels(): List<CloudChannel> {
        val raw = prefs.getString("cloud_channels", null) ?: return defaultChannels()
        val parsed = try {
            val arr = org.json.JSONArray(raw)
            (0 until arr.length()).mapNotNull { i ->
                val o = arr.optJSONObject(i) ?: return@mapNotNull null
                CloudChannel(
                    name = o.optString("name").ifBlank { o.optString("url") },
                    url = o.optString("url"),
                    note = o.optString("note"),
                    platforms = o.optJSONArray("platforms")?.let { pa ->
                        (0 until pa.length()).mapNotNull { pa.optString(it).ifBlank { null } }.toSet()
                    } ?: emptySet()
                )
            }
        } catch (_: Exception) {
            null
        } ?: return defaultChannels()
        if (parsed.isEmpty()) return defaultChannels()
        // 内置通道定义升级：同域名的旧内置通道刷新为新定义（支持平台等），
        // 并追加本次新增的内置通道（如 Hellotik），自定义通道原样保留
        val rev = prefs.getInt(KEY_BUILTIN_REV, 1)
        if (rev < BUILTIN_CHANNELS_REV) {
            val builtins = builtinByHost()
            fun hostOf(url: String) =
                runCatching { java.net.URI(url).host.orEmpty() }.getOrDefault("")
            val migrated = parsed.map { ch -> builtins[hostOf(ch.url)] ?: ch }.toMutableList()
            for ((host, def) in builtins) {
                if (migrated.none { hostOf(it.url) == host }) migrated.add(def)
            }
            prefs.edit().putInt(KEY_BUILTIN_REV, BUILTIN_CHANNELS_REV).apply()
            setCloudChannels(migrated)
            return migrated
        }
        return parsed
    }

    fun setCloudChannels(channels: List<CloudChannel>) {
        val arr = org.json.JSONArray()
        channels.filter { it.url.isNotBlank() }.forEach {
            arr.put(org.json.JSONObject().apply {
                put("name", it.name); put("url", it.url); put("note", it.note)
                if (it.platforms.isNotEmpty()) put("platforms", org.json.JSONArray(it.platforms))
            })
        }
        prefs.edit().putString("cloud_channels", arr.toString()).apply()
    }

    // === 首选云端通道（按 url 匹配；通道列表序备用，逐平台首选见 getPlatformChannel） ===
    fun getPreferredChannel(): String = prefs.getString("cloud_preferred", "") ?: ""

    fun setPreferredChannel(channel: String) {
        prefs.edit().putString("cloud_preferred", channel).apply()
    }

    // === 博主主页增量下载：已下载的作品 ID 集合 ===
    fun getBloggerDone(): Set<String> = prefs.getStringSet("blogger_done", emptySet()) ?: emptySet()

    fun addBloggerDone(ids: Collection<String>) {
        val set = LinkedHashSet(getBloggerDone())
        set.addAll(ids)
        // 上限 10000（支持常追多博主增量拉新），超出裁掉最早的
        val trimmed = if (set.size > 10000) set.drop(set.size - 10000).toSet() else set
        prefs.edit().putStringSet("blogger_done", trimmed).apply()
    }

    fun clearBloggerDone() {
        prefs.edit().remove("blogger_done").apply()
    }

    // === 保存路径 ===
    /** 公共保存目录（导出备份或「公共目录」存储模式时使用） */
    fun getPublicSavePath(): String =
        prefs.getString("save_path", "/storage/emulated/0/Download/ClipDownloader")!!

    fun setPublicSavePath(path: String) {
        prefs.edit().putString("save_path", path).apply()
    }

    /**
     * 是否使用应用私有空间（默认 true）：作品、评论与配图落到 `filesDir/vault`，
     * 系统相册 / 文件管理器 / USB / 其他 App 均不可见；关闭则回落到公共 `Download/ClipDownloader`。
     */
    fun isPrivateVaultEnabled(): Boolean = prefs.getBoolean("private_vault", true)

    fun setPrivateVaultEnabled(enabled: Boolean) {
        prefs.edit().putBoolean("private_vault", enabled).apply()
    }

    /** 应用私有空间的根目录（`filesDir/vault`） */
    fun privateVaultDir(context: Context): java.io.File =
        java.io.File(context.applicationContext.filesDir, "vault")

    // === 应用锁 ===
    fun isAppLockEnabled(): Boolean = prefs.getBoolean("app_lock_enabled", false)

    fun setAppLockEnabled(enabled: Boolean) {
        prefs.edit().putBoolean("app_lock_enabled", enabled).apply()
    }

    fun isBiometricUnlockEnabled(): Boolean = prefs.getBoolean("app_lock_biometric", true)

    fun setBiometricUnlockEnabled(enabled: Boolean) {
        prefs.edit().putBoolean("app_lock_biometric", enabled).apply()
    }

    /** 防截屏 / 隐藏最近任务预览（默认 true） */
    fun isScreenSecureEnabled(): Boolean = prefs.getBoolean("screen_secure", true)

    fun setScreenSecureEnabled(enabled: Boolean) {
        prefs.edit().putBoolean("screen_secure", enabled).apply()
    }

    fun saveAppLockPin(salt: String, hash: String, length: Int) {
        prefs.edit()
            .putString("app_lock_salt", salt)
            .putString("app_lock_hash", hash)
            .putInt("app_lock_pin_len", length)
            .apply()
    }

    fun getAppLockSalt(): String = prefs.getString("app_lock_salt", "") ?: ""

    fun getAppLockHash(): String = prefs.getString("app_lock_hash", "") ?: ""

    fun getAppLockPinLength(): Int = prefs.getInt("app_lock_pin_len", 0)

    fun clearAppLockPin() {
        prefs.edit()
            .remove("app_lock_salt")
            .remove("app_lock_hash")
            .remove("app_lock_pin_len")
            .apply()
    }

    // === 通知隐私：锁屏 / 通知栏不显示作品标题与文案 ===
    fun isNotificationPrivate(): Boolean = prefs.getBoolean("notification_private", true)

    fun setNotificationPrivate(enabled: Boolean) {
        prefs.edit().putBoolean("notification_private", enabled).apply()
    }

    /**
     * 当前生效的保存根目录：私有空间（默认）或公共目录（由 [isPrivateVaultEnabled] 决定）。
     * **注意**：下载落盘、作品库归并、本地去重扫描与评论归档都以它为准。
     */
    fun getSavePath(context: Context): String =
        if (isPrivateVaultEnabled()) privateVaultDir(context).absolutePath else getPublicSavePath()

    /** 兼容旧调用：无 Context 时按公共目录返回（仅用于展示与迁移源判断） */
    fun getSavePath(): String = getPublicSavePath()

    // === 下载设置 ===
    fun isWifiOnly(): Boolean = prefs.getBoolean("wifi_only", false)
    fun setWifiOnly(wifiOnly: Boolean) {
        prefs.edit().putBoolean("wifi_only", wifiOnly).apply()
    }

    // === 强制重新下载：重复视频重新下载（总开关）/ 覆盖旧文件（仅总开关开启时可设） ===
    /** 开=下载时不跳过本地已存在的重复视频，直接重新下载；关=跳过（默认） */
    fun isRedownloadDuplicates(): Boolean = prefs.getBoolean("redownload_duplicates", false)

    fun setRedownloadDuplicates(enabled: Boolean) {
        prefs.edit().putBoolean("redownload_duplicates", enabled).apply()
    }

    /** 重新下载后是否删除并替换旧文件；关=另存新文件，新旧都保留。仅总开关开启时生效 */
    fun isRedownloadOverwrite(): Boolean = prefs.getBoolean("redownload_overwrite", false)

    fun setRedownloadOverwrite(enabled: Boolean) {
        prefs.edit().putBoolean("redownload_overwrite", enabled).apply()
    }

    // === 下载完成通知 ===
    fun isShowDownloadResult(): Boolean = prefs.getBoolean("show_download_result", true)
    fun setShowDownloadResult(enabled: Boolean) {
        prefs.edit().putBoolean("show_download_result", enabled).apply()
    }

    // === 打开时自动读剪贴板 ===
    /** 打开 App 时若发现剪贴板里有链接则自动开始下载 */
    fun isAutoReadClipboardOnLaunch(): Boolean = prefs.getBoolean("auto_read_clipboard", true)
    fun setAutoReadClipboardOnLaunch(enabled: Boolean) {
        prefs.edit().putBoolean("auto_read_clipboard", enabled).apply()
    }

    // === 已自动下载过的剪贴板内容（去重，防止同一链接反复下载） ===
    companion object {
        const val KEY_CONSUMED_CLIPS = "consumed_clips"
        const val MAX_CONSUMED_CLIPS = 200

        /** FlClash 默认主题色 */
        const val DEFAULT_PRIMARY_COLOR = 0xFFF44847.toInt()

        /** FlClash 预置的 8 个主题色 */
        val PRESET_PRIMARY_COLORS = intArrayOf(
            0xFFF44847.toInt(),
            0xFF007AFF.toInt(),
            0xFFCB30E0.toInt(),
            0xFFFF2D55.toInt(),
            0xFFFF8D28.toInt(),
            0xFFFFCC00.toInt(),
            0xFF34C759.toInt(),
            0xFF8E8E93.toInt()
        )

        /** 补齐速度：稳（固定慢速串行） */
        const val BACKFILL_SPEED_STEADY = 0

        /** 补齐速度：自适应（从慢起步，不出风控信号就提速） */
        const val BACKFILL_SPEED_ADAPTIVE = 1

        /** 内置通道定义版本：升级后把存储里同域名的内置通道刷新成新定义（自定义通道不动）
         *  v3（2026-08-24）：修复 v2 迁移只替换不追加的问题——跑过 v2 的设备
         *  （rev 已=2）缺 Hellotik，需要再次触发迁移补上
         *  v4（2026-08-29）：新增 DownCats/SnapAny/Oivo 三个内置通道
         *  v5（2026-08-29）：新增 SnapTok/XiaZaiTool/Kukutool 三个内置通道；
         *  DownCats 收窄为仅视频解析（其主页提取需付费会员，App 不接入）
         *  v6（2026-08-29）：新增 VidDown 内置通道（全平台异步任务制） */
        private const val BUILTIN_CHANNELS_REV = 6
        private const val KEY_BUILTIN_REV = "builtin_channels_rev"

        /** 「本地解析」通道取值；存储 key 前缀与迁移版本 */
        const val CHANNEL_LOCAL = "local"
        private const val KEY_PLATFORM_CHANNEL_PREFIX = "platform_channel_"
        private const val KEY_PLATFORM_CHANNELS_REV = "platform_channels_rev"
        /** v1：分组配置拆到 11 个平台键；v2：补国内其他/国外其他两个兜底键 */
        private const val PLATFORM_CHANNELS_REV = 2

        /** 有本地解析器的平台 key（这些平台下拉里才有「本地解析」选项） */
        val LOCAL_CAPABLE_KEYS = setOf(
            "douyin", "kuaishou", "bilibili", "xiaohongshu", "weibo", "tiktok", "youtube"
        )
    }

    /**
     * 内置默认云端通道。
     *
     * 2026-08-29 起共 8 个内置通道（协议均已在 App 内逆向内置）：
     * - MaxHelper：auth + AES-GCM 信封 + rc 解密，国内抖音/B站/小红书与 TikTok 实测通过。
     * - Hellotik：ticket 动态字段名 + AES-GCM 信封 + AES-CBC 响应解密。
     * - DownCats（downcats.com）：POST /v1/extract/free/video，仅视频解析
     *   （抖音/TikTok/快手/小红书/B站；其主页提取需付费会员，App 不接入）。
     * - SnapAny（snapany.com）：api.snapany.com HMAC 签名接口，声明支持全平台。
     * - Oivo（dy.oivo.cn）：转发 tangdouz 接口，仅抖音。
     * - SnapTok（snaptik.net）：POST /api/ajaxSearch，仅抖音/TikTok。
     * - XiaZaiTool（xiazaitool.com 下载狗）：SHA-256 签名接口，国内全平台+海外主流。
     * - Kukutool（dy.kukutool.com）：MaxHelper 同款信封协议（字段名动态发现），国内全平台+TikTok。
     * 需要更多通道时请自行填写可用的自建/公共通道（设置 → 云端解析通道 → 新增）。
     */
    fun defaultChannels(): List<CloudChannel> = listOf(
        CloudChannel(
            "MaxHelper",
            "https://www.maxhelper.app",
            "内置加密协议，实测通过",
            setOf("douyin", "kuaishou", "bilibili", "xiaohongshu", "weibo", "tiktok")
        ),
        CloudChannel(
            "Hellotik",
            "https://www.hellotik.app",
            "内置加密协议（ticket 动态字段）",
            setOf("douyin", "kuaishou", "bilibili", "xiaohongshu", "weibo", "tiktok")
        ),
        CloudChannel(
            "DownCats",
            "https://www.downcats.com",
            "免登录视频解析（抖音/TikTok/快手/小红书/B站）",
            setOf("douyin", "kuaishou", "bilibili", "xiaohongshu", "tiktok")
        ),
        CloudChannel(
            "SnapAny",
            "https://snapany.com",
            "HMAC 签名接口，支持全平台",
            setOf(
                "douyin", "kuaishou", "bilibili", "xiaohongshu", "weibo",
                "youtube", "tiktok", "instagram", "twitter", "facebook", "pinterest",
                "domestic_other", "overseas_other"
            )
        ),
        CloudChannel(
            "Oivo",
            "https://dy.oivo.cn",
            "仅抖音",
            setOf("douyin")
        ),
        CloudChannel(
            "SnapTok",
            "https://snaptik.net",
            "免登录，仅抖音/TikTok",
            setOf("douyin", "tiktok")
        ),
        CloudChannel(
            "XiaZaiTool",
            "https://www.xiazaitool.com",
            "免登录 SHA-256 签名接口，全平台",
            setOf(
                "douyin", "kuaishou", "bilibili", "xiaohongshu", "weibo",
                "tiktok", "youtube", "facebook", "instagram"
            )
        ),
        CloudChannel(
            "Kukutool",
            "https://dy.kukutool.com",
            "信封协议（动态字段），国内全平台+TikTok",
            setOf("douyin", "kuaishou", "bilibili", "xiaohongshu", "weibo", "tiktok")
        ),
        CloudChannel(
            "VidDown",
            "https://www.viddown.cn",
            "异步任务制，支持全平台",
            setOf(
                "douyin", "kuaishou", "bilibili", "xiaohongshu", "weibo",
                "youtube", "tiktok", "instagram", "twitter", "facebook",
                "domestic_other", "overseas_other"
            )
        )
    )

    /** 内置通道定义版本：升级后自动把存储里同域名的内置通道刷新成新定义（自定义通道不动） */
    private fun builtinByHost(): Map<String, CloudChannel> =
        defaultChannels().associateBy { runCatching { java.net.URI(it.url).host.orEmpty() }.getOrDefault("") }

    fun getConsumedClips(): Set<String> =
        prefs.getStringSet(KEY_CONSUMED_CLIPS, emptySet()) ?: emptySet()

    fun addConsumedClip(text: String) {
        val set = LinkedHashSet(getConsumedClips())
        set.add(text)
        // 集合过大时裁掉最早的一部分，避免无限增长
        val trimmed = if (set.size > MAX_CONSUMED_CLIPS) set.drop(set.size - MAX_CONSUMED_CLIPS).toSet() else set
        prefs.edit().putStringSet(KEY_CONSUMED_CLIPS, trimmed).apply()
    }

    fun clearConsumedClips() {
        prefs.edit().remove(KEY_CONSUMED_CLIPS).apply()
    }

    // === 微博解析端：pc（桌面页 ajax，默认）/ mobile（m.weibo.cn 页面） ===
    // 用开关表示：开=PC 端（推荐），关=移动端
    fun isWeiboPcEndpoint(): Boolean = prefs.getBoolean("weibo_endpoint_pc", true)
    fun setWeiboPcEndpoint(pc: Boolean) {
        prefs.edit().putBoolean("weibo_endpoint_pc", pc).apply()
    }

    /** 返回解析器使用的端点字符串（pc / mobile） */
    fun getWeiboEndpoint(): String = if (isWeiboPcEndpoint()) "pc" else "mobile"
}

// ==================== 通道与平台匹配（顶层扩展，供解析器与设置页直接调用） ====================

/** 通道是否可用于该平台（未知链接 OTHER 归入国外其他；空集=旧数据视为全平台） */
fun PreferencesManager.CloudChannel.supportsPlatform(platform: com.clipdownloader.model.Platform): Boolean {
    if (platforms.isEmpty()) return true
    val key = if (platform == com.clipdownloader.model.Platform.OTHER)
        PreferencesManager.ChannelPlatforms.OVERSEAS_OTHER
    else platform.name.lowercase()
    return key in platforms
}
