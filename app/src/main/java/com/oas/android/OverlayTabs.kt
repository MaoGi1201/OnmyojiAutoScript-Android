// SPDX-License-Identifier: AGPL-3.0-only
package com.oas.android

import android.animation.ValueAnimator
import android.content.Context
import android.content.Intent
import android.graphics.PixelFormat
import android.hardware.display.DisplayManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.util.DisplayMetrics
import android.view.Display
import android.view.Gravity
import android.view.MotionEvent
import android.view.Surface
import android.view.SurfaceHolder
import android.view.SurfaceView
import android.view.WindowManager
import android.view.animation.DecelerateInterpolator
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Home
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.ViewCompositionStrategy
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import androidx.lifecycle.ViewModelStore
import androidx.lifecycle.ViewModelStoreOwner
import androidx.lifecycle.setViewTreeLifecycleOwner
import androidx.lifecycle.setViewTreeViewModelStoreOwner
import androidx.savedstate.SavedStateRegistry
import androidx.savedstate.SavedStateRegistryController
import androidx.savedstate.SavedStateRegistryOwner
import androidx.savedstate.setViewTreeSavedStateRegistryOwner
import com.oas.android.api.OasApi
import com.oas.android.engine.PythonHost
import com.oas.android.engine.TaskDashboard
import com.oas.android.engine.TaskEngine
import com.oas.android.engine.getTaskSummary
import com.oas.android.engine.putTaskSummary
import com.oas.android.ui.OasDesignTokens
import com.oas.android.ui.OasTheme
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.concurrent.CopyOnWriteArraySet
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.min
import kotlin.math.roundToInt


@Composable
internal fun OverlayScreenTab(
    session: DeviceSession?,
    connected: Boolean,
    isPrimary: Boolean
) {
    var surface by remember { mutableStateOf<Surface?>(null) }
    var live by remember { mutableStateOf(false) }
    var dimensions by remember { mutableStateOf(1280 to 720) }
    var statusLabel by remember { mutableStateOf("正在连接虚拟屏画面…") }
    var attachedBridge by remember { mutableStateOf<IDeviceBridge?>(null) }
    val owner = remember { System.nanoTime() }
    val touchExecutor = remember { Executors.newSingleThreadExecutor() }
    val allowTouch = remember { AtomicBoolean(false) }
    val currentDimensions by rememberUpdatedState(dimensions)

    SideEffect { allowTouch.set(live && !isPrimary && connected) }

    DisposableEffect(Unit) {
        onDispose {
            allowTouch.set(false)
            val bridge = attachedBridge
            if (bridge != null) {
                touchExecutor.submit { try { bridge.previewTouch(MotionEvent.ACTION_CANCEL, 0, 0, owner) } catch (_: Throwable) { } }
            }
            touchExecutor.shutdown()
        }
    }

    LaunchedEffect(session, connected, isPrimary, surface) {
        live = false
        attachedBridge = null
        if (isPrimary) {
            statusLabel = "当前为真实屏模式\n游戏画面直接显示在手机主屏"
            return@LaunchedEffect
        }
        if (!connected || session == null) {
            statusLabel = "请先连接 Shizuku 与后台虚拟屏"
            return@LaunchedEffect
        }
        val currentSurface = surface ?: return@LaunchedEffect
        var bridge: IDeviceBridge? = null
        var attached = false
        try {
            bridge = session.requireBridge()
            while (isActive) {
                val status = withContext(Dispatchers.IO) { JSONObject(bridge.previewStatus()) }
                val w = status.optInt("width", 1280).coerceAtLeast(1)
                val h = status.optInt("height", 720).coerceAtLeast(1)
                dimensions = w to h
                if (status.optString("mode") == "primary") {
                    live = false
                    statusLabel = "当前为真实屏模式"
                } else if (status.optInt("displayId", -1) < 0) {
                    live = false
                    statusLabel = "尚未创建后台虚拟屏"
                } else {
                    val activeOwner = status.optLong("owner", 0L)
                    val takenByOther = activeOwner != 0L && activeOwner != owner
                    if (!takenByOther && (!attached || !status.optBoolean("attached"))) {
                        withContext(Dispatchers.IO) { bridge.setPreviewSurface(currentSurface, owner) }
                        attached = true
                        attachedBridge = bridge
                    }
                    val owned = status.optBoolean("attached") && activeOwner == owner
                    val age = status.optLong("ageMs", -1)
                    val err = status.optString("error")
                    live = owned && age in 0..2500
                    statusLabel = when {
                        takenByOther -> "画面已切换至主界面"
                        err.isNotBlank() -> "预览异常：$err"
                        live -> ""
                        else -> "等待虚拟屏新画面…"
                    }
                }
                delay(500)
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (problem: Throwable) {
            live = false
            statusLabel = problem.message ?: "预览连接失败"
        } finally {
            allowTouch.set(false)
            attachedBridge = null
            if (bridge != null && attached) {
                withContext(NonCancellable + Dispatchers.IO) {
                    try { bridge.previewTouch(MotionEvent.ACTION_CANCEL, 0, 0, owner) } catch (_: Throwable) { }
                    try { bridge.clearPreviewSurface(owner) } catch (_: Throwable) { }
                }
            }
        }
    }

    val aspect = (dimensions.first.toFloat() / dimensions.second.toFloat()).coerceIn(0.5f, 2.5f)
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .aspectRatio(aspect)
            .clip(RoundedCornerShape(12.dp))
            .background(Color.Black),
        contentAlignment = Alignment.Center
    ) {
        if (!isPrimary && connected) {
            AndroidView(
                factory = { ctx ->
                    SurfaceView(ctx).apply {
                        holder.setFormat(PixelFormat.RGBA_8888)
                        holder.addCallback(object : SurfaceHolder.Callback {
                            override fun surfaceCreated(holder: SurfaceHolder) { surface = holder.surface }
                            override fun surfaceChanged(holder: SurfaceHolder, format: Int, width: Int, height: Int) { surface = holder.surface }
                            override fun surfaceDestroyed(holder: SurfaceHolder) { if (surface == holder.surface) surface = null }
                        })
                        val held = linkedSetOf<Int>()
                        var lastMove = 0L
                        setOnTouchListener { view, event ->
                            val bridge = attachedBridge
                            if (!allowTouch.get() || bridge == null || view.width <= 0 || view.height <= 0) {
                                held.clear()
                                return@setOnTouchListener false
                            }
                            val (fw, fh) = currentDimensions
                            val scale = min(view.width.toFloat() / fw, view.height.toFloat() / fh)
                            val offsetX = (view.width - fw * scale) / 2f
                            val offsetY = (view.height - fh * scale) / 2f
                            val action = event.actionMasked
                            val changed = event.getPointerId(event.actionIndex)
                            if (action == MotionEvent.ACTION_DOWN || action == MotionEvent.ACTION_POINTER_DOWN) {
                                val x = (event.getX(event.actionIndex) - offsetX) / scale
                                val y = (event.getY(event.actionIndex) - offsetY) / scale
                                if (x < 0 || y < 0 || x >= fw || y >= fh) return@setOnTouchListener held.isNotEmpty()
                                if (action == MotionEvent.ACTION_DOWN) held.clear()
                                if (held.size >= 10) return@setOnTouchListener true
                                held.add(changed)
                            }
                            if (held.isEmpty()) return@setOnTouchListener false
                            if (action == MotionEvent.ACTION_MOVE && event.eventTime - lastMove < 16) return@setOnTouchListener true
                            if (action != MotionEvent.ACTION_MOVE && action != MotionEvent.ACTION_CANCEL && changed !in held) return@setOnTouchListener true
                            lastMove = event.eventTime
                            val indices = (0 until event.pointerCount).filter { event.getPointerId(it) in held }
                            val ids = indices.map { event.getPointerId(it) }.toIntArray()
                            val xy = FloatArray(ids.size * 2)
                            indices.forEachIndexed { slot, idx ->
                                xy[slot * 2] = ((event.getX(idx) - offsetX) / scale).coerceIn(0f, fw - 1f)
                                xy[slot * 2 + 1] = ((event.getY(idx) - offsetY) / scale).coerceIn(0f, fh - 1f)
                            }
                            val mapped = when {
                                action == MotionEvent.ACTION_POINTER_DOWN && ids.size == 1 -> MotionEvent.ACTION_DOWN
                                action == MotionEvent.ACTION_POINTER_UP && ids.size == 1 -> MotionEvent.ACTION_UP
                                else -> action
                            }
                            val actionIndex = ids.indexOf(changed).coerceAtLeast(0)
                            touchExecutor.submit {
                                try {
                                    if (allowTouch.get()) bridge.previewPointers(mapped, actionIndex, ids, xy, owner)
                                    else bridge.previewTouch(MotionEvent.ACTION_CANCEL, 0, 0, owner)
                                } catch (_: Throwable) {
                                    try { bridge.previewTouch(MotionEvent.ACTION_CANCEL, 0, 0, owner) } catch (_: Throwable) { }
                                }
                            }
                            if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_POINTER_UP) held.remove(changed)
                            if (action == MotionEvent.ACTION_CANCEL) held.clear()
                            if (held.isEmpty() && action == MotionEvent.ACTION_UP) view.performClick()
                            true
                        }
                    }
                },
                modifier = Modifier.fillMaxSize()
            )
        }
        if (!live) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(MaterialTheme.colorScheme.surfaceContainerLowest),
                contentAlignment = Alignment.Center
            ) {
                Text(
                    text = statusLabel,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(14.dp)
                )
            }
        }
    }

}

@Composable
internal fun OverlayLogTab(
    logs: List<String>,
    fallbackMessage: String
) {
    val listState = rememberLazyListState()
    val displayLogs = remember(logs, fallbackMessage) {
        if (logs.isNotEmpty()) logs
        else listOfNotNull(fallbackMessage.takeIf { it.isNotBlank() })
    }
    LaunchedEffect(displayLogs.size) {
        if (displayLogs.isNotEmpty()) listState.scrollToItem(displayLogs.lastIndex)
    }

    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .height(172.dp),
        shape = RoundedCornerShape(12.dp),
        color = MaterialTheme.colorScheme.surfaceContainerLowest,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.6f))
    ) {
        if (displayLogs.isEmpty()) {
            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                Text("暂无实时日志", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        } else {
            LazyColumn(
                state = listState,
                modifier = Modifier.fillMaxSize(),
                contentPadding = PaddingValues(horizontal = 8.dp, vertical = 6.dp),
                verticalArrangement = Arrangement.spacedBy(2.dp)
            ) {
                items(displayLogs) { line ->
                    val lineColor = when {
                        line.contains("| ERROR |") || line.contains("失败") -> MaterialTheme.colorScheme.error
                        line.contains("| WARNING |") || line.contains("| WARN |") -> Color(0xFFD97706)
                        else -> MaterialTheme.colorScheme.onSurface
                    }
                    Text(
                        text = line,
                        color = lineColor,
                        fontSize = 10.5.sp,
                        lineHeight = 14.sp,
                        fontFamily = FontFamily.Monospace
                    )
                }
            }
        }
    }
}
