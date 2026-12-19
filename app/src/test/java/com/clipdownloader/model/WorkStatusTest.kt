package com.clipdownloader.model

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 下载记录聚合回作品维度（[WorkStatus]）单元测试。
 * 样本取自真机：nie11 主页批量，3 个作品拆成 6 个媒体条目（一个 3 图图集、一个实况图+视频、一个单视频）。
 */
class WorkStatusTest {

    private fun record(
        workKeys: List<String>,
        titles: List<String>,
        paths: List<String>,
        errors: List<String?> = List(paths.size) { null },
        skipped: List<Boolean> = List(paths.size) { false },
        mediaIds: List<String> = workKeys
    ) = DownloadRecord(
        batchId = 1L, platform = Platform.DOUYIN, title = "nie11", success = true,
        filePath = paths.first(), filePaths = paths, itemCount = paths.size,
        itemWorkKeys = workKeys, itemTitles = titles, itemErrors = errors, itemSkipped = skipped,
        itemMediaIds = mediaIds, itemAuthors = List(paths.size) { "nie11" }
    )

    @Test
    fun summarize_groupsItemsBackIntoWorks() {
        // 作品 A 是 3 图图集（3 个条目），作品 B 是实况（图 + 视频 2 个条目），作品 C 是单视频
        val s = WorkStatus.summarize(
            record(
                workKeys = listOf("A", "A", "A", "B", "B", "C"),
                titles = listOf("图集作品", "图集作品", "图集作品", "实况作品", "实况作品", "单视频"),
                paths = List(6) { "/vault/$it.mp4" }
            )
        )
        assertEquals(3, s.workCount)
        assertEquals(6, s.totalItems)
        assertEquals(6, s.okItems)
        assertEquals(0, s.failedWorks)
        assertTrue(s.hasDetail)
        assertEquals(listOf("图集作品", "实况作品", "单视频"), s.works.map { it.title })
        assertEquals(3, s.works[0].itemCount)
        assertEquals(WorkStatus.State.SUCCESS, s.works[2].state)
        assertEquals("3 个作品 · 成功 3（共 6 个文件）", WorkStatus.summaryText(s))
    }

    @Test
    fun summarize_marksTheExactWorkThatFailed_andPartialWhenOnlySomeItemsOfAWorkFailed() {
        // 作品 A（3 图）里第 2 张失败 → 部分失败；作品 B 整个失败 → 失败；作品 C 成功
        val s = WorkStatus.summarize(
            record(
                workKeys = listOf("A", "A", "A", "B", "B", "C"),
                titles = listOf("图集", "图集", "图集", "实况", "实况", "单视频"),
                paths = listOf("/vault/a1.jpg", "", "/vault/a3.jpg", "", "", "/vault/c.mp4"),
                errors = listOf(null, "图片下载失败（HTTP 403）", null, "视频下载失败（HTTP 403）", "封面下载失败", null)
            )
        )
        assertEquals(WorkStatus.State.PARTIAL, s.works[0].state)
        assertEquals(WorkStatus.State.FAILED, s.works[1].state)
        assertEquals(WorkStatus.State.SUCCESS, s.works[2].state)
        // 用户最关心的：到底是哪个作品坏了
        assertEquals(listOf("图集", "实况"), s.works.filter { it.state != WorkStatus.State.SUCCESS }.map { it.title })
        assertEquals("图片下载失败（HTTP 403）", s.works[0].error)
        assertEquals(1, s.okWorks)
        assertEquals(1, s.failedWorks)
        assertEquals(1, s.partialWorks)
        assertEquals(2, s.problemWorks)
        assertEquals(3, s.failedItems)
        assertEquals("3 个作品 · 成功 1 · 部分失败 1 · 失败 1（共 6 个文件）", WorkStatus.summaryText(s))
    }

    @Test
    fun summarize_treatsSkippedAsAlreadyExisting() {
        val s = WorkStatus.summarize(
            record(
                workKeys = listOf("A", "A", "B"),
                titles = listOf("图集", "图集", "单视频"),
                paths = listOf("/vault/a1.jpg", "/vault/a2.jpg", "/vault/b.mp4"),
                skipped = listOf(true, true, false)
            )
        )
        assertEquals(WorkStatus.State.SKIPPED, s.works[0].state)
        assertEquals(WorkStatus.State.SUCCESS, s.works[1].state)
        assertEquals("2 个作品 · 成功 1 · 已存在 1（共 3 个文件）", WorkStatus.summaryText(s))
    }

    @Test
    fun summarize_oldRecordWithoutWorkKeys_fallsBackToTitleAndReportsNoDetail() {
        // 旧记录：没有 itemWorkKeys，只能靠文案 / 作品 ID 粗略归并
        val old = DownloadRecord(
            batchId = 2L, platform = Platform.DOUYIN, title = "nie11", success = true,
            filePath = "/vault/a1.jpg", filePaths = listOf("/vault/a1.jpg", "/vault/a2.jpg", "/vault/b.mp4"),
            itemCount = 3, itemTitles = listOf("图集", "图集", "单视频")
        )
        val s = WorkStatus.summarize(old)
        assertFalse(s.hasDetail)
        assertEquals(2, s.workCount)
        assertEquals(3, s.totalItems)
    }

    @Test
    fun summarize_bareOldRecord_isOneWorkWithTotalsOnly() {
        val old = DownloadRecord(
            batchId = 3L, platform = Platform.BILIBILI, title = "bishi", success = true,
            filePath = "/vault/b.mp4", itemCount = 1
        )
        val s = WorkStatus.summarize(old)
        assertFalse(s.hasDetail)
        assertEquals(1, s.workCount)
        assertEquals(WorkStatus.State.SUCCESS, s.works.single().state)
    }
}
