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

data class TaskItem(val id: String, val title: String, val enabled: Boolean, val runnable: Boolean,
    val deferred: Boolean, val schedulable: Boolean, val nextRun: String,
    val groupId: String, val category: String, val running: Boolean, val preset: String)

data class PresetItem(val name: String, val active: Boolean, val running: Boolean,
    val previewType: String, val previewId: String, val previewTitle: String, val previewTime: String)

data class ErrorLogItem(val id: String, val timeText: String, val config: String,
    val task: String, val taskLabel: String, val summary: String, val imageCount: Int)

data class ErrorLogDetail(val item: ErrorLogItem, val logText: String, val imagePaths: List<String>)

data class StatsTaskRun(val startTime: String, val endTime: String, val durationSeconds: Double, val battleCount: Int, val battleAvgDurationSeconds: Double)
data class StatsTaskSummary(val taskName: String, val runCount: Int, val totalDurationSeconds: Double, val battleCount: Int, val battleAvgDurationSeconds: Double, val runs: List<StatsTaskRun>)
data class StatsDayData(val scriptName: String, val date: String, val totalRuntimeSeconds: Double, val totalTaskRunCount: Int, val totalBattleCount: Int, val tasks: List<StatsTaskSummary>)

enum class ShizukuStage { NOT_INSTALLED, NOT_RUNNING, ACTIVATED_OFFLINE, NEED_AUTH, READY, CONNECTED }

/** UI adapter only: settings and task decisions continue to belong to the OAS engine. */
class OasController(private val activity: Activity) {
    val session = (activity.application as OasApp).session
    private val preferences = activity.getSharedPreferences("MainActivity", 0)
    private val executor = Executors.newSingleThreadExecutor()
    // Stream loops run on their own threads so a slow Binder poll never blocks task/schedule writes.
    private val logStreamExecutor = Executors.newSingleThreadExecutor()
    private val statsStreamExecutor = Executors.newSingleThreadExecutor()
    private var disposed = false
    private var refreshQueued = false
    var tasks by mutableStateOf<List<TaskItem>>(emptyList()); private set
    var loading by mutableStateOf(false); private set
    var error by mutableStateOf(""); private set
    var message by mutableStateOf(session.message); private set
    var logLines by mutableStateOf<List<String>>(emptyList()); private set
    /**
     * Last quick action per task id ("run" / "wait"), used only to tint the row icons.
     * Mirrors OASX's _appliedActions: a UI marker that says "you just did this", cleared
     * when the run stops or when the same task gets a different edit.
     */
    var appliedActions by mutableStateOf<Map<String, String>>(emptyMap()); private set
    /** Last snapshot copied out of DeviceSession.recentLogs; guards against re-setting state. */
    private var sessionLogs: List<String> = emptyList()
    var active by mutableStateOf(session.taskActive.get()); private set
    /** Config the running :script belongs to; blank when nothing runs. */
    val runningPreset: String get() = session.runningPreset
    /** True when a task runs, but under a different config than the one on screen. */
    val runningElsewhere: Boolean get() = active && runningPreset.isNotBlank() && runningPreset != activePreset
    var stopping by mutableStateOf(false); private set
    var connected by mutableStateOf(session.bridge != null); private set
    // Refreshed off the main thread: probing 127.0.0.1 with a socket on the UI thread throws.
    @Volatile private var shizukuActivated = false
    var shizukuStage by mutableStateOf(detectShizukuStage()); private set
    var shizukuBinding by mutableStateOf(session.binding); private set
    var environmentReady by mutableStateOf(false); private set
    var screenLabel by mutableStateOf("未创建"); private set
    private var knownBridge: android.os.IBinder? = null
    private var knownStateVersion = -1
    var busy by mutableStateOf(false); private set
    var editorBusy by mutableStateOf(false); private set
    var systemBusy by mutableStateOf(false); private set
    var systemInfo by mutableStateOf(JSONObject()); private set
    /** Persisted total of display-drift rescues, survives app restarts for multi-day runs. */
    private val rescueBaseAtStart = run {
        // The previous process left its live counter behind; fold it into the base now so a
        // restart between two observations cannot swallow the rescues it recovered.
        val base = preferences.getInt("rescueBase", 0) + preferences.getInt("rescueLive", 0)
        preferences.edit().putInt("rescueBase", base).putInt("rescueLive", 0).commit()
        base
    }
    var rescueCount by mutableStateOf(rescueBaseAtStart); private set
    private var rescueSeen = 0
    var keepAwake by mutableStateOf(preferences.getBoolean("keepAwake",true)); private set
    var autoPanelOff by mutableStateOf(preferences.getBoolean("autoPanelOff",false)); private set
    var autoMute by mutableStateOf(preferences.getBoolean("autoMute",false)); private set
    var fpsEnabled by mutableStateOf(preferences.getBoolean("fpsEnabled",true)); private set
    var floatingBallEnabled by mutableStateOf(preferences.getBoolean("floatingBallEnabled", true)); private set
    var floatingBallVisible by mutableStateOf(com.oas.android.FloatingOverlayController.isShowing()); private set
    var overlayGranted by mutableStateOf(com.oas.android.FloatingOverlayController.canDrawOverlays(activity)); private set
    private var autoShownOverlayOnce = false
    private val overlayListener = Runnable { ui { floatingBallVisible = com.oas.android.FloatingOverlayController.isShowing() } }
    var captureFps by mutableIntStateOf(DeviceSession.clampCaptureFps(preferences.getInt("captureFps",30))); private set
    var previewFps by mutableIntStateOf(DeviceSession.clampPreviewFps(preferences.getInt("previewFps",30))); private set
    var gameMuted by mutableStateOf(false); private set
    private var refreshingSystem=false
    var pending by mutableStateOf(setOf<String>()); private set
    var bulkMode by mutableStateOf("none"); private set
    var deviceEpoch by mutableIntStateOf(0); private set
    /** GET /{script}/{task}/args result for the open parameter panel. */
    var argGroups by mutableStateOf<Map<String, List<com.oas.android.api.OasArgument>>>(emptyMap()); private set
    var editorRevision by mutableIntStateOf(0); private set
    var labels by mutableStateOf(JSONObject()); private set
    var editorError by mutableStateOf(""); private set
    var editing by mutableStateOf(""); private set
    private var editorPreset = ""
    var mode by mutableStateOf(preferences.getBoolean("primaryMode", session.primaryMode)); private set
    var dpi by mutableIntStateOf(preferences.getInt("dpi", 240)); private set
    var appearance by mutableStateOf(preferences.getString("appearance", "system") ?: "system"); private set
    var gamePackage by mutableStateOf(savedPackage()); private set
    var activePreset by mutableStateOf(preferences.getString("activePreset", "android") ?: "android"); private set
    var presets by mutableStateOf<List<PresetItem>>(emptyList()); private set
    var presetBusy by mutableStateOf(false); private set
    var errorLogs by mutableStateOf<List<ErrorLogItem>>(emptyList()); private set
    var selectedError by mutableStateOf<ErrorLogDetail?>(null); private set
    var errorLogsLoading by mutableStateOf(false); private set
    /** Error meta (task label / summary) keyed by error dir id; refreshed with the list. */
    @Volatile private var errorMetaCache: Map<String, OasErrorLogMeta> = emptyMap()
    var statsDates by mutableStateOf<List<String>>(emptyList()); private set
    var statsSelectedDate by mutableStateOf(""); private set
    var statsDay by mutableStateOf<StatsDayData?>(null); private set
    /** Previous day, drawn as the comparison track under today's hours. */
    var statsCompareDay by mutableStateOf<StatsDayData?>(null); private set
    var statsLoading by mutableStateOf(false); private set
    var statsError by mutableStateOf(""); private set
    // Assets / income tab, mirrors OASX HomeIncomeController state.
    var incomeDates by mutableStateOf<List<String>>(emptyList()); private set
    var incomeSelectedDate by mutableStateOf(""); private set
    var incomeDay by mutableStateOf<OasIncomeDay?>(null); private set
    var incomeDatesLoading by mutableStateOf(false); private set
    var incomeDayLoading by mutableStateOf(false); private set
    var incomeError by mutableStateOf(""); private set
    var incomeTrendField by mutableStateOf(""); private set
    var incomeTrendHistory by mutableStateOf<OasIncomeHistory?>(null); private set
    var incomeTrendLoading by mutableStateOf(false); private set
    var incomeTrendError by mutableStateOf(""); private set
    private var incomeBindingRevision = 0
    private var incomeDayRequestId = 0
    private var incomeTrendRequestId = 0
    private var incomeBoundScript = ""
    var localRuntimeVersion by mutableStateOf(RuntimeUpdater.localRuntimeInfo(activity).version); private set
    var updateManifestUrl by mutableStateOf(preferences.getString("updateManifestUrl", RuntimeUpdater.DEFAULT_MANIFEST_URL) ?: RuntimeUpdater.DEFAULT_MANIFEST_URL); private set
    var updateMirrorPrefix by mutableStateOf(preferences.getString("updateMirrorPrefix", "") ?: ""); private set
    var remoteUpdate by mutableStateOf<RemoteUpdateInfo?>(null); private set
    var updateBusy by mutableStateOf(false); private set
    var updateProgress by mutableFloatStateOf(0f); private set
    var updateStatus by mutableStateOf(""); private set
    var updateNeedsRestart by mutableStateOf(false); private set
    var apkInstalling by mutableStateOf(false); private set
    var apkProgress by mutableFloatStateOf(0f); private set
    var apkStatus by mutableStateOf(""); private set
    var capturingScreenshot by mutableStateOf(false); private set
    var exportingErrorMarkdown by mutableStateOf(false); private set
    var lastResult by mutableStateOf(activity.getSharedPreferences("task_records", 0).getString("last", "") ?: ""); private set
    var onPickJsonFile: (((String, String) -> Unit) -> Unit)? = null
    var onSaveJsonFile: ((String, ByteArray) -> Unit)? = null
    var onSaveMarkdownFile: ((String, ByteArray) -> Unit)? = null
    private val listener = Runnable { sync() }

    init {
        session.addListener(listener)
        com.oas.android.FloatingOverlayController.addVisibilityListener(overlayListener)
        tasks = cachedTasks(activePreset)
        val cachedPresets = preferences.getString("presetSummary", null)
        presets = try {
            if(cachedPresets != null) parsePresets(cachedPresets).ifEmpty {
                listOf(PresetItem(activePreset, active = true, running = false, previewType = "none", previewId = "", previewTitle = "", previewTime = ""))
            } else {
                listOf(PresetItem(activePreset, active = true, running = false, previewType = "none", previewId = "", previewTitle = "", previewTime = ""))
            }
        } catch(_: Exception) {
            listOf(PresetItem(activePreset, active = true, running = false, previewType = "none", previewId = "", previewTitle = "", previewTime = ""))
        }
    }

    private fun ui(action: () -> Unit) { activity.runOnUiThread { if(!disposed) action() } }
    // Config I/O must go through :config. Calling TaskEngine.initialize() here started a
    // second interpreter in the UI process: every schedule edit wrote the file from a
    // different process than the one that computes the queue, so the running scheduler
    // never learned about it.
    private val configEngine by lazy { com.oas.android.engine.ConfigEngineClient(activity) }
    private fun engine(): com.oas.android.engine.ConfigEngineClient = configEngine
    // Contract layer (docs/oasx-contract.md): routes go through oas_call on the same engine.
    private val oasApi by lazy { com.oas.android.api.OasApi(configEngine) }
    private fun selectedPreset() = preferences.getString("activePreset", "android") ?: "android"
    private fun cachedTasks(preset: String) =
        runCatching { preferences.getTaskSummary(preset)?.let { parseTasks(it, preset) } }.getOrNull().orEmpty()

    private fun syncSelectedPreset() {
        val selected = selectedPreset()
        if (selected == activePreset) return
        activePreset = selected
        tasks = cachedTasks(selected)
        // Log/stats streams are bound to one script; switching presets drops the old binding.
        stopHistoryStream()
        stopStatisticsStream()
        historyLines = emptyList()
        historyLineKeys.clear()
        historyOlderCursor = null
        historyHasOlder = false
        historyLiveCursor = null
        historyStreamError = ""
    }

    private fun displayTasks(preset: String, values: List<TaskItem>) {
        if (selectedPreset() == preset) {
            activePreset = preset
            // parseTasks already dropped run flags when no run is active.
            tasks = values
        }
    }
    private fun parsePresets(raw: String): List<PresetItem> {
        val values = JSONArray(raw)
        // ScriptState is owned by the main process (desktop ScriptProcess.start/stop).
        val runActive = session.taskActive.get()
        val runningPreset = session.runningPreset
        return (0 until values.length()).map { index ->
            val item = values.getJSONObject(index)
            val preview = item.optJSONObject("preview") ?: JSONObject()
            val name = item.getString("name")
            PresetItem(
                name = name,
                active = item.optBoolean("active"),
                running = runActive && name == runningPreset,
                previewType = preview.optString("type", "none"),
                previewId = preview.optString("id", ""),
                previewTitle = preview.optString("title", ""),
                previewTime = preview.optString("time", "")
            )
        }
    }
    private fun parseTasks(raw: String, preset: String): List<TaskItem> {
        val values = JSONArray(raw)
        // The dashboard is a disk read; running state comes only from the live frame.
        return (0 until values.length()).map { index ->
            val item = values.getJSONObject(index)
            TaskItem(item.getString("id"), item.getString("label"), item.optBoolean("enabled"),
                item.optBoolean("runnable"), item.optBoolean("deferred"), item.optBoolean("hasScheduler"), item.optString("nextRun", ""),
                item.getString("groupId"), item.getString("groupLabel"), false, preset)
        }
    }
    /**
     * Overlay the live scheduler frame pushed from :script onto the DB-backed list.
     * Frame shape (identical to OASX's schedule message):
     * {"running":{"name","next_run"},"pending":[{"name","next_run"}],"waiting":[...]}
     * Only nextRun/running are taken; labels/enabled stay DB-authoritative.
     */
    /**
     * Static catalog metadata (menu placement + runnable/deferred/hasScheduler flags),
     * fetched once per controller: it only changes with the runtime pack.
     */
    @Volatile private var taskCatalogCache: String? = null
    private fun taskCatalog(module: com.oas.android.engine.ConfigEngineClient): String =
        taskCatalogCache ?: module.call("task_catalog").toString().also { taskCatalogCache = it }

    /**
     * Scheduler frame, same shape OASX receives over WS: while this preset runs the
     * live `{schedule}` frame pushed by :script; otherwise the queue the backend
     * computes from disk (OAS `get_schedule_data`, Android adapter `schedule_view`).
     */
    private fun scheduleFrame(module: com.oas.android.engine.ConfigEngineClient, preset: String): String {
        val live = session.scheduleSnapshot
        return if(session.taskActive.get() && preset == session.runningPreset && live.isNotBlank()) live
            else module.call("schedule_view", preset).toString()
    }

    /** Dashboard rows built like OASX: catalog metadata + schedule frame (never config state). */
    private fun dashboardRaw(preset: String): String {
        val module = engine()
        val runActive = session.taskActive.get() && preset == session.runningPreset
        return TaskDashboard.rows(taskCatalog(module), scheduleFrame(module, preset), runActive).toString()
    }

    /** Preset list + dashboard rows for one preset (replaces the old backend preset_bundle). */
    private fun loadPresetBundle(preset: String): JSONObject {
        val module = engine()
        val presetsRaw = module.call("list_presets", preset).toString()
        val dashRaw = dashboardRaw(preset)
        return JSONObject().put("active", preset)
            .put("presets", JSONArray(presetsRaw))
            .put("dashboard", JSONArray(dashRaw))
    }
    fun sync() {
        val wasActive = active
        // The session already keeps a bounded log of every line (DeviceSession.recentLogs).
        // This used to read only `message`, i.e. the newest line: whenever :script logged
        // faster than the UI recomposed, everything in between was dropped.
        val latestLogs = session.recentLogsSnapshot()
        if(latestLogs != sessionLogs) {
            sessionLogs = latestLogs
            logLines = latestLogs.takeLast(200)
        }
        message = session.message; active = session.taskActive.get() && !busy; connected = session.bridge != null
        syncSelectedPreset()
        shizukuStage = detectShizukuStage(); shizukuBinding = session.binding
        val binder = session.bridge?.asBinder()
        if(binder != knownBridge) { knownBridge = binder; deviceEpoch++; refreshDeviceStatus() }
        lastResult = activity.getSharedPreferences("task_records", 0).getString("last", "") ?: ""
        val ver = session.stateVersion.get()
        if(ver != knownStateVersion) {
            knownStateVersion = ver
            refresh()
        }
        if(wasActive && !active) {
            refresh(); refreshDeviceStatus()
            // Same rule as OASX: once a run ends (or is cancelled) the "you just did this"
            // marks no longer describe anything.
            appliedActions = emptyMap()
        }
    }
    fun refresh() {
        syncWithoutRefresh()
        syncSelectedPreset()
        if(loading) { refreshQueued = true; return }
        val preset = activePreset
        loading = true; error = ""
        executor.submit {
            try {
                val module = engine()
                // Same data OASX consumes: catalog from the menu metadata, enabled /
                // next_run / running only from the scheduler frame (live WS-equivalent
                // frame while running, backend-computed queue while idle).
                val owner = preset
                val raw = dashboardRaw(preset)
                val presetsRaw = module.call("list_presets", preset).toString()
                val values = parseTasks(raw, owner)
                val presetList = parsePresets(presetsRaw).map { it.copy(active = it.name == owner) }
                val translations = JSONObject(module.call("labels").toString())
                ui {
                    if (owner == selectedPreset()) {
                        preferences.edit().putTaskSummary(owner, raw).putString("presetSummary", presetsRaw).apply()
                        displayTasks(owner, values)
                        presets = presetList
                        labels = translations
                    }
                    finishRefresh()
                }
            } catch(problem: Throwable) {
                ui {
                    if (preset == selectedPreset()) error = problem.message ?: "任务加载失败"
                    finishRefresh()
                }
            }
        }
    }
    private fun finishRefresh() {
        loading = false
        if (refreshQueued) {
            refreshQueued = false
            refresh()
        }
    }
    fun selectPreset(name: String, onDone: () -> Unit = {}) {
        if(active || presetBusy) { if(name == activePreset) onDone(); return }
        if(name == activePreset && presets.any { it.name == name && it.active }) { onDone(); return }
        val previous = selectedPreset()
        presetBusy = true
        executor.submit {
            try {
                if(session.taskActive.get()) error("任务运行中，请先停止再切换预设")
                val res = loadPresetBundle(name)
                applyPresetBundle(res, previous) { selected -> if(selected) onDone() }
            } catch(problem: Throwable) { ui { presetBusy = false; notify(problem.message ?: "切换预设失败") } }
        }
    }
    fun suggestPresetName(): String {
        val used = presets.map { it.name }.toSet()
        var i = 1
        while("oas$i" in used) i++
        return "oas$i"
    }

    fun createPreset(name: String, source: String?, importJson: String?, onCreated: (String) -> Unit) {
        if(active || presetBusy) return
        val previous = selectedPreset()
        presetBusy = true
        executor.submit {
            try {
                if(session.taskActive.get()) error("任务运行中，请先停止再新建预设")
                // POST /config/import for JSON text, otherwise POST /config_copy?file=&template=
                if(!importJson.isNullOrBlank()) {
                    oasApi.importConfig(name, importJson)
                } else if(!source.isNullOrBlank() && source != "__template__") {
                    oasApi.configCopy(name, source)
                } else {
                    oasApi.configCopy(name, "template")
                }
                val res = loadPresetBundle(name)
                applyPresetBundle(res, previous) { selected ->
                    notify("已创建预设：$name")
                    if(selected) onCreated(name)
                }
            } catch(problem: Throwable) { ui { presetBusy = false; notify(problem.message ?: "新建预设失败") } }
        }
    }
    fun renamePreset(oldName: String, newName: String, onDone: () -> Unit = {}) {
        if(active || presetBusy) return
        val previous = selectedPreset()
        presetBusy = true
        executor.submit {
            try {
                if(session.taskActive.get()) error("任务运行中，请先停止再重命名")
                // PUT /config?old_name=&new_name=
                if(!oasApi.renameConfig(oldName, newName)) error("重命名失败")
                val selected = if(previous == oldName) newName else previous
                val res = loadPresetBundle(selected)
                applyPresetBundle(res, previous, oldName) { notify("已重命名为 $newName"); onDone() }
            } catch(problem: Throwable) { ui { presetBusy = false; notify(problem.message ?: "重命名失败") } }
        }
    }
    fun deletePreset(name: String) {
        if(active || presetBusy) return
        val previous = selectedPreset()
        presetBusy = true
        executor.submit {
            try {
                if(session.taskActive.get()) error("任务运行中，请先停止再删除")
                // DELETE /config?name=
                oasApi.deleteConfig(name)
                val remaining = oasApi.getConfigList()
                val selected = if(previous == name) remaining.firstOrNull() ?: "android" else previous
                val res = loadPresetBundle(selected)
                applyPresetBundle(res, previous, name) { notify("已删除预设：$name") }
            } catch(problem: Throwable) { ui { presetBusy = false; notify(problem.message ?: "删除失败") } }
        }
    }
    fun exportPreset(name: String) {
        executor.submit {
            try {
                // GET /config/export?name= (redacted JSON text)
                val jsonText = oasApi.exportConfig(name)
                val bytes = jsonText.toByteArray(Charsets.UTF_8)
                ui {
                    val saver = onSaveJsonFile
                    if(saver != null) saver("$name.json", bytes) else notify("当前不支持导出文件")
                }
            } catch(problem: Throwable) { ui { notify(problem.message ?: "导出失败") } }
        }
    }
    fun importTaskJson(taskId: String, jsonText: String) {
        if(editorBusy) return
        val preset = editorPreset
        editorBusy = true; editorError = ""
        executor.submit {
            try {
                // POST /config/task/import (OAS ConfigManager.import_task_json)
                val result = oasApi.importTaskJson(preset, taskId, jsonText = jsonText)
                val groups = oasApi.getScriptTask(preset, taskId)
                val translations = JSONObject(engine().call("labels").toString())
                ui {
                    if(editing == taskId && editorPreset == preset) {
                        argGroups = groups; editorRevision++
                    }
                    labels = translations; editorBusy = false
                    notify(if(result.updated) "任务配置已导入" else "任务配置已导入（覆盖）")
                    refresh()
                }
            } catch(problem: Throwable) { ui { editorBusy = false; notify(problem.message ?: "导入失败") } }
        }
    }
    fun exportTaskJson(taskId: String, copyOnly: Boolean) {
        val preset = editorPreset
        executor.submit {
            try {
                // GET /config/task/export (redacted JSON text)
                val jsonText = oasApi.exportTaskJson(preset, taskId)
                ui {
                    if(copyOnly) {
                        val cm = activity.getSystemService(android.content.ClipboardManager::class.java)
                        cm?.setPrimaryClip(android.content.ClipData.newPlainText(taskId, jsonText))
                        notify("已复制 $taskId JSON")
                    } else {
                        val saver = onSaveJsonFile
                        if(saver != null) saver("${preset}_${taskId}.json", jsonText.toByteArray(Charsets.UTF_8))
                        else notify("当前不支持导出文件")
                    }
                }
            } catch(problem: Throwable) { ui { notify(problem.message ?: "导出失败") } }
        }
    }
    private fun applyPresetBundle(res: JSONObject, previous: String, removed: String? = null, after: (Boolean) -> Unit) {
        val nextActive = res.getString("active")
        val presetsRaw = res.getJSONArray("presets").toString()
        val presetList = parsePresets(presetsRaw)
        val dashRaw = res.getJSONArray("dashboard").toString()
        val values = parseTasks(dashRaw, nextActive)
        ui {
            val current = selectedPreset()
            val selected = current == nextActive || current == removed ||
                (current == previous && !session.taskActive.get())
            val edit = preferences.edit().putString("presetSummary", presetsRaw)
            if(removed != null) edit.removeTaskSummary(removed)
            if(selected) edit.putString("activePreset", nextActive).putTaskSummary(nextActive, dashRaw)
            edit.apply()
            presets = presetList.map { it.copy(active = it.name == selectedPreset()) }
            if(selected) displayTasks(nextActive, values) else syncSelectedPreset()
            presetBusy = false
            session.notifyStateChanged()
            after(selected)
        }
    }
    private fun syncWithoutRefresh() { message = session.message; active = session.taskActive.get() && !busy; if(!active) stopping = false; connected = session.bridge != null
        // Drop the last schedule frame as soon as no run owns the scheduler: it is
        // a snapshot from a dead (or stopped) script process, and reusing it would
        // resurrect "运行中" the next time the list is drawn.
        if(!session.taskActive.get() && session.scheduleSnapshot.isNotEmpty()) session.scheduleSnapshot = ""
        shizukuStage = detectShizukuStage(); shizukuBinding = session.binding
        val binder = session.bridge?.asBinder(); if(binder != knownBridge) {
            knownBridge = binder; deviceEpoch++; refreshDeviceStatus()
            // A new bridge (or reconnection) invalidates any preview owner left by
            // an earlier UI session; drop it so the preview can attach again.
            val live = binder
            if(live != null) executor.submit { try { session.bridge?.clearPreviewSurface(0L) } catch(_: Throwable) { } }
        } }
    private fun refreshDeviceStatus() {
        if(session.bridge == null) { environmentReady = false; screenLabel = "等待连接"; return }
        executor.submit {
            try { val value = JSONObject(session.requireBridge().status())
                ui { environmentReady = value.optInt("displayId", -1) >= 0
                    screenLabel = if(environmentReady) "${value.optInt("width")} × ${value.optInt("height")}" else "未创建" }
            } catch(_: Throwable) { ui { environmentReady = false; screenLabel = "等待连接" } }
        }
    }
    /** OASX quick-schedule timestamps: run-now sets next_run to yesterday, wait to tomorrow. */
    private fun quickTargetTime(runNow: Boolean): String =
        (if(runNow) LocalDateTime.now().withNano(0).minusDays(1) else LocalDateTime.now().withNano(0).plusDays(1))
            .format(DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss"))

    fun setEnabled(task: TaskItem, enabled: Boolean) = mutateSchedule(task) {
        // PUT /{script}/{task}/scheduler/enable/value (OASX updateScriptTask)
        oasApi.putScriptArg(task.preset, task.id, "scheduler", "enable", "boolean", enabled)
    }
    fun quickRun(task: TaskItem) = mutateSchedule(task, "已设为立即运行", "run") {
        // OASX quickScheduleTask(runNow: true) -> updateTaskNextRun(now - 1 day)
        oasApi.putScriptArg(task.preset, task.id, "scheduler", "next_run", "date_time",
            quickTargetTime(true))
    }
    fun quickWait(task: TaskItem) = mutateSchedule(task, "已设为等待中", "wait") {
        // OASX quickScheduleTask(runNow: false) -> PUT /{script}/{task}/sync_next_run?target_dt=
        oasApi.syncScriptTaskNextRun(task.preset, task.id, "")
    }
    fun setNextRun(task: TaskItem, nextRun: String) = mutateSchedule(task, "执行时间已更新") {
        // PUT /{script}/{task}/scheduler/next_run/value (OASX updateScriptTaskNextRun)
        oasApi.putScriptArg(task.preset, task.id, "scheduler", "next_run", "date_time", nextRun)
    }
    fun bulkQuickSchedule(runNow: Boolean) {
        if(bulkMode != "none") return
        val preset = activePreset
        val targets = tasks.filter { it.enabled && it.runnable && it.schedulable && !it.running }
        bulkMode = if(runNow) "runNow" else "waitNow"
        executor.submit {
            try {
                val target = quickTargetTime(runNow)
                var failure: Throwable? = null
                for (task in targets) {
                    try {
                        if(runNow) oasApi.putScriptArg(preset, task.id, "scheduler", "next_run", "date_time", target)
                        else oasApi.syncScriptTaskNextRun(preset, task.id, "")
                    } catch (problem: Throwable) { if(failure == null) failure = problem }
                }
                val raw = dashboardRaw(preset)
                val values = parseTasks(raw, preset)
                ui {
                    preferences.edit().putTaskSummary(preset, raw).apply()
                    displayTasks(preset, values)
                    bulkMode = "none"
                    val failed = failure
                    if(failed != null) notify("部分任务调度失败：${failed.message}")
                    else notify(if(runNow) "已将启用任务全部设为立即运行" else "已将启用任务全部设为等待")
                }
            } catch(problem: Throwable) { ui { bulkMode = "none"; notify(problem.message ?: "批量调度失败") } }
        }
    }
    private fun mutateSchedule(task: TaskItem, doneText: String? = null, action: String? = null, call: () -> Unit) {
        val id = task.id
        // Was a silent return: the button just looked dead. Say why instead.
        if(task.running) { notify("「${task.title}」正在运行中，结束后才能调整"); return }
        if(id in pending) { notify("上一项调度还在提交，请稍候"); return }
        if(bulkMode != "none") { notify("批量调度进行中，请稍候"); return }
        pending = pending + id
        executor.submit {
            try {
                call()
                // Re-read the dashboard adapter so enabled/next_run reflect the write.
                val raw = dashboardRaw(task.preset)
                val values = parseTasks(raw, task.preset)
                ui {
                    preferences.edit().putTaskSummary(task.preset, raw).apply()
                    displayTasks(task.preset, values)
                    pending = pending - id
                    // Another edit on the same task replaces its marker; no action means
                    // the row no longer represents a quick run/wait.
                    appliedActions = if(action != null) appliedActions + (id to action) else appliedActions - id
                    if(doneText != null) notify(if(session.taskActive.get()) "$doneText（当前任务结束后生效）" else doneText)
                }
            } catch(problem: Throwable) { ui { pending = pending - id; notify(problem.message ?: "调度更新失败") } }
        }
    }
    fun clearLogs() {
        // Clear the source as well, otherwise the next snapshot refills the page with
        // everything that was just cleared.
        session.clearRecentLogs()
        sessionLogs = emptyList()
        logLines = emptyList()
    }

    // ---- history log: GET /logs/{script_name} cursor window + /stream live append ----
    // Binder form of the desktop SSE stream (docs/oasx-contract.md §4.2): the loop polls
    // with the previous live_cursor and applies the same ready/append/rotate/heartbeat/error
    // events, so lines append while the tab is open without a socket.
    var historyLines by mutableStateOf<List<String>>(emptyList()); private set
    var historyHasOlder by mutableStateOf(false); private set
    var historyLoading by mutableStateOf(false); private set
    var historyStreaming by mutableStateOf(false); private set
    var historyStreamError by mutableStateOf(""); private set
    private var historyOlderCursor: String? = null
    @Volatile private var historyLiveCursor: String? = null
    private var historyStreamToken = 0
    /** Dedupe keys (file:line:offset) of lines currently shown, mirrors OASX `_lineKeys`. */
    private val historyLineKeys = LinkedHashSet<String>()
    private fun rememberHistoryKey(key: String): Boolean {
        if (!historyLineKeys.add(key)) return false
        if (historyLineKeys.size > 5000) {
            val iterator = historyLineKeys.iterator()
            repeat(historyLineKeys.size - 4000) { if (iterator.hasNext()) { iterator.next(); iterator.remove() } }
        }
        return true
    }
    private fun sleepQuietly(ms: Long): Boolean = try { Thread.sleep(ms); true } catch(_: InterruptedException) { false }

    /** Opens the newest window (tail of the live log file, crossing rotated files). */
    fun openHistory() {
        val preset = activePreset
        val token = ++historyStreamToken
        historyStreaming = false
        historyStreamError = ""
        historyLoading = true
        executor.submit {
            try {
                val window = oasApi.getScriptLogWindow(preset, cursor = null, limitLines = 500, limitBytes = 262144)
                ui {
                    if (token != historyStreamToken) return@ui
                    historyLines = window.lines.map { it.text }
                    historyLineKeys.clear()
                    window.lines.forEach { historyLineKeys.add(it.key) }
                    historyOlderCursor = window.olderCursor
                    historyHasOlder = window.hasOlder && !window.reachedStart
                    historyLiveCursor = window.liveCursor.takeIf { it.isNotBlank() }
                    historyLoading = false
                    startHistoryStream(preset, token)
                }
            } catch(problem: Throwable) {
                ui {
                    if (token == historyStreamToken) {
                        historyLoading = false
                        notify(problem.message ?: "读取日志失败")
                    }
                }
            }
        }
    }

    /** Pulls the next older window upwards using `older_cursor`. */
    fun loadMoreHistory() {
        val cursor = historyOlderCursor ?: return
        if(historyLoading) return
        val preset = activePreset
        val token = historyStreamToken
        historyLoading = true
        executor.submit {
            try {
                val window = oasApi.getScriptLogWindow(preset, cursor = cursor, limitLines = 500, limitBytes = 262144)
                ui {
                    if (token == historyStreamToken) {
                        val fresh = window.lines.filter { rememberHistoryKey(it.key) }
                        historyLines = fresh.map { it.text } + historyLines
                        historyOlderCursor = window.olderCursor
                        historyHasOlder = window.hasOlder && !window.reachedStart
                    }
                    historyLoading = false
                }
            } catch(problem: Throwable) { ui { historyLoading = false; notify(problem.message ?: "读取日志失败") } }
        }
    }

    /** Stops the live log poll loop (tab closed, preset switched, screen disposed). */
    fun stopHistoryStream() {
        historyStreamToken++
        ui { historyStreaming = false }
    }

    private fun startHistoryStream(preset: String, token: Int) {
        historyStreaming = true
        logStreamExecutor.submit {
            while (!disposed && token == historyStreamToken) {
                try {
                    val poll = oasApi.pollScriptLogStream(preset, historyLiveCursor, limitLines = 500, limitBytes = 262144)
                    val appended = mutableListOf<String>()
                    val appendedKeys = mutableListOf<String>()
                    val errors = mutableListOf<String>()
                    var cursor = poll.cursor ?: historyLiveCursor
                    for (event in poll.events) {
                        val data = event.data
                        when (event.event) {
                            "ready", "heartbeat", "rotate" ->
                                data.optString("cursor").takeIf { it.isNotBlank() }?.let { cursor = it }
                            "append" -> {
                                val lines = data.optJSONArray("lines")
                                if (lines != null) for (index in 0 until lines.length()) {
                                    val line = OasLogLine.fromJson(lines.optJSONObject(index) ?: continue)
                                    appended.add(line.text)
                                    appendedKeys.add(line.key)
                                }
                                data.optString("next_cursor").takeIf { it.isNotBlank() }?.let { cursor = it }
                            }
                            "error" -> errors.add(data.optString("message").ifBlank { "日志流错误" })
                        }
                    }
                    ui {
                        if (token != historyStreamToken) return@ui
                        if (cursor != null) historyLiveCursor = cursor
                        if (appended.isNotEmpty()) {
                            val fresh = appended.filterIndexed { index, _ -> rememberHistoryKey(appendedKeys[index]) }
                            if (fresh.isNotEmpty()) {
                                historyLines = (historyLines + fresh).takeLast(HISTORY_LIVE_MAX_LINES)
                            }
                        }
                        if (errors.isNotEmpty()) {
                            historyStreamError = errors.last()
                            // Invalid/expired cursor: re-resolve the live position on the next tick.
                            historyLiveCursor = null
                        } else if (historyStreamError.isNotEmpty()) historyStreamError = ""
                    }
                } catch (problem: Throwable) {
                    ui { if (token == historyStreamToken) historyStreamError = problem.message ?: "日志流中断" }
                    if (!sleepQuietly(2000)) break
                    continue
                }
                if (!sleepQuietly(1000)) break
            }
            ui { if (token == historyStreamToken) historyStreaming = false }
        }
    }

    private fun toErrorLogItem(
        entry: com.oas.android.api.OasErrorLogItem,
        meta: OasErrorLogMeta? = null
    ): ErrorLogItem = ErrorLogItem(
        id = entry.id,
        timeText = meta?.timeText?.takeIf { it.isNotBlank() } ?: entry.time.ifBlank { entry.id },
        config = meta?.config?.takeIf { it.isNotBlank() } ?: entry.scriptName.orEmpty(),
        task = meta?.task.orEmpty(),
        taskLabel = meta?.taskLabel?.takeIf { it.isNotBlank() }
            ?: entry.scriptName?.takeIf { it.isNotBlank() } ?: "异常",
        summary = meta?.summary.orEmpty(),
        imageCount = entry.imageCount
    )

    fun refreshErrorLogs() {
        if(errorLogsLoading) return
        errorLogsLoading = true
        executor.submit {
            try {
                val list = oasApi.getScriptErrorLogs(limit = 100)
                // Android extension: meta.json carries the failed task label + reason,
                // which the desktop /logs/errors response does not include.
                val meta = try { oasApi.getScriptErrorLogMeta().items } catch(_: Throwable) { emptyMap() }
                errorMetaCache = meta
                val items = list.items.map { toErrorLogItem(it, meta[it.id]) }
                ui { errorLogs = items; errorLogsLoading = false }
            } catch(_: Throwable) { ui { errorLogsLoading = false } }
        }
    }

    fun openErrorLog(id: String) {
        errorLogsLoading = true
        executor.submit {
            try {
                // GET /logs/errors/{id}
                val detail = oasApi.getScriptErrorLogDetail(id)
                val meta = errorMetaCache[id] ?: try {
                    oasApi.getScriptErrorLogMeta().items[id]?.also {
                        errorMetaCache = errorMetaCache + (id to it)
                    }
                } catch(_: Throwable) { null }
                val item = ErrorLogItem(
                    id = detail.id,
                    timeText = meta?.timeText?.takeIf { it.isNotBlank() } ?: detail.time.ifBlank { id },
                    config = meta?.config?.takeIf { it.isNotBlank() } ?: detail.scriptName.orEmpty(),
                    task = meta?.task.orEmpty(),
                    taskLabel = meta?.taskLabel?.takeIf { it.isNotBlank() }
                        ?: detail.scriptName?.takeIf { it.isNotBlank() } ?: "异常",
                    summary = meta?.summary.orEmpty(),
                    imageCount = detail.images.size
                )
                // Images are fetched via GET /logs/errors/{id}/images/{name} and cached
                // locally so the existing preview UI can keep taking file paths.
                val cacheDir = java.io.File(activity.cacheDir, "error_images/${detail.id}")
                val paths = detail.images.mapNotNull { image ->
                    runCatching {
                        val bytes = oasApi.getScriptErrorImage(detail.id, image.name)
                        if(!cacheDir.exists()) cacheDir.mkdirs()
                        val file = java.io.File(cacheDir, image.name)
                        file.writeBytes(bytes)
                        file.absolutePath
                    }.getOrNull()
                }
                val result = ErrorLogDetail(item, detail.log.content, paths)
                ui { selectedError = result; errorLogsLoading = false }
            } catch(problem: Throwable) { ui { errorLogsLoading = false; notify(problem.message ?: "读取错误详情失败") } }
        }
    }
    fun closeErrorLog() { selectedError = null }
    fun deleteErrorLog(id: String? = null) {
        executor.submit {
            try {
                // DELETE /logs/errors/{id} (Android extension route; returns the
                // remaining ErrorLogListResponse, so no second list request is needed).
                val list = oasApi.deleteScriptErrorLog(id)
                val meta = errorMetaCache
                val items = list.items.map { toErrorLogItem(it, meta[it.id]) }
                if (id != null) errorMetaCache = meta - id
                ui {
                    errorLogs = items
                    if(id == null || selectedError?.item?.id == id) selectedError = null
                    notify(if(id == null) "已清空报错记录" else "已删除该报错记录")
                }
            } catch(problem: Throwable) { ui { notify(problem.message ?: "删除失败") } }
        }
    }
    fun loadStats(targetDate: String? = null) {
        if(statsLoading) return
        statsLoading = true; statsError = ""
        stopStatisticsStream()
        val scriptName = activePreset
        executor.submit {
            try {
                // GET /stats/{script_name}/dates
                val dates = oasApi.getScriptStatisticsDates(scriptName).dates
                val today = java.time.LocalDate.now().toString()
                val chosen = when {
                    !targetDate.isNullOrBlank() -> targetDate
                    statsSelectedDate.isNotBlank() && statsSelectedDate in dates -> statsSelectedDate
                    dates.isNotEmpty() -> dates.first()
                    else -> today
                }
                val dayData = readStatsDay(chosen, scriptName)
                // The hour track draws the previous day underneath today's for comparison;
                // a missing previous day simply hides that track.
                val previousDate = runCatching {
                    java.time.LocalDate.parse(chosen).minusDays(1).toString()
                }.getOrNull()
                val previousDay = previousDate?.let { date ->
                    runCatching { readStatsDay(date, scriptName) }
                        .getOrNull()
                        ?.takeIf { it.totalRuntimeSeconds > 0.0 || it.tasks.isNotEmpty() }
                }
                ui {
                    if (scriptName != activePreset) { statsLoading = false; return@ui }
                    statsDates = if(chosen in dates) dates else (listOf(chosen) + dates).distinct()
                    statsSelectedDate = chosen
                    statsDay = dayData
                    statsCompareDay = previousDay
                    statsLoading = false
                    // Today follows the live stream (GET /stats/{script}/stream), like OASX.
                    if (chosen == today) startStatisticsStream(scriptName, chosen)
                }
            } catch(problem: Throwable) {
                ui { statsError = problem.message ?: "统计加载失败"; statsLoading = false }
            }
        }
    }

    // ---- live stats stream: Binder form of GET /stats/{script_name}/stream (today only) ----
    // Mirrors OASX HomeStatisticsController: first poll (reset=1) yields `snapshot`, later
    // polls yield `update` (StatsUpdateResponse) merged into statsDay when the log changed.
    var statsLive by mutableStateOf(false); private set
    @Volatile private var statsStreamToken = 0

    /** Stops the live stats poll loop (leaving the page, selecting another day, switching preset). */
    fun stopStatisticsStream() {
        statsStreamToken++
        ui { statsLive = false }
    }

    private fun startStatisticsStream(scriptName: String, dateKey: String) {
        val token = ++statsStreamToken
        statsStreamExecutor.submit {
            var reset = true
            while (!disposed && token == statsStreamToken) {
                if (java.time.LocalDate.now().toString() != dateKey) break
                try {
                    val poll = oasApi.pollScriptStatisticsStream(scriptName, dateKey, reset = reset)
                    reset = false
                    ui {
                        if (token != statsStreamToken) return@ui
                        for (event in poll.events) {
                            when (event.event) {
                                "snapshot" -> statsDay = toStatsDay(OasStatsDay.fromJson(event.data), scriptName, dateKey)
                                "update" -> statsDay?.let { current ->
                                    statsDay = applyStatsUpdate(current, OasStatsUpdate.fromJson(event.data))
                                }
                            }
                        }
                        statsLive = true
                        statsError = ""
                    }
                } catch (problem: Throwable) {
                    ui { if (token == statsStreamToken) statsLive = false }
                    val message = problem.message.orEmpty()
                    // Non-today dates are rejected with 400 by the desktop route; stop retrying.
                    if (message.contains("Only today's date")) break
                    if (!sleepQuietly(3000)) break
                    continue
                }
                if (!sleepQuietly(2000)) break
            }
            ui { if (token == statsStreamToken) statsLive = false }
        }
    }

    /** Applies one StatsUpdateResponse to the rendered day (OASX ScriptStatisticsDay.applyUpdate). */
    private fun applyStatsUpdate(current: StatsDayData, update: OasStatsUpdate): StatsDayData {
        val merged = LinkedHashMap<String, StatsTaskSummary>()
        for (task in current.tasks) merged[task.taskName] = task
        for (taskName in update.removedTasks) merged.remove(taskName)
        for ((taskName, task) in update.changedTasks) merged[taskName] = toTaskSummary(taskName, task)
        return current.copy(
            totalRuntimeSeconds = update.totalRuntimeSeconds,
            totalTaskRunCount = update.totalTaskRunCount,
            totalBattleCount = update.totalBattleCount,
            tasks = merged.values.toList()
        )
    }

    private fun toTaskSummary(taskName: String, task: OasTaskStats): StatsTaskSummary = StatsTaskSummary(
        taskName = taskName,
        runCount = task.runCount,
        totalDurationSeconds = task.totalDurationSeconds,
        battleCount = task.battle?.count ?: 0,
        battleAvgDurationSeconds = task.battle?.avgDurationSeconds ?: 0.0,
        runs = task.runs.map { run ->
            StatsTaskRun(
                startTime = run.startTime,
                endTime = run.endTime,
                durationSeconds = run.durationSeconds,
                battleCount = run.battle?.count ?: 0,
                battleAvgDurationSeconds = run.battle?.avgDurationSeconds ?: 0.0
            )
        }
    )

    private fun toStatsDay(snap: OasStatsDay, scriptName: String, date: String): StatsDayData = StatsDayData(
        scriptName = snap.scriptName.ifBlank { scriptName },
        date = date,
        totalRuntimeSeconds = snap.totalRuntimeSeconds,
        totalTaskRunCount = snap.totalTaskRunCount,
        totalBattleCount = snap.totalBattleCount,
        tasks = snap.tasks.map { (key, task) -> toTaskSummary(key, task) }
    )

    /** Reads one GET /stats/{script_name}?date= snapshot; shared by selected/compare day. */
    private fun readStatsDay(date: String, scriptName: String): StatsDayData =
        toStatsDay(oasApi.getScriptStatisticsDay(scriptName, date), scriptName, date)
    // ------------------------------------------------------------------ assets / income
    // Mirrors OASX HomeIncomeController: GET /income/{script}/dates, /income/{script}?date=,
    // /income/{script}/history?days=7&end=<selected date>.
    private fun incomeTodayKey(): String = java.time.LocalDate.now().toString()

    private fun chooseIncomeDate(dates: List<String>, today: String, preferred: String?): String {
        if (dates.isEmpty()) return ""
        if (!preferred.isNullOrEmpty() && preferred in dates) return preferred
        if (today.isNotEmpty() && today in dates) return today
        return dates.first()
    }

    private fun resetIncomeTrend() {
        incomeTrendRequestId++
        incomeTrendField = ""; incomeTrendHistory = null; incomeTrendLoading = false; incomeTrendError = ""
    }

    /** Re-binds the assets tab to the active preset (OASX syncIncomeBinding -> _bootstrap). */
    fun loadIncome(preferredDate: String? = null) {
        val script = activePreset
        if (script.isBlank()) { leaveIncome(); return }
        val revision = ++incomeBindingRevision
        incomeDayRequestId++
        // OASX: keep the expanded trend only when re-binding the same config.
        val keepTrend = if (incomeBoundScript == script) incomeTrendField else ""
        incomeBoundScript = script
        incomeDates = emptyList(); incomeSelectedDate = ""; incomeDay = null; incomeError = ""
        incomeDatesLoading = true; incomeDayLoading = false
        resetIncomeTrend()
        executor.submit {
            try {
                val dates = oasApi.getScriptIncomeDates(script).dates
                ui {
                    if (revision != incomeBindingRevision || activePreset != script) return@ui
                    incomeDates = dates
                    incomeDatesLoading = false
                }
                if (revision != incomeBindingRevision || activePreset != script) return@submit
                if (dates.isEmpty()) return@submit
                val chosen = chooseIncomeDate(dates, incomeTodayKey(), preferredDate)
                ui {
                    if (revision != incomeBindingRevision || activePreset != script) return@ui
                    incomeSelectedDate = chosen
                }
                if (keepTrend.isNotEmpty()) {
                    ui { if (revision == incomeBindingRevision && activePreset == script) incomeTrendField = keepTrend }
                    loadIncomeTrend(script, chosen, keepTrend, revision)
                }
                loadIncomeDay(script, chosen, revision)
            } catch (problem: Throwable) {
                ui {
                    if (revision != incomeBindingRevision || activePreset != script) return@ui
                    incomeDatesLoading = false
                    incomeError = problem.message ?: "资产加载失败"
                }
            }
        }
    }

    /** Switches to another available date and loads its snapshot (+ trend if expanded). */
    fun selectIncomeDate(dateKey: String) {
        if (dateKey == incomeSelectedDate || dateKey !in incomeDates) return
        val script = activePreset
        if (script.isBlank()) return
        incomeSelectedDate = dateKey
        val revision = incomeBindingRevision
        loadIncomeDay(script, dateKey, revision)
        val field = incomeTrendField
        if (field.isNotEmpty()) loadIncomeTrend(script, dateKey, field, revision)
    }

    private fun loadIncomeDay(script: String, dateKey: String, revision: Int) {
        val requestId = ++incomeDayRequestId
        incomeDayLoading = true; incomeError = ""
        executor.submit {
            try {
                val day = oasApi.getScriptIncomeDay(script, dateKey)
                ui {
                    if (revision == incomeBindingRevision && activePreset == script &&
                        requestId == incomeDayRequestId && incomeSelectedDate == dateKey) {
                        incomeDay = day; incomeDayLoading = false
                    }
                }
            } catch (problem: Throwable) {
                ui {
                    if (revision == incomeBindingRevision && activePreset == script &&
                        requestId == incomeDayRequestId && incomeSelectedDate == dateKey) {
                        incomeDay = null; incomeError = problem.message ?: "资产加载失败"; incomeDayLoading = false
                    }
                }
            }
        }
    }

    private fun loadIncomeTrend(script: String, dateKey: String, field: String, revision: Int) {
        val requestId = ++incomeTrendRequestId
        incomeTrendLoading = true; incomeTrendError = ""; incomeTrendHistory = null
        executor.submit {
            try {
                val history = oasApi.getScriptIncomeHistory(script, days = 7, endDate = dateKey)
                ui {
                    if (revision == incomeBindingRevision && activePreset == script &&
                        requestId == incomeTrendRequestId && incomeSelectedDate == dateKey && incomeTrendField == field) {
                        incomeTrendHistory = history; incomeTrendLoading = false
                    }
                }
            } catch (problem: Throwable) {
                ui {
                    if (revision == incomeBindingRevision && activePreset == script &&
                        requestId == incomeTrendRequestId && incomeSelectedDate == dateKey && incomeTrendField == field) {
                        incomeTrendHistory = null; incomeTrendError = problem.message ?: "走势加载失败"; incomeTrendLoading = false
                    }
                }
            }
        }
    }

    /** Tapping a card toggles its 7-day trend block (OASX toggleTrend). */
    fun toggleIncomeTrend(field: String) {
        val name = field.trim()
        val script = activePreset
        if (name.isEmpty() || script.isBlank() || incomeSelectedDate.isEmpty()) return
        if (incomeTrendField == name) { collapseIncomeTrend(); return }
        incomeTrendField = name
        loadIncomeTrend(script, incomeSelectedDate, name, incomeBindingRevision)
    }

    fun collapseIncomeTrend() { resetIncomeTrend() }

    fun retryIncomeTrend() {
        val field = incomeTrendField
        val script = activePreset
        val date = incomeSelectedDate
        if (field.isEmpty() || script.isBlank() || date.isEmpty()) return
        loadIncomeTrend(script, date, field, incomeBindingRevision)
    }

    fun refreshIncome() {
        if (incomeDatesLoading || incomeDayLoading) return
        val script = activePreset
        if (script.isBlank()) return
        loadIncome(preferredDate = incomeSelectedDate)
    }

    /** Called when the assets tab leaves composition: drops state and stale responses. */
    fun leaveIncome() {
        incomeBindingRevision++
        incomeDayRequestId++
        incomeBoundScript = ""
        incomeDatesLoading = false; incomeDayLoading = false
        incomeDates = emptyList(); incomeSelectedDate = ""; incomeDay = null; incomeError = ""
        resetIncomeTrend()
    }
    fun loadEditor(id: String) {
        val preset = activePreset
        editorPreset = preset
        editing = id; argGroups = emptyMap(); editorError = ""
        executor.submit {
            try {
                // GET /{script}/{task}/args (ConfigModel.script_task)
                val groups = oasApi.getScriptTask(preset, id)
                val translations = JSONObject(engine().call("labels").toString())
                ui {
                    if(editing == id && editorPreset == preset) {
                        argGroups = groups; labels = translations; editorRevision++
                    }
                }
            } catch(problem: Throwable) { ui { if(editing == id && editorPreset == preset) editorError = problem.message ?: "配置加载失败" } }
        }
    }
    /**
     * Saves staged fields one by one (PUT /{script}/{task}/{group}/{arg}/value), the
     * desktop script_set_arg path. No whole-form overwrite, so the scheduler can
     * advance `next_run` while the panel is open without being clobbered.
     */
    fun saveEditorArgs(id: String, changes: List<OasArgChange>, run: Boolean, onSaved: () -> Unit) {
        if(editorBusy) return
        val preset = editorPreset
        editorBusy = true; editorError = ""
        executor.submit {
            try {
                for (change in changes) {
                    oasApi.putScriptArg(preset, id, change.group, change.name, change.type, change.value)
                }
                val groups = runCatching { oasApi.getScriptTask(preset, id) }.getOrNull()
                ui {
                    editorBusy = false
                    if(groups != null && editing == id && editorPreset == preset) {
                        argGroups = groups; editorRevision++
                    }
                    notify(if(changes.isEmpty()) "已启动任务" else "配置已保存")
                    refresh()
                    onSaved()
                    if(run && !active) start(id, preset)
                }
            } catch(problem: Throwable) { ui { editorBusy = false; editorError = problem.message ?: "配置校验失败" } }
        }
    }
    fun start(task: String? = null, preset: String = activePreset) {
        if(active || busy) return
        if(task == null && tasks.none { it.enabled && it.runnable }) { notify("先在任务页勾选要运行的任务"); return }
        try {
            session.requireBridge()
            if(!environmentReady) { notify("请先在设备与游戏中准备运行环境"); return }
            if(Build.VERSION.SDK_INT >= 33 && activity.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED)
                activity.requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 3)
            session.update("启动配置：$preset")
            activity.startForegroundService(Intent(activity, MonitorService::class.java)
                .setAction(if(task == null) "engine-schedule" else "engine").putExtra("package", gamePackage)
                .putExtra("engineTask", task).putExtra("preset", preset))
            message = "正在启动任务…"; active = true
        } catch(problem: Throwable) { notify(problem.message ?: "启动失败") }
    }
    fun stop() {
        if(stopping) return
        stopping = true
        message = "正在停止任务…"
        // Stopping MonitorService kills the :script process in onDestroy, which
        // is the whole scheduler. No in-process Python stop signal is needed.
        activity.stopService(Intent(activity, MonitorService::class.java))
        // Clear the run-owned state right away instead of waiting for the process
        // to die: the schedule frame and the per-task "running" flags are copies
        // of what :script last published, so they would stay on screen - and leak
        // onto every other preset - after the stop.
        session.scheduleSnapshot = ""
        tasks = tasks.map { if(it.running) it.copy(running = false) else it }
        val running = session.runningPreset
        session.taskActive.set(false)
        session.runningPreset = ""
        if(running.isNotBlank()) com.oas.android.script.ScriptRegistry.setState(
            running, com.oas.android.api.OasScriptState.INACTIVE)
        session.notifyStateChanged()
    }
    fun connect() { session.connect(); sync() }
    /** 单一入口：Shizuku 服务优先，内置 ADB 仅作回退。 */
    fun connectAuto() { session.connectAuto(); sync() }
    /** 显式选择内置 ADB 通道（需要无线调试或已信任的 5555 端口）。 */
    /** 离线自连：只探测本机已钉死的端口，不弹向导、不依赖外部 Shizuku。 */
    fun connectEmbeddedAuto() { session.connectEmbeddedAuto(); sync() }
    /** 无线调试配对：启动搜索并下发通知栏输入入口，避免切走设置页导致配对弹窗关闭。 */
    fun startPairing() { session.startPairingDiscovery(); sync() }
    fun refreshShizuku(autoConnect: Boolean = true) {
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
    fun onResume() {
        overlayGranted = com.oas.android.FloatingOverlayController.canDrawOverlays(activity)
        if (floatingBallEnabled && overlayGranted && !autoShownOverlayOnce && !com.oas.android.FloatingOverlayController.isShowing()) {
            autoShownOverlayOnce = true
            com.oas.android.FloatingOverlayController.show(activity)
        }
        floatingBallVisible = com.oas.android.FloatingOverlayController.isShowing()
        refreshShizuku(autoConnect = true)
        refresh()
    }
    fun requestOverlayPermission() {
        try {
            activity.startActivity(Intent(android.provider.Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                Uri.fromParts("package", activity.packageName, null)))
        } catch (_: Throwable) {
            notify("请在系统设置中允许 OASA「显示在其他应用上层」权限")
        }
    }
    fun updateFloatingBallEnabled(enabled: Boolean) {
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
    fun toggleFloatingBall() {
        if (com.oas.android.FloatingOverlayController.isShowing()) {
            com.oas.android.FloatingOverlayController.hide()
            floatingBallVisible = false
            return
        }
        updateFloatingBallEnabled(true)
    }
    fun openShizuku() {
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
    private fun detectShizukuStage(): ShizukuStage {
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
    fun permissionText(): String = when {
        connected -> "已连接"
        shizukuBinding -> "连接中…"
        else -> "未连接"
    }
    fun saveDevice(packageName: String, primary: Boolean, density: Int): Boolean {
        if(!packageName.matches(Regex("[A-Za-z][A-Za-z0-9_]*(\\.[A-Za-z0-9_]+)+"))) { notify("应用包名格式不正确"); return false }
        gamePackage = packageName; mode = primary; dpi = density
        preferences.edit().putString("package", gamePackage).putBoolean("primaryMode", mode).putInt("dpi", dpi).apply()
        return true
    }
    fun prepare() = deviceOperation {
        val bridge = session.requireBridge()
        if(mode) bridge.usePrimaryDisplay() else bridge.createDisplay(dpi)
        session.primaryMode = mode
        // The preview owner token is a per-process System.nanoTime(); a previous
        // UI session can leave a stale owner in the bridge, which makes the new
        // preview show "taken by another window" forever. Reset it here.
        try { bridge.clearPreviewSurface(0L) } catch(_: Throwable) { }
        if(mode) "前台兼容环境已就绪" else "虚拟屏幕已创建"
    }
    fun release() = deviceOperation { try { session.restoreAudio() } finally { session.requireBridge().releaseDisplay() }; "运行屏幕已释放" }
    private fun deviceOperation(operation: () -> String) {
        if(busy || !session.taskActive.compareAndSet(false, true)) { notify("请先停止当前任务"); return }
        busy = true
        executor.submit {
            try { val result = operation(); session.update(result); ui { notify(result) } }
            catch(problem: Throwable) { ui { notify(problem.message ?: "设备操作失败") } }
            finally { session.taskActive.set(false); ui { busy = false; sync(); refreshDeviceStatus() } }
        }
    }
    fun refreshSystem() {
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
    private fun foldRescueCounter(live: Int) {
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
    fun systemOption(key: String,value: Boolean) {
        when(key) { "keepAwake" -> keepAwake=value; "autoPanelOff" -> autoPanelOff=value; "autoMute" -> autoMute=value; "fpsEnabled" -> fpsEnabled=value; else -> return }
        preferences.edit().putBoolean(key,value).apply()
        if(connected) systemOperation {
            session.requireBridge().configureRuntime(session.taskActive.get(),keepAwake,fpsEnabled)
        }
    }
    fun frameRate(capture: Int=captureFps,preview: Int=previewFps) {
        // Clamp on write too: a bad value here would be persisted and make every later
        // reconnect fail with "不支持的帧率" until the user re-paired.
        captureFps=DeviceSession.clampCaptureFps(capture);previewFps=DeviceSession.clampPreviewFps(preview)
        preferences.edit().putInt("captureFps",captureFps).putInt("previewFps",previewFps).apply()
        if(connected) systemOperation {session.requireBridge().configureFrameRates(captureFps,previewFps)}
    }
    fun panelPower(on: Boolean) = systemOperation {session.requireBridge().setDisplayPower(on)}
    fun toggleGameAudio() = systemOperation {session.setGameMuted(gamePackage,!session.isGameMuted(gamePackage))}

    /** 解包/热更都会换掉当前脚本包，设置页每次进来都重读一遍，别显示上一次的快照。 */
    fun refreshLocalRuntime() {
        val value = RuntimeUpdater.localRuntimeInfo(activity).version
        if(value != localRuntimeVersion) localRuntimeVersion = value
    }

    private fun systemOperation(operation: () -> Any) {
        if(systemBusy) return
        if(!connected) {notify("请先连接设备服务");return}
        systemBusy=true
        executor.submit {
            try {operation()}
            catch(problem: Exception) {ui {notify(problem.message ?: "系统操作失败")}}
            finally {ui {systemBusy=false;gameMuted=session.isGameMuted(gamePackage);refreshSystem()}}
        }
    }
    fun changeAppearance(value: String) { appearance = value; preferences.edit().putString("appearance", value).apply() }
    fun updateSystemBars(dark: Boolean) {
        val insets = androidx.core.view.WindowCompat.getInsetsController(activity.window, activity.window.decorView)
        insets.isAppearanceLightStatusBars = !dark; insets.isAppearanceLightNavigationBars = !dark
    }
    fun openTools() { activity.startActivity(Intent(activity, ToolsActivity::class.java)) }
    fun saveUpdateSource(manifestUrl: String, mirrorPrefix: String) {
        updateManifestUrl = manifestUrl.trim().ifBlank { RuntimeUpdater.DEFAULT_MANIFEST_URL }
        updateMirrorPrefix = mirrorPrefix.trim()
        preferences.edit()
            .putString("updateManifestUrl", updateManifestUrl)
            .putString("updateMirrorPrefix", updateMirrorPrefix)
            .apply()
        notify("更新源已保存")
    }
    fun checkUpdates() {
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
    fun applyRuntimeUpdate() {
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
    fun downloadAndInstallApk() {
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
    fun restartApp() {
        val launch = activity.packageManager.getLaunchIntentForPackage(activity.packageName) ?: return
        launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)
        activity.startActivity(launch)
        activity.finishAffinity()
        Runtime.getRuntime().exit(0)
    }
    fun openExternalUrl(url: String) {
        try {
            activity.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        } catch(problem: Throwable) {
            notify(problem.message ?: "无法打开链接")
        }
    }
    fun captureVirtualScreen() {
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
    private fun saveScreenshotBitmap(bitmap: android.graphics.Bitmap, fileName: String): String {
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
    fun exportErrorLogMarkdown(detail: ErrorLogDetail) {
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
    fun notify(text: String) { Toast.makeText(activity, text, Toast.LENGTH_LONG).show() }
    fun installedGames(): List<Pair<String,String>> = candidates.mapNotNull { pkg ->
        try { val info = activity.packageManager.getApplicationInfo(pkg, 0); pkg to activity.packageManager.getApplicationLabel(info).toString() }
        catch(_: Exception) { null }
    }
    /**
     * Clients this build supports. OASA only ships the Japanese client (the bundled
     * OAS build accepts "auto" or com.netease.onmyoji.na), so the picker never
     * offers the mainland channels even when they happen to be installed.
     */
    fun supportedGames(): List<Pair<String,String>> = gameClients.map { (pkg, fallback) ->
        val label = try {
            val info = activity.packageManager.getApplicationInfo(pkg, 0)
            activity.packageManager.getApplicationLabel(info).toString()
        } catch(_: Exception) { "" }
        pkg to label.ifBlank { fallback }
    }
    fun isGameInstalled(pkg: String): Boolean = isInstalled(pkg)
    private fun isInstalled(pkg: String): Boolean = try {
        activity.packageManager.getApplicationInfo(pkg, 0); true
    } catch(_: Exception) { false }
    /** Keeps a saved package only while it is installed; OAS rejects names outside its own enum. */
    private fun savedPackage(): String {
        val saved = preferences.getString("package", null)
        // 旧版本可能存过国服渠道包名，这里统一收敛到本封装支持的客户端。
        if(saved != null && gameClients.any { it.first == saved } && isInstalled(saved)) return saved
        return detectPackage()
    }
    private fun detectPackage(): String = candidates.firstOrNull { isInstalled(it) } ?: "auto"
    fun dispose() { disposed = true; historyStreamToken++; statsStreamToken++; session.removeListener(listener); com.oas.android.FloatingOverlayController.removeVisibilityListener(overlayListener); logStreamExecutor.shutdownNow(); statsStreamExecutor.shutdownNow(); executor.shutdownNow() }
    companion object {
        /** Upper bound for lines kept while the history tab follows the live stream. */
        const val HISTORY_LIVE_MAX_LINES = 2000
        // Japan client only: the bundled OAS build (fix-jp) accepts "auto" or com.netease.onmyoji.na.
        val candidates = listOf("com.netease.onmyoji.na")
        /** Picker entries: package name to the label used when the app is not installed. */
        val gameClients = listOf("com.netease.onmyoji.na" to "陰陽師本格幻想（日服）")
    }
}
