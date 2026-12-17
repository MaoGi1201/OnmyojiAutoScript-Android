package com.oas.android.ui

import android.Manifest
import android.app.Activity
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.widget.Toast
import androidx.compose.runtime.*
import com.oas.android.*
import com.oas.android.api.OasErrorLogMeta
import com.oas.android.api.OasIncomeDay
import com.oas.android.api.OasIncomeHistory
import com.oas.android.api.OasLogLine
import com.oas.android.api.OasStatsDay
import com.oas.android.api.OasStatsUpdate
import com.oas.android.api.OasTaskStats
import com.oas.android.engine.TaskDashboard
import com.oas.android.engine.getTaskSummary
import com.oas.android.engine.putTaskSummary
import com.oas.android.engine.removeTaskSummary
import org.json.JSONArray
import org.json.JSONObject
import rikka.shizuku.Shizuku
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter
import java.util.concurrent.Executors

internal fun OasController.connect() { session.connect(); sync() }
/** 单一入口：Shizuku 服务优先，内置 ADB 仅作回退。 */
internal fun OasController.connectAuto() { session.connectAuto(); sync() }
/** 显式选择内置 ADB 通道（需要无线调试或已信任的 5555 端口）。 */
/** 离线自连：只探测本机已钉死的端口，不弹向导、不依赖外部 Shizuku。 */
internal fun OasController.connectEmbeddedAuto() { session.connectEmbeddedAuto(); sync() }
/** 无线调试配对：启动搜索并下发通知栏输入入口，避免切走设置页导致配对弹窗关闭。 */
internal fun OasController.startPairing() { session.startPairingDiscovery(); sync() }
internal fun OasController.refreshShizuku(autoConnect: Boolean = true) {
    syncWithoutRefresh()
    Thread({
        val activated = session.embeddedAdbAvailable()
        if(activated != shizukuActivated) {
            shizukuActivated = activated
            ui { shizukuStage = detectShizukuStage() }
        }
    }, "oas-shizuku-probe").start()
    if(autoConnect && shizukuStage == ShizukuStage.READY && !shizukuBinding) connect()
}
internal fun OasController.onResume() {
    overlayGranted = com.oas.android.FloatingOverlayController.canDrawOverlays(activity)
    if (floatingBallEnabled && overlayGranted && !autoShownOverlayOnce && !com.oas.android.FloatingOverlayController.isShowing()) {
        autoShownOverlayOnce = true
        com.oas.android.FloatingOverlayController.show(activity)
    }
    floatingBallVisible = com.oas.android.FloatingOverlayController.isShowing()
    refreshShizuku(autoConnect = true)
    refresh()
}
internal fun OasController.requestOverlayPermission() {
    try {
        activity.startActivity(Intent(android.provider.Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
            Uri.fromParts("package", activity.packageName, null)))
    } catch (_: Throwable) {
        notify("请在系统设置中允许 OASA「显示在其他应用上层」权限")
    }
}
internal fun OasController.updateFloatingBallEnabled(enabled: Boolean) {
    floatingBallEnabled = enabled
    preferences.edit().putBoolean("floatingBallEnabled", enabled).apply()
    if (!enabled) {
        com.oas.android.FloatingOverlayController.hide()
        floatingBallVisible = false
        return
    }
    if (!com.oas.android.FloatingOverlayController.canDrawOverlays(activity)) {
        notify("请先开启「显示在其他应用上层」悬浮窗权限")
        requestOverlayPermission()
        return
    }
    autoShownOverlayOnce = true
    if (com.oas.android.FloatingOverlayController.show(activity)) {
        floatingBallVisible = true
    }
}
internal fun OasController.toggleFloatingBall() {
    if (com.oas.android.FloatingOverlayController.isShowing()) {
        com.oas.android.FloatingOverlayController.hide()
        floatingBallVisible = false
        return
    }
    updateFloatingBallEnabled(true)
}
internal fun OasController.openShizuku() {
    try {
        val intent = (activity.packageManager.getLaunchIntentForPackage(DeviceSession.SHIZUKU_PACKAGE)
            ?: Intent(Intent.ACTION_VIEW, Uri.parse("https://shizuku.rikka.app/download/")))
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        activity.startActivity(intent)
    } catch(problem: Throwable) {
        notify("无法打开 Shizuku：" + (problem.message ?: "请手动前往安装或启动"))
    }
}
/**
 * 状态围绕"本机 5555 是否已激活"判定，而不是"是否装了 Shizuku"。
 * 5555 活着时即使用户没装任何管理器，也能直接离线自连。
 */
internal fun OasController.detectShizukuStage(): ShizukuStage {
    if(session.bridge != null) return ShizukuStage.CONNECTED
    if(shizukuActivated) return ShizukuStage.ACTIVATED_OFFLINE
    return try {
        if(!Shizuku.pingBinder()) {
            if(session.isShizukuInstalled()) ShizukuStage.NOT_RUNNING else ShizukuStage.NOT_INSTALLED
        } else if(Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED) {
            ShizukuStage.READY
        } else ShizukuStage.NEED_AUTH
    } catch(_: Throwable) {
        if(session.isShizukuInstalled()) ShizukuStage.NOT_RUNNING else ShizukuStage.NOT_INSTALLED
    }
}
/** 通道对用户不可见：只反映"连上没连上"。 */
internal fun OasController.permissionText(): String = when {
    connected -> "已连接"
    shizukuBinding -> "连接中…"
    else -> "未连接"
}
internal fun OasController.saveDevice(packageName: String, primary: Boolean, density: Int): Boolean {
    if(!packageName.matches(Regex("[A-Za-z][A-Za-z0-9_]*(\\.[A-Za-z0-9_]+)+"))) { notify("应用包名格式不正确"); return false }
    gamePackage = packageName; mode = primary; dpi = density
    preferences.edit().putString("package", gamePackage).putBoolean("primaryMode", mode).putInt("dpi", dpi).apply()
    return true
}
internal fun OasController.prepare() = deviceOperation {
    val bridge = session.requireBridge()
    if(mode) bridge.usePrimaryDisplay() else bridge.createDisplay(dpi)
    session.primaryMode = mode
    // The preview owner token is a per-process System.nanoTime(); a previous
    // UI session can leave a stale owner in the bridge, which makes the new
    // preview show "taken by another window" forever. Reset it here.
    try { bridge.clearPreviewSurface(0L) } catch(_: Throwable) { }
    if(mode) "前台兼容环境已就绪" else "虚拟屏幕已创建"
}
internal fun OasController.release() = deviceOperation { try { session.restoreAudio() } finally { session.requireBridge().releaseDisplay() }; "运行屏幕已释放" }
internal fun OasController.deviceOperation(operation: () -> String) {
    if(busy || !session.taskActive.compareAndSet(false, true)) { notify("请先停止当前任务"); return }
    busy = true
    executor.submit {
        try { val result = operation(); session.update(result); ui { notify(result) } }
        catch(problem: Throwable) { ui { notify(problem.message ?: "设备操作失败") } }
        finally { session.taskActive.set(false); ui { busy = false; sync(); refreshDeviceStatus() } }
    }
}
internal fun OasController.refreshSystem() {
    if(refreshingSystem) return
    if(!connected) { systemInfo=JSONObject(); return }
    refreshingSystem=true
    executor.submit {
        try {
            val value=JSONObject(session.requireBridge().systemStatus())
            ui {
                systemInfo=value
                gameMuted=session.isGameMuted(gamePackage)
                foldRescueCounter(value.optInt("rescued", 0))
            }
        }
        catch(problem: Exception) { ui { systemInfo=JSONObject().put("powerError",problem.message ?: "设备状态读取失败") } }
        finally { ui { refreshingSystem=false } }
    }
}

/**
 * DeviceBridge counts rescues per process, so restarts would silently reset the number.
 * Whenever the live counter goes backwards the previous process's total is folded into a
 * persisted base, which keeps a multi-day observation intact across app restarts.
 */
internal fun OasController.foldRescueCounter(live: Int) {
    if(live < rescueSeen) {
        // In-process reset (bridge rebuilt while the app stayed alive): keep the old count.
        val base = preferences.getInt("rescueBase", 0) + rescueSeen
        preferences.edit().putInt("rescueBase", base).commit()
    }
    rescueSeen = live
    // Persist the live value on every read so a restart can fold it in next launch.
    preferences.edit().putInt("rescueLive", live).apply()
    rescueCount = preferences.getInt("rescueBase", 0) + live
}
internal fun OasController.systemOption(key: String,value: Boolean) {
    when(key) { "keepAwake" -> keepAwake=value; "autoPanelOff" -> autoPanelOff=value; "autoMute" -> autoMute=value; "fpsEnabled" -> fpsEnabled=value; else -> return }
    preferences.edit().putBoolean(key,value).apply()
    if(connected) systemOperation {
        session.requireBridge().configureRuntime(session.taskActive.get(),keepAwake,fpsEnabled)
    }
}
internal fun OasController.frameRate(capture: Int=captureFps,preview: Int=previewFps) {
    // Clamp on write too: a bad value here would be persisted and make every later
    // reconnect fail with "不支持的帧率" until the user re-paired.
    captureFps=DeviceSession.clampCaptureFps(capture);previewFps=DeviceSession.clampPreviewFps(preview)
    preferences.edit().putInt("captureFps",captureFps).putInt("previewFps",previewFps).apply()
    if(connected) systemOperation {session.requireBridge().configureFrameRates(captureFps,previewFps)}
}
internal fun OasController.panelPower(on: Boolean) = systemOperation {session.requireBridge().setDisplayPower(on)}
internal fun OasController.toggleGameAudio() = systemOperation {session.setGameMuted(gamePackage,!session.isGameMuted(gamePackage))}

/** 解包/热更都会换掉当前脚本包，设置页每次进来都重读一遍，别显示上一次的快照。 */
internal fun OasController.refreshLocalRuntime() {
    val value = RuntimeUpdater.localRuntimeInfo(activity).version
    if(value != localRuntimeVersion) localRuntimeVersion = value
}

internal fun OasController.systemOperation(operation: () -> Any) {
    if(systemBusy) return
    if(!connected) {notify("请先连接设备服务");return}
    systemBusy=true
    executor.submit {
        try {operation()}
        catch(problem: Exception) {ui {notify(problem.message ?: "系统操作失败")}}
        finally {ui {systemBusy=false;gameMuted=session.isGameMuted(gamePackage);refreshSystem()}}
    }
}
internal fun OasController.changeAppearance(value: String) { appearance = value; preferences.edit().putString("appearance", value).apply() }
internal fun OasController.updateSystemBars(dark: Boolean) {
    val insets = androidx.core.view.WindowCompat.getInsetsController(activity.window, activity.window.decorView)
    insets.isAppearanceLightStatusBars = !dark; insets.isAppearanceLightNavigationBars = !dark
}
internal fun OasController.openTools() { activity.startActivity(Intent(activity, ToolsActivity::class.java)) }
internal fun OasController.saveUpdateSource(manifestUrl: String, mirrorPrefix: String) {
    updateManifestUrl = manifestUrl.trim().ifBlank { RuntimeUpdater.DEFAULT_MANIFEST_URL }
    updateMirrorPrefix = mirrorPrefix.trim()
    preferences.edit()
        .putString("updateManifestUrl", updateManifestUrl)
        .putString("updateMirrorPrefix", updateMirrorPrefix)
        .apply()
    notify("更新源已保存")
}
internal fun OasController.checkUpdates() {
    if(updateBusy || apkInstalling) return
    updateBusy = true; updateProgress = 0f; updateStatus = "正在检查更新…"; apkStatus = ""
    val url = updateManifestUrl; val mirror = updateMirrorPrefix
    Thread({
        try {
            val info = RuntimeUpdater.checkUpdate(activity, url, mirror)
            val status = when {
                info.hasRuntimeUpdate && info.hasAppUpdate -> "发现新脚本 (${info.runtimeVersion}) 与新版 APK (${info.appVersion})"
                info.hasRuntimeUpdate -> "发现新脚本版本：${info.runtimeVersion}"
                info.hasAppUpdate -> if(info.canInstallApk) "发现新版 APK：${info.appVersion}"
                    else "发现新版 APK：${info.appVersion}（清单缺校验信息，请前往发布页）"
                else -> "当前脚本与客户端均为最新版本"
            }
            ui { remoteUpdate = info; updateStatus = status; updateBusy = false }
        } catch(problem: Throwable) {
            ui { updateStatus = problem.message ?: "检查更新失败"; updateBusy = false }
        }
    }, "oas-update-check").start()
}
internal fun OasController.applyRuntimeUpdate() {
    val info = remoteUpdate ?: return
    if(updateBusy || apkInstalling) return
    if(active) { notify("请先停止正在运行的脚本再更新"); return }
    updateBusy = true; updateProgress = 0f; updateStatus = "准备下载…"
    val mirror = updateMirrorPrefix
    Thread({
        try {
            RuntimeUpdater.applyRuntimeUpdate(activity, info, mirror) { pct, text ->
                ui { updateProgress = pct; updateStatus = text }
            }
            val refreshed = RuntimeUpdater.localRuntimeInfo(activity).version
            ui {
                localRuntimeVersion = refreshed
                remoteUpdate = info.copy(hasRuntimeUpdate = false)
                updateNeedsRestart = true
                updateBusy = false
            }
        } catch(problem: Throwable) {
            ui { updateStatus = problem.message ?: "更新失败"; updateBusy = false }
        }
    }, "oas-update-apply").start()
}
/**
 * 下载新版 APK 并交给系统安装器。
 *
 * 覆盖安装会杀掉当前进程，所以必须先停任务；安装成功后旧的热更包会因
 * baseApkVersionCode 不再匹配而自动失效，重启后应重新检查脚本热更。
 */
internal fun OasController.downloadAndInstallApk() {
    val info = remoteUpdate ?: return
    if(updateBusy || apkInstalling) return
    if(active) { notify("请先停止正在运行的脚本再更新"); return }
    if(!info.canInstallApk) {
        notify("更新清单缺少 APK 校验信息，请前往发布页下载")
        openExternalUrl(info.appDownloadUrl)
        return
    }
    apkInstalling = true; apkProgress = 0f; apkStatus = "准备下载 APK…"
    val mirror = updateMirrorPrefix
    Thread({
        try {
            val apk = ApkUpdateManager.download(
                activity,
                info,
                mirror
            ) { done, total ->
                val pct = if(total > 0) (done.toFloat() / total).coerceIn(0f, 1f) else 0f
                ui { apkProgress = pct; apkStatus = "正在下载 APK ${(pct * 100).toInt()}%" }
            }
            ui { apkStatus = "正在拉起系统安装器…" }
            val launched = ApkUpdateManager.launchInstaller(activity, apk)
            ui {
                apkInstalling = false
                apkStatus = if(launched) "已交给系统安装器，请按提示完成覆盖安装"
                    else "未找到系统安装器，请前往发布页手动下载"
                if(!launched) openExternalUrl(info.appDownloadUrl)
            }
        } catch(problem: Throwable) {
            ui { apkInstalling = false; apkStatus = problem.message ?: "下载 APK 失败" }
        }
    }, "oas-apk-update").start()
}
internal fun OasController.restartApp() {
    val launch = activity.packageManager.getLaunchIntentForPackage(activity.packageName) ?: return
    launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)
    activity.startActivity(launch)
    activity.finishAffinity()
    Runtime.getRuntime().exit(0)
}
internal fun OasController.openExternalUrl(url: String) {
    try {
        activity.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    } catch(problem: Throwable) {
        notify(problem.message ?: "无法打开链接")
    }
}
internal fun OasController.captureVirtualScreen() {
    if(capturingScreenshot) return
    if(mode) {
        notify("前台兼容模式不支持在画面页截取虚拟屏")
        return
    }
    if(!connected || !environmentReady) {
        notify("请先连接 Shizuku 并准备后台虚拟屏")
        return
    }
    capturingScreenshot = true
    val preset = activePreset
    Thread({
        var bitmap: android.graphics.Bitmap? = null
        try {
            bitmap = session.captureDisplay()
            val timestamp = java.text.SimpleDateFormat("yyyyMMdd_HHmmss", java.util.Locale.US).format(java.util.Date())
            val fileName = ErrorLogMarkdownExporter.buildScreenshotFileName(preset, timestamp)
            val savedLocation = saveScreenshotBitmap(bitmap, fileName)
            ui {
                capturingScreenshot = false
                notify("虚拟屏截图已保存：$savedLocation")
            }
        } catch(problem: Throwable) {
            ui {
                capturingScreenshot = false
                notify("截图失败：${problem.message ?: "未知错误"}")
            }
        } finally {
            bitmap?.recycle()
        }
    }, "oas-capture-screen").start()
}
internal fun OasController.saveScreenshotBitmap(bitmap: android.graphics.Bitmap, fileName: String): String {
    if(Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
        val resolver = activity.contentResolver
        val values = android.content.ContentValues().apply {
            put(android.provider.MediaStore.Images.Media.DISPLAY_NAME, fileName)
            put(android.provider.MediaStore.Images.Media.MIME_TYPE, "image/png")
            put(android.provider.MediaStore.Images.Media.RELATIVE_PATH, "${android.os.Environment.DIRECTORY_PICTURES}/OASA")
            put(android.provider.MediaStore.Images.Media.IS_PENDING, 1)
        }
        val uri = resolver.insert(android.provider.MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values)
            ?: throw IllegalStateException("无法创建相册图片条目")
        try {
            resolver.openOutputStream(uri)?.use { out ->
                if(!bitmap.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, out)) {
                    throw IllegalStateException("PNG 编码失败")
                }
            } ?: throw IllegalStateException("无法写入相册文件")
            val publish = android.content.ContentValues().apply {
                put(android.provider.MediaStore.Images.Media.IS_PENDING, 0)
            }
            resolver.update(uri, publish, null, null)
            return "Pictures/OASA/$fileName"
        } catch(problem: Throwable) {
            try { resolver.delete(uri, null, null) } catch(_: Throwable) { }
            throw problem
        }
    }
    val baseDir = activity.getExternalFilesDir(android.os.Environment.DIRECTORY_PICTURES) ?: activity.filesDir
    val dir = java.io.File(baseDir, "OASA").apply { mkdirs() }
    val target = java.io.File(dir, fileName)
    java.io.FileOutputStream(target).use { out ->
        if(!bitmap.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, out)) {
            throw IllegalStateException("PNG 编码失败")
        }
    }
    return target.absolutePath
}
internal fun OasController.exportErrorLogMarkdown(detail: ErrorLogDetail) {
    if(exportingErrorMarkdown) return
    val saver = onSaveMarkdownFile
    if(saver == null) {
        notify("当前页面不支持导出文件")
        return
    }
    exportingErrorMarkdown = true
    Thread({
        try {
            val encodedImages = mutableListOf<EmbeddedErrorImage>()
            val missing = mutableListOf<String>()
            for(path in detail.imagePaths) {
                val encoded = ErrorLogMarkdownExporter.encodeImageFile(path)
                if(encoded != null) encodedImages.add(encoded)
                else missing.add(java.io.File(path).name.ifBlank { path })
            }
            val exportedAt = java.text.SimpleDateFormat("yyyy-MM-dd HH:mm:ss", java.util.Locale.US).format(java.util.Date())
            val markdown = ErrorLogMarkdownExporter.buildMarkdown(
                detail = detail,
                images = encodedImages,
                appVersion = BuildConfig.VERSION_NAME,
                exportedAt = exportedAt,
                missingImageNames = missing
            )
            val fileName = ErrorLogMarkdownExporter.buildErrorLogFileName(detail.item)
            val bytes = markdown.toByteArray(Charsets.UTF_8)
            ui {
                exportingErrorMarkdown = false
                saver(fileName, bytes)
            }
        } catch(problem: Throwable) {
            ui {
                exportingErrorMarkdown = false
                notify("生成报错 MD 失败：${problem.message ?: "未知错误"}")
            }
        }
    }, "oas-export-error-md").start()
}
