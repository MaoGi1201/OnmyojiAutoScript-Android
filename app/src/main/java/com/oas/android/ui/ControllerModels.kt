package com.oas.android.ui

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
