package com.clipdownloader.model

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 应用锁（[PrivacyLock]）单元测试：覆盖 PIN 格式、加盐哈希校验、会话锁定与防爆破退避。
 */
class PrivacyLockTest {

    @Test
    fun pinValidationAndSaltedHash() {
        assertTrue(PrivacyLock.isValidPin("1234"))
        assertTrue(PrivacyLock.isValidPin("000000"))
        assertFalse(PrivacyLock.isValidPin("123"))
        assertFalse(PrivacyLock.isValidPin("1234567"))
        assertFalse(PrivacyLock.isValidPin("12ab"))

        val salt1 = PrivacyLock.generateSalt()
        val salt2 = PrivacyLock.generateSalt()
        assertEquals(32, salt1.length)
        assertNotEquals(salt1, salt2)

        val h1 = PrivacyLock.hashPin("2468", salt1)
        val h2 = PrivacyLock.hashPin("2468", salt2)
        assertNotEquals(h1, h2)
        assertTrue(PrivacyLock.verifyPin("2468", salt1, h1))
        assertFalse(PrivacyLock.verifyPin("2469", salt1, h1))
        assertFalse(PrivacyLock.verifyPin("", salt1, h1))
    }

    @Test
    fun sessionGate_locksOnStartAndBackgroundAndEnforcesLockout() {
        var now = 100_000L
        val gate = PrivacyLock.SessionGate(maxAttempts = 3, lockoutMs = 30_000L) { now }

        // 未启用锁时不拦截；启用时默认锁定
        assertFalse(gate.isLocked(lockEnabled = false))
        assertTrue(gate.isLocked(lockEnabled = true))

        // 连续输错 3 次进入 30s 冷却
        assertEquals(1 to 0L, gate.recordFailedAttempt())
        assertEquals(2 to 0L, gate.recordFailedAttempt())
        assertEquals(3 to 30_000L, gate.recordFailedAttempt())
        assertEquals(30_000L, gate.remainingLockoutMs())

        now += 10_000L
        assertEquals(20_000L, gate.remainingLockoutMs())

        // 解锁成功：清零错误次数与冷却，进入未锁状态
        gate.onUnlockSuccess()
        assertFalse(gate.isLocked(lockEnabled = true))
        assertEquals(0L, gate.remainingLockoutMs())

        // 切后台立即重新锁定
        gate.onProcessBackground(lockEnabled = true)
        assertTrue(gate.isLocked(lockEnabled = true))
    }
}
