package com.clipdownloader.model

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 作品库按博主分组与搜索（[LibraryGroups]）单元测试。
 */
class LibraryGroupsTest {

    private fun work(token: String, author: String, title: String, publish: Long, platform: Platform = Platform.DOUYIN, comments: Int = 0) =
        LibraryWorks.Work(
            token = token, platform = platform, title = title, author = author, publishTimeMs = publish,
            dir = "/vault/$token", files = emptyList(), typeLabel = "视频", coverPath = "", coverUrl = "",
            commentCount = comments
        )

    @Test
    fun group_mergesByPlatformAndAuthor_andSortsByLatestWork() {
        val works = listOf(
            work("a1", "nie11", "旧作品", 1_000L),
            work("b1", "bishi", "b站作品", 9_000L, Platform.BILIBILI),
            work("a2", "nie11", "新作品", 5_000L),
            // 同名作者但不同平台：算两个博主
            work("c1", "bishi", "抖音上的另一个 bishi", 7_000L)
        )
        val r = LibraryGroups.group(works)

        assertEquals(3, r.authors.size)
        // 最新作品时间倒序：bishi(B站, 9000) → bishi(抖音, 7000) → nie11(5000)
        assertEquals(listOf(Platform.BILIBILI, Platform.DOUYIN, Platform.DOUYIN), r.authors.map { it.platform })
        assertEquals(listOf("b站作品", "抖音上的另一个 bishi"), r.authors.take(2).map { it.works.single().title })
        // 组内按发布时间倒序
        assertEquals(listOf("新作品", "旧作品"), r.authors[2].works.map { it.title })
        assertEquals(4, r.workCount)
    }

    @Test
    fun group_searchMatchesAuthorNameOrWorkTitle() {
        val works = listOf(
            work("a1", "nie11", "如花似梦是我们短暂的相逢", 1L),
            work("a2", "nie11", "关掉了我的手机", 2L),
            work("b1", "bishi", "最春哥", 3L, Platform.BILIBILI)
        )
        // 按博主名
        assertEquals(listOf("bishi"), LibraryGroups.group(works, "bishi").authors.map { it.name })
        // 按文案（部分匹配）
        val r = LibraryGroups.group(works, "手机")
        assertEquals(1, r.authors.size)
        assertEquals(listOf("关掉了我的手机"), r.authors[0].works.map { it.title })
        // 搜不到
        assertTrue(LibraryGroups.group(works, "不存在的关键词").isEmpty)
        // 大小写不敏感
        assertEquals(1, LibraryGroups.group(works, "BISHI").authors.size)
    }

    @Test
    fun group_blankAuthorGoesToUnknown_andCommentCountSums() {
        val works = listOf(
            work("x1", "", "无作者作品 A", 1L, comments = 5),
            work("x2", "  ", "无作者作品 B", 2L, comments = 7)
        )
        val r = LibraryGroups.group(works)
        assertEquals(1, r.authors.size)
        assertEquals("未知作者", r.authors[0].displayName)
        assertEquals(12, r.authors[0].commentCount)
    }
}
