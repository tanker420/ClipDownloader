package com.clipdownloader.util

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.util.Log
import com.clipdownloader.model.DownloadRecord
import com.clipdownloader.model.SavedProfile
import com.clipdownloader.model.SavedProfiles
import com.google.gson.Gson
import com.google.gson.reflect.TypeToken
import java.io.File
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.Executors

/**
 * 「已下载的博主」持久化存储（filesDir/saved_profiles.json，进程内单例）。
 *
 * 与 [DownloadRecordStore] 解耦：清空下载历史、或下载记录达到 100 条上限时，
 * 曾经下载过的博主依然保留，可在「主页下载」一键拉取最新作品。
 */
class SavedProfileStore private constructor(context: Context) {

    private val appContext = context.applicationContext
    private val gson = Gson()
    private val file: File by lazy { File(appContext.filesDir, "saved_profiles.json") }
    private val profiles = CopyOnWriteArrayList<SavedProfile>()
    private val listeners = CopyOnWriteArrayList<(List<SavedProfile>) -> Unit>()
    private val persistExecutor = Executors.newSingleThreadExecutor { runnable ->
        Thread(runnable, "SavedProfileStore-persist").apply { isDaemon = true }
    }
    private val mainHandler = Handler(Looper.getMainLooper())

    @Volatile private var loadFailed = false
    @Volatile private var existedOnLoad = false

    companion object {
        private const val TAG = "SavedProfileStore"
        @Volatile private var instance: SavedProfileStore? = null

        fun get(context: Context): SavedProfileStore =
            instance ?: synchronized(this) {
                instance ?: SavedProfileStore(context).also { instance = it; it.load() }
            }
    }

    private fun load() {
        try {
            if (!file.exists()) {
                existedOnLoad = false
                return
            }
            existedOnLoad = true
            val json = file.readText()
            val type = object : TypeToken<List<SavedProfile>>() {}.type
            val list: List<SavedProfile> = gson.fromJson(json, type) ?: emptyList()
            // Gson 反射反序列化旧 JSON 时可能把非空 Kotlin 字段填为 null，这里显式兜底
            @Suppress("UNNECESSARY_SAFE_CALL", "USELESS_ELVIS", "SENSELESS_COMPARISON")
            val fixed = list.mapNotNull { p ->
                if (p.platform == null) return@mapNotNull null
                val url = p.profileUrl ?: ""
                if (url.isBlank() && p.profileId.isNullOrBlank()) return@mapNotNull null
                p.copy(
                    profileId = p.profileId ?: "",
                    profileUrl = url,
                    author = p.author ?: "",
                    avatarUrl = p.avatarUrl ?: "",
                    lastStatus = p.lastStatus ?: ""
                )
            }.sortedByDescending { it.lastCheckedAt }
            profiles.addAll(fixed)
            Log.i(TAG, "已保存博主列表加载完成：${profiles.size} 个")
        } catch (e: Exception) {
            Log.w(TAG, "读取已保存博主列表失败", e)
            loadFailed = true
            runCatching {
                val backup = File(file.parentFile, file.name + ".bad")
                file.copyTo(backup, overwrite = true)
            }
        }
    }

    /**
     * 首次升级时，从现有主页下载历史记录里自动迁移博主列表。
     * 只在本地尚未生成 `saved_profiles.json` 时执行一次；迁移落盘后，用户手动移出的博主不会复活。
     */
    @Synchronized
    fun seedFromRecordsIfFirstRun(records: List<DownloadRecord>) {
        if (existedOnLoad || loadFailed) return
        existedOnLoad = true
        val migrated = SavedProfiles.migrateFromRecords(records)
        if (migrated.isNotEmpty()) {
            profiles.clear()
            profiles.addAll(migrated)
        }
        // 即便迁移结果为空也落盘 []，标记已完成初始化
        persist()
        if (migrated.isNotEmpty()) notifyChanged()
    }

    fun getProfiles(): List<SavedProfile> = profiles.toList()

    fun findByKey(key: String): SavedProfile? = profiles.firstOrNull { it.key == key }

    @Synchronized
    fun upsert(
        profile: SavedProfile,
        replacedKey: String? = null,
        preserveLargerTotal: Boolean = false
    ) {
        val next = SavedProfiles.upsert(profiles.toList(), profile, replacedKey, preserveLargerTotal)
        profiles.clear()
        profiles.addAll(next)
        existedOnLoad = true
        persist()
        notifyChanged()
    }

    /** 仅在批次顺利全部完成后提升 completeFetch，避免中途取消/失败后误触发早停 */
    @Synchronized
    fun markCompleteFetch(key: String, status: String? = null) {
        val idx = profiles.indexOfFirst { it.key == key }
        if (idx < 0) return
        val cur = profiles[idx]
        profiles[idx] = cur.copy(
            completeFetch = true,
            lastStatus = status ?: cur.lastStatus
        )
        persist()
        notifyChanged()
    }

    /** 下载批次中途取消或存在失败条目时重置 completeFetch，下次拉新自动走全量补漏 */
    @Synchronized
    fun resetCompleteFetch(key: String, status: String? = null) {
        val idx = profiles.indexOfFirst { it.key == key }
        if (idx < 0) return
        val cur = profiles[idx]
        profiles[idx] = cur.copy(
            completeFetch = false,
            lastStatus = status ?: cur.lastStatus
        )
        persist()
        notifyChanged()
    }

    @Synchronized
    fun updateStatus(key: String, status: String) {
        val idx = profiles.indexOfFirst { it.key == key }
        if (idx < 0) return
        val cur = profiles[idx]
        if (cur.lastStatus == status) return
        profiles[idx] = cur.copy(lastStatus = status)
        persist()
        notifyChanged()
    }

    @Synchronized
    fun remove(key: String) {
        if (!profiles.removeAll { it.key == key }) return
        persist()
        notifyChanged()
    }

    fun addListener(listener: (List<SavedProfile>) -> Unit) {
        listeners.add(listener)
        listener(profiles.toList())
    }

    fun removeListener(listener: (List<SavedProfile>) -> Unit) {
        listeners.remove(listener)
    }

    private fun persist() {
        if (loadFailed) {
            Log.w(TAG, "已保存博主文件读取曾失败，跳过写盘以保护原文件")
            return
        }
        val snapshot = profiles.toList()
        persistExecutor.execute {
            try {
                synchronized(this) {
                    file.writeText(gson.toJson(snapshot))
                }
            } catch (e: Exception) {
                Log.w(TAG, "保存博主列表失败", e)
            }
        }
    }

    private fun notifyChanged() {
        val snapshot = profiles.toList()
        mainHandler.post { listeners.forEach { it(snapshot) } }
    }
}
