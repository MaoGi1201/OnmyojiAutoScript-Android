package com.oas.android

import android.app.NotificationManager
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.provider.OpenableColumns
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.mutableStateOf
import com.oas.android.ui.OasAppScreen
import com.oas.android.ui.OasController
import com.oas.android.ui.onResume
import java.io.InputStream
import java.nio.charset.StandardCharsets

class MainActivity : ComponentActivity() {
    private lateinit var controller: OasController
    private var pendingImport: ((String, String) -> Unit)? = null
    private var pendingExport: ByteArray? = null
    private var pendingMarkdownExport: ByteArray? = null
    /** Shown when notifications are off: pairing relies on the notification shade to enter a code. */
    private val notifyPrompt = mutableStateOf(false)

    private val openJsonLauncher = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        val callback = pendingImport
        pendingImport = null
        if(uri != null && callback != null) {
            try {
                val text = contentResolver.openInputStream(uri)?.use { it.readBytes().toString(StandardCharsets.UTF_8) }
                    ?: error("无法读取所选文件")
                callback(displayNameOf(uri), text)
            } catch(problem: Throwable) {
                controller.notify("读取 JSON 失败：" + (problem.message ?: "未知错误"))
            }
        }
    }

    private val saveJsonLauncher = registerForActivityResult(ActivityResultContracts.CreateDocument("application/json")) { uri ->
        val payload = pendingExport
        pendingExport = null
        if(uri != null && payload != null) {
            try {
                contentResolver.openOutputStream(uri)?.use { it.write(payload) } ?: error("无法写入目标文件")
                controller.notify("配置已导出")
            } catch(problem: Throwable) {
                controller.notify("导出失败：" + (problem.message ?: "未知错误"))
            }
        }
    }

    private val saveMarkdownLauncher = registerForActivityResult(ActivityResultContracts.CreateDocument("text/markdown")) { uri ->
        val payload = pendingMarkdownExport
        pendingMarkdownExport = null
        if(uri != null && payload != null) {
            try {
                contentResolver.openOutputStream(uri)?.use { it.write(payload) } ?: error("无法写入目标文件")
                controller.notify("报错日志 MD 已导出")
            } catch(problem: Throwable) {
                controller.notify("导出 MD 失败：" + (problem.message ?: "未知错误"))
            }
        }
    }

    private fun displayNameOf(uri: Uri): String {
        contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { cursor ->
            if(cursor.moveToFirst()) return cursor.getString(0) ?: "config.json"
        }
        return uri.lastPathSegment ?: "config.json"
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if(BuildConfig.DEBUG) when(intent.getStringExtra("uiTestOrientation")) {
            "portrait" -> requestedOrientation = android.content.pm.ActivityInfo.SCREEN_ORIENTATION_PORTRAIT
            "landscape" -> requestedOrientation = android.content.pm.ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE
        }
        enableEdgeToEdge()
        controller = OasController(this).apply {
            onPickJsonFile = { callback ->
                pendingImport = callback
                openJsonLauncher.launch(arrayOf("application/json", "text/plain", "*/*"))
            }
            onSaveJsonFile = { fileName, bytes ->
                pendingExport = bytes
                saveJsonLauncher.launch(fileName)
            }
            onSaveMarkdownFile = { fileName, bytes ->
                pendingMarkdownExport = bytes
                saveMarkdownLauncher.launch(fileName)
            }
        }
        notifyPrompt.value = !notificationsEnabled()
        setContent {
            OasAppScreen(controller)
            if(notifyPrompt.value) {
                AlertDialog(
                    onDismissRequest = { notifyPrompt.value = false },
                    title = { Text("开启通知权限") },
                    text = {
                        Text(
                            "OASA 需要通知权限：配对时要在通知栏输入 6 位配对码，" +
                                "后台服务也依赖通知保持运行。\n\n请到通知设置中打开「允许通知」。"
                        )
                    },
                    confirmButton = {
                        TextButton(onClick = {
                            notifyPrompt.value = false
                            runCatching {
                                startActivity(
                                    Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS)
                                        .putExtra(Settings.EXTRA_APP_PACKAGE, packageName)
                                )
                            }
                        }) { Text("去开启") }
                    },
                    dismissButton = {
                        TextButton(onClick = { notifyPrompt.value = false }) { Text("稍后") }
                    }
                )
            }
        }
    }

    private fun notificationsEnabled(): Boolean =
        getSystemService(NotificationManager::class.java)?.areNotificationsEnabled() ?: true

    override fun onResume() {
        super.onResume()
        FloatingOverlayController.collapse()
        if(::controller.isInitialized) controller.onResume()
        // Coming back from system settings: drop the prompt as soon as notifications are on.
        if(notificationsEnabled()) notifyPrompt.value = false
    }
    override fun onDestroy() {
        if (!isChangingConfigurations) FloatingOverlayController.hide()
        if(::controller.isInitialized) controller.dispose()
        super.onDestroy()
    }
    companion object { @JvmStatic fun readText(input: InputStream): String = ToolsActivity.readText(input) }
}
