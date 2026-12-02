// OASX settings_view.dart, setting_card.dart & setting_item.dart adapted for native Android.
package com.oas.android.ui

import android.content.Intent
import android.os.Build
import android.provider.Settings
import androidx.compose.foundation.clickable
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import com.oas.android.BuildConfig

@Composable
fun SettingsScreen(controller: OasController, onDevice: () -> Unit, onEdit: (String) -> Unit, onInfo: (String, String) -> Unit) {
    var showUpdateDialog by remember { mutableStateOf(false) }
    LazyColumn(
        Modifier.fillMaxSize(),
        contentPadding = PaddingValues(12.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        item {
            OasSettingCard("设备与环境") {
                SettingItemRow(
                    title = "设备与游戏",
                    subtitle = if(controller.mode) "前台兼容模式" else "后台虚拟屏模式",
                    trailing = {
                        Text(
                            controller.permissionText(),
                            style = MaterialTheme.typography.labelMedium,
                            color = if(controller.connected) OasDesignTokens.StatusColors.RunningAccent else OasDesignTokens.StatusColors.AbnormalAccent
                        )
                        Spacer(Modifier.width(4.dp))
                        Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
                    },
                    onClick = onDevice
                )
                SettingItemRow(
                    title = "游戏包名",
                    subtitle = controller.gamePackage,
                    trailing = {
                        Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
                    },
                    onClick = onDevice
                )
            }
        }
        item {
            OasSettingCard("OAS 设置") {
                SettingItemRow(
                    title = "游戏设置",
                    subtitle = "庭院皮肤、战斗、邀请与全局选项",
                    trailing = { Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, null, tint = MaterialTheme.colorScheme.onSurfaceVariant) },
                    onClick = { onEdit("GlobalGame") }
                )
                SettingItemRow(
                    title = "脚本与调度",
                    subtitle = "优先级、作息与任务间隔",
                    trailing = { Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, null, tint = MaterialTheme.colorScheme.onSurfaceVariant) },
                    onClick = { onEdit("Script") }
                )
                SettingItemRow(
                    title = "最近运行结果",
                    subtitle = "查看任务状态与结束原因",
                    trailing = { Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, null, tint = MaterialTheme.colorScheme.onSurfaceVariant) },
                    onClick = { onInfo("运行结果", resultText(controller.lastResult, controller.labels)) }
                )
                SettingItemRow(
                    title = "识别与高级工具",
                    subtitle = "截图、触控、OCR、原生副本与诊断",
                    trailing = { Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, null, tint = MaterialTheme.colorScheme.onSurfaceVariant) },
                    onClick = controller::openTools
                )
            }
        }
        item {
            OasSettingCard("外观与系统") {
                Text("外观主题", style = MaterialTheme.typography.bodyMedium)
                Row(Modifier.padding(top = 6.dp, bottom = 6.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    listOf("system" to "跟随系统", "light" to "浅色", "dark" to "深色").forEach { (value, label) ->
                        FilterChip(
                            selected = controller.appearance == value,
                            onClick = { controller.changeAppearance(value) },
                            label = { Text(label) }
                        )
                    }
                }
                SettingItemRow(
                    title = "检查更新",
                    subtitle = "脚本热更新与版本检查 · ${controller.localRuntimeVersion}",
                    trailing = {
                        if(controller.remoteUpdate?.let { it.hasRuntimeUpdate || it.hasAppUpdate } == true) {
                            Text("有新版", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.primary)
                            Spacer(Modifier.width(4.dp))
                        }
                        Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
                    },
                    onClick = { showUpdateDialog = true }
                )
                SettingItemRow(
                    title = "当前版本",
                    subtitle = "Onmyoji AutoScript Android",
                    trailing = {
                        Text("OASA ${BuildConfig.VERSION_NAME}", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
                    },
                    onClick = null
                )
            }
        }
        item { SystemSettings(controller) }
    }

    if(showUpdateDialog) {
        UpdateDialog(controller = controller, onDismiss = { showUpdateDialog = false })
    }
}

@Composable
private fun UpdateDialog(controller: OasController, onDismiss: () -> Unit) {
    var showSourceConfig by remember { mutableStateOf(false) }
    var manifestInput by remember(controller.updateManifestUrl) { mutableStateOf(controller.updateManifestUrl) }
    var mirrorInput by remember(controller.updateMirrorPrefix) { mutableStateOf(controller.updateMirrorPrefix) }
    val info = controller.remoteUpdate

    AlertDialog(
        onDismissRequest = { if(!controller.updateBusy && !controller.apkInstalling) onDismiss() },
        title = { Text("脚本与版本更新") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text("客户端版本：OASA ${BuildConfig.VERSION_NAME}", style = MaterialTheme.typography.bodyMedium)
                Text("当前脚本包：${controller.localRuntimeVersion}", style = MaterialTheme.typography.bodyMedium)
                if(controller.updateStatus.isNotBlank()) {
                    Text(
                        controller.updateStatus,
                        style = MaterialTheme.typography.bodySmall,
                        color = if(controller.updateNeedsRestart || info?.hasRuntimeUpdate == true) MaterialTheme.colorScheme.primary
                        else MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                if(controller.updateBusy && controller.updateProgress > 0f) {
                    LinearProgressIndicator(progress = { controller.updateProgress }, modifier = Modifier.fillMaxWidth())
                }
                if(controller.apkStatus.isNotBlank()) {
                    Text(
                        controller.apkStatus,
                        style = MaterialTheme.typography.bodySmall,
                        color = if(controller.apkInstalling) MaterialTheme.colorScheme.primary
                        else MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                if(controller.apkInstalling) {
                    LinearProgressIndicator(progress = { controller.apkProgress }, modifier = Modifier.fillMaxWidth())
                }
                if(info != null && info.runtimeNotes.isNotBlank()) {
                    Text("脚本更新说明：${info.runtimeNotes}", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                if(info != null && info.hasAppUpdate) {
                    if(info.canInstallApk) {
                        OutlinedButton(
                            onClick = controller::downloadAndInstallApk,
                            enabled = !controller.apkInstalling && !controller.active,
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Text(
                                if(controller.apkInstalling) "正在下载新版 APK (${info.appVersion})…"
                                else "下载并安装新版 APK (${info.appVersion})"
                            )
                        }
                        TextButton(
                            onClick = { controller.openExternalUrl(info.appDownloadUrl) },
                            enabled = !controller.apkInstalling
                        ) { Text("改用浏览器前往发布页") }
                    } else {
                        OutlinedButton(
                            onClick = { controller.openExternalUrl(info.appDownloadUrl) },
                            modifier = Modifier.fillMaxWidth()
                        ) { Text("前往下载新版 APK (${info.appVersion})") }
                    }
                }
                TextButton(
                    onClick = { showSourceConfig = !showSourceConfig },
                    contentPadding = PaddingValues(0.dp)
                ) { Text(if(showSourceConfig) "收起更新源设置" else "配置更新源 / 镜像加速") }
                if(showSourceConfig) {
                    OutlinedTextField(
                        value = manifestInput,
                        onValueChange = { manifestInput = it },
                        label = { Text("update.json 地址") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                    OutlinedTextField(
                        value = mirrorInput,
                        onValueChange = { mirrorInput = it },
                        label = { Text("GitHub 镜像前缀（可选，如 https://ghfast.top/）") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                    TextButton(
                        onClick = { controller.saveUpdateSource(manifestInput, mirrorInput) },
                        enabled = !controller.updateBusy && !controller.apkInstalling
                    ) { Text("保存更新源") }
                }
            }
        },
        confirmButton = {
            when {
                controller.updateNeedsRestart -> Button(onClick = controller::restartApp) { Text("立即重启生效") }
                // APK 更新优先：升包后 baseApkVersionCode 变化会让旧热更包自动作废，
                // 应装完 APK、重启后再重新检查脚本热更。
                info?.hasAppUpdate == true && info.canInstallApk -> Button(
                    onClick = controller::downloadAndInstallApk,
                    enabled = !controller.updateBusy && !controller.apkInstalling && !controller.active
                ) { Text(if(controller.apkInstalling) "正在下载…" else "下载并安装 APK") }
                info?.hasRuntimeUpdate == true -> Button(
                    onClick = controller::applyRuntimeUpdate,
                    enabled = !controller.updateBusy && !controller.apkInstalling && !controller.active
                ) { Text("更新脚本") }
                else -> Button(
                    onClick = controller::checkUpdates,
                    enabled = !controller.updateBusy && !controller.apkInstalling
                ) { Text("检查更新") }
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss, enabled = !controller.updateBusy && !controller.apkInstalling) { Text("关闭") }
        }
    )
}

@Composable
fun OasSettingCard(title: String, content: @Composable ColumnScope.() -> Unit) {
    OasCard {
        Column(Modifier.fillMaxWidth().padding(14.dp)) {
            Text(title, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
            Spacer(Modifier.height(10.dp))
            content()
        }
    }
}

@Composable
fun SettingItemRow(
    title: String,
    subtitle: String? = null,
    trailing: @Composable RowScope.() -> Unit,
    onClick: (() -> Unit)?
) {
    val modifier = if(onClick != null) Modifier.fillMaxWidth().clickable(onClick = onClick) else Modifier.fillMaxWidth()
    Row(modifier.padding(vertical = 7.dp), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f).padding(end = 8.dp)) {
            Text(title, style = MaterialTheme.typography.bodyLarge)
            if(!subtitle.isNullOrBlank()) {
                Text(subtitle, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(top = 2.dp))
            }
        }
        Row(verticalAlignment = Alignment.CenterVertically, content = trailing)
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun DeviceSheet(controller: OasController, onDismiss: () -> Unit) {
    val context = LocalContext.current
    var packageName by remember { mutableStateOf(controller.gamePackage) }
    var primary by remember { mutableStateOf(controller.mode) }
    var dpi by remember { mutableIntStateOf(controller.dpi) }
    val games = remember { controller.supportedGames() }
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    LaunchedEffect(Unit) { controller.refreshLocalRuntime() }
    var showPairing by remember { mutableStateOf(false) }
    var showDevGuide by remember { mutableStateOf(false) }
    var pairingUnsupported by remember { mutableStateOf(false) }

    if(pairingUnsupported) {
        AlertDialog(
            onDismissRequest = { pairingUnsupported = false },
            title = { Text("当前系统不支持") },
            text = {
                Text(
                    "配对码功能需要 Android 11 及以上（无线调试从该版本才引入）。\n\n" +
                    "这台设备可以先在电脑上执行 adb tcpip 5555，再用本页的「授权并连接」接入。",
                    style = MaterialTheme.typography.bodyMedium
                )
            },
            confirmButton = {
                TextButton(onClick = { pairingUnsupported = false }) { Text("知道了") }
            }
        )
    }

    if(showDevGuide) {
        AlertDialog(
            onDismissRequest = { showDevGuide = false },
            title = { Text("需要先开启开发者选项") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text("无线调试藏在开发者选项里，当前还没有打开：", style = MaterialTheme.typography.bodyMedium)
                    Text("1. 设置 → 关于手机", style = MaterialTheme.typography.bodyMedium)
                    Text("2. 连续点击「版本号」7 次", style = MaterialTheme.typography.bodyMedium)
                    Text("3. 回到 设置 → 系统 → 开发者选项", style = MaterialTheme.typography.bodyMedium)
                    Text("4. 打开「无线调试」，再回到本页点「开始配对」", style = MaterialTheme.typography.bodyMedium)
                    Text(
                        "开启后无需重新配对，直接从第 4 步继续。",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            },
            confirmButton = {
                TextButton(onClick = {
                    showDevGuide = false
                    runCatching {
                        context.startActivity(
                            Intent(Settings.ACTION_DEVICE_INFO_SETTINGS)
                                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                        )
                    }
                }) { Text("前往「关于手机」") }
            },
            dismissButton = {
                TextButton(onClick = { showDevGuide = false }) { Text("取消") }
            }
        )
    }

    if(showPairing) {
        AlertDialog(
            onDismissRequest = { showPairing = false },
            title = { Text("配对码建立信任") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text("1. 打开 设置 → 开发者选项 → 无线调试", style = MaterialTheme.typography.bodyMedium)
                    Text("2. 点「使用配对码配对设备」，记住 6 位码", style = MaterialTheme.typography.bodyMedium)
                    Text("3. 下拉通知栏，点「输入配对码」填入", style = MaterialTheme.typography.bodyMedium)
                    Text(
                        "输入时不要切回本应用，否则配对页会关闭。配对成功后回到本页点「授权并连接」。",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            },
            confirmButton = {
                TextButton(onClick = {
                    showPairing = false
                    // Wireless debugging (and the pairing code) only exists from Android 11.
                    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) {
                        pairingUnsupported = true
                        return@TextButton
                    }
                    // Developer options gate everything: wireless debugging does not exist until
                    // the switch is on, and jumping there without it lands on a dead screen.
                    val developerEnabled = runCatching {
                        Settings.Global.getInt(
                            context.contentResolver,
                            Settings.Global.DEVELOPMENT_SETTINGS_ENABLED, 0
                        ) == 1
                    }.getOrDefault(false)
                    if (!developerEnabled) { showDevGuide = true; return@TextButton }
                    // Arm the pairing service first so the notification is already waiting
                    // in the shade by the time the user gets to the code screen.
                    controller.startPairing()
                    // Jump straight to developer options: the user still has to enable
                    // wireless debugging and tap "pair with code" themselves.
                    val opened = runCatching {
                        context.startActivity(
                            Intent(Settings.ACTION_APPLICATION_DEVELOPMENT_SETTINGS)
                                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                        )
                    }.isSuccess
                    // Some ROMs hide this activity; pairing is still possible, the user just has
                    // to navigate manually, so say so instead of doing nothing at all.
                    if (!opened) showDevGuide = true
                }) {
                    Text("开始配对")
                }
            }
        )
    }
    LaunchedEffect(controller.connected) { if(controller.connected) controller.refreshGmsState() }

    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = sheetState, containerColor = MaterialTheme.colorScheme.background) {
        Column(
            Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).imePadding().padding(start = 24.dp, end = 24.dp, bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            Text("设备与游戏", style = MaterialTheme.typography.headlineSmall)
            InfoRow("Shizuku 服务", controller.permissionText(), controller.connected)
            // 只暴露一个动作：连接由内部按 内置 adb → Shizuku 的顺序自动挑选。
            if(!controller.connected) {
                Text(
                    "开启「无线调试」后点下方连接，首次会弹出授权窗点允许即可。",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Button(
                    onClick = controller::connectAuto,
                    enabled = !controller.shizukuBinding,
                    modifier = Modifier.fillMaxWidth(),
                    shape = MaterialTheme.shapes.small
                ) { Text(if(controller.shizukuBinding) "正在连接…" else "授权并连接") }
                TextButton(onClick = { showPairing = true }, modifier = Modifier.fillMaxWidth()) {
                    Text("配对码建立信任", style = MaterialTheme.typography.bodySmall)
                }
                val status = controller.message.trim()
                if(status.isNotBlank()) {
                    Text(
                        status,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
            SectionTitle("运行模式")
            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth().clickable { primary = false }) {
                RadioButton(selected = !primary, onClick = { primary = false })
                Column {
                    Text("后台虚拟屏", style = MaterialTheme.typography.bodyLarge)
                    Text("真机推荐 · 游戏在独立屏幕运行", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth().clickable { primary = true }) {
                RadioButton(selected = primary, onClick = { primary = true })
                Column {
                    Text("前台兼容", style = MaterialTheme.typography.bodyLarge)
                    Text("模拟器推荐 · 游戏画面需为 1280 × 720", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
            if(!primary) Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                listOf(240, 160).forEach { value -> FilterChip(selected = dpi == value, onClick = { dpi = value }, label = { Text("$value DPI") }) }
            }
            SectionTitle("阴阳师版本")
            // 本封装只带日服客户端：国服各渠道包名一律不列，避免选到 OAS 枚举之外的包名。
            games.forEach { (pkg, title) ->
                val installed = controller.isGameInstalled(pkg)
                Row(Modifier.fillMaxWidth().clickable { packageName = pkg }, verticalAlignment = Alignment.CenterVertically) {
                    RadioButton(selected = packageName == pkg, onClick = { packageName = pkg })
                    Column(Modifier.weight(1f)) {
                        Text(title, style = MaterialTheme.typography.bodyMedium)
                        Text(
                            if(installed) pkg else "未安装 · $pkg",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            }
            OutlinedTextField(
                value = packageName,
                onValueChange = { },
                readOnly = true,
                label = { Text("游戏应用包名") },
                modifier = Modifier.fillMaxWidth(),
                singleLine = true,
                shape = MaterialTheme.shapes.small
            )
            SectionTitle("虚拟屏保护")
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text("关闭 Google 服务（GMS）", style = MaterialTheme.typography.bodyLarge)
                    Text(
                        when {
                            !controller.connected -> "连接 Shizuku 服务后可切换"
                            !controller.gmsInstalled -> "本机未安装 GMS，无需关闭（国产 ROM / 模拟器常见）"
                            controller.gmsDisabled -> "已关闭 · 避免 Play Games 抢 display 导致虚拟屏进程崩溃"
                            else -> "未关闭 · 日服启动时可能因 Play Games 崩溃"
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = if(controller.gmsDisabled || !controller.gmsInstalled || !controller.connected) MaterialTheme.colorScheme.onSurfaceVariant
                        else OasDesignTokens.StatusColors.AbnormalAccent
                    )
                }
                Spacer(Modifier.width(8.dp))
                Switch(
                    checked = controller.gmsDisabled && controller.gmsInstalled,
                    onCheckedChange = { controller.applyGmsPolicy(it) },
                    enabled = controller.connected && controller.gmsInstalled && !controller.gmsBusy
                )
            }
            Button(
                onClick = { if(controller.saveDevice(packageName, primary, dpi)) { controller.prepare(); onDismiss() } },
                enabled = controller.connected && !controller.active && !controller.busy,
                modifier = Modifier.fillMaxWidth().height(50.dp),
                shape = MaterialTheme.shapes.small
            ) { Text(if(primary) "保存并准备前台模式" else "保存并打开虚拟屏幕") }
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                TextButton(onClick = { if(controller.saveDevice(packageName, primary, dpi)) onDismiss() }) { Text("仅保存配置") }
                TextButton(onClick = { controller.release(); onDismiss() }, enabled = controller.connected && !controller.active) { Text("释放运行屏幕") }
            }
        }
    }
}
