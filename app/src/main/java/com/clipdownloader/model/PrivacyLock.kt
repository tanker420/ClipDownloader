package com.clipdownloader.model

import java.security.MessageDigest
import java.security.SecureRandom

/**
 * 应用锁的核心密码校验、防爆破退避与会话锁定状态机（纯 Kotlin，无 Android 依赖，附单元测试）。
 */
object PrivacyLock {

    const val MIN_PIN_LEN = 4
    const val MAX_PIN_LEN = 6
    const val MAX_FAILED_ATTEMPTS = 5
    const val LOCKOUT_MS = 30_000L

    private val DIGITS_REGEX = Regex("^\\d{$MIN_PIN_LEN,$MAX_PIN_LEN}$")

    /** 校验 PIN 格式：4–6 位纯数字 */
    fun isValidPin(pin: String): Boolean = DIGITS_REGEX.matches(pin)

    /** 生成 16 字节随机盐（32 位小写十六进制） */
    fun generateSalt(random: SecureRandom = SecureRandom()): String {
        val bytes = ByteArray(16)
        random.nextBytes(bytes)
        return bytes.joinToString("") { "%02x".format(it) }
    }

    /** 加盐 SHA-256 哈希（不存明文 PIN） */
    fun hashPin(pin: String, salt: String): String {
        val digest = MessageDigest.getInstance("SHA-256")
            .digest("clipdownloader:pin:v1|$salt|$pin".toByteArray(Charsets.UTF_8))
        return digest.joinToString("") { "%02x".format(it) }
    }

    /** 常量时间比对，避免时序侧信道 */
    fun verifyPin(pin: String, salt: String, expectedHash: String): Boolean {
        if (pin.isEmpty() || salt.isEmpty() || expectedHash.isEmpty()) return false
        val actual = hashPin(pin, salt)
        return MessageDigest.isEqual(actual.toByteArray(Charsets.UTF_8), expectedHash.toByteArray(Charsets.UTF_8))
    }

    /**
     * 进程级锁定状态机：
     * - 启用应用锁时初始为锁定态；
     * - 进程进入后台（[onProcessBackground]）立即重新锁定；
     * - 连续输错 [maxAttempts] 次进入 [lockoutMs] 冷却，防止随手乱试。
     */
    class SessionGate(
        private val maxAttempts: Int = MAX_FAILED_ATTEMPTS,
        private val lockoutMs: Long = LOCKOUT_MS,
        private val clock: () -> Long = { System.currentTimeMillis() }
    ) {
        private var locked: Boolean = true
        private var failedAttempts: Int = 0
        private var lockoutUntilMs: Long = 0L

        @Synchronized
        fun isLocked(lockEnabled: Boolean): Boolean = lockEnabled && locked

        @Synchronized
        fun onProcessBackground(lockEnabled: Boolean) {
            if (lockEnabled) locked = true
        }

        @Synchronized
        fun lockNow() {
            locked = true
        }

        @Synchronized
        fun onUnlockSuccess() {
            locked = false
            failedAttempts = 0
            lockoutUntilMs = 0L
        }

        @Synchronized
        fun remainingLockoutMs(): Long = (lockoutUntilMs - clock()).coerceAtLeast(0L)

        /** 记录一次密码错误，返回 (当前连续错误次数, 剩余冷却毫秒数) */
        @Synchronized
        fun recordFailedAttempt(): Pair<Int, Long> {
            val now = clock()
            if (lockoutUntilMs > 0L && now >= lockoutUntilMs) {
                lockoutUntilMs = 0L
                failedAttempts = 0
            }
            failedAttempts++
            if (failedAttempts >= maxAttempts) {
                lockoutUntilMs = now + lockoutMs
            }
            return failedAttempts to remainingLockoutMs()
        }
    }
}
