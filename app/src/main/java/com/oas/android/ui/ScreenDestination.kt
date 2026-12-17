// OASX config_collection_panel.dart, active_config_panel.dart & log_center_panel.dart adapted for native Android.
package com.oas.android.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.graphics.BitmapFactory
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import android.content.res.Configuration
import androidx.compose.ui.res.painterResource
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.oas.android.R
import org.json.JSONObject

@Composable
fun ScreenDestination(controller: OasController, onDevice: () -> Unit) {
    // Landscape: the phone is functioning as a handheld screen, so the preview gets the whole
    // canvas and the controls move to a narrow rail. Logs are deliberately omitted here - the
    // point of this mode is screen real estate.
    val landscape = LocalConfiguration.current.orientation == Configuration.ORIENTATION_LANDSCAPE
    if(landscape) {
        Row(
            Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background)
        ) {
            Box(Modifier.weight(1f).fillMaxHeight()) { GamePreview(controller, fill = true) }
            Column(
                Modifier.width(76.dp).fillMaxHeight().padding(horizontal = 6.dp, vertical = 8.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp, Alignment.CenterVertically),
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                if(controller.active) {
                    FilledTonalButton(
                        onClick = controller::stop,
                        enabled = !controller.stopping,
                        shape = RoundedCornerShape(10.dp),
                        contentPadding = PaddingValues(4.dp),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Icon(painterResource(R.drawable.ic_oasx_power), "停止", modifier = Modifier.size(22.dp))
                    }
                } else if(controller.connected && controller.environmentReady) {
                    OutlinedButton(
                        onClick = controller::release,
                        enabled = !controller.busy,
                        shape = RoundedCornerShape(10.dp),
                        contentPadding = PaddingValues(vertical = 10.dp),
                        modifier = Modifier.fillMaxWidth()
                    ) { Text("释放", style = MaterialTheme.typography.labelMedium) }
                } else {
                    OutlinedButton(
                        onClick = onDevice,
                        shape = RoundedCornerShape(10.dp),
                        contentPadding = PaddingValues(vertical = 10.dp),
                        modifier = Modifier.fillMaxWidth()
                    ) { Text("设备", style = MaterialTheme.typography.labelMedium) }
                }
                if(!controller.mode) {
                    OutlinedButton(
                        onClick = controller::captureVirtualScreen,
                        enabled = controller.connected && controller.environmentReady && !controller.capturingScreenshot,
                        shape = RoundedCornerShape(10.dp),
                        contentPadding = PaddingValues(vertical = 10.dp),
                        modifier = Modifier.fillMaxWidth()
                    ) { Text(if(controller.capturingScreenshot) "…" else "截图", style = MaterialTheme.typography.labelMedium) }
                }
                OutlinedButton(
                    onClick = controller::toggleFloatingBall,
                    shape = RoundedCornerShape(10.dp),
                    contentPadding = PaddingValues(vertical = 10.dp),
                    modifier = Modifier.fillMaxWidth()
                ) { Text(if(controller.floatingBallVisible) "收球" else "悬浮", style = MaterialTheme.typography.labelMedium) }
            }
        }
        return
    }
    val listState = rememberLazyListState()
    val infoLines = remember(controller.logLines, controller.message) {
        if(controller.logLines.isNotEmpty()) controller.logLines
        else listOfNotNull(controller.message.takeIf { it.isNotBlank() })
    }
    LaunchedEffect(infoLines.size) {
        if(infoLines.isNotEmpty()) listState.scrollToItem(infoLines.lastIndex)
    }

    Column(Modifier.fillMaxSize().padding(8.dp)) {
        OasCard(Modifier.fillMaxSize()) {
            Column(
                Modifier.fillMaxSize().padding(12.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                GamePreview(controller)
                Row(
                    Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    if(controller.active) {
                        Button(
                            onClick = controller::stop,
                            enabled = !controller.stopping,
                            colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error),
                            shape = RoundedCornerShape(10.dp),
                            contentPadding = PaddingValues(horizontal = 8.dp, vertical = 8.dp),
                            modifier = Modifier.weight(1f)
                        ) {
                            Icon(painterResource(R.drawable.ic_oasx_power), null, modifier = Modifier.size(16.dp))
                            Spacer(Modifier.width(4.dp))
                            Text(
                                if(controller.stopping) "正在停止…" else "停止 · ${controller.activePreset}",
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    } else if(controller.connected && controller.environmentReady) {
                        OutlinedButton(
                            onClick = controller::release,
                            enabled = !controller.busy,
                            shape = RoundedCornerShape(10.dp),
                            contentPadding = PaddingValues(horizontal = 8.dp, vertical = 8.dp),
                            modifier = Modifier.weight(1f)
                        ) { Text("释放虚拟屏", maxLines = 1, overflow = TextOverflow.Ellipsis) }
                    } else {
                        OutlinedButton(
                            onClick = onDevice,
                            shape = RoundedCornerShape(10.dp),
                            contentPadding = PaddingValues(horizontal = 8.dp, vertical = 8.dp),
                            modifier = Modifier.weight(1f)
                        ) { Text("设备与游戏", maxLines = 1, overflow = TextOverflow.Ellipsis) }
                    }
                    if(!controller.mode) {
                        OutlinedButton(
                            onClick = controller::captureVirtualScreen,
                            enabled = controller.connected && controller.environmentReady && !controller.capturingScreenshot,
                            shape = RoundedCornerShape(10.dp),
                            contentPadding = PaddingValues(horizontal = 8.dp, vertical = 8.dp),
                            modifier = Modifier.weight(1f)
                        ) { Text(if(controller.capturingScreenshot) "截图中…" else "截图", maxLines = 1, overflow = TextOverflow.Ellipsis) }
                    }
                    OutlinedButton(
                        onClick = controller::toggleFloatingBall,
                        shape = RoundedCornerShape(10.dp),
                        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 8.dp),
                        modifier = Modifier.weight(1f)
                    ) { Text(if(controller.floatingBallVisible) "关闭悬浮球" else "打开悬浮球", maxLines = 1, overflow = TextOverflow.Ellipsis) }
                }
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        "实时日志 · ${controller.activePreset}",
                        style = MaterialTheme.typography.labelLarge,
                        color = MaterialTheme.colorScheme.primary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f)
                    )
                    Text(
                        when {
                            // A run belonging to another config must not read as "this config is
                            // running" - the task list here will legitimately show 待运行.
                            controller.runningElsewhere -> "运行中（${controller.runningPreset}）"
                            controller.active -> "运行中"
                            controller.environmentReady -> "已就绪"
                            else -> controller.screenLabel
                        },
                        style = MaterialTheme.typography.labelSmall,
                        color = if(controller.active) OasDesignTokens.StatusColors.Running else MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                Surface(
                    modifier = Modifier.weight(1f).fillMaxWidth(),
                    shape = RoundedCornerShape(12.dp),
                    color = MaterialTheme.colorScheme.surfaceContainerLowest,
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.7f))
                ) {
                    if(infoLines.isEmpty()) {
                        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                            Text("暂无运行日志", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    } else {
                        SelectionContainer {
                            LazyColumn(
                                state = listState,
                                modifier = Modifier.fillMaxSize(),
                                contentPadding = PaddingValues(10.dp),
                                verticalArrangement = Arrangement.spacedBy(3.dp)
                            ) {
                                items(infoLines) { line ->
                                    OasxLogLineText(line = line, wrapLines = true)
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}
