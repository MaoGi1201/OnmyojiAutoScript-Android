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

internal fun OasController.loadStats(targetDate: String? = null) {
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

/** Stops the live stats poll loop (leaving the page, selecting another day, switching preset). */
internal fun OasController.stopStatisticsStream() {
    statsStreamToken++
    ui { statsLive = false }
}

internal fun OasController.startStatisticsStream(scriptName: String, dateKey: String) {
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
internal fun OasController.applyStatsUpdate(current: StatsDayData, update: OasStatsUpdate): StatsDayData {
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

internal fun OasController.toTaskSummary(taskName: String, task: OasTaskStats): StatsTaskSummary = StatsTaskSummary(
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

internal fun OasController.toStatsDay(snap: OasStatsDay, scriptName: String, date: String): StatsDayData = StatsDayData(
    scriptName = snap.scriptName.ifBlank { scriptName },
    date = date,
    totalRuntimeSeconds = snap.totalRuntimeSeconds,
    totalTaskRunCount = snap.totalTaskRunCount,
    totalBattleCount = snap.totalBattleCount,
    tasks = snap.tasks.map { (key, task) -> toTaskSummary(key, task) }
)

/** Reads one GET /stats/{script_name}?date= snapshot; shared by selected/compare day. */
internal fun OasController.readStatsDay(date: String, scriptName: String): StatsDayData =
    toStatsDay(oasApi.getScriptStatisticsDay(scriptName, date), scriptName, date)
