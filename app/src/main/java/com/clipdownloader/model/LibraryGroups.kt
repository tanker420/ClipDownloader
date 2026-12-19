package com.clipdownloader.model

import java.util.Locale

/**
 * 作品库的「按博主」视图模型：把作品按作者归并成一个个博主分组，并提供搜索过滤。
 * 纯 Kotlin、无 Android 依赖，附单元测试。
 *
 * 归并键：`平台 + 作者名`（同一作者名在不同平台算两个人；作者名为空的归到「未知作者」）。
 * 排序：按该博主**最新作品的发布时间**倒序——最近在追的博主排最前面。
 */
object LibraryGroups {

    /** 一位博主（或「未知作者」分组）及其作品 */
    data class Author(
        val key: String,
        val platform: Platform,
        val name: String,
        val works: List<LibraryWorks.Work>,
        /** 这位博主作品里最新的发布时间（毫秒，0 = 未知），用于排序 */
        val latestPublishMs: Long,
        val commentCount: Int
    ) {
        val displayName: String get() = name.ifBlank { "未知作者" }
    }

    data class Result(
        val authors: List<Author>
    ) {
        val workCount: Int get() = authors.sumOf { it.works.size }
        /** 搜索后是否一位都没匹配上 */
        val isEmpty: Boolean get() = authors.isEmpty()
    }

    fun group(works: List<LibraryWorks.Work>, query: String = ""): Result {
        val q = query.trim().lowercase(Locale.getDefault())
        // 先按搜索过滤：博主名或作品文案命中任一即保留
        val filtered = if (q.isEmpty()) works else works.filter { w ->
            w.author.lowercase(Locale.getDefault()).contains(q) ||
                w.title.lowercase(Locale.getDefault()).contains(q)
        }
        val order = ArrayList<String>()
        val byKey = LinkedHashMap<String, MutableList<LibraryWorks.Work>>()
        filtered.forEach { w ->
            val key = "${w.platform.name}|${w.author.trim()}"
            val list = byKey.getOrPut(key) { order.add(key); mutableListOf() }
            list.add(w)
        }
        val authors = order.mapNotNull { key ->
            val list = byKey.getValue(key)
            if (list.isEmpty()) return@mapNotNull null
            val first = list.first()
            // 组内作品按发布时间倒序（与作品库卡片墙一致）
            val sorted = list.sortedByDescending { it.publishTimeMs }
            Author(
                key = key,
                platform = first.platform,
                name = first.author.trim(),
                works = sorted,
                latestPublishMs = sorted.firstOrNull()?.publishTimeMs ?: 0L,
                commentCount = sorted.sumOf { it.commentCount }
            )
        }.sortedWith(
            compareByDescending<Author> { it.latestPublishMs }.thenBy { it.displayName }
        )
        return Result(authors)
    }
}
