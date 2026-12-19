package com.clipdownloader.model

import java.io.File

/**
 * 私有存储空间与公共目录之间的作品迁移、导出、路径重映射与容量统计（纯 Kotlin，无 Android 依赖，附单测）。
 *
 * 约定：
 * - 私有空间根目录：`<context.filesDir>/vault`（系统相册、文件管理器、USB/MTP 与其他 App 均不可见）；
 * - 公共目录根目录：`/storage/emulated/0/Download/ClipDownloader`（导出备份或公共模式时使用）；
 * - 迁移/导出完整保留目录层级（`[平台/][博主/]<作品目录>/`）及评论文件（`comments.json`、`comments.txt`、`comments_media/`）。
 */
object StorageVault {

    const val VAULT_DIR_NAME = "vault"

    data class TransferResult(
        val movedFiles: Int = 0,
        val failedFiles: Int = 0,
        val pathMap: Map<String, String> = emptyMap(),
        val exportedMediaFiles: List<File> = emptyList(),
        val deletedPublicFiles: List<File> = emptyList(),
        /**
         * 已安全复制到目标、但原件因系统限制删不掉的文件（Android 不允许 App 删除非自己创建的共享存储文件）。
         * 这些文件**仍然留在公共目录、相册可见**，必须交给系统删除确认框（MediaStore.createDeleteRequest）
         * 或明确告知用户手动处理，绝不能当成「已迁移」静默吞掉。
         */
        val leftoverSourceFiles: List<File> = emptyList()
    ) {
        /** 全部源文件都已被删除（真正的「移动」完成） */
        val fullyMoved: Boolean get() = leftoverSourceFiles.isEmpty()
    }

    /** 判断文件或目录是否位于私有空间内 */
    fun isInside(path: String, root: File): Boolean {
        if (path.isBlank()) return false
        val rootPath = root.absolutePath.trimEnd('/') + "/"
        val p = File(path).absolutePath
        return p == root.absolutePath.trimEnd('/') || p.startsWith(rootPath)
    }

    /** 统计目录下可识别的作品媒体文件数与总占用字节（含评论与配图） */
    fun statsOf(root: File): Pair<Int, Long> {
        if (!root.exists() || !root.isDirectory) return 0 to 0L
        var mediaCount = 0
        var totalBytes = 0L
        root.walkTopDown().maxDepth(5).filter { it.isFile }.forEach { f ->
            totalBytes += f.length()
            if (WorkLayout.tokenOf(f.name) != null) mediaCount++
        }
        return mediaCount to totalBytes
    }

    /**
     * 把 [srcRoot]（公共目录）中全部已下载作品（含评论与评论配图）迁移到 [dstRoot]（私有空间）：
     * - 逐文件复制到目标相对路径并校验字节大小相等；
     * - 复制成功后删除源文件，再清理空目录；
     * - 返回 `oldPath -> newPath` 映射供更新历史记录，以及已删公共文件列表供通知媒体库撤销相册条目。
     */
    fun migrateAll(srcRoot: File, dstRoot: File): TransferResult {
        if (!srcRoot.exists() || !srcRoot.isDirectory) return TransferResult()
        if (srcRoot.canonicalPath == dstRoot.canonicalPath) return TransferResult()

        val pathMap = LinkedHashMap<String, String>()
        val deletedPublic = mutableListOf<File>()
        val leftover = mutableListOf<File>()
        var moved = 0
        var failed = 0

        val allFiles = srcRoot.walkTopDown().maxDepth(5).filter { it.isFile }.toList()
        for (src in allFiles) {
            val rel = src.relativeTo(srcRoot).path
            val dst = File(dstRoot, rel)
            val copied = copyFileVerified(src, dst)
            if (copied) {
                pathMap[src.absolutePath] = dst.absolutePath
                moved++
                if (src.delete() && !src.exists()) {
                    deletedPublic.add(src)
                } else {
                    // 系统不允许删除非本 App 创建的共享存储文件：记录下来交给调用方走系统确认框
                    leftover.add(src)
                }
            } else {
                failed++
            }
        }
        cleanEmptyDirs(srcRoot)
        return TransferResult(
            movedFiles = moved,
            failedFiles = failed,
            pathMap = pathMap,
            deletedPublicFiles = deletedPublic,
            leftoverSourceFiles = leftover
        )
    }

    /**
     * 把单个作品目录（或单个文件）从私有空间复制到公共导出目录 [publicRoot]：
     * - 若 [workDir] 位于 [vaultRoot] 下，保留相同的相对层级（如 `Douyin/nie11/2026-11-17_xxx/`）；
     * - 否则直接放到 `[publicRoot]/<workDir.name>`；
     * - 不删除私有空间原件；返回导出的媒体文件列表供调用方触发相册扫描。
     */
    fun exportWorkDir(workDir: File, vaultRoot: File, publicRoot: File): TransferResult {
        if (!workDir.exists() || !workDir.isDirectory) return TransferResult()
        val targetDir = if (isInside(workDir.absolutePath, vaultRoot)) {
            File(publicRoot, workDir.relativeTo(vaultRoot).path)
        } else {
            File(publicRoot, workDir.name)
        }
        return copyDirectory(workDir, targetDir)
    }

    /** 把单个文件复制到公共导出目录（保留相对路径，不删除私有原件） */
    fun exportSingleFile(file: File, vaultRoot: File, publicRoot: File): File? {
        if (!file.exists() || !file.isFile) return null
        val dst = if (isInside(file.absolutePath, vaultRoot)) {
            File(publicRoot, file.relativeTo(vaultRoot).path)
        } else {
            File(publicRoot, file.name)
        }
        return if (copyFileVerified(file, dst)) dst else null
    }

    /** 导出整个私有空间全部作品到公共目录（卸载前备份用，不删除私有原件） */
    fun exportAll(vaultRoot: File, publicRoot: File): TransferResult {
        if (!vaultRoot.exists() || !vaultRoot.isDirectory) return TransferResult()
        if (vaultRoot.canonicalPath == publicRoot.canonicalPath) return TransferResult()
        return copyDirectory(vaultRoot, publicRoot)
    }

    /** 把历史记录里的旧路径按 [pathMap] 批量替换为迁移后的新路径 */
    fun remapRecord(record: DownloadRecord, pathMap: Map<String, String>): DownloadRecord {
        if (pathMap.isEmpty()) return record
        val newPrimary = pathMap[record.filePath] ?: record.filePath
        val newPaths = record.filePaths.map { pathMap[it] ?: it }
        if (newPrimary == record.filePath && newPaths == record.filePaths) return record
        return record.copy(filePath = newPrimary, filePaths = newPaths)
    }

    private fun copyDirectory(srcDir: File, dstDir: File): TransferResult {
        val pathMap = LinkedHashMap<String, String>()
        val exportedMedia = mutableListOf<File>()
        var ok = 0
        var fail = 0
        srcDir.walkTopDown().maxDepth(5).filter { it.isFile }.forEach { src ->
            val rel = src.relativeTo(srcDir).path
            val dst = File(dstDir, rel)
            if (copyFileVerified(src, dst)) {
                pathMap[src.absolutePath] = dst.absolutePath
                ok++
                if (WorkLayout.tokenOf(dst.name) != null) exportedMedia.add(dst)
            } else {
                fail++
            }
        }
        return TransferResult(
            movedFiles = ok,
            failedFiles = fail,
            pathMap = pathMap,
            exportedMediaFiles = exportedMedia
        )
    }

    private fun copyFileVerified(src: File, dst: File): Boolean = try {
        dst.parentFile?.mkdirs()
        val expectedLen = src.length()
        val lastMod = src.lastModified()
        if (dst.exists() && dst.length() == expectedLen && expectedLen > 0L) {
            true
        } else {
            src.copyTo(dst, overwrite = true)
            if (lastMod > 0L) dst.setLastModified(lastMod)
            dst.exists() && dst.length() == expectedLen
        }
    } catch (_: Exception) {
        false
    }

    private fun cleanEmptyDirs(root: File) {
        root.walkBottomUp().forEach { dir ->
            if (dir.isDirectory && dir.list()?.isEmpty() == true) {
                dir.delete()
            }
        }
    }
}
