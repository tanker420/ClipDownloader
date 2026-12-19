package com.clipdownloader.model

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

/**
 * 作品评论归档（[WorkComments]）单元测试：
 * 覆盖落盘读写、TXT 排版、增量合并（含保留已删旧评与本地配图路径）、筛选排序、作品库不污染与删除清理。
 */
class WorkCommentsTest {

    @get:Rule
    val tmp = TemporaryFolder()

    @Test
    fun saveAndLoad_writesJsonAndReadableTxtWithoutPollutingWorkLayout() {
        val dir = tmp.newFolder("2026-11-17_测试作品_06dee402ce")
        val mediaFile = File(dir, "comments_media/c_1_0.png").apply {
            parentFile?.mkdirs()
            writeBytes(byteArrayOf(1, 2, 3))
        }
        val archive = WorkComments.Archive(
            platform = Platform.DOUYIN,
            workId = "7708828279771853898",
            workToken = "06dee402ce",
            workTitle = "测试作品",
            workAuthor = "nie11",
            fetchedAt = 1_797_077_000_000L,
            totalCount = 10,
            comments = listOf(
                WorkComments.Comment(
                    id = "1",
                    userName = "张三",
                    isPinned = true,
                    authorLiked = true,
                    ipLabel = "广东",
                    text = "拍得真好看",
                    likeCount = 12345,
                    createTimeMs = 1_797_000_000_000L,
                    replyTotal = 2,
                    media = listOf(WorkComments.CommentMedia("https://img/1.png", "comments_media/c_1_0.png", false)),
                    replies = listOf(
                        WorkComments.CommentReply(
                            id = "101",
                            userName = "nie11",
                            isAuthor = true,
                            ipLabel = "上海",
                            text = "谢谢支持！",
                            likeCount = 88,
                            createTimeMs = 1_797_000_600_000L
                        ),
                        WorkComments.CommentReply(
                            id = "102",
                            userName = "路人乙",
                            replyToUser = "nie11",
                            text = "求BGM",
                            likeCount = 3,
                            createTimeMs = 1_797_001_200_000L
                        )
                    )
                )
            )
        )

        WorkComments.save(dir, archive)

        assertTrue(WorkComments.jsonFile(dir).exists())
        assertTrue(WorkComments.txtFile(dir).exists())
        // 关键：评论文件绝不能被 WorkLayout 误认成作品媒体文件
        assertNull(WorkLayout.tokenOf(WorkComments.JSON_FILE_NAME))
        assertNull(WorkLayout.tokenOf(WorkComments.TXT_FILE_NAME))
        assertNotNull(WorkComments.resolveMediaFile(dir, "comments_media/c_1_0.png"))
        assertEquals(mediaFile.absolutePath, WorkComments.resolveMediaFile(dir, "comments_media/c_1_0.png")?.absolutePath)
        // 越界路径被拦截
        assertNull(WorkComments.resolveMediaFile(dir, "../escape.png"))

        val loaded = WorkComments.load(dir)
        assertNotNull(loaded)
        assertEquals(3, loaded!!.savedItemCount())
        assertEquals(1, loaded.savedMediaCount())
        assertEquals("7708828279771853898", WorkComments.quickSummary(dir).workId)
        assertEquals(3, WorkComments.quickSummary(dir).savedCount)

        val txt = WorkComments.txtFile(dir).readText(Charsets.UTF_8)
        assertTrue(txt.contains("[1] 张三 [置顶] [作者赞过]"))
        assertTrue(txt.contains("赞 1.2万"))
        assertTrue(txt.contains("[配图: comments_media/c_1_0.png]"))
        assertTrue(txt.contains("├─ nie11 [作者]"))
        assertTrue(txt.contains("└─ 路人乙 回复 nie11"))

        val deleted = WorkComments.deleteAll(dir)
        assertEquals(3, deleted) // json + txt + 1 png
        assertFalse(WorkComments.jsonFile(dir).exists())
        assertFalse(WorkComments.txtFile(dir).exists())
        assertFalse(WorkComments.mediaDir(dir).exists())
    }

    @Test
    fun merge_keepsDeletedOldCommentsUpdatesStatsAndPreservesLocalMediaPaths() {
        val old = WorkComments.Archive(
            platform = Platform.DOUYIN,
            workId = "aweme1",
            workToken = "06dee402ce",
            fetchedAt = 1000L,
            totalCount = 2,
            comments = listOf(
                WorkComments.Comment(
                    id = "c1",
                    userName = "甲",
                    text = "评论1",
                    likeCount = 10,
                    media = listOf(WorkComments.CommentMedia("https://img/a.png", "comments_media/c_c1_0.png")),
                    replies = listOf(
                        WorkComments.CommentReply(id = "r1", userName = "乙", text = "旧回复")
                    )
                ),
                WorkComments.Comment(
                    id = "c_deleted",
                    userName = "已被删",
                    text = "后来删掉的评论",
                    likeCount = 5
                )
            )
        )
        val incoming = WorkComments.Archive(
            platform = Platform.DOUYIN,
            workId = "aweme1",
            workToken = "06dee402ce",
            fetchedAt = 2000L,
            totalCount = 3,
            comments = listOf(
                WorkComments.Comment(
                    id = "c1",
                    userName = "甲",
                    text = "评论1",
                    likeCount = 99,
                    media = listOf(WorkComments.CommentMedia("https://img/a.png", "")), // 未重新下载时应保留旧路径
                    replies = listOf(
                        WorkComments.CommentReply(id = "r2", userName = "丙", text = "新回复")
                    )
                ),
                WorkComments.Comment(
                    id = "c2",
                    userName = "新用户",
                    text = "新评论",
                    likeCount = 1
                )
            )
        )

        val merged = WorkComments.merge(old, incoming)

        assertEquals(3, merged.comments.size)
        val c1 = merged.comments.first { it.id == "c1" }
        assertEquals(99L, c1.likeCount)
        assertEquals("comments_media/c_c1_0.png", c1.media.first().localPath)
        assertEquals(listOf("r2", "r1"), c1.replies.map { it.id })
        // 平台删掉的旧评论在本地档案中保留
        assertTrue(merged.comments.any { it.id == "c_deleted" })
        assertTrue(merged.comments.any { it.id == "c2" })
    }

    @Test
    fun pendingFlags_roundTripFollowLatestFetch_andOldArchivesCountAsComplete() {
        val dir = tmp.newFolder("2026-12-01_待补作品_8c31e7ab12")
        val c1 = WorkComments.Comment(id = "c1", userName = "甲", text = "评论1", replyTotal = 3)

        // 后台先只抓主评：存盘时标记「回复待补」，读出来还在，TXT 里也写明
        val first = WorkComments.Archive(
            platform = Platform.DOUYIN, workId = "aweme1", workToken = "8c31e7ab12", fetchedAt = 1000L,
            totalCount = 5, comments = listOf(c1), repliesPending = true
        )
        WorkComments.save(dir, first)
        val loaded = WorkComments.load(dir)!!
        assertTrue(loaded.repliesPending)
        assertFalse(loaded.mainPending)
        assertTrue(WorkComments.txtFile(dir).readText(Charsets.UTF_8).contains("[回复待补齐]"))

        // 之后补回复：合并结果以这次为准，标记清掉，回复合并进对应的楼层
        val second = loaded.copy(
            fetchedAt = 2000L,
            repliesPending = false,
            comments = listOf(
                c1.copy(replies = listOf(WorkComments.CommentReply(id = "r1", text = "回复")))
            )
        )
        val merged = WorkComments.merge(loaded, second)
        assertFalse(merged.repliesPending)
        assertFalse(merged.mainPending)
        assertEquals(1, merged.comments.first().replies.size)
        assertEquals(2000L, merged.fetchedAt)

        // 被打断：标记「主评待补」也要原样带过去
        val cut = merged.copy(mainPending = true)
        assertTrue(WorkComments.merge(merged, cut).mainPending)

        // 旧版本存的档案没有这两个字段：读出来当作已完整，不会被误判成待补
        WorkComments.jsonFile(dir).writeText(
            """{"schemaVersion":1,"platform":"DOUYIN","workId":"x","workToken":"8c31e7ab12",""" +
                """"workTitle":"","workAuthor":"","fetchedAt":1,"totalCount":0,"truncated":true,"comments":[]}"""
        )
        val old = WorkComments.load(dir)!!
        assertFalse(old.mainPending)
        assertFalse(old.repliesPending)
        // 旧档案没有「主评已翻到底」「楼层的回复已翻到底」的标记：后台补齐会把它当作还要再补一遍
        assertFalse(old.mainDone)
        assertTrue(old.pendingReplyThreads() >= 0)
    }

    @Test
    fun repliesDone_isSetByTheFetchThatExpandedTheThread_andKeptWhenALaterFetchOnlyTouchesMainComments() {
        val expanded = WorkComments.Comment(
            id = "c1", text = "楼", replyTotal = 3, repliesDone = true,
            replies = listOf(WorkComments.CommentReply(id = "r1", text = "回复"))
        )
        // 之后只重新抓了主评（没碰回复）：沿用原来的「已翻到底」，旧回复也还在
        val mainOnly = WorkComments.Comment(id = "c1", text = "楼", replyTotal = 3)
        val a1 = WorkComments.Archive(workId = "w", comments = listOf(expanded), mainDone = true, mainLimit = 300)
        val a2 = WorkComments.Archive(workId = "w", comments = listOf(mainOnly), mainDone = true)
        val merged = WorkComments.merge(a1, a2)
        assertTrue(merged.comments.first().repliesDone)
        assertEquals(listOf("r1"), merged.comments.first().replies.map { it.id })
        assertEquals(0, merged.pendingReplyThreads())
        // 「当时按多大上限抓的」以本次为准
        assertEquals(CommentGuard.LIMIT_ALL, merged.mainLimit)

        // 还没翻到底的「有回复的楼层」才算待补：没回复的楼层、已翻到底的楼层都不算
        val partial = WorkComments.Archive(
            workId = "w",
            comments = listOf(
                // 旧档案里的楼层都没有 repliesDone → 算待补
                WorkComments.Comment(id = "c1", replyTotal = 2, replies = listOf(WorkComments.CommentReply(id = "r1"))),
                WorkComments.Comment(id = "c2", replyTotal = 0),
                WorkComments.Comment(id = "c3", replyTotal = 5, repliesDone = true)
            )
        )
        assertEquals(1, partial.pendingReplyThreads())
    }

    @Test
    fun filterAndSort_supportsHotTimeAuthorOnlyAndKeywordSearch() {
        val list = listOf(
            WorkComments.Comment(id = "1", userName = "普通", text = "不错", likeCount = 50, createTimeMs = 1000L),
            WorkComments.Comment(
                id = "2", userName = "置顶君", text = "大家好", isPinned = true,
                likeCount = 5, createTimeMs = 500L
            ),
            WorkComments.Comment(
                id = "3", userName = "粉丝", text = "求滤镜", likeCount = 200, createTimeMs = 2000L,
                replies = listOf(
                    WorkComments.CommentReply(id = "31", userName = "nie11", isAuthor = true, text = "剪映自带")
                )
            )
        )

        // 按热度：置顶优先，再按点赞
        assertEquals(listOf("2", "3", "1"), WorkComments.filterAndSort(list, sortByHot = true).map { it.id })
        // 按时间：最新优先
        assertEquals(listOf("3", "1", "2"), WorkComments.filterAndSort(list, sortByHot = false).map { it.id })
        // 仅看作者：包含作者回复的楼也命中
        assertEquals(listOf("3"), WorkComments.filterAndSort(list, authorOnly = true).map { it.id })
        // 搜索命中楼中楼正文
        assertEquals(listOf("3"), WorkComments.filterAndSort(list, query = "剪映").map { it.id })
    }
}
