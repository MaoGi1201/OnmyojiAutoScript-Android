package com.oas.android

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import androidx.core.content.FileProvider
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.io.IOException
import java.io.RandomAccessFile
import java.security.MessageDigest
import java.util.Locale
import java.util.concurrent.Callable
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong

/** Gitee Release 单附件 100MB 限制下的 APK 分片。 */
data class ApkPart(val url: String, val size: Long, val sha256: String)

/**
 * APK 覆盖安装的下载与安装入口。
 *
 * 只负责「下载 → 校验 → 拉起系统安装器」，不碰已解压的 Runtime 与配置。
 * 安装包按 SHA-256 命名，落盘后不再改写：系统安装器可能在 startActivity
 * 返回后才读取文件，二次点击若覆写同名文件会导致 APK v2 摘要不匹配。
 */
object ApkUpdateManager {
    private const val SEGMENTS = 4
    private const val READ_BUFFER = 64 * 1024
    private const val REPORT_INTERVAL_NS = 200_000_000L
    private const val EXTRA_SPACE = 32L * 1024 * 1024
    private const val MAX_ATTEMPTS = 4
    private const val PART_GAP_MS = 250L

    private val userAgent = "OASA/${BuildConfig.VERSION_NAME}"

    /** Gitee 对匿名下载大附件有频率限制，429/5xx 属于可重试的临时失败（GitHub 同样适用）。 */
    private fun isRetryable(code: Int): Boolean = code == 429 || code in 500..599

    private fun retryDelayMs(attempt: Int, retryAfter: String?): Long {
        val header = retryAfter?.trim()?.toLongOrNull()
        if(header != null && header in 1..30) return header * 1000
        return 1000L shl (attempt - 1).coerceAtMost(4)
    }

    private fun failureMessage(code: Int, label: String): String = when(code) {
        429 -> "$label（HTTP 429）：下载被限流，请稍后重试"
        else -> "$label（HTTP $code）"
    }

    private fun requestBuilder(url: String): Request.Builder =
        Request.Builder().url(url).header("Accept-Encoding", "identity").header("User-Agent", userAgent)

    private val client = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(60, TimeUnit.SECONDS)
        .followRedirects(true)
        .build()

    /** 清单里的 APK 地址必须是本项目固定的主源/备源 Release 地址（GitHub 或 Gitee）。 */
    fun isAllowedReleaseUrl(url: String): Boolean {
        val targets = listOf(
            BuildConfig.RELEASE_HOST to BuildConfig.RELEASE_REPO,
            BuildConfig.FALLBACK_HOST to BuildConfig.FALLBACK_REPO,
        )
        return targets.any { (host, repo) ->
            if(repo.isBlank()) return@any false
            val hostName = if(host.equals("gitee", true)) "gitee.com" else "github.com"
            url.startsWith("https://$hostName/$repo/releases/")
        }
    }

    /** 与 RuntimeUpdater 相同的 ghproxy 形态镜像；Gitee 地址不套镜像。 */
    fun applyMirror(rawUrl: String, mirrorPrefix: String): String {
        val url = rawUrl.trim()
        val prefix = mirrorPrefix.trim()
        if (prefix.isEmpty() || !url.startsWith("https://github.com/")) return url
        return if (prefix.endsWith("/")) "$prefix$url" else "$prefix/$url"
    }

    fun cachedFile(context: Context, sha256: String): File =
        File(updateDir(context), sha256.lowercase(Locale.ROOT) + ".apk")

    /** 下载并校验 APK；已有同 SHA 的缓存会复核后直接复用。 */
    fun download(
        context: Context,
        url: String,
        expectedSize: Long,
        expectedSha256: String,
        onProgress: (doneBytes: Long, totalBytes: Long) -> Unit
    ): File {
        require(expectedSha256.matches(Regex("[0-9a-fA-F]{64}"))) { "APK SHA-256 格式无效" }
        require(expectedSize > 0) { "APK 大小无效" }
        require(url.startsWith("https://")) { "APK 地址必须是 HTTPS" }

        val dir = updateDir(context).apply { check(mkdirs() || isDirectory) { "无法创建更新缓存目录" } }
        val target = File(dir, expectedSha256.lowercase(Locale.ROOT) + ".apk")
        if (target.isFile && target.length() == expectedSize &&
            sha256(target).equals(expectedSha256, ignoreCase = true)
        ) {
            onProgress(expectedSize, expectedSize)
            return target
        }

        val free = dir.usableSpace
        if (free in 1L until expectedSize + EXTRA_SPACE) {
            throw IllegalStateException("存储空间不足：需要约 ${expectedSize / 1024 / 1024} MB")
        }

        val partial = File(dir, target.name + ".part")
        partial.delete()
        try {
            try {
                downloadSegmented(url, partial, expectedSize, onProgress)
            } catch (problem: Throwable) {
                partial.delete()
                downloadSingle(url, partial, expectedSize, onProgress)
            }
            check(partial.length() == expectedSize) { "APK 大小校验失败" }
            check(sha256(partial).equals(expectedSha256, ignoreCase = true)) { "APK 校验失败" }
            onProgress(expectedSize, expectedSize)
            target.delete()
            check(partial.renameTo(target)) { "无法保存更新安装包" }
            return target
        } finally {
            if (partial.exists()) partial.delete()
        }
    }

    /** 清单只有单个 APK 时走单文件，有 apkParts 时按顺序下载并合并；主源失败自动走备源。 */
    fun download(
        context: Context,
        info: RemoteUpdateInfo,
        mirrorPrefix: String,
        onProgress: (doneBytes: Long, totalBytes: Long) -> Unit
    ): File {
        val primaryParts = info.apkParts.map { it.copy(url = applyMirror(it.url, mirrorPrefix)) }
        val fallbackParts = info.fallbackApkParts.map { it.copy(url = applyMirror(it.url, mirrorPrefix)) }
        val hasFallback = fallbackParts.isNotEmpty() || info.fallbackApkUrl.isNotBlank()
        try {
            return if (primaryParts.isEmpty()) {
                download(
                    context,
                    applyMirror(info.apkUrl, mirrorPrefix),
                    info.apkSize,
                    info.apkSha256,
                    onProgress
                )
            } else {
                downloadParts(context, primaryParts, info.apkSize, info.apkSha256, onProgress)
            }
        } catch (problem: Throwable) {
            if (!hasFallback) throw problem
            return if (fallbackParts.isNotEmpty()) {
                downloadParts(context, fallbackParts, info.apkSize, info.apkSha256, onProgress)
            } else {
                download(
                    context,
                    applyMirror(info.fallbackApkUrl, mirrorPrefix),
                    info.apkSize,
                    info.apkSha256,
                    onProgress
                )
            }
        }
    }

    /**
     * 分片顺序写入同一个 `.part` 文件，每片单独校验 SHA-256，最后再校验整包。
     * 这样不需要同时保留“所有分片 + 整包”，386MB 的 APK 只占一份磁盘。
     */
    private fun downloadParts(
        context: Context,
        parts: List<ApkPart>,
        expectedSize: Long,
        expectedSha256: String,
        onProgress: (Long, Long) -> Unit
    ): File {
        require(parts.isNotEmpty()) { "APK 分片列表为空" }
        require(parts.sumOf { it.size } == expectedSize) { "APK 分片大小与总大小不一致" }
        require(expectedSha256.matches(Regex("[0-9a-fA-F]{64}"))) { "APK SHA-256 格式无效" }

        val dir = updateDir(context).apply { check(mkdirs() || isDirectory) { "无法创建更新缓存目录" } }
        val target = File(dir, expectedSha256.lowercase(Locale.ROOT) + ".apk")
        if (target.isFile && target.length() == expectedSize &&
            sha256(target).equals(expectedSha256, ignoreCase = true)
        ) {
            onProgress(expectedSize, expectedSize)
            return target
        }

        val free = dir.usableSpace
        if (free in 1L until expectedSize + EXTRA_SPACE) {
            throw IllegalStateException("存储空间不足：需要约 ${expectedSize / 1024 / 1024} MB")
        }

        val partial = File(dir, target.name + ".part")
        partial.delete()
        try {
            val done = AtomicLong(0)
            val lastReport = AtomicLong(0)
            RandomAccessFile(partial, "rw").use { output ->
                output.setLength(0)
                for ((index, part) in parts.withIndex()) {
                    val partStart = output.filePointer
                    var attempt = 0
                    while (true) {
                        attempt++
                        output.seek(partStart)
                        val digest = MessageDigest.getInstance("SHA-256")
                        var written = 0L
                        var retryReason: String? = null
                        var retryAfter: String? = null
                        try {
                            client.newCall(requestBuilder(part.url).build()).execute().use { response ->
                                if(isRetryable(response.code)) {
                                    retryAfter = response.header("Retry-After")
                                    retryReason = failureMessage(response.code, "下载 APK 分片失败")
                                } else {
                                    check(response.isSuccessful) { failureMessage(response.code, "下载 APK 分片失败") }
                                    val body = response.body ?: error("下载响应为空")
                                    body.byteStream().use { input ->
                                        val buffer = ByteArray(READ_BUFFER)
                                        while (true) {
                                            val count = input.read(buffer)
                                            if (count < 0) break
                                            written += count
                                            if (written > part.size) error("APK 分片超出预期大小")
                                            output.write(buffer, 0, count)
                                            digest.update(buffer, 0, count)
                                            report(done.addAndGet(count.toLong()), expectedSize, onProgress, lastReport)
                                        }
                                    }
                                }
                            }
                        } catch (problem: IOException) {
                            retryReason = problem.message ?: "网络错误"
                        }
                        if (retryReason == null) {
                            check(written == part.size) { "APK 分片大小校验失败" }
                            val actual = digest.digest().joinToString("") {
                                "%02x".format(Locale.ROOT, it.toInt() and 0xff)
                            }
                            check(actual.equals(part.sha256, ignoreCase = true)) { "APK 分片校验失败" }
                            break
                        }
                        // 失败/限流的字节全部回滚，下一次从该分片起点重新下载。
                        done.addAndGet(-written)
                        if (attempt >= MAX_ATTEMPTS) throw IllegalStateException(retryReason)
                        Thread.sleep(retryDelayMs(attempt, retryAfter))
                    }
                    if (index < parts.lastIndex) Thread.sleep(PART_GAP_MS)
                }
            }
            check(partial.length() == expectedSize) { "APK 大小校验失败" }
            check(sha256(partial).equals(expectedSha256, ignoreCase = true)) { "APK 校验失败" }
            onProgress(expectedSize, expectedSize)
            target.delete()
            check(partial.renameTo(target)) { "无法保存更新安装包" }
            return target
        } finally {
            if (partial.exists()) partial.delete()
        }
    }

    /** 拉起系统 Package Installer；返回 false 表示设备没有可用安装器。 */
    fun launchInstaller(context: Context, apk: File): Boolean = try {
        val uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", apk)
        val intent = Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(uri, "application/vnd.android.package-archive")
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        context.startActivity(intent)
        true
    } catch (_: ActivityNotFoundException) {
        false
    } catch (_: IllegalArgumentException) {
        false
    }

    fun sha256(file: File): String {
        val digest = MessageDigest.getInstance("SHA-256")
        file.inputStream().use { input ->
            val buffer = ByteArray(1024 * 1024)
            while (true) {
                val count = input.read(buffer)
                if (count < 0) break
                digest.update(buffer, 0, count)
            }
        }
        return digest.digest().joinToString("") { "%02x".format(Locale.ROOT, it.toInt() and 0xff) }
    }

    private fun updateDir(context: Context) = File(context.cacheDir, "updates")

    private fun downloadSegmented(
        url: String,
        target: File,
        size: Long,
        onProgress: (Long, Long) -> Unit
    ) {
        val chunk = (size + SEGMENTS - 1) / SEGMENTS
        RandomAccessFile(target, "rw").use { it.setLength(size) }

        val done = AtomicLong(0)
        val lastReport = AtomicLong(0)
        val pool = Executors.newFixedThreadPool(SEGMENTS)
        try {
            val tasks = (0 until SEGMENTS).mapNotNull { index ->
                val start = index * chunk
                if (start >= size) return@mapNotNull null
                val end = minOf(start + chunk - 1, size - 1)
                pool.submit(Callable {
                    downloadSegment(url, target, start, end, done, size, lastReport, onProgress)
                })
            }
            var failure: Throwable? = null
            tasks.forEach { task ->
                try {
                    task.get()
                } catch (problem: Throwable) {
                    if (failure == null) failure = problem
                }
            }
            failure?.let { throw it }
        } finally {
            pool.shutdownNow()
        }
    }

    private fun downloadSegment(
        url: String,
        target: File,
        start: Long,
        end: Long,
        done: AtomicLong,
        total: Long,
        lastReport: AtomicLong,
        onProgress: (Long, Long) -> Unit
    ) {
        val request = Request.Builder()
            .url(url)
            .header("Range", "bytes=$start-$end")
            .header("Accept-Encoding", "identity")
            .build()
        client.newCall(request).execute().use { response ->
            check(response.code == 206) { "服务器不支持分段下载（HTTP ${response.code}）" }
            val body = response.body ?: error("下载响应为空")
            val expected = end - start + 1
            var written = 0L
            RandomAccessFile(target, "rw").use { file ->
                file.seek(start)
                body.byteStream().use { input ->
                    val buffer = ByteArray(READ_BUFFER)
                    while (true) {
                        val count = input.read(buffer)
                        if (count < 0) break
                        written += count
                        if (written > expected) error("分段响应超出范围")
                        file.write(buffer, 0, count)
                        report(done.addAndGet(count.toLong()), total, onProgress, lastReport)
                    }
                }
            }
            check(written == expected) { "分段下载不完整" }
        }
    }

    private fun downloadSingle(
        url: String,
        target: File,
        expectedSize: Long,
        onProgress: (Long, Long) -> Unit
    ) {
        var attempt = 0
        while (true) {
            attempt++
            var retryReason: String? = null
            var retryAfter: String? = null
            try {
                client.newCall(requestBuilder(url).build()).execute().use { response ->
                    if(isRetryable(response.code)) {
                        retryAfter = response.header("Retry-After")
                        retryReason = failureMessage(response.code, "下载 APK 失败")
                    } else {
                        check(response.isSuccessful) { failureMessage(response.code, "下载 APK 失败") }
                        val body = response.body ?: error("下载响应为空")
                        var copied = 0L
                        val lastReport = AtomicLong(0)
                        target.outputStream().use { output ->
                            body.byteStream().use { input ->
                                val buffer = ByteArray(READ_BUFFER)
                                while (true) {
                                    val count = input.read(buffer)
                                    if (count < 0) break
                                    output.write(buffer, 0, count)
                                    copied += count
                                    report(copied, expectedSize, onProgress, lastReport)
                                }
                            }
                        }
                        onProgress(copied, expectedSize)
                    }
                }
            } catch (problem: IOException) {
                retryReason = problem.message ?: "网络错误"
            }
            if (retryReason == null) return
            if (attempt >= MAX_ATTEMPTS) throw IllegalStateException(retryReason)
            Thread.sleep(retryDelayMs(attempt, retryAfter))
        }
    }

    private fun report(
        done: Long,
        total: Long,
        onProgress: (Long, Long) -> Unit,
        lastReport: AtomicLong
    ) {
        val now = System.nanoTime()
        val previous = lastReport.get()
        if (done >= total || now - previous >= REPORT_INTERVAL_NS) {
            if (lastReport.compareAndSet(previous, now)) onProgress(done, total)
        }
    }
}
