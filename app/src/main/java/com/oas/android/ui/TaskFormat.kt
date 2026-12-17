// SPDX-License-Identifier: AGPL-3.0-only
// OASX task_status_panel.dart & task_catalog_panel.dart adapted for native Android.
package com.oas.android.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.List
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.oas.android.R
import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter

internal enum class OverviewBucket { RUNNING, PENDING, WAITING }

internal fun parseOasxDateTime(value: String): LocalDateTime? = try {
    if(value.isBlank() || value == "null") null else LocalDateTime.parse(value.trim().replace(' ', 'T'))
} catch(_: Exception) { null }

fun isTaskDueOrNow(value: String): Boolean {
    val dt = parseOasxDateTime(value) ?: return true
    return !dt.isAfter(LocalDateTime.now())
}

internal fun bucketOf(task: TaskItem): OverviewBucket = when {
    task.running -> OverviewBucket.RUNNING
    isTaskDueOrNow(task.nextRun) -> OverviewBucket.PENDING
    else -> OverviewBucket.WAITING
}

internal fun bucketPriority(bucket: OverviewBucket): Int = when(bucket) {
    OverviewBucket.RUNNING -> 0
    OverviewBucket.PENDING -> 1
    OverviewBucket.WAITING -> 2
}

fun formatOasxClockOnly(value: String): String {
    val dt = parseOasxDateTime(value) ?: return ""
    // OASX shows HH:mm in list rows and preset previews; seconds only add noise there.
    return dt.format(DateTimeFormatter.ofPattern("HH:mm"))
}

internal fun formatOasxNextRun(value: String): String {
    val dt = parseOasxDateTime(value) ?: return if(value.isBlank() || value == "null") "未设置时间" else value
    return dt.format(DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss"))
}
