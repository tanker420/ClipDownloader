package com.clipdownloader.util

import android.content.Context
import com.google.gson.Gson
import com.google.gson.reflect.TypeToken
import java.io.File

/**
 * 作品 ID 登记表：作品标识（目录名 / 文件名末尾的 10 位）→ 平台作品 ID，
 * 存在应用私有目录的 `work_ids.json`，不随下载记录清空而丢失。
 *
 * 为什么要单独存一份：给作品补评论要知道抖音作品 ID，而这个 ID 以前只跟着下载记录走——
 * 记录会被清空 / 移除，旧版本下载的、后来迁进私有空间的作品更是从来没有记录，
 * 这些作品就一直没法拉评论。只要见过这个作品（主页列表、下载），就把它的 ID 记在这里，
 * 之后不管记录还在不在都认得出它。
 */
class WorkIdRegistry internal constructor(private val file: File) {

    private val lock = Any()
    private val ids = LinkedHashMap<String, String>()
    private var loaded = false

    companion object {
        private const val FILE_NAME = "work_ids.json"
        private val gson = Gson()
        private val TYPE = object : TypeToken<LinkedHashMap<String, String>>() {}.type
        @Volatile private var instance: WorkIdRegistry? = null

        fun get(context: Context): WorkIdRegistry =
            instance ?: synchronized(this) {
                instance ?: WorkIdRegistry(File(context.applicationContext.filesDir, FILE_NAME))
                    .also { instance = it }
            }
    }

    /** 查作品 ID；没登记过返回 null */
    fun lookup(token: String): String? = synchronized(lock) {
        ensureLoaded()
        ids[token.trim()]
    }

    /** 登记一批「作品标识 → 作品 ID」；全都已经登记过时不写盘 */
    fun registerAll(pairs: Iterable<Pair<String, String>>) {
        synchronized(lock) {
            ensureLoaded()
            var changed = false
            for ((token, id) in pairs) {
                val t = token.trim()
                val v = id.trim()
                if (t.isBlank() || v.isBlank() || ids[t] == v) continue
                ids[t] = v
                changed = true
            }
            if (changed) saveLocked()
        }
    }

    /** 已登记的作品数 */
    val size: Int
        get() = synchronized(lock) {
            ensureLoaded()
            ids.size
        }

    private fun ensureLoaded() {
        if (loaded) return
        loaded = true
        if (!file.isFile) return
        runCatching {
            gson.fromJson<LinkedHashMap<String, String>>(file.readText(Charsets.UTF_8), TYPE)
        }.getOrNull()?.forEach { (k, v) -> if (k.isNotBlank() && v.isNotBlank()) ids[k] = v }
    }

    private fun saveLocked() {
        runCatching {
            file.parentFile?.mkdirs()
            val text = gson.toJson(ids)
            val tmp = File(file.parentFile, file.name + ".tmp")
            tmp.writeText(text, Charsets.UTF_8)
            if (!tmp.renameTo(file)) {
                file.writeText(text, Charsets.UTF_8)
                tmp.delete()
            }
        }
    }
}
