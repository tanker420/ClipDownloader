package com.clipdownloader.model

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

/**
 * 私有存储空间迁移与导出（[StorageVault]）单元测试。
 */
class StorageVaultTest {

    @get:Rule
    val tmp = TemporaryFolder()

    @Test
    fun migrateAll_movesWorksCommentsAndMediaAndRemapsRecords() {
        val pubRoot = tmp.newFolder("Download/ClipDownloader")
        val vaultRoot = tmp.newFolder("files/vault")
        val workDir = File(pubRoot, "Douyin/nie11/2026-11-17_测试作品_06dee402ce").apply { mkdirs() }
        val video = File(workDir, "测试作品_06dee402ce_01.mp4").apply { writeBytes(ByteArray(128) { 7 }) }
        val cJson = File(workDir, "comments.json").apply { writeText("""{"comments":[]}""") }
        val cImg = File(workDir, "comments_media/c_1_0.jpg").apply {
            parentFile?.mkdirs(); writeBytes(ByteArray(32) { 3 })
        }

        val (countBefore, bytesBefore) = StorageVault.statsOf(pubRoot)
        assertEquals(1, countBefore)
        assertTrue(bytesBefore > 160L)

        val res = StorageVault.migrateAll(pubRoot, vaultRoot)

        assertEquals(3, res.movedFiles)
        assertEquals(0, res.failedFiles)
        assertEquals(3, res.deletedPublicFiles.size)
        assertFalse(video.exists())
        assertFalse(workDir.exists()) // 空目录已清干净

        val movedVideo = File(vaultRoot, "Douyin/nie11/2026-11-17_测试作品_06dee402ce/测试作品_06dee402ce_01.mp4")
        val movedImg = File(vaultRoot, "Douyin/nie11/2026-11-17_测试作品_06dee402ce/comments_media/c_1_0.jpg")
        assertTrue(movedVideo.exists())
        assertEquals(128L, movedVideo.length())
        assertTrue(movedImg.exists())
        assertTrue(File(vaultRoot, "Douyin/nie11/2026-11-17_测试作品_06dee402ce/comments.json").exists())
        assertTrue(StorageVault.isInside(movedVideo.absolutePath, vaultRoot))
        assertFalse(StorageVault.isInside(video.absolutePath, vaultRoot))

        val rec = DownloadRecord(
            batchId = 1L,
            platform = Platform.DOUYIN,
            title = "nie11",
            filePath = video.absolutePath,
            filePaths = listOf(video.absolutePath),
            success = true
        )
        val remapped = StorageVault.remapRecord(rec, res.pathMap)
        assertEquals(movedVideo.absolutePath, remapped.filePath)
        assertEquals(listOf(movedVideo.absolutePath), remapped.filePaths)
        assertFalse(cJson.exists())
        assertFalse(cImg.exists())
    }

    @Test
    fun exportWorkDirAndSingleFile_copiesWithoutDeletingVaultOriginals() {
        val pubRoot = tmp.newFolder("Download/ClipDownloader")
        val vaultRoot = tmp.newFolder("files/vault")
        val workDir = File(vaultRoot, "Douyin/nie11/2026-11-17_测试作品_06dee402ce").apply { mkdirs() }
        val video = File(workDir, "测试作品_06dee402ce_01.mp4").apply { writeBytes(ByteArray(64) { 1 }) }
        File(workDir, "comments.txt").apply { writeText("评论内容") }

        val res = StorageVault.exportWorkDir(workDir, vaultRoot, pubRoot)
        assertEquals(2, res.movedFiles)
        assertEquals(1, res.exportedMediaFiles.size)
        assertTrue(video.exists()) // 私有原件保留
        assertTrue(File(pubRoot, "Douyin/nie11/2026-11-17_测试作品_06dee402ce/测试作品_06dee402ce_01.mp4").exists())
        assertTrue(File(pubRoot, "Douyin/nie11/2026-11-17_测试作品_06dee402ce/comments.txt").exists())

        val singleOut = StorageVault.exportSingleFile(video, vaultRoot, pubRoot)
        assertNotNull(singleOut)
        assertTrue(singleOut!!.exists())
    }
}
