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

// ------------------------------------------------------------------ assets / income
// Mirrors OASX HomeIncomeController: GET /income/{script}/dates, /income/{script}?date=,
// /income/{script}/history?days=7&end=<selected date>.
internal fun OasController.incomeTodayKey(): String = java.time.LocalDate.now().toString()

internal fun OasController.chooseIncomeDate(dates: List<String>, today: String, preferred: String?): String {
    if (dates.isEmpty()) return ""
    if (!preferred.isNullOrEmpty() && preferred in dates) return preferred
    if (today.isNotEmpty() && today in dates) return today
    return dates.first()
}

internal fun OasController.resetIncomeTrend() {
    incomeTrendRequestId++
    incomeTrendField = ""; incomeTrendHistory = null; incomeTrendLoading = false; incomeTrendError = ""
}

/** Re-binds the assets tab to the active preset (OASX syncIncomeBinding -> _bootstrap). */
internal fun OasController.loadIncome(preferredDate: String? = null) {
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
internal fun OasController.selectIncomeDate(dateKey: String) {
    if (dateKey == incomeSelectedDate || dateKey !in incomeDates) return
    val script = activePreset
    if (script.isBlank()) return
    incomeSelectedDate = dateKey
    val revision = incomeBindingRevision
    loadIncomeDay(script, dateKey, revision)
    val field = incomeTrendField
    if (field.isNotEmpty()) loadIncomeTrend(script, dateKey, field, revision)
}

internal fun OasController.loadIncomeDay(script: String, dateKey: String, revision: Int) {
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

internal fun OasController.loadIncomeTrend(script: String, dateKey: String, field: String, revision: Int) {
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
internal fun OasController.toggleIncomeTrend(field: String) {
    val name = field.trim()
    val script = activePreset
    if (name.isEmpty() || script.isBlank() || incomeSelectedDate.isEmpty()) return
    if (incomeTrendField == name) { collapseIncomeTrend(); return }
    incomeTrendField = name
    loadIncomeTrend(script, incomeSelectedDate, name, incomeBindingRevision)
}

internal fun OasController.collapseIncomeTrend() { resetIncomeTrend() }

internal fun OasController.retryIncomeTrend() {
    val field = incomeTrendField
    val script = activePreset
    val date = incomeSelectedDate
    if (field.isEmpty() || script.isBlank() || date.isEmpty()) return
    loadIncomeTrend(script, date, field, incomeBindingRevision)
}

internal fun OasController.refreshIncome() {
    if (incomeDatesLoading || incomeDayLoading) return
    val script = activePreset
    if (script.isBlank()) return
    loadIncome(preferredDate = incomeSelectedDate)
}

/** Called when the assets tab leaves composition: drops state and stale responses. */
internal fun OasController.leaveIncome() {
    incomeBindingRevision++
    incomeDayRequestId++
    incomeBoundScript = ""
    incomeDatesLoading = false; incomeDayLoading = false
    incomeDates = emptyList(); incomeSelectedDate = ""; incomeDay = null; incomeError = ""
    resetIncomeTrend()
}
