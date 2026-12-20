// MAA-style script hot-updater & release checker for OASA.
package com.oas.android

import android.content.Context
import org.json.JSONObject
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest
import java.util.Locale
import java.util.zip.ZipInputStream

data class LocalRuntimeInfo(val version: String, val sha256: String)

data class RemoteUpdateInfo(
    val runtimeVersion: String,
    val runtimeArchiveUrl: String,
    val runtimeSha256: String,
    val runtimeManifestUrl: String,
    val runtimeNotes: String,
    val appVersion: String,
    val appVersionCode: Int,
    val appDownloadUrl: String,
    val appNotes: String,
    val hasRuntimeUpdate: Boolean,
    val hasAppUpdate: Boolean,
    val apkUrl: String = "",
    val apkSha256: String = "",
    val apkSize: Long = 0L,
    /** Gitee 100MB 限制下的 APK 分片；为空表示走单个 apkUrl。 */
    val apkParts: List<ApkPart> = emptyList(),
    /** 清单带齐可下载的 APK（单文件或分片）与校验信息时才能应用内安装。 */
    val canInstallApk: Boolean = false,
    /** 主源（GitHub）资产不可达时使用的备源（Gitee）地址。 */
    val fallbackRuntimeArchiveUrl: String = "",
    val fallbackRuntimeManifestUrl: String = "",
    val fallbackApkUrl: String = "",
    val fallbackApkParts: List<ApkPart> = emptyList()
)

object RuntimeUpdater {
    /**
     * 发布仓库与站点：构建期由 `-PreleaseRepo` / `-PreleaseHost`（或 OASA_RELEASE_REPO /
     * OASA_RELEASE_HOST）注入。双通道：GitHub 为主，Gitee 为备。
     */
    val RELEASE_REPO: String = BuildConfig.RELEASE_REPO
    val RELEASE_HOST: String = BuildConfig.RELEASE_HOST
    val FALLBACK_REPO: String = BuildConfig.FALLBACK_REPO
    val FALLBACK_HOST: String = BuildConfig.FALLBACK_HOST

    private fun hostNameOf(host: String): String =
        if(host.equals("gitee", true)) "gitee.com" else "github.com"

    private fun releaseBaseOf(host: String, repo: String): String =
        "https://${hostNameOf(host)}/$repo"

    private val releaseBase: String
        get() = releaseBaseOf(RELEASE_HOST, RELEASE_REPO)
    val DEFAULT_MANIFEST_URL: String
        get() = "$releaseBase/releases/latest/download/update.json"
    /** 备源（Gitee）清单地址；未配置备源仓库时为空。 */
    private val FALLBACK_MANIFEST_URL: String
        get() = if(FALLBACK_REPO.isBlank()) "" else
            "${releaseBaseOf(FALLBACK_HOST, FALLBACK_REPO)}/releases/latest/download/update.json"

    /** 1.0.18 及以前内置的默认更新源；升级后自动迁到新主源，避免旧配置把用户钉死在 Gitee。 */
    private const val LEGACY_MANIFEST_URL =
        "https://gitee.com/onikiri/OnmyojiAutoScript-Android/releases/latest/download/update.json"

    fun normalizeManifestUrl(url: String): String {
        val trimmed = url.trim()
        if(trimmed.isEmpty() || trimmed == LEGACY_MANIFEST_URL) return DEFAULT_MANIFEST_URL
        return trimmed
    }

    // update.json 缺 appDownloadUrl 时的兜底。Gitee 的 /releases/latest 会 302 到
    // 「最新 tag 的源码归档」而不是 release 页面，所以统一用 /releases 列表页。
    private val DEFAULT_RELEASE_PAGE: String
        get() = "$releaseBase/releases"

    /**
     * 引擎快照对应的 OAS 提交（导出时写的 runtime-source.json）。
     * 内置快照读 assets 里那份，解包/热更过的读运行目录那份——否则用户无从判断「是不是最新」。
     */
    private fun snapshotSource(context: Context): String {
        fun from(text: String): String {
            val source = try { JSONObject(text).optJSONObject("source") } catch(_: Exception) { null } ?: return ""
            val commit = source.optString("sourceCommit", "").trim()
            if(commit.isEmpty()) return ""
            val branch = source.optString("branch", "").trim().ifBlank { "?" }
            val date = source.optString("committedAt", "").trim()
            val dirty = if(source.optBoolean("dirty", false)) " · 含未提交改动" else ""
            return " · $branch@$commit" + (if(date.isEmpty()) "" else " · $date") + dirty
        }
        val extracted = File(context.filesDir, "oas-engine/runtime-source.json")
        if(extracted.isFile) {
            try { return from(extracted.readText(Charsets.UTF_8)) } catch(_: Exception) { }
        }
        return try {
            context.assets.open("runtime/source.json").use { from(it.readBytes().decodeToString()) }
        } catch(_: Exception) { "" }
    }

    fun localRuntimeInfo(context: Context): LocalRuntimeInfo {
        val root = File(context.filesDir, "oas-engine")
        val source = snapshotSource(context)
        val hot = File(root, ".hot-update.json")
        if(hot.isFile) {
            try {
                val obj = JSONObject(hot.readText(Charsets.UTF_8))
                val sha = obj.optString("archiveSha256", "").trim()
                val ver = obj.optString("runtimeVersion", "").trim()
                if(sha.isNotEmpty()) return LocalRuntimeInfo((ver.ifBlank { "已热更" }) + " · " + sha.take(8) + source, sha)
            } catch(_: Exception) { }
        }
        val marker = File(root, ".source-sha256")
        val sha = if(marker.isFile) try { marker.readText(Charsets.UTF_8).trim() } catch(_: Exception) { "" } else ""
        val fallbackSha = if(sha.isNotEmpty()) sha else try {
            context.assets.open("runtime/manifest.json").use { JSONObject(it.readBytes().decodeToString()).optString("archiveSha256", "") }
        } catch(_: Exception) { "" }
        return LocalRuntimeInfo("内置 (${BuildConfig.VERSION_NAME})" + (if(fallbackSha.length >= 8) " · ${fallbackSha.take(8)}" else "") + source, fallbackSha)
    }

    private fun applyMirror(rawUrl: String, mirrorPrefix: String): String {
        val url = rawUrl.trim()
        val prefix = mirrorPrefix.trim()
        if(prefix.isEmpty() || !url.startsWith("https://github.com/")) return url
        return if(prefix.endsWith("/")) "$prefix$url" else "$prefix/$url"
    }

    private fun openConnection(url: String): HttpURLConnection {
        val conn = URL(url).openConnection() as HttpURLConnection
        conn.connectTimeout = 15_000
        conn.readTimeout = 30_000
        conn.instanceFollowRedirects = true
        conn.setRequestProperty("User-Agent", "OASA/${BuildConfig.VERSION_NAME}")
        return conn
    }

    private const val MAX_ATTEMPTS = 4

    /** Gitee 对匿名下载大附件有频率限制，429/5xx 属于可重试的临时失败。 */
    private fun isRetryable(code: Int): Boolean = code == 429 || code in 500..599

    private fun retryDelayMs(attempt: Int, retryAfter: String?): Long {
        val header = retryAfter?.trim()?.toLongOrNull()
        if(header != null && header in 1..30) return header * 1000
        return 1000L shl (attempt - 1).coerceAtMost(4)
    }

    private fun failureText(code: Int, label: String): String =
        if(code == 429) "$label（HTTP 429）：下载被限流，请稍后重试" else "$label（HTTP $code）"

    private fun fetchText(url: String, timeoutMs: Int = 20_000): String {
        var attempt = 0
        while (true) {
            attempt++
            val conn = openConnection(url)
            conn.connectTimeout = timeoutMs
            conn.readTimeout = timeoutMs
            try {
                val code = conn.responseCode
                if(code in 200..299) return conn.inputStream.use { it.readBytes().decodeToString() }
                if(isRetryable(code) && attempt < MAX_ATTEMPTS) {
                    val wait = retryDelayMs(attempt, conn.getHeaderField("Retry-After"))
                    conn.disconnect()
                    Thread.sleep(wait)
                    continue
                }
                throw IllegalStateException(failureText(code, "请求失败"))
            } catch (problem: java.io.IOException) {
                if(attempt >= MAX_ATTEMPTS) throw problem
                Thread.sleep(retryDelayMs(attempt, null))
            } finally {
                conn.disconnect()
            }
        }
    }

    /**
     * Gitee 没有 GitHub 的 `releases/latest/download/<file>` 别名（该路径只会 302 到登录页），
     * 所以先问 API 要最新 tag，再拼出 `releases/download/<tag>/update.json`。
     * 非 Gitee 地址原样返回。
     */
    private fun resolveGiteeManifest(manifestUrl: String): String {
        val uri = try { java.net.URI(manifestUrl) } catch(_: Exception) { return manifestUrl }
        if(uri.host?.lowercase() != "gitee.com") return manifestUrl
        val segments = uri.path.orEmpty().trim('/').split('/')
        if(segments.size < 2) return manifestUrl
        val repo = segments[0] + "/" + segments[1]
        val body = try {
            fetchText("https://gitee.com/api/v5/repos/$repo/releases/latest")
        } catch(problem: Throwable) {
            throw IllegalStateException("Gitee 上还没有 Release（$repo），先发布一次热更新/正式版：${problem.message}")
        }
        val tag = try { JSONObject(body).optString("tag_name", "").trim() } catch(_: Exception) { "" }
        if(tag.isEmpty()) throw IllegalStateException("Gitee 上还没有 Release（$repo），先发布一次热更新/正式版")
        return "https://gitee.com/$repo/releases/download/$tag/update.json"
    }

    fun checkUpdate(context: Context, manifestUrl: String, mirrorPrefix: String): RemoteUpdateInfo {
        val raw = normalizeManifestUrl(manifestUrl)
        // 双通道：默认主源（GitHub）失败时回退到备源（Gitee）；用户自定义了别的地址则只用自定义地址。
        val candidates = mutableListOf(raw)
        if(raw == DEFAULT_MANIFEST_URL && FALLBACK_MANIFEST_URL.isNotBlank() &&
            FALLBACK_MANIFEST_URL != raw
        ) {
            candidates += FALLBACK_MANIFEST_URL
        }
        var lastError: Throwable? = null
        for(candidate in candidates) {
            try {
                return fetchUpdateInfo(context, candidate, mirrorPrefix)
            } catch(problem: Throwable) {
                lastError = problem
            }
        }
        throw lastError ?: IllegalStateException("获取更新信息失败")
    }

    private fun fetchUpdateInfo(context: Context, manifestUrl: String, mirrorPrefix: String): RemoteUpdateInfo {
        val resolved = if(manifestUrl.contains("gitee.com")) resolveGiteeManifest(manifestUrl) else manifestUrl
        val target = applyMirror(resolved, mirrorPrefix)
        var attempt = 0
        var body = ""
        while (true) {
            attempt++
            val conn = openConnection(target)
            try {
                val code = conn.responseCode
                if(code == 404) throw IllegalStateException("发布仓库还没有 Release（$RELEASE_REPO），先跑一次发布")
                if(code in 200..299) {
                    body = conn.inputStream.use { it.readBytes().decodeToString() }
                    break
                }
                if(isRetryable(code) && attempt < MAX_ATTEMPTS) {
                    val wait = retryDelayMs(attempt, conn.getHeaderField("Retry-After"))
                    conn.disconnect()
                    Thread.sleep(wait)
                    continue
                }
                throw IllegalStateException(failureText(code, "获取更新信息失败"))
            } catch (problem: java.io.IOException) {
                if(attempt >= MAX_ATTEMPTS) throw problem
                Thread.sleep(retryDelayMs(attempt, null))
            } finally {
                conn.disconnect()
            }
        }
        return parseUpdateInfo(context, body)
    }

    private fun parseUpdateInfo(context: Context, body: String): RemoteUpdateInfo {
        val json = JSONObject(body)
        val local = localRuntimeInfo(context)
        val rtVer = json.optString("runtimeVersion", "").trim()
        val rtUrl = json.optString("runtimeArchiveUrl", "").trim()
        val rtSha = json.optString("runtimeSha256", "").trim().lowercase(Locale.ROOT)
        val rtManifestUrl = json.optString("runtimeManifestUrl", "").trim()
        val rtNotes = json.optString("runtimeNotes", "").trim()
        val appVer = json.optString("appVersion", "").trim()
        val appCode = json.optInt("appVersionCode", 0)
        val appUrl = json.optString("appDownloadUrl", DEFAULT_RELEASE_PAGE).trim()
        val appNotes = json.optString("appNotes", "").trim()
        val apkUrl = json.optString("apkUrl", "").trim().ifBlank {
            // 兼容旧清单：只有 appDownloadUrl 直链且确实是 APK 时才尝试使用。
            appUrl.takeIf { it.endsWith(".apk", ignoreCase = true) } ?: ""
        }
        val apkSha = json.optString("apkSha256", "").trim().lowercase(Locale.ROOT)
        val apkSize = json.optLong("apkSize", 0L)
        val parts = json.optJSONArray("apkParts")?.let { array ->
            (0 until array.length()).mapNotNull { index ->
                val item = array.optJSONObject(index) ?: return@mapNotNull null
                val url = item.optString("url", "").trim()
                val size = item.optLong("size", 0L)
                val hash = item.optString("sha256", "").trim().lowercase(Locale.ROOT)
                if(url.isNotEmpty() && size > 0 && hash.matches(Regex("[0-9a-f]{64}"))) {
                    ApkPart(url, size, hash)
                } else null
            }
        } ?: emptyList()
        val fallbackRtUrl = json.optString("fallbackRuntimeArchiveUrl", "").trim()
            .takeIf { it.isNotEmpty() && ApkUpdateManager.isAllowedReleaseUrl(it) } ?: ""
        val fallbackRtManifestUrl = json.optString("fallbackRuntimeManifestUrl", "").trim()
            .takeIf { it.isNotEmpty() && ApkUpdateManager.isAllowedReleaseUrl(it) } ?: ""
        val fallbackApkUrlRaw = json.optString("fallbackApkUrl", "").trim()
        val fallbackParts = json.optJSONArray("fallbackApkParts")?.let { array ->
            (0 until array.length()).mapNotNull { index ->
                val item = array.optJSONObject(index) ?: return@mapNotNull null
                val url = item.optString("url", "").trim()
                val size = item.optLong("size", 0L)
                val hash = item.optString("sha256", "").trim().lowercase(Locale.ROOT)
                if(url.isNotEmpty() && size > 0 && hash.matches(Regex("[0-9a-f]{64}"))) {
                    ApkPart(url, size, hash)
                } else null
            }
        } ?: emptyList()
        val singleValid = apkUrl.isNotEmpty() &&
            ApkUpdateManager.isAllowedReleaseUrl(apkUrl)
        val partsValid = parts.isNotEmpty() &&
            parts.sumOf { it.size } == apkSize &&
            parts.all { ApkUpdateManager.isAllowedReleaseUrl(it.url) }
        val fallbackSingleValid = fallbackApkUrlRaw.isNotEmpty() &&
            ApkUpdateManager.isAllowedReleaseUrl(fallbackApkUrlRaw)
        val fallbackPartsValid = fallbackParts.isNotEmpty() &&
            fallbackParts.sumOf { it.size } == apkSize &&
            fallbackParts.all { ApkUpdateManager.isAllowedReleaseUrl(it.url) }
        val canInstall = apkSize > 0 && apkSha.matches(Regex("[0-9a-f]{64}")) &&
            (singleValid || partsValid || fallbackSingleValid || fallbackPartsValid)
        val hasRt = rtUrl.isNotEmpty() && rtSha.length == 64 && !rtSha.equals(local.sha256, ignoreCase = true)
        val hasApp = appCode > BuildConfig.VERSION_CODE
        return RemoteUpdateInfo(
            rtVer, rtUrl, rtSha, rtManifestUrl, rtNotes, appVer, appCode,
            appUrl, appNotes, hasRt, hasApp,
            apkUrl = apkUrl, apkSha256 = apkSha, apkSize = apkSize,
            apkParts = parts, canInstallApk = canInstall,
            fallbackRuntimeArchiveUrl = fallbackRtUrl,
            fallbackRuntimeManifestUrl = fallbackRtManifestUrl,
            fallbackApkUrl = if(fallbackSingleValid) fallbackApkUrlRaw else "",
            fallbackApkParts = if(fallbackPartsValid) fallbackParts else emptyList(),
        )
    }

    /** 下载脚本包并校验 SHA-256；429/5xx/网络错误按退避重试。 */
    private fun downloadRuntimeArchive(
        url: String,
        mirrorPrefix: String,
        expectedSha256: String,
        tempZip: File,
        onProgress: (Float, String) -> Unit
    ) {
        var attempt = 0
        while (true) {
            attempt++
            val conn = openConnection(applyMirror(url, mirrorPrefix))
            try {
                val code = conn.responseCode
                if(code in 200..299) {
                    val total = conn.contentLengthLong
                    val digest = MessageDigest.getInstance("SHA-256")
                    conn.inputStream.use { input ->
                        FileOutputStream(tempZip).use { output ->
                            val buf = ByteArray(16384)
                            var copied = 0L
                            while(true) {
                                val n = input.read(buf)
                                if(n < 0) break
                                output.write(buf, 0, n)
                                digest.update(buf, 0, n)
                                copied += n
                                if(total > 0) {
                                    val pct = (copied.toFloat() / total.toFloat()).coerceIn(0f, 1f)
                                    onProgress(pct * 0.8f, "正在下载 ${(pct * 100).toInt()}%")
                                }
                            }
                        }
                    }
                    val actualSha = digest.digest().joinToString("") { "%02x".format(Locale.ROOT, it.toInt() and 0xff) }
                    if(!actualSha.equals(expectedSha256, ignoreCase = true)) {
                        throw SecurityException("脚本包 SHA-256 校验失败，已取消更新")
                    }
                    return
                }
                if(isRetryable(code) && attempt < MAX_ATTEMPTS) {
                    val wait = retryDelayMs(attempt, conn.getHeaderField("Retry-After"))
                    conn.disconnect()
                    Thread.sleep(wait)
                    continue
                }
                throw IllegalStateException(failureText(code, "下载脚本包失败"))
            } catch (problem: java.io.IOException) {
                if(attempt >= MAX_ATTEMPTS) throw problem
                Thread.sleep(retryDelayMs(attempt, null))
            } finally {
                conn.disconnect()
            }
        }
    }

    fun applyRuntimeUpdate(
        context: Context,
        info: RemoteUpdateInfo,
        mirrorPrefix: String,
        onProgress: (Float, String) -> Unit
    ) {
        if(info.runtimeArchiveUrl.isBlank() || info.runtimeSha256.length != 64) {
            throw IllegalArgumentException("更新清单缺少有效的脚本包地址或 SHA-256")
        }
        val tempZip = File(context.cacheDir, "oas-runtime-update.zip")
        val root = File(context.filesDir, "oas-engine")
        try {
            onProgress(0f, "正在下载脚本更新包…")
            // 双通道：主源（GitHub）失败后自动改走清单里的备源（Gitee）。
            val sources = listOf(info.runtimeArchiveUrl, info.fallbackRuntimeArchiveUrl)
                .filter { it.isNotBlank() }.distinct()
            var lastError: Throwable? = null
            for((index, source) in sources.withIndex()) {
                try {
                    downloadRuntimeArchive(source, mirrorPrefix, info.runtimeSha256, tempZip, onProgress)
                    lastError = null
                    break
                } catch(problem: Throwable) {
                    lastError = problem
                    if(index + 1 < sources.size) onProgress(0f, "主源下载失败，尝试备用源…")
                }
            }
            lastError?.let { throw it }

            // Optional remote manifest.json (contains updated task list if upstream added tasks)
            val remoteManifest = listOf(info.runtimeManifestUrl, info.fallbackRuntimeManifestUrl)
                .filter { it.isNotBlank() }.distinct()
                .firstNotNullOfOrNull { url ->
                    try {
                        val mConn = openConnection(applyMirror(url, mirrorPrefix))
                        try {
                            if(mConn.responseCode in 200..299) mConn.inputStream.use { it.readBytes().decodeToString() } else null
                        } finally { mConn.disconnect() }
                    } catch(_: Exception) { null }
                }

            onProgress(0.85f, "正在校验并应用脚本文件…")
            root.mkdirs()
            val prefix = root.canonicalPath + File.separator
            ZipInputStream(FileInputStream(tempZip)).use { zip ->
                var entry = zip.nextEntry
                while(entry != null) {
                    val name = entry.name
                    if(!name.startsWith("config/") && !name.startsWith("log/")) {
                        val target = File(root, name)
                        if(!target.canonicalPath.startsWith(prefix)) throw SecurityException("压缩包路径越界：$name")
                        if(entry.isDirectory) {
                            target.mkdirs()
                        } else {
                            target.parentFile?.mkdirs()
                            FileOutputStream(target).use { out ->
                                val buf = ByteArray(16384)
                                while(true) {
                                    val n = zip.read(buf)
                                    if(n < 0) break
                                    out.write(buf, 0, n)
                                }
                            }
                        }
                    }
                    entry = zip.nextEntry
                }
            }
            if(!remoteManifest.isNullOrBlank()) {
                File(root, "runtime-manifest.json").writeText(remoteManifest, Charsets.UTF_8)
            }
            File(root, ".source-sha256").writeText(info.runtimeSha256, Charsets.US_ASCII)
            val baseAssetSha = try {
                context.assets.open("runtime/manifest.json").use {
                    JSONObject(it.readBytes().decodeToString()).optString("archiveSha256", "")
                }
            } catch(_: Exception) { "" }
            val hotMeta = JSONObject()
                .put("runtimeVersion", info.runtimeVersion.ifBlank { info.runtimeSha256.take(8) })
                .put("archiveSha256", info.runtimeSha256)
                .put("baseApkVersionCode", BuildConfig.VERSION_CODE)
                .put("baseAssetSha256", baseAssetSha)
            File(root, ".hot-update.json").writeText(hotMeta.toString(2), Charsets.UTF_8)
            onProgress(1f, "脚本已更新到 ${info.runtimeVersion.ifBlank { info.runtimeSha256.take(8) }}，重启应用后生效")
        } finally {
            if(tempZip.exists()) tempZip.delete()
        }
    }
}
