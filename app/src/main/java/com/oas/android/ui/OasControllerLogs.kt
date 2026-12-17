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

internal fun OasController.clearLogs() {
    // Clear the source as well, otherwise the next snapshot refills the page with
    // everything that was just cleared.
    session.clearRecentLogs()
    sessionLogs = emptyList()
    logLines = emptyList()
}

internal fun OasController.rememberHistoryKey(key: String): Boolean {
    if (!historyLineKeys.add(key)) return false
    if (historyLineKeys.size > 5000) {
        val iterator = historyLineKeys.iterator()
        repeat(historyLineKeys.size - 4000) { if (iterator.hasNext()) { iterator.next(); iterator.remove() } }
    }
    return true
}
internal fun OasController.sleepQuietly(ms: Long): Boolean = try { Thread.sleep(ms); true } catch(_: InterruptedException) { false }

/** Opens the newest window (tail of the live log file, crossing rotated files). */
internal fun OasController.openHistory() {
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
internal fun OasController.loadMoreHistory() {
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
internal fun OasController.stopHistoryStream() {
    historyStreamToken++
    ui { historyStreaming = false }
}

internal fun OasController.startHistoryStream(preset: String, token: Int) {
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
                            historyLines = (historyLines + fresh).takeLast(OasController.HISTORY_LIVE_MAX_LINES)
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

internal fun OasController.toErrorLogItem(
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

internal fun OasController.refreshErrorLogs() {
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

internal fun OasController.openErrorLog(id: String) {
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
internal fun OasController.closeErrorLog() { selectedError = null }
internal fun OasController.deleteErrorLog(id: String? = null) {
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
