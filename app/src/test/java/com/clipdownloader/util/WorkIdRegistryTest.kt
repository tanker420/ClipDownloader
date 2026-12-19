package com.clipdownloader.util

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/**
 * 作品 ID 登记表（[WorkIdRegistry]）：标识 → 作品 ID 的持久化，不依赖下载记录。
 */
class WorkIdRegistryTest {

    @get:Rule
    val tmp = TemporaryFolder()

    @Test
    fun registerAndLookup_survivesReopen_andSkipsKnownEntries() {
        val file = tmp.newFile("work_ids.json")
        val a = WorkIdRegistry(file)
        assertNull(a.lookup("88078389d4"))

        a.registerAll(listOf("88078389d4" to "7704268114222419112", "06dee402ce" to " 7708828279771853898 "))
        assertEquals("7704268114222419112", a.lookup("88078389d4"))
        // 首尾空白会被去掉
        assertEquals("7708828279771853898", a.lookup(" 06dee402ce "))
        assertEquals(2, a.size)

        // 模拟进程重启：从同一个文件重新读出来还在
        val b = WorkIdRegistry(file)
        assertEquals("7708828279771853898", b.lookup("06dee402ce"))
        assertEquals(2, b.size)

        // 重复登记同样的内容不改变结果；空标识 / 空 ID 被忽略
        b.registerAll(listOf("88078389d4" to "7704268114222419112", "" to "1", "x" to ""))
        assertEquals(2, b.size)
    }

    @Test
    fun corruptFile_startsEmptyAndCanStillBeWritten() {
        val file = tmp.newFile("work_ids.json")
        file.writeText("{not json at all", Charsets.UTF_8)
        val reg = WorkIdRegistry(file)
        assertNull(reg.lookup("any"))
        reg.registerAll(listOf("8c31e73ccf" to "7300000000000000000"))
        assertEquals("7300000000000000000", WorkIdRegistry(file).lookup("8c31e73ccf"))
    }

    @Test
    fun lookupOnMissingFile_returnsNull() {
        val reg = WorkIdRegistry(tmp.newFolder("none").resolve("work_ids.json"))
        assertNull(reg.lookup("88078389d4"))
        assertEquals(0, reg.size)
    }
}
