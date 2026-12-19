package com.clipdownloader.download

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * 「主页下载」一次粘贴多个链接时的链接提取（[PlatformParser.extractUrls]）与主页识别单元测试。
 */
class PlatformParserMultiLinkTest {

    @Test
    fun extractUrls_splitsNewlineSpaceAndCommaSeparatedLinks() {
        val text = """
            https://space.bilibili.com/946974
            https://www.douyin.com/user/MS4wLjABAAAA_test-1
            https://www.kuaishou.com/profile/3xabc，https://space.bilibili.com/2
        """.trimIndent()
        assertEquals(
            listOf(
                "https://space.bilibili.com/946974",
                "https://www.douyin.com/user/MS4wLjABAAAA_test-1",
                "https://www.kuaishou.com/profile/3xabc",
                "https://space.bilibili.com/2"
            ),
            PlatformParser.extractUrls(text)
        )
    }

    @Test
    fun extractUrls_dedupesAndKeepsFirstOccurrenceOrder() {
        val text = "https://v.douyin.com/AbC/ 和 https://v.douyin.com/AbC/ 重复 https://v.douyin.com/XyZ/"
        assertEquals(
            listOf("https://v.douyin.com/AbC/", "https://v.douyin.com/XyZ/"),
            PlatformParser.extractUrls(text)
        )
    }

    @Test
    fun extractUrls_stripsTrailingChinesePunctuationInShareText() {
        val text = "7.99 复制打开抖音，看看 https://v.douyin.com/AbC/ 这段视频\n" +
            "长按复制此条消息，打开B站 https://b23.tv/XyZ。"
        assertEquals(
            listOf("https://v.douyin.com/AbC/", "https://b23.tv/XyZ"),
            PlatformParser.extractUrls(text)
        )
    }

    @Test
    fun extractUrls_returnsEmptyWhenNoLink() {
        assertEquals(emptyList<String>(), PlatformParser.extractUrls("这里没有链接，只有文字"))
        assertEquals(emptyList<String>(), PlatformParser.extractUrls("   \n  "))
        // 与单链接版本保持一致：没有链接时单链接版本返回 null
        assertNull(PlatformParser.extractUrl("这里没有链接"))
    }

    @Test
    fun extractUrl_stillReturnsOnlyTheFirstLink() {
        // 老行为保持不变：首页单作品解析等依赖「只取第一个」的地方不受影响
        assertEquals(
            "https://space.bilibili.com/946974",
            PlatformParser.extractUrl("https://space.bilibili.com/946974\nhttps://space.bilibili.com/2")
        )
    }
}
