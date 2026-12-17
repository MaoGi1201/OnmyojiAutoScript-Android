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


/**
 * Material 3 Jetpack Compose floating ball + 3-tab expandable panel (Config / Screen / Log),
 * pinned to the physical default display metrics so Activity PiP never shrinks the overlay.
 */
object FloatingOverlayController {
    private val main = Handler(Looper.getMainLooper())
    private val stateListeners = CopyOnWriteArraySet<Runnable>()

    private var appContext: Context? = null
    private var windowManager: WindowManager? = null
    private var composeView: ComposeView? = null
    private var lifecycleOwner: OverlayLifecycleOwner? = null
    private var layoutParams: WindowManager.LayoutParams? = null

    private var expanded by mutableStateOf(false)
    private var selectedTab by mutableStateOf(OverlayTab.CONFIG)
    private var viewingTasks by mutableStateOf(false)
    private var uiState by mutableStateOf(OverlayUiState())
    private var idleHalfHidden by mutableStateOf(false)
    private var stoppingLocal = false
    private val taskExecutor = Executors.newSingleThreadExecutor()
    private var configClient: com.oas.android.engine.ConfigEngineClient? = null
    /** Settings live in :config; this controller never loads an interpreter itself. */
    private fun configEngine(ctx: Context): com.oas.android.engine.ConfigEngineClient {
        configClient?.let { return it }
        return com.oas.android.engine.ConfigEngineClient(ctx).also { configClient = it }
    }
    private var taskLoadId = 0L

    private var ballX = 0
    private var ballY = 0
    private var hasSavedPos = false
    private var dockedLeft = false
    private var edgeAnimator: ValueAnimator? = null
    private val autoDockRunnable = Runnable { enterHalfHidden() }

    private val sessionListener = Runnable { refreshState() }

    @JvmStatic
    fun canDrawOverlays(context: Context): Boolean = Settings.canDrawOverlays(context)

    @JvmStatic
    fun isShowing(): Boolean = composeView != null

    @JvmStatic
    fun addVisibilityListener(listener: Runnable) { stateListeners.add(listener) }

    @JvmStatic
    fun removeVisibilityListener(listener: Runnable) { stateListeners.remove(listener) }

    private fun notifyVisibility() {
        main.post { stateListeners.forEach { it.run() } }
    }

    @JvmStatic
    fun show(context: Context): Boolean {
        val app = context.applicationContext
        if (!canDrawOverlays(app)) return false
        main.post {
            appContext = app
            if (composeView != null) {
                refreshState()
                return@post
            }
            windowManager = app.getSystemService(Context.WINDOW_SERVICE) as WindowManager
            expanded = false
            refreshState()
            attachComposeOverlay(app)
            (app as? OasApp)?.session?.addListener(sessionListener)
            notifyVisibility()
        }
        return true
    }

    @JvmStatic
    fun hide() {
        main.post {
            (appContext as? OasApp)?.session?.removeListener(sessionListener)
            detachComposeOverlay()
            expanded = false
            stoppingLocal = false
            notifyVisibility()
        }
    }

    @JvmStatic
    fun collapse(halfHideImmediately: Boolean = false) {
        main.post {
            if (composeView == null) return@post
            if (expanded) updateExpanded(false)
            if (halfHideImmediately) {
                cancelAutoDock()
                enterHalfHidden()
            }
        }
    }

    @JvmStatic
    fun toggle(context: Context): Boolean = if (isShowing()) { hide(); false } else show(context)

    /** Always read physical default display metrics so Activity PiP configuration changes never shrink the overlay. */
    private fun physicalDisplayMetrics(): DisplayMetrics {
        val ctx = appContext
        val dm = DisplayMetrics()
        if (ctx != null) {
            val displayManager = ctx.getSystemService(Context.DISPLAY_SERVICE) as? DisplayManager
            val display = displayManager?.getDisplay(Display.DEFAULT_DISPLAY)
            if (display != null) {
                @Suppress("DEPRECATION")
                display.getRealMetrics(dm)
                if (dm.widthPixels > 0 && dm.density > 0f) return dm
            }
            return ctx.resources.displayMetrics
        }
        dm.widthPixels = 1080
        dm.heightPixels = 2400
        dm.density = 3f
        dm.scaledDensity = 3f
        return dm
    }

    private fun dp(value: Float): Int = (value * physicalDisplayMetrics().density).roundToInt()

    private fun screenSize(): Pair<Int, Int> {
        val dm = physicalDisplayMetrics()
        return dm.widthPixels to dm.heightPixels
    }

    private fun overlayType(): Int =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
        else @Suppress("DEPRECATION") WindowManager.LayoutParams.TYPE_PHONE

    private fun attachComposeOverlay(ctx: Context) {
        val wm = windowManager ?: return
        detachComposeOverlay()

        val (sw, sh) = screenSize()
        if (!hasSavedPos) {
            ballX = sw - dp(54f)
            ballY = (sh * 0.30f).toInt()
            hasSavedPos = true
        }

        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            overlayType(),
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
                or WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN
                or WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = ballX.coerceIn(dp(6f), (sw - dp(54f)).coerceAtLeast(dp(6f)))
            y = ballY.coerceIn(dp(48f), (sh - dp(96f)).coerceAtLeast(dp(48f)))
        }
        layoutParams = params
        dockedLeft = params.x + dp(26f) < sw / 2
        idleHalfHidden = false

        val owner = OverlayLifecycleOwner()
        lifecycleOwner = owner

        val displayContext = run {
            val dm = ctx.getSystemService(Context.DISPLAY_SERVICE) as? DisplayManager
            val defaultDisplay = dm?.getDisplay(Display.DEFAULT_DISPLAY)
            if (defaultDisplay != null) ctx.createDisplayContext(defaultDisplay) else ctx
        }

        val view = ComposeView(displayContext).apply {
            setViewCompositionStrategy(ViewCompositionStrategy.DisposeOnDetachedFromWindow)
            setViewTreeLifecycleOwner(owner)
            setViewTreeViewModelStoreOwner(owner)
            setViewTreeSavedStateRegistryOwner(owner)
            setContent {
                val fixedMetrics = remember { physicalDisplayMetrics() }
                val fixedDensity = remember(fixedMetrics) {
                    Density(
                        density = fixedMetrics.density,
                        fontScale = (fixedMetrics.scaledDensity / fixedMetrics.density).coerceIn(0.85f, 1.3f)
                    )
                }
                CompositionLocalProvider(LocalDensity provides fixedDensity) {
                    val displayedState = uiState
                    OverlayRootContent(
                        session = (ctx as? OasApp)?.session,
                        state = displayedState,
                        expanded = expanded,
                        halfHidden = idleHalfHidden,
                        selectedTab = selectedTab,
                        viewingTasks = viewingTasks,
                        onTabSelect = { selectedTab = it },
                        onOpenPreset = { openPresetTasks(it) },
                        onBackToPresets = { viewingTasks = false },
                        onQuickSchedule = { taskId, runNow -> quickScheduleTask(displayedState.tasksPreset, taskId, runNow) },
                        onPoll = { refreshState() },
                        onExpand = { updateExpanded(true) },
                        onCollapse = { updateExpanded(false) },
                        onClose = { hide() },
                        onToggleRun = { handleToggleRun() },
                        onOpenApp = { openMainApp() },
                        onDrag = { dx, dy -> moveBy(dx, dy) },
                        onBallDragEnd = { snapBallToEdge() }
                    )
                }
            }
        }
        composeView = view
        try {
            wm.addView(view, params)
            owner.start()
            scheduleAutoDock()
        } catch (e: Throwable) {
            android.util.Log.e("OAS", "Failed to attach Compose overlay", e)
            detachComposeOverlay()
            notifyVisibility()
        }
    }

    private fun cancelAutoDock() {
        main.removeCallbacks(autoDockRunnable)
        edgeAnimator?.cancel()
        edgeAnimator = null
    }

    private fun scheduleAutoDock() {
        cancelAutoDock()
        if (!expanded && composeView != null) {
            main.postDelayed(autoDockRunnable, 3000L)
        }
    }

    private fun animateBallX(targetX: Int, durationMs: Long = 240L) {
        val view = composeView ?: return
        val params = layoutParams ?: return
        edgeAnimator?.cancel()
        val startX = params.x
        if (startX == targetX) return
        edgeAnimator = ValueAnimator.ofInt(startX, targetX).apply {
            duration = durationMs
            interpolator = DecelerateInterpolator()
            addUpdateListener { anim ->
                val v = composeView ?: return@addUpdateListener
                val p = layoutParams ?: return@addUpdateListener
                p.x = anim.animatedValue as Int
                try { windowManager?.updateViewLayout(v, p) } catch (_: Throwable) { }
            }
            start()
        }
    }

    private fun enterHalfHidden() {
        if (expanded || composeView == null) return
        val (sw, _) = screenSize()
        val totalSize = dp(52f) // 44dp ball + 4dp padding each side
        val halfOffset = dp(24f)
        val targetX = if (dockedLeft) -halfOffset else sw - totalSize + halfOffset
        idleHalfHidden = true
        animateBallX(targetX, 260L)
    }

    private fun detachComposeOverlay() {
        cancelAutoDock()
        idleHalfHidden = false
        val view = composeView
        composeView = null
        layoutParams = null
        if (view != null) {
            try { windowManager?.removeViewImmediate(view) } catch (_: Throwable) { }
        }
        lifecycleOwner?.destroy()
        lifecycleOwner = null
    }

    private fun updateExpanded(target: Boolean) {
        if (expanded == target) return
        cancelAutoDock()
        idleHalfHidden = false
        expanded = target
        val view = composeView ?: return
        val params = layoutParams ?: return
        val (sw, sh) = screenSize()
        if (target) {
            refreshState(forceFull = true)
            val panelW = dp(316f)
            params.x = ((sw - panelW) / 2).coerceAtLeast(dp(8f))
            params.y = ballY.coerceIn(dp(44f), (sh - dp(390f)).coerceAtLeast(dp(44f)))
        } else {
            val totalSize = dp(52f)
            val edgeX = if (dockedLeft) dp(4f) else (sw - totalSize - dp(4f)).coerceAtLeast(dp(4f))
            ballX = edgeX
            params.x = edgeX
            params.y = ballY.coerceIn(dp(44f), (sh - dp(96f)).coerceAtLeast(dp(44f)))
            scheduleAutoDock()
        }
        try { windowManager?.updateViewLayout(view, params) } catch (_: Throwable) { }
    }

    private fun moveBy(dx: Float, dy: Float) {
        cancelAutoDock()
        if (idleHalfHidden) idleHalfHidden = false
        val view = composeView ?: return
        val params = layoutParams ?: return
        val (sw, sh) = screenSize()
        val maxW = if (expanded) dp(316f) else dp(52f)
        val maxH = if (expanded) dp(120f) else dp(60f)
        params.x = (params.x + dx.roundToInt()).coerceIn(-dp(24f), (sw - maxW + dp(24f)).coerceAtLeast(0))
        params.y = (params.y + dy.roundToInt()).coerceIn(dp(24f), (sh - maxH).coerceAtLeast(dp(24f)))
        if (!expanded) {
            ballX = params.x
            ballY = params.y
        } else {
            ballY = params.y
        }
        try { windowManager?.updateViewLayout(view, params) } catch (_: Throwable) { }
    }

    private fun snapBallToEdge() {
        if (expanded) return
        val params = layoutParams ?: return
        val (sw, _) = screenSize()
        val totalSize = dp(52f)
        dockedLeft = params.x + totalSize / 2 < sw / 2
        val targetX = if (dockedLeft) dp(4f) else (sw - totalSize - dp(4f)).coerceAtLeast(dp(4f))
        ballX = targetX
        ballY = params.y
        idleHalfHidden = false
        animateBallX(targetX, 180L)
        scheduleAutoDock()
    }

    private fun openMainApp() {
        val ctx = appContext ?: return
        updateExpanded(false)
        try {
            val intent = Intent(ctx, MainActivity::class.java).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
            }
            ctx.startActivity(intent)
        } catch (_: Throwable) { }
    }

    private fun openPresetTasks(name: String) {
        val ctx = appContext ?: return
        val session = (ctx as? OasApp)?.session ?: return
        val prefs = ctx.getSharedPreferences("MainActivity", 0)
        val current = prefs.getString("activePreset", "android") ?: "android"
        if (name != current && session.taskActive.get()) {
            session.update("请先停止当前任务再切换配置")
            return
        }
        // Never allow stale tasks from another preset to remain clickable while loading.
        if (uiState.tasksPreset != name) {
            uiState = uiState.copy(preset = name, tasks = emptyList(), tasksPreset = "", tasksLoading = true)
        } else {
            uiState = uiState.copy(preset = name, tasksLoading = true)
        }
        viewingTasks = true
        loadTasksAsync(name, current)
    }

    /** Chinese label for a live running task, so the subtitle matches "待运行 · 中文名". */
    private fun overlayTaskLabel(ctx: Context, preset: String, id: String): String {
        if (id.isBlank()) return ""
        val raw = ctx.getSharedPreferences("MainActivity", 0).getTaskSummary(preset) ?: return id
        return try {
            val arr = JSONArray(raw)
            for (i in 0 until arr.length()) {
                val obj = arr.getJSONObject(i)
                if (obj.optString("id") == id) return obj.optString("label").ifBlank { id }
            }
            id
        } catch (_: Throwable) { id }
    }

    private fun parseOverlayTasks(raw: String, preset: String, runningPreset: String, runActive: Boolean, frame: String): List<OverlayTask> {
        val arr = JSONArray(raw)
        val nowStr = java.text.SimpleDateFormat("yyyy-MM-dd HH:mm:ss", java.util.Locale.US).format(java.util.Date())
        val snapshot = com.oas.android.engine.ScriptSnapshot.parse(frame)
        val result = mutableListOf<OverlayTask>()
        for (i in 0 until arr.length()) {
            val obj = arr.getJSONObject(i)
            if (!obj.optBoolean("enabled") || !obj.optBoolean("hasScheduler")) continue
            val id = obj.optString("id")
            val nextRun = com.oas.android.engine.ScriptSnapshot.time(snapshot.times[id] ?: obj.optString("nextRun", ""))
            // ScriptState (taskActive) plus the live frame are the only authorities.
            // Same field OASX uses: the frame's `running` slot.
            // Only the config :script was started for can have a running task. Without the
            // preset check, same-named tasks of the config on screen were marked 运行中.
            val running = runActive && preset == runningPreset && id == snapshot.runningTask
            val due = runActive && !running && (nextRun.isEmpty() || nextRun <= nowStr)
            result.add(
                OverlayTask(
                    id = id,
                    label = obj.optString("label").ifBlank { id },
                    nextRun = nextRun,
                    running = running,
                    due = due
                )
            )
        }
        return result.sortedWith(
            compareByDescending<OverlayTask> { it.running }
                .thenByDescending { it.due }
                .thenBy { it.nextRun.ifEmpty { "9999-99-99 99:99:99" } }
        )
    }

    /** Dashboard rows for the overlay: catalog metadata + the scheduler frame. */
    private fun overlayDashboard(engine: com.oas.android.engine.ConfigEngineClient, presetName: String): String {
        val session = (appContext as? OasApp)?.session
        val live = session?.scheduleSnapshot ?: ""
        val runActive = session != null && session.taskActive.get() && session.runningPreset == presetName
        val frame = if (runActive && live.isNotBlank()) live else engine.call("schedule_view", presetName).toString()
        return TaskDashboard.rows(engine.call("task_catalog").toString(), frame, runActive).toString()
    }

    private fun loadTasksAsync(presetName: String, previous: String) {
        val ctx = appContext ?: return
        val session = (ctx as? OasApp)?.session ?: return
        val loadId = ++taskLoadId
        taskExecutor.submit {
            try {
                val prefs = ctx.getSharedPreferences("MainActivity", 0)
                val engine = configEngine(ctx)
                val owner = presetName
                // Same rows OASX derives: catalog metadata + scheduler frame (live while
                // running, backend-computed queue while idle).
                val raw = overlayDashboard(engine, presetName)
                val presetsRaw = engine.call("list_presets", presetName).toString()
                val parsed = parseOverlayTasks(raw, presetName, session.runningPreset, session.taskActive.get(), session.scheduleSnapshot)
                main.post {
                    if (loadId == taskLoadId) {
                        val current = prefs.getString("activePreset", "android") ?: "android"
                        if (current == owner || (current == previous && !session.taskActive.get())) {
                            prefs.edit().putString("activePreset", owner).putTaskSummary(owner, raw)
                                .putString("presetSummary", presetsRaw).apply()
                            uiState = uiState.copy(preset = owner, tasks = parsed, tasksPreset = owner, tasksLoading = false)
                            if (current != owner) session.notifyStateChanged()
                        } else {
                            uiState = uiState.copy(tasksLoading = false)
                            refreshState()
                        }
                    }
                }
            } catch (e: Throwable) {
                main.post {
                    if (loadId == taskLoadId) {
                        uiState = uiState.copy(tasksLoading = false)
                        refreshState()
                        session.update("读取任务列表失败：" + (e.message ?: "未知错误"))
                    }
                }
            }
        }
    }

    private fun quickScheduleTask(presetName: String, taskId: String, runNow: Boolean) {
        val ctx = appContext ?: return
        val session = (ctx as? OasApp)?.session ?: return
        val prefs = ctx.getSharedPreferences("MainActivity", 0)
        // Was one silent return for all three: the chip just looked dead.
        if (uiState.busyTaskId != null) { session.update("上一项调度还在提交，请稍候"); return }
        if (uiState.tasksLoading) { session.update("任务列表还在加载，请稍候"); return }
        if (uiState.tasksPreset != presetName || prefs.getString("activePreset", "android") != presetName) {
            session.update("预设已切换，请重新打开任务列表"); return
        }
        uiState = uiState.copy(busyTaskId = taskId)
        taskExecutor.submit {
            try {
                val engine = configEngine(ctx)
                val api = OasApi(engine)
                if (runNow) {
                    // OASX quickScheduleTask(runNow: true) -> putScriptArg scheduler.next_run = now - 1 day
                    val target = java.time.LocalDateTime.now().withNano(0).minusDays(1)
                        .format(java.time.format.DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss"))
                    api.putScriptArg(presetName, taskId, "scheduler", "next_run", "date_time", target)
                } else {
                    // OASX quickScheduleTask(runNow: false) -> PUT /{script}/{task}/sync_next_run
                    api.syncScriptTaskNextRun(presetName, taskId, "")
                }
                val raw = overlayDashboard(engine, presetName)
                val parsed = parseOverlayTasks(raw, presetName, session.runningPreset, session.taskActive.get(), session.scheduleSnapshot)
                main.post {
                    prefs.edit().putTaskSummary(presetName, raw).apply()
                    if (prefs.getString("activePreset", "android") == presetName && uiState.preset == presetName) {
                        uiState = uiState.copy(tasks = parsed, tasksPreset = presetName, busyTaskId = null)
                    } else {
                        uiState = uiState.copy(busyTaskId = null)
                    }
                    // A running scheduler only re-reads the file when it idles, so the
                    // new time takes effect after the current task, exactly like desktop.
                    val done = if (runNow) "已设为立即运行" else "已设为等待中"
                    session.update(if (session.taskActive.get()) "$done（当前任务结束后生效）" else done)
                    session.notifyStateChanged()
                }
            } catch (e: Throwable) {
                main.post { uiState = uiState.copy(busyTaskId = null) }
                session.update("调度操作失败：" + (e.message ?: "未知错误"))
            }
        }
    }

    private fun handleToggleRun() {
        val ctx = appContext ?: return
        val session = (ctx as? OasApp)?.session ?: return
        if (session.taskActive.get()) {
            if (stoppingLocal) return
            stoppingLocal = true
            session.update("正在停止任务…")
            ctx.stopService(Intent(ctx, MonitorService::class.java))
        } else {
            if (uiState.tasksLoading) {
                session.update("请等待配置加载")
                return
            }
            val prefs = ctx.getSharedPreferences("MainActivity", 0)
            val pkg = prefs.getString("package", "com.netease.onmyoji") ?: "com.netease.onmyoji"
            val preset = prefs.getString("activePreset", "android") ?: "android"
            val isPrimary = prefs.getBoolean("primaryMode", session.primaryMode)
            try {
                ctx.startForegroundService(
                    Intent(ctx, MonitorService::class.java)
                        .setAction("engine-schedule")
                        .putExtra("package", pkg)
                        .putExtra("preset", preset)
                )
                session.update("正在启动配置：$preset …")
                if (isPrimary) collapse(halfHideImmediately = true)
            } catch (e: Throwable) {
                session.update("悬浮窗启动失败：" + (e.message ?: "未知错误"))
            }
        }
        refreshState()
    }

    private fun loadPresets(ctx: Context, activeName: String, runningPreset: String, runActive: Boolean, frame: String): List<OverlayPreset> {
        val byName = linkedMapOf<String, OverlayPreset>()
        val prefs = ctx.getSharedPreferences("MainActivity", 0)
        val cached = prefs.getString("presetSummary", null)
        // ScriptState (taskActive) plus the live frame are the only authorities;
        // presetSummary's disk-time based preview is informational only.
        val liveRunning = com.oas.android.engine.ScriptSnapshot.parse(frame).runningTask
        val runningTitle = if (runActive && liveRunning.isNotBlank()) overlayTaskLabel(ctx, runningPreset, liveRunning) else ""
        if (!cached.isNullOrBlank()) {
            try {
                val arr = JSONArray(cached)
                for (i in 0 until arr.length()) {
                    val obj = arr.getJSONObject(i)
                    val name = obj.optString("name").trim()
                    if (name.isEmpty()) continue
                    val preview = obj.optJSONObject("preview")
                    val title = preview?.optString("title").orEmpty()
                    val type = preview?.optString("type").orEmpty()
                    val sub = when {
                        runActive && name == runningPreset -> if (runningTitle.isNotBlank()) "运行中 · $runningTitle" else "运行中"
                        type == "pending" && title.isNotBlank() -> "待运行 · $title"
                        type == "waiting" && title.isNotBlank() -> "等待中 · $title"
                        else -> ""
                    }
                    byName[name] = OverlayPreset(name, sub)
                }
            } catch (_: Throwable) { }
        }
        val configDir = File(ctx.filesDir, "oas-engine/config")
        configDir.listFiles()?.forEach { file ->
            // template 是 OAS 的模板，android-audit 是引擎自检用的私有预设（bootstrap._RESERVED_PRESETS），
            // 都不该出现在用户的配置列里。
            if (file.isFile && file.name.endsWith(".json") && file.name.removeSuffix(".json") !in OVERLAY_RESERVED_PRESETS) {
                val name = file.name.removeSuffix(".json")
                if (name.isNotBlank() && name !in byName) {
                    byName[name] = OverlayPreset(name)
                }
            }
        }
        if (activeName.isNotBlank() && activeName !in byName) {
            byName[activeName] = OverlayPreset(activeName)
        }
        return byName.values.toList()
    }

    private fun refreshState(forceFull: Boolean = false) {
        val ctx = appContext ?: return
        val session = (ctx as? OasApp)?.session ?: return
        val active = session.taskActive.get()
        if (!active) stoppingLocal = false
        val prefs = ctx.getSharedPreferences("MainActivity", 0)
        val appearance = prefs.getString("appearance", "system") ?: "system"
        val connected = session.bridge != null
        // When collapsed to the edge ball, skip JSON parsing, directory scans, and log copying.
        if (!expanded && !forceFull) {
            if (uiState.active != active || uiState.stopping != stoppingLocal || uiState.connected != connected || uiState.appearance != appearance) {
                uiState = uiState.copy(
                    appearance = appearance,
                    active = active,
                    stopping = stoppingLocal,
                    connected = connected
                )
            }
            return
        }
        val activePreset = if (uiState.tasksLoading) uiState.preset
            else prefs.getString("activePreset", "android") ?: "android"
        val cachedTasks = prefs.getTaskSummary(activePreset)
        val (parsedTasks, resolvedTasksPreset) = when {
            !cachedTasks.isNullOrBlank() -> try {
                parseOverlayTasks(cachedTasks, activePreset, session.runningPreset, active, session.scheduleSnapshot) to activePreset
            } catch (_: Throwable) {
                if (uiState.tasksPreset == activePreset) uiState.tasks to activePreset else emptyList<OverlayTask>() to ""
            }
            uiState.tasksPreset == activePreset -> uiState.tasks to activePreset
            else -> emptyList<OverlayTask>() to ""
        }
        uiState = uiState.copy(
            appearance = appearance,
            preset = activePreset,
            presets = if (selectedTab == OverlayTab.CONFIG || forceFull) loadPresets(ctx, activePreset, session.runningPreset, active, session.scheduleSnapshot) else uiState.presets,
            tasks = parsedTasks,
            tasksPreset = resolvedTasksPreset,
            isPrimary = prefs.getBoolean("primaryMode", session.primaryMode),
            active = active,
            stopping = stoppingLocal,
            connected = connected,
            message = session.message,
            logs = if (selectedTab == OverlayTab.LOG || forceFull) session.recentLogsSnapshot().takeLast(60) else uiState.logs
        )
    }
}
