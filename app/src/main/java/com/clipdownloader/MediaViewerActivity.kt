package com.clipdownloader

import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.net.Uri
import android.os.Bundle
import android.view.Menu
import android.view.MenuItem
import android.view.View
import android.widget.MediaController
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.appcompat.content.res.AppCompatResources
import androidx.core.graphics.drawable.DrawableCompat
import androidx.lifecycle.lifecycleScope
import com.bumptech.glide.Glide
import com.clipdownloader.databinding.ActivityMediaViewerBinding
import com.clipdownloader.model.StorageVault
import com.clipdownloader.model.WorkLayout
import com.clipdownloader.util.AppearanceManager
import com.clipdownloader.util.FileActions
import com.clipdownloader.util.PreferencesManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

/**
 * 应用内隐私媒体查看器：
 * - 在 App 内部直接看图片（含动图 GIF / WebP）、播视频与音频，不调用外部相册/播放器，
 *   避免在系统相册或第三方播放器里留下「最近播放 / 历史记录」；
 * - 继承全局 `FLAG_SECURE` 防截屏；右上角菜单仍提供「导出到相册 / Download」「分享」「用其他应用打开」。
 */
class MediaViewerActivity : AppCompatActivity() {

    private lateinit var binding: ActivityMediaViewerBinding
    private lateinit var file: File

    override fun attachBaseContext(newBase: android.content.Context) {
        super.attachBaseContext(AppearanceManager.wrap(newBase))
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // 外观：色板 / 纯黑必须在视图 inflate 之前叠加（AppCompat 在 onCreate 里会重设主题）
        AppearanceManager.applyToActivity(this)
        binding = ActivityMediaViewerBinding.inflate(layoutInflater)
        setContentView(binding.root)

        val path = intent.getStringExtra(EXTRA_PATH).orEmpty()
        file = File(path)
        if (path.isBlank() || !file.exists() || !file.isFile) {
            Toast.makeText(this, "文件已被移动或删除", Toast.LENGTH_SHORT).show()
            finish()
            return
        }

        binding.toolbar.title = file.name
        AppCompatResources.getDrawable(this, androidx.appcompat.R.drawable.abc_ic_ab_back_material)?.let {
            val wrapped = DrawableCompat.wrap(it.mutate())
            DrawableCompat.setTint(wrapped, Color.WHITE)
            binding.toolbar.navigationIcon = wrapped
        }
        binding.toolbar.setNavigationOnClickListener { finish() }
        binding.toolbar.menu.apply {
            add(0, MENU_EXPORT, 0, "导出到相册 / Download").setShowAsAction(MenuItem.SHOW_AS_ACTION_NEVER)
            add(0, MENU_SHARE, 1, "分享").setShowAsAction(MenuItem.SHOW_AS_ACTION_NEVER)
            add(0, MENU_EXTERNAL, 2, "用其他应用打开").setShowAsAction(MenuItem.SHOW_AS_ACTION_NEVER)
        }
        binding.toolbar.overflowIcon?.let {
            val wrapped = DrawableCompat.wrap(it.mutate())
            DrawableCompat.setTint(wrapped, Color.WHITE)
            binding.toolbar.overflowIcon = wrapped
        }
        binding.toolbar.setOnMenuItemClickListener { onMenuSelected(it) }

        val ext = file.extension.lowercase()
        when {
            ext in WorkLayout.IMAGE_EXTS -> showImage()
            ext in WorkLayout.VIDEO_EXTS -> showVideo(isAudio = false)
            ext in WorkLayout.AUDIO_EXTS -> showVideo(isAudio = true)
            else -> {
                FileActions.openExternal(this, file.absolutePath)
                finish()
            }
        }
    }

    private fun showImage() {
        binding.imgPreview.visibility = View.VISIBLE
        Glide.with(this)
            .load(file)
            .into(binding.imgPreview)
        binding.imgPreview.setOnClickListener {
            binding.toolbar.visibility =
                if (binding.toolbar.visibility == View.VISIBLE) View.GONE else View.VISIBLE
        }
    }

    private fun showVideo(isAudio: Boolean) {
        binding.videoPreview.visibility = View.VISIBLE
        if (isAudio) binding.imgAudioIcon.visibility = View.VISIBLE
        val controller = MediaController(this)
        controller.setAnchorView(binding.videoPreview)
        binding.videoPreview.setMediaController(controller)
        binding.videoPreview.setVideoURI(Uri.fromFile(file))
        binding.videoPreview.setOnPreparedListener { mp ->
            mp.isLooping = true
            binding.videoPreview.start()
        }
        binding.videoPreview.setOnErrorListener { _, _, _ ->
            Toast.makeText(this, "内置播放器无法解码该格式，可点右上角「用其他应用打开」", Toast.LENGTH_LONG).show()
            true
        }
    }

    private fun onMenuSelected(item: MenuItem): Boolean = when (item.itemId) {
        MENU_EXPORT -> {
            val prefs = PreferencesManager(this)
            val vaultRoot = prefs.privateVaultDir(this)
            val publicRoot = File(prefs.getPublicSavePath())
            lifecycleScope.launch {
                val out = withContext(Dispatchers.IO) {
                    StorageVault.exportSingleFile(file, vaultRoot, publicRoot)
                }
                if (out != null) {
                    FileActions.scanPublicMedia(this@MediaViewerActivity, listOf(out))
                    Toast.makeText(this@MediaViewerActivity, "已导出到 ${out.absolutePath}", Toast.LENGTH_LONG).show()
                } else {
                    Toast.makeText(this@MediaViewerActivity, "导出失败", Toast.LENGTH_SHORT).show()
                }
            }
            true
        }
        MENU_SHARE -> {
            FileActions.share(this, file.absolutePath)
            true
        }
        MENU_EXTERNAL -> {
            FileActions.openExternal(this, file.absolutePath)
            true
        }
        else -> false
    }

    override fun onPause() {
        super.onPause()
        if (binding.videoPreview.isPlaying) binding.videoPreview.pause()
    }

    override fun onDestroy() {
        super.onDestroy()
        runCatching { binding.videoPreview.stopPlayback() }
    }

    companion object {
        private const val EXTRA_PATH = "path"
        private const val MENU_EXPORT = 1
        private const val MENU_SHARE = 2
        private const val MENU_EXTERNAL = 3

        fun start(context: Context, path: String) {
            context.startActivity(Intent(context, MediaViewerActivity::class.java).putExtra(EXTRA_PATH, path))
        }
    }
}
