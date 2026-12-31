package com.clipdownloader

import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.view.View
import android.widget.Toast
import androidx.activity.OnBackPressedCallback
import androidx.appcompat.app.AppCompatActivity
import androidx.biometric.BiometricManager
import androidx.biometric.BiometricPrompt
import androidx.core.content.ContextCompat
import com.clipdownloader.databinding.ActivityLockBinding
import com.clipdownloader.model.PrivacyLock
import com.clipdownloader.util.AppearanceManager
import com.clipdownloader.util.PreferencesManager
import com.clipdownloader.util.PrivacyLockManager

/**
 * 应用锁界面（支持解锁 / 首次设置密码 / 验证后关闭或修改密码）：
 * - 同时支持 4–6 位独立应用数字密码（加盐 SHA-256 存储，无生物识别的机型也能用）
 *   与系统原生指纹 / 面容生物识别（[BiometricPrompt]）；
 * - 解锁模式下拦截返回键退到后台，不能绕过锁屏；连续输错 5 次冷却 30 秒。
 */
class LockActivity : AppCompatActivity() {

    private lateinit var binding: ActivityLockBinding
    private lateinit var prefs: PreferencesManager

    private var mode: String = MODE_UNLOCK
    private val input = StringBuilder()
    /** 设置新密码阶段：非空表示正在第二次确认 */
    private var firstPinForConfirm: String? = null
    private var biometricPromptedOnce = false

    override fun attachBaseContext(newBase: android.content.Context) {
        super.attachBaseContext(AppearanceManager.wrap(newBase))
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // 外观：色板 / 纯黑必须在视图 inflate 之前叠加（AppCompat 在 onCreate 里会重设主题）
        AppearanceManager.applyToActivity(this)
        binding = ActivityLockBinding.inflate(layoutInflater)
        setContentView(binding.root)

        prefs = PreferencesManager(this)
        mode = intent.getStringExtra(EXTRA_MODE) ?: MODE_UNLOCK

        setupHeader()
        setupKeypad()
        updatePinDisplay()

        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                if (mode == MODE_UNLOCK) {
                    // 解锁模式按返回键直接退到桌面，防止绕过锁屏进入内容页
                    moveTaskToBack(true)
                } else {
                    setResult(RESULT_CANCELED)
                    finish()
                }
            }
        })

        // 解锁或验证关闭时，若本机支持且开启了生物识别，自动弹出一次指纹/面容验证
        val canBio = (mode == MODE_UNLOCK || mode == MODE_VERIFY_DISABLE) &&
            prefs.isBiometricUnlockEnabled() &&
            PrivacyLockManager.canUseBiometric(this)
        binding.btnBiometric.visibility = if (canBio) View.VISIBLE else View.GONE
        binding.btnBiometric.setOnClickListener { launchBiometricPrompt() }
        if (canBio && !biometricPromptedOnce) {
            biometricPromptedOnce = true
            binding.root.post { launchBiometricPrompt() }
        }
    }

    override fun onResume() {
        super.onResume()
        if (mode == MODE_UNLOCK) {
            // 若会话已经解锁（如防重兜底），立刻关闭自己
            if (!PrivacyLockManager.isLocked(this)) {
                finish()
                overridePendingTransition(0, 0)
                return
            }
            PrivacyLockManager.onLockScreenVisible(true)
        }
    }

    override fun onDestroy() {
        super.onDestroy()
        if (mode == MODE_UNLOCK) {
            PrivacyLockManager.onLockScreenVisible(false)
        }
    }

    private fun setupHeader() {
        when (mode) {
            MODE_SETUP -> {
                binding.tvLockTitle.text = "设置应用密码"
                binding.tvLockSubtitle.text = "请输入 4–6 位数字密码，输完点「确定」"
                binding.btnCancel.visibility = View.VISIBLE
            }
            MODE_VERIFY_DISABLE -> {
                binding.tvLockTitle.text = "验证以关闭应用锁"
                binding.tvLockSubtitle.text = "请输入当前应用密码或验证指纹"
                binding.btnCancel.visibility = View.VISIBLE
            }
            MODE_CHANGE_VERIFY -> {
                binding.tvLockTitle.text = "验证原密码"
                binding.tvLockSubtitle.text = "请输入当前应用密码以继续修改"
                binding.btnCancel.visibility = View.VISIBLE
            }
            else -> {
                binding.tvLockTitle.text = "应用已锁定"
                binding.tvLockSubtitle.text = "请输入应用密码解锁"
                binding.btnCancel.visibility = View.GONE
            }
        }
        binding.btnCancel.setOnClickListener {
            setResult(RESULT_CANCELED)
            finish()
        }
    }

    private fun setupKeypad() {
        val digitButtons = listOf(
            binding.key0 to '0', binding.key1 to '1', binding.key2 to '2',
            binding.key3 to '3', binding.key4 to '4', binding.key5 to '5',
            binding.key6 to '6', binding.key7 to '7', binding.key8 to '8',
            binding.key9 to '9'
        )
        digitButtons.forEach { (btn, ch) ->
            btn.setOnClickListener {
                if (input.length >= PrivacyLock.MAX_PIN_LEN) return@setOnClickListener
                binding.tvLockError.text = ""
                input.append(ch)
                updatePinDisplay()
                // 解锁/验证模式下，达到已设密码长度即自动校验，无需再按「确定」
                val savedLen = prefs.getAppLockPinLength()
                if (mode != MODE_SETUP && savedLen in PrivacyLock.MIN_PIN_LEN..PrivacyLock.MAX_PIN_LEN &&
                    input.length == savedLen
                ) {
                    submitInput()
                }
            }
        }
        binding.keyDel.setOnClickListener {
            if (input.isNotEmpty()) {
                input.deleteCharAt(input.length - 1)
                binding.tvLockError.text = ""
                updatePinDisplay()
            }
        }
        binding.keyOk.setOnClickListener { submitInput() }
    }

    private fun updatePinDisplay() {
        val targetLen = if (mode == MODE_SETUP) {
            maxOf(PrivacyLock.MIN_PIN_LEN, input.length)
        } else {
            prefs.getAppLockPinLength().coerceIn(PrivacyLock.MIN_PIN_LEN, PrivacyLock.MAX_PIN_LEN)
        }
        val filled = "●".repeat(input.length)
        val empty = "○".repeat((targetLen - input.length).coerceAtLeast(0))
        binding.tvPinDots.text = filled + empty
    }

    private fun submitInput() {
        val pin = input.toString()
        if (!PrivacyLock.isValidPin(pin)) {
            binding.tvLockError.text = "请输入 ${PrivacyLock.MIN_PIN_LEN}–${PrivacyLock.MAX_PIN_LEN} 位数字密码"
            return
        }

        if (mode == MODE_SETUP) {
            val first = firstPinForConfirm
            if (first == null) {
                firstPinForConfirm = pin
                input.clear()
                binding.tvLockTitle.text = "再次确认密码"
                binding.tvLockSubtitle.text = "请再输入一遍相同的 ${pin.length} 位数字"
                binding.tvLockError.text = ""
                updatePinDisplay()
                return
            }
            if (pin != first) {
                firstPinForConfirm = null
                input.clear()
                binding.tvLockTitle.text = "设置应用密码"
                binding.tvLockSubtitle.text = "请输入 4–6 位数字密码，输完点「确定」"
                binding.tvLockError.text = "两次输入不一致，请重新设置"
                updatePinDisplay()
                return
            }
            val salt = PrivacyLock.generateSalt()
            val hash = PrivacyLock.hashPin(pin, salt)
            prefs.saveAppLockPin(salt, hash, pin.length)
            prefs.setAppLockEnabled(true)
            // 若本机支持指纹/面容，默认顺手开启生物识别快捷解锁
            if (PrivacyLockManager.canUseBiometric(this)) {
                prefs.setBiometricUnlockEnabled(true)
            }
            PrivacyLockManager.gate.onUnlockSuccess()
            Toast.makeText(this, "应用锁已开启", Toast.LENGTH_SHORT).show()
            setResult(RESULT_OK)
            finish()
            return
        }

        // 解锁 / 验证关闭 / 验证修改
        val rem = PrivacyLockManager.gate.remainingLockoutMs()
        if (rem > 0L) {
            val sec = ((rem + 999L) / 1000L).coerceAtLeast(1L)
            binding.tvLockError.text = "输入错误次数过多，请 ${sec} 秒后再试"
            input.clear()
            updatePinDisplay()
            return
        }

        val ok = PrivacyLock.verifyPin(pin, prefs.getAppLockSalt(), prefs.getAppLockHash())
        if (ok) {
            onVerified()
        } else {
            val (fails, lockout) = PrivacyLockManager.gate.recordFailedAttempt()
            input.clear()
            updatePinDisplay()
            binding.tvLockError.text = if (lockout > 0L) {
                "密码错误已达 $fails 次，请 ${(lockout / 1000L)} 秒后再试"
            } else {
                "密码错误（剩余 ${PrivacyLock.MAX_FAILED_ATTEMPTS - fails} 次机会）"
            }
        }
    }

    private fun onVerified() {
        PrivacyLockManager.gate.onUnlockSuccess()
        when (mode) {
            MODE_VERIFY_DISABLE -> {
                prefs.setAppLockEnabled(false)
                Toast.makeText(this, "应用锁已关闭", Toast.LENGTH_SHORT).show()
                setResult(RESULT_OK)
                finish()
            }
            MODE_CHANGE_VERIFY -> {
                // 验证通过，直接原地切入设置新密码流程
                mode = MODE_SETUP
                firstPinForConfirm = null
                input.clear()
                binding.btnBiometric.visibility = View.GONE
                setupHeader()
                binding.tvLockError.text = ""
                updatePinDisplay()
            }
            else -> {
                setResult(RESULT_OK)
                finish()
                overridePendingTransition(0, 0)
            }
        }
    }

    private fun launchBiometricPrompt() {
        if (isFinishing || isDestroyed) return
        val executor = ContextCompat.getMainExecutor(this)
        val prompt = BiometricPrompt(
            this,
            executor,
            object : BiometricPrompt.AuthenticationCallback() {
                override fun onAuthenticationSucceeded(result: BiometricPrompt.AuthenticationResult) {
                    onVerified()
                }

                override fun onAuthenticationError(errorCode: Int, errString: CharSequence) {
                    if (errorCode != BiometricPrompt.ERROR_NEGATIVE_BUTTON &&
                        errorCode != BiometricPrompt.ERROR_USER_CANCELED
                    ) {
                        binding.tvLockError.text = errString
                    }
                }
            }
        )
        val info = BiometricPrompt.PromptInfo.Builder()
            .setTitle("解锁剪贴板下载器")
            .setSubtitle("验证指纹或面容以进入隐私空间")
            .setAllowedAuthenticators(
                BiometricManager.Authenticators.BIOMETRIC_STRONG or
                    BiometricManager.Authenticators.BIOMETRIC_WEAK
            )
            .setNegativeButtonText("使用应用密码")
            .build()
        try {
            prompt.authenticate(info)
        } catch (e: Exception) {
            binding.tvLockError.text = "生物识别暂不可用，请使用应用密码"
        }
    }

    companion object {
        const val EXTRA_MODE = "mode"
        const val MODE_UNLOCK = "unlock"
        const val MODE_SETUP = "setup"
        const val MODE_VERIFY_DISABLE = "verify_disable"
        const val MODE_CHANGE_VERIFY = "change_verify"

        fun intent(context: Context, mode: String): Intent =
            Intent(context, LockActivity::class.java).putExtra(EXTRA_MODE, mode)
    }
}
