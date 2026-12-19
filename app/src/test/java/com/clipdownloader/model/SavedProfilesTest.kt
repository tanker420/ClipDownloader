package com.clipdownloader.model

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 已保存博主主页（[SavedProfiles]）的单元测试：
 * 覆盖规范链接构造、主页 ID 提取、去重合并、短链升级、老记录迁移与增量分页早停判据。
 */
class SavedProfilesTest {

    @Test
    fun canonicalUrl_formatsSupportedPlatforms() {
        assertEquals(
            "https://www.douyin.com/user/MS4wLjABAAAA123",
            SavedProfiles.canonicalUrl(Platform.DOUYIN, "MS4wLjABAAAA123")
        )
        assertEquals(
            "https://space.bilibili.com/946974",
            SavedProfiles.canonicalUrl(Platform.BILIBILI, "946974")
        )
        assertEquals(
            "https://www.kuaishou.com/profile/3xabcdef",
            SavedProfiles.canonicalUrl(Platform.KUAISHOU, "3xabcdef")
        )
        assertEquals("", SavedProfiles.canonicalUrl(Platform.DOUYIN, "   "))
        assertEquals("", SavedProfiles.canonicalUrl(Platform.YOUTUBE, "abc"))
    }

    @Test
    fun extractProfileId_handlesLongMobileAndShareUrls() {
        assertEquals(
            "MS4wLjABAAAA_test-1",
            SavedProfiles.extractProfileId(
                Platform.DOUYIN,
                "长按复制 https://www.douyin.com/user/MS4wLjABAAAA_test-1?from=tab 打开抖音"
            )
        )
        assertEquals(
            "MS4wShareId",
            SavedProfiles.extractProfileId(
                Platform.DOUYIN,
                "https://www.iesdouyin.com/share/user/MS4wShareId"
            )
        )
        // 短链无法直接提取 ID（需网络展开）
        assertEquals("", SavedProfiles.extractProfileId(Platform.DOUYIN, "https://v.douyin.com/iRNBHO6/"))

        assertEquals(
            "12345678",
            SavedProfiles.extractProfileId(Platform.BILIBILI, "https://space.bilibili.com/12345678")
        )
        assertEquals(
            "12345678",
            SavedProfiles.extractProfileId(Platform.BILIBILI, "https://m.bilibili.com/space/12345678")
        )
        assertEquals(
            "3xfoo_bar",
            SavedProfiles.extractProfileId(Platform.KUAISHOU, "https://www.kuaishou.com/profile/3xfoo_bar")
        )
        assertEquals(
            "3xfoo.bar",
            SavedProfiles.extractProfileId(Platform.KUAISHOU, "https://v.m.chenzhongtech.com/fw/user/3xfoo.bar")
        )
    }

    @Test
    fun upsert_deduplicatesPreservesMetadataAndUpgradesShortLink() {
        val rawShort = SavedProfile(
            platform = Platform.DOUYIN,
            profileId = "",
            profileUrl = "https://v.douyin.com/iRNBHO6/",
            author = "老昵称",
            avatarUrl = "https://img/old.jpg",
            lastCheckedAt = 1000L,
            lastTotalWorks = 50,
            completeFetch = false
        )
        val other = SavedProfile(
            platform = Platform.BILIBILI,
            profileId = "946974",
            profileUrl = "https://space.bilibili.com/946974",
            author = "影视飓风",
            lastCheckedAt = 2000L
        )
        val initial = listOf(other, rawShort)

        // 短链首次拉新展开拿到 sec_uid，通过 replacedKey 把旧短链条目升级合并
        val upgraded = SavedProfile(
            platform = Platform.DOUYIN,
            profileId = "MS4wLjABAAAA999",
            profileUrl = "https://www.douyin.com/user/MS4wLjABAAAA999",
            author = "新昵称",
            avatarUrl = "", // 空头像时保留原有头像
            lastCheckedAt = 3000L,
            lastTotalWorks = 18, // 局部早停只扫到 18 条，preserveLargerTotal=true 不覆盖 50
            completeFetch = true,
            lastStatus = "已是最新"
        )
        val next = SavedProfiles.upsert(
            initial,
            upgraded,
            replacedKey = rawShort.key,
            preserveLargerTotal = true
        )

        assertEquals(2, next.size)
        // 按 lastCheckedAt 降序，刚刷新的排第一
        val first = next[0]
        assertEquals("DOUYIN:MS4wLjABAAAA999", first.key)
        assertEquals("https://www.douyin.com/user/MS4wLjABAAAA999", first.profileUrl)
        assertEquals("新昵称", first.author)
        assertEquals("https://img/old.jpg", first.avatarUrl)
        assertEquals(50, first.lastTotalWorks)
        assertTrue(first.completeFetch)
        assertEquals("已是最新", first.lastStatus)
    }

    @Test
    fun migrateFromRecords_onlyTakesProfilesDeduplicatesAndStartsConservative() {
        val singleWork = DownloadRecord(
            batchId = 1,
            platform = Platform.DOUYIN,
            title = "单视频",
            success = true,
            isProfile = false,
            shareText = "https://www.douyin.com/video/7000001"
        )
        val olderBatch = DownloadRecord(
            batchId = 2,
            platform = Platform.BILIBILI,
            title = "旧UP名",
            success = true,
            isProfile = true,
            avatarUrl = "https://img/v1.jpg",
            shareText = "https://space.bilibili.com/946974",
            mediaId = "946974",
            timestamp = 1000L
        )
        val newerBatch = DownloadRecord(
            batchId = 3,
            platform = Platform.BILIBILI,
            title = "影视飓风",
            success = true,
            isProfile = true,
            avatarUrl = "https://img/v2.jpg",
            shareText = "https://b23.tv/abc",
            mediaId = "946974",
            timestamp = 2000L
        )
        val shortOnly = DownloadRecord(
            batchId = 4,
            platform = Platform.DOUYIN,
            title = "短链博主",
            success = true,
            isProfile = true,
            shareText = "https://v.douyin.com/xyz/",
            mediaId = "",
            timestamp = 1500L
        )

        val migrated = SavedProfiles.migrateFromRecords(listOf(newerBatch, singleWork, olderBatch, shortOnly))

        assertEquals(2, migrated.size)
        assertEquals("BILIBILI:946974", migrated[0].key)
        assertEquals("影视飓风", migrated[0].author)
        assertEquals("https://img/v2.jpg", migrated[0].avatarUrl)
        assertEquals("https://space.bilibili.com/946974", migrated[0].profileUrl)
        assertFalse(migrated[0].completeFetch)

        assertEquals("DOUYIN:raw:https://v.douyin.com/xyz/", migrated[1].key)
        assertEquals("短链博主", migrated[1].author)
        assertFalse(migrated[1].completeFetch)
    }

    @Test
    fun shouldStopAfterPage_handlesPinnedMixedAndAllKnownPages() {
        val known = setOf("pin_old_1", "pin_old_2", "w10", "w9", "w8")

        // 空页不触发早停
        assertFalse(SavedProfiles.shouldStopAfterPage(emptyList()) { it in known })
        assertFalse(SavedProfiles.shouldStopAfterPage(listOf("", "  ")) { it in known })

        // 首页有置顶旧作品 + 1 个新作品：不能停
        assertFalse(
            SavedProfiles.shouldStopAfterPage(listOf("pin_old_1", "pin_old_2", "w11_new", "w10")) {
                it in known
            }
        )

        // 整页全是已下载作品（含置顶旧作品）：可以安全停页
        assertTrue(
            SavedProfiles.shouldStopAfterPage(listOf("pin_old_1", "pin_old_2", "w10", "w9", "w8")) {
                it in known
            }
        )
    }
}
