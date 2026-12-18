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

/**
 * OASX `_TasksColumn` search field: a 32dp rounded box with a dense single-line input.
 *
 * M3 `OutlinedTextField` enforces a 56dp minimum height; forcing it to 32dp pushed the
 * typed text (and even the placeholder) outside the visible area. Building it from
 * `BasicTextField` keeps the OASX proportions and the caret visible.
 */
@Composable
private fun CatalogSearchField(query: String, onQueryChange: (String) -> Unit) {
    Surface(
        modifier = Modifier.fillMaxWidth().padding(horizontal = 14.dp).height(32.dp),
        shape = RoundedCornerShape(OasDesignTokens.Radius.button),
        color = oasxSurface2(),
        border = BorderStroke(1.dp, oasxBorder())
    ) {
        Row(
            Modifier.fillMaxSize().padding(start = 8.dp, end = 6.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Icon(Icons.Default.Search, null, Modifier.size(16.dp), tint = oasxText3())
            Spacer(Modifier.width(6.dp))
            Box(Modifier.weight(1f), contentAlignment = Alignment.CenterStart) {
                BasicTextField(
                    value = query,
                    onValueChange = onQueryChange,
                    singleLine = true,
                    textStyle = androidx.compose.ui.text.TextStyle(
                        fontSize = 12.5.sp,
                        color = MaterialTheme.colorScheme.onSurface
                    ),
                    cursorBrush = SolidColor(oasxTeal()),
                    modifier = Modifier.fillMaxWidth()
                )
                if(query.isEmpty()) {
                    Text("搜索任务", fontSize = 12.5.sp, color = oasxText3(), maxLines = 1)
                }
            }
            if(query.isNotEmpty()) {
                Spacer(Modifier.width(4.dp))
                Icon(
                    Icons.Default.Close,
                    "清除搜索",
                    Modifier.size(16.dp).clickable { onQueryChange("") },
                    tint = oasxText3()
                )
            }
        }
    }
}

@Composable
fun TaskScreen(controller: OasController, onEdit: (String) -> Unit) {    var query by rememberSaveable { mutableStateOf("") }
    var expanded by rememberSaveable { mutableStateOf(emptySet<String>()) }

    val catalog = controller.tasks.filter { it.groupId.isNotEmpty() && !it.deferred }
    val enabledCount = catalog.count { it.enabled }
    val visible = catalog.filter {
        query.isBlank() || it.title.contains(query.trim(), true) || it.id.contains(query.trim(), true)
    }

    Column(Modifier.fillMaxSize()) {
        OasxPanelToolbar(
            label = "总览",
            countText = "共 ${catalog.size} 项 · 已启用 $enabledCount",
            onRefresh = { controller.refresh() }
        )
        // OASX `_TasksColumn` 的搜索框：32dp 容器 + dense TextField。
        // M3 的 OutlinedTextField 最小高度是 56dp，硬压到 32dp 会把输入内容裁出可视区，
        // 表现就是「能打字但看不见字」，所以这里用 BasicTextField 自己搭。
        CatalogSearchField(query = query, onQueryChange = { query = it })
        Spacer(Modifier.height(8.dp))
        LazyColumn(Modifier.weight(1f).fillMaxWidth(), contentPadding = PaddingValues(start = 8.dp, end = 8.dp, bottom = 6.dp)) {
            if(controller.loading && controller.tasks.isEmpty()) item { LoadingPanel("正在载入完整任务…") }
            if(controller.error.isNotBlank()) item { ErrorPanel(controller.error, controller::refresh) }

            visible.groupBy { it.groupId }.forEach { (group, tasks) ->
                val isExpanded = group in expanded || query.isNotBlank()
                item(key = "section-$group") {
                    CatalogSectionCard(
                        category = tasks.first().category,
                        tasks = tasks,
                        expanded = isExpanded,
                        forceExpanded = query.isNotBlank(),
                        onToggleExpand = { expanded = if(group in expanded) expanded - group else expanded + group },
                        controller = controller,
                        onEdit = onEdit
                    )
                }
            }
            if(visible.isEmpty() && !controller.loading) {
                item { EmptyPanel(if(query.isNotBlank()) "未找到相关任务" else "暂无任务", "") }
            }
        }
    }
}

@Composable
private fun CatalogSectionCard(
    category: String,
    tasks: List<TaskItem>,
    expanded: Boolean,
    forceExpanded: Boolean,
    onToggleExpand: () -> Unit,
    controller: OasController,
    onEdit: (String) -> Unit
) {
    val scheme = MaterialTheme.colorScheme
    Column(Modifier.fillMaxWidth()) {
        Row(
            Modifier
                .fillMaxWidth()
                .clickable(enabled = !forceExpanded, onClick = onToggleExpand)
                .padding(horizontal = 4.dp, vertical = 5.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Icon(
                painterResource(if(expanded) R.drawable.ic_oasx_expand_less else R.drawable.ic_oasx_expand_more),
                null,
                modifier = Modifier.size(15.dp),
                tint = scheme.onSurfaceVariant
            )
            Spacer(Modifier.width(2.dp))
            Text(
                category,
                fontSize = 11.5.sp,
                color = scheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f)
            )
            Text(tasks.size.toString(), fontSize = 11.5.sp, color = scheme.onSurfaceVariant)
        }
        if(expanded) {
            // OASX renders the catalog as a two-column grid of 32dp chips.
            Column(
                Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 4.dp),
                verticalArrangement = Arrangement.spacedBy(5.dp)
            ) {
                tasks.chunked(2).forEach { pair ->
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                        pair.forEach { task ->
                            CatalogTaskChip(task, controller, onEdit, Modifier.weight(1f))
                        }
                        if(pair.size == 1) Spacer(Modifier.weight(1f))
                    }
                }
            }
        }
        Spacer(Modifier.height(4.dp))
    }
}

/** 目录里的 32dp 任务 chip：勾选 + 名称 + 立即执行 / 延后，整格点开参数。 */
@Composable
private fun CatalogTaskChip(
    task: TaskItem,
    controller: OasController,
    onEdit: (String) -> Unit,
    modifier: Modifier = Modifier
) {
    val scheme = MaterialTheme.colorScheme
    val teal = oasxTeal()
    val isPending = task.id in controller.pending
    val locked = task.running || isPending || controller.bulkMode != "none"
    val canQuick = task.runnable && task.schedulable && !task.deferred && !locked && task.enabled
    val highlighted = task.enabled && !task.deferred

    Surface(
        onClick = { if(!task.deferred) onEdit(task.id) },
        modifier = modifier.height(32.dp),
        shape = RoundedCornerShape(OasDesignTokens.Radius.button),
        color = if(highlighted) teal.copy(alpha = 0.10f) else scheme.surfaceContainerLow,
        border = BorderStroke(
            1.dp,
            if(highlighted) teal.copy(alpha = 0.30f) else scheme.outlineVariant.copy(alpha = 0.55f)
        )
    ) {
        Row(
            Modifier.fillMaxSize().padding(horizontal = 6.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            if(task.schedulable && !task.deferred) {
                if(isPending) {
                    CircularProgressIndicator(Modifier.size(13.dp), strokeWidth = 1.5.dp)
                } else {
                    Icon(
                        painterResource(if(task.enabled) R.drawable.ic_oasx_check_circle else R.drawable.ic_oasx_unchecked),
                        if(task.enabled) "禁用 ${task.title}" else "启用 ${task.title}",
                        modifier = Modifier
                            .size(13.dp)
                            // OASX refuses the toggle outright and says why instead of greying
                            // the checkbox out: a silent no-op reads as a broken tap, and if the
                            // live running flag is ever stale the request would go through and
                            // the row would vanish while the engine keeps running it.
                            .clickable {
                                when {
                                    task.running -> controller.notify("「${task.title}」正在运行，无法取消勾选")
                                    isPending -> controller.notify("上一项修改正在提交，请稍候")
                                    controller.bulkMode != "none" -> controller.notify("批量操作进行中，请稍候")
                                    else -> controller.setEnabled(task, !task.enabled)
                                }
                            },
                        tint = if(task.enabled) teal else scheme.onSurfaceVariant
                    )
                }
            } else {
                Box(Modifier.size(13.dp))
            }
            Spacer(Modifier.width(4.dp))
            Text(
                task.title,
                fontSize = 12.sp,
                color = if(highlighted) scheme.onSurface else scheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f)
            )
            if(!task.deferred) {
                ChipIcon(
                    R.drawable.ic_oasx_flash_on, canQuick,
                    if(canQuick) "立即运行" else "任务未启用",
                    controller.appliedActions[task.id] == "run", oasxTeal()
                ) { controller.quickRun(task) }
                ChipIcon(
                    R.drawable.ic_oasx_schedule, canQuick,
                    if(canQuick) "置为等待" else "任务未启用",
                    controller.appliedActions[task.id] == "wait", oasxBlue()
                ) { controller.quickWait(task) }
            }
        }
    }
}

@Composable
private fun ChipIcon(iconRes: Int, enabled: Boolean, label: String,
                     active: Boolean = false, activeTint: Color = Color.Unspecified,
                     onClick: () -> Unit) {
    // Filled 26dp square with a real ripple, same as OASX's _RowIconButton(filled: true):
    // the shortcut has to read as a button, and the tint has to show which quick action
    // was just applied to this row.
    val tint = when {
        active -> activeTint
        !enabled -> oasxText3().copy(alpha = 0.30f)
        else -> oasxText3()
    }
    Surface(
        // Keep the tap: a disabled-looking shortcut explains why it cannot run
        // (task not enabled / running / pending) instead of doing nothing.
        onClick = onClick,
        modifier = Modifier.size(26.dp),
        shape = RoundedCornerShape(OasDesignTokens.Radius.button),
        color = oasxSurface2()
    ) {
        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            Icon(
                painterResource(iconRes),
                label,
                modifier = Modifier.size(13.dp),
                tint = tint
            )
        }
    }
}
