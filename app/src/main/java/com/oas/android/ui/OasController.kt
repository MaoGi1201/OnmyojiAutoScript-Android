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

/** UI adapter only: settings and task decisions continue to belong to the OAS engine. */
class OasController(internal val activity: Activity) {
    val session = (activity.application as OasApp).session
    internal val preferences = activity.getSharedPreferences("MainActivity", 0)
    internal val executor = Executors.newSingleThreadExecutor()
    // Stream loops run on their own threads so a slow Binder poll never blocks task/schedule writes.
    internal val logStreamExecutor = Executors.newSingleThreadExecutor()
    internal val statsStreamExecutor = Executors.newSingleThreadExecutor()
    internal var disposed = false
    internal var refreshQueued = false
    var tasks by mutableStateOf<List<TaskItem>>(emptyList()); internal set
    var loading by mutableStateOf(false); internal set
    var error by mutableStateOf(""); internal set
    var message by mutableStateOf(session.message); internal set
    var logLines by mutableStateOf<List<String>>(emptyList()); internal set
    /**
     * Last quick action per task id ("run" / "wait"), used only to tint the row icons.
     * Mirrors OASX's _appliedActions: a UI marker that says "you just did this", cleared
     * when the run stops or when the same task gets a different edit.
     */
    var appliedActions by mutableStateOf<Map<String, String>>(emptyMap()); internal set
    /** Last snapshot copied out of DeviceSession.recentLogs; guards against re-setting state. */
    internal var sessionLogs: List<String> = emptyList()
    var active by mutableStateOf(session.taskActive.get()); internal set
    /** Config the running :script belongs to; blank when nothing runs. */
    val runningPreset: String get() = session.runningPreset
    /** True when a task runs, but under a different config than the one on screen. */
    val runningElsewhere: Boolean get() = active && runningPreset.isNotBlank() && runningPreset != activePreset
    var stopping by mutableStateOf(false); internal set
    var connected by mutableStateOf(session.bridge != null); internal set
    // Refreshed off the main thread: probing 127.0.0.1 with a socket on the UI thread throws.
    @Volatile internal var shizukuActivated = false
    var shizukuStage by mutableStateOf(detectShizukuStage()); internal set
    var shizukuBinding by mutableStateOf(session.binding); internal set
    var environmentReady by mutableStateOf(false); internal set
    var screenLabel by mutableStateOf("未创建"); internal set
    internal var knownBridge: android.os.IBinder? = null
    internal var knownStateVersion = -1
    var busy by mutableStateOf(false); internal set
    var editorBusy by mutableStateOf(false); internal set
    var systemBusy by mutableStateOf(false); internal set
    var systemInfo by mutableStateOf(JSONObject()); internal set
    /** Persisted total of display-drift rescues, survives app restarts for multi-day runs. */
    private val rescueBaseAtStart = run {
        // The previous process left its live counter behind; fold it into the base now so a
        // restart between two observations cannot swallow the rescues it recovered.
        val base = preferences.getInt("rescueBase", 0) + preferences.getInt("rescueLive", 0)
        preferences.edit().putInt("rescueBase", base).putInt("rescueLive", 0).commit()
        base
    }
    var rescueCount by mutableStateOf(rescueBaseAtStart); internal set
    internal var rescueSeen = 0
    var keepAwake by mutableStateOf(preferences.getBoolean("keepAwake",true)); internal set
    var autoPanelOff by mutableStateOf(preferences.getBoolean("autoPanelOff",false)); internal set
    var autoMute by mutableStateOf(preferences.getBoolean("autoMute",false)); internal set
    var fpsEnabled by mutableStateOf(preferences.getBoolean("fpsEnabled",true)); internal set
    var floatingBallEnabled by mutableStateOf(preferences.getBoolean("floatingBallEnabled", true)); internal set
    var floatingBallVisible by mutableStateOf(com.oas.android.FloatingOverlayController.isShowing()); internal set
    var overlayGranted by mutableStateOf(com.oas.android.FloatingOverlayController.canDrawOverlays(activity)); internal set
    internal var autoShownOverlayOnce = false
    private val overlayListener = Runnable { ui { floatingBallVisible = com.oas.android.FloatingOverlayController.isShowing() } }
    var captureFps by mutableIntStateOf(DeviceSession.clampCaptureFps(preferences.getInt("captureFps",30))); internal set
    var previewFps by mutableIntStateOf(DeviceSession.clampPreviewFps(preferences.getInt("previewFps",30))); internal set
    var gameMuted by mutableStateOf(false); internal set
    internal var refreshingSystem=false
    var pending by mutableStateOf(setOf<String>()); internal set
    var bulkMode by mutableStateOf("none"); internal set
    var deviceEpoch by mutableIntStateOf(0); internal set
    /** GET /{script}/{task}/args result for the open parameter panel. */
    var argGroups by mutableStateOf<Map<String, List<com.oas.android.api.OasArgument>>>(emptyMap()); internal set
    /** CustomTask 条目列表（id 与「序号. 类型」标签），用于编排控件的删除按钮。 */
    var customTaskEntries by mutableStateOf<List<Pair<String, String>>>(emptyList()); internal set
    var editorRevision by mutableIntStateOf(0); internal set
    var labels by mutableStateOf(JSONObject()); internal set
    var editorError by mutableStateOf(""); internal set
    var editing by mutableStateOf(""); internal set
    internal var editorPreset = ""
    var mode by mutableStateOf(preferences.getBoolean("primaryMode", session.primaryMode)); internal set
    var dpi by mutableIntStateOf(preferences.getInt("dpi", 240)); internal set
    var appearance by mutableStateOf(preferences.getString("appearance", "system") ?: "system"); internal set
    var gamePackage by mutableStateOf(savedPackage()); internal set
    var activePreset by mutableStateOf(preferences.getString("activePreset", "android") ?: "android"); internal set
    var presets by mutableStateOf<List<PresetItem>>(emptyList()); internal set
    var presetBusy by mutableStateOf(false); internal set
    var errorLogs by mutableStateOf<List<ErrorLogItem>>(emptyList()); internal set
    var selectedError by mutableStateOf<ErrorLogDetail?>(null); internal set
    var errorLogsLoading by mutableStateOf(false); internal set
    /** Error meta (task label / summary) keyed by error dir id; refreshed with the list. */
    @Volatile internal var errorMetaCache: Map<String, OasErrorLogMeta> = emptyMap()
    var statsDates by mutableStateOf<List<String>>(emptyList()); internal set
    var statsSelectedDate by mutableStateOf(""); internal set
    var statsDay by mutableStateOf<StatsDayData?>(null); internal set
    /** Previous day, drawn as the comparison track under today's hours. */
    var statsCompareDay by mutableStateOf<StatsDayData?>(null); internal set
    var statsLoading by mutableStateOf(false); internal set
    var statsError by mutableStateOf(""); internal set
    // Assets / income tab, mirrors OASX HomeIncomeController state.
    var incomeDates by mutableStateOf<List<String>>(emptyList()); internal set
    var incomeSelectedDate by mutableStateOf(""); internal set
    var incomeDay by mutableStateOf<OasIncomeDay?>(null); internal set
    var incomeDatesLoading by mutableStateOf(false); internal set
    var incomeDayLoading by mutableStateOf(false); internal set
    var incomeError by mutableStateOf(""); internal set
    var incomeTrendField by mutableStateOf(""); internal set
    var incomeTrendHistory by mutableStateOf<OasIncomeHistory?>(null); internal set
    var incomeTrendLoading by mutableStateOf(false); internal set
    var incomeTrendError by mutableStateOf(""); internal set
    internal var incomeBindingRevision = 0
    internal var incomeDayRequestId = 0
    internal var incomeTrendRequestId = 0
    internal var incomeBoundScript = ""
    var localRuntimeVersion by mutableStateOf(RuntimeUpdater.localRuntimeInfo(activity).version); internal set
    var updateManifestUrl by mutableStateOf(RuntimeUpdater.normalizeManifestUrl(preferences.getString("updateManifestUrl", RuntimeUpdater.DEFAULT_MANIFEST_URL) ?: "")); internal set
    var updateMirrorPrefix by mutableStateOf(preferences.getString("updateMirrorPrefix", "") ?: ""); internal set
    var remoteUpdate by mutableStateOf<RemoteUpdateInfo?>(null); internal set
    var updateBusy by mutableStateOf(false); internal set
    var updateProgress by mutableFloatStateOf(0f); internal set
    var updateStatus by mutableStateOf(""); internal set
    var updateNeedsRestart by mutableStateOf(false); internal set
    var apkInstalling by mutableStateOf(false); internal set
    var apkProgress by mutableFloatStateOf(0f); internal set
    var apkStatus by mutableStateOf(""); internal set
    var capturingScreenshot by mutableStateOf(false); internal set
    var exportingErrorMarkdown by mutableStateOf(false); internal set
    var lastResult by mutableStateOf(activity.getSharedPreferences("task_records", 0).getString("last", "") ?: ""); internal set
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

    internal fun ui(action: () -> Unit) { activity.runOnUiThread { if(!disposed) action() } }
    // Config I/O must go through :config. Calling TaskEngine.initialize() here started a
    // second interpreter in the UI process: every schedule edit wrote the file from a
    // different process than the one that computes the queue, so the running scheduler
    // never learned about it.
    internal val configEngine by lazy { com.oas.android.engine.ConfigEngineClient(activity) }
    internal fun engine(): com.oas.android.engine.ConfigEngineClient = configEngine
    // Contract layer (docs/oasx-contract.md): routes go through oas_call on the same engine.
    internal val oasApi by lazy { com.oas.android.api.OasApi(configEngine) }
    private fun selectedPreset() = preferences.getString("activePreset", "android") ?: "android"
    private fun cachedTasks(preset: String) =
        runCatching { preferences.getTaskSummary(preset)?.let { parseTasks(it, preset) } }.getOrNull().orEmpty()

    private fun syncSelectedPreset() {
        val selected = selectedPreset()
        if (selected == activePreset) return
        activePreset = selected
        tasks = cachedTasks(selected)
        // OASX clears the quick-action marks when the script/preset changes.
        appliedActions = emptyMap()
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
    private fun parseTasks(raw: String, preset: String): List<TaskItem> =
        parseDashboardTasks(raw, preset, session.taskActive.get() && preset == session.runningPreset)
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
    @Volatile internal var taskCatalogCache: String? = null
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
            if(nextActive != previous) appliedActions = emptyMap()
            presetBusy = false
            session.notifyStateChanged()
            after(selected)
        }
    }
    internal fun syncWithoutRefresh() { message = session.message; active = session.taskActive.get() && !busy; if(!active) stopping = false; connected = session.bridge != null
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
    internal fun refreshDeviceStatus() {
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
        if(!task.schedulable) { notify("「${task.title}」不支持调度"); return }
        if(task.running) { notify("「${task.title}」正在运行中，结束后才能调整"); return }
        if(id in pending) { notify("上一项调度还在提交，请稍候"); return }
        if(bulkMode != "none") { notify("批量调度进行中，请稍候"); return }
        // Quick run/wait only make sense for a task already in the plan; without this
        // guard an always-clickable icon would silently rewrite a disabled task.
        if(action != null && !task.enabled) { notify("「${task.title}」未启用，请先勾选启用"); return }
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
            } catch(problem: Throwable) { ui {
                pending = pending - id
                // OASX only keeps the tint when the write really succeeded.
                if(action != null) appliedActions = appliedActions - id
                notify(problem.message ?: "调度更新失败")
            } }
        }
    }

    // ---- history log: GET /logs/{script_name} cursor window + /stream live append ----
    // Binder form of the desktop SSE stream (docs/oasx-contract.md §4.2): the loop polls
    // with the previous live_cursor and applies the same ready/append/rotate/heartbeat/error
    // events, so lines append while the tab is open without a socket.
    var historyLines by mutableStateOf<List<String>>(emptyList()); internal set
    var historyHasOlder by mutableStateOf(false); internal set
    var historyLoading by mutableStateOf(false); internal set
    var historyStreaming by mutableStateOf(false); internal set
    var historyStreamError by mutableStateOf(""); internal set
    internal var historyOlderCursor: String? = null
    @Volatile internal var historyLiveCursor: String? = null
    internal var historyStreamToken = 0
    /** Dedupe keys (file:line:offset) of lines currently shown, mirrors OASX `_lineKeys`. */
    internal val historyLineKeys = LinkedHashSet<String>()

    // ---- live stats stream: Binder form of GET /stats/{script_name}/stream (today only) ----
    // Mirrors OASX HomeStatisticsController: first poll (reset=1) yields `snapshot`, later
    // polls yield `update` (StatsUpdateResponse) merged into statsDay when the log changed.
    var statsLive by mutableStateOf(false); internal set
    @Volatile internal var statsStreamToken = 0

    fun loadEditor(id: String) {
        val preset = activePreset
        editorPreset = preset
        editing = id; argGroups = emptyMap(); editorError = ""; customTaskEntries = emptyList()
        executor.submit {
            try {
                // GET /{script}/{task}/args (ConfigModel.script_task)
                val groups = oasApi.getScriptTask(preset, id)
                val translations = JSONObject(engine().call("labels").toString())
                val entries = if(id == "CustomTask") runCatching { customTaskEntriesOf(preset) }.getOrDefault(emptyList()) else emptyList()
                ui {
                    if(editing == id && editorPreset == preset) {
                        argGroups = groups; labels = translations; customTaskEntries = entries; editorRevision++
                    }
                }
            } catch(problem: Throwable) { ui { if(editing == id && editorPreset == preset) editorError = problem.message ?: "配置加载失败" } }
        }
    }

    private fun customTaskEntriesOf(preset: String): List<Pair<String, String>> {
        val payload = oasApi.changeTaskList(preset, "CustomTask", JSONObject().put("action", "list")) ?: return emptyList()
        val array = payload.optJSONArray("entries") ?: return emptyList()
        return (0 until array.length()).mapNotNull { index ->
            val item = array.optJSONObject(index) ?: return@mapNotNull null
            val entryId = item.optString("id")
            if(entryId.isBlank()) null else entryId to "${index + 1}. ${item.optString("title", entryId)}"
        }
    }

    /** 删除 CustomTask 的一个条目（POST /{script}/{task}/list action=remove）并刷新当前面板。 */
    fun removeCustomTaskEntry(entryId: String) {
        if(editorBusy || entryId.isBlank()) return
        val preset = editorPreset
        editorBusy = true; editorError = ""
        executor.submit {
            try {
                oasApi.changeTaskList(preset, "CustomTask", JSONObject().put("action", "remove").put("id", entryId))
                val groups = oasApi.getScriptTask(preset, "CustomTask")
                val entries = customTaskEntriesOf(preset)
                ui {
                    editorBusy = false
                    if(editing == "CustomTask" && editorPreset == preset) {
                        argGroups = groups; customTaskEntries = entries; editorRevision++
                    }
                    notify("已删除任务条目")
                    refresh()
                }
            } catch(problem: Throwable) { ui { editorBusy = false; editorError = problem.message ?: "删除任务条目失败" } }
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
                val entries = if(id == "CustomTask") runCatching { customTaskEntriesOf(preset) }.getOrDefault(emptyList()) else null
                ui {
                    editorBusy = false
                    if(groups != null && editing == id && editorPreset == preset) {
                        argGroups = groups; editorRevision++
                        if(entries != null) customTaskEntries = entries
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
