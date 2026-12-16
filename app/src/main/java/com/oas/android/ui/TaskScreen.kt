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

private enum class OverviewBucket { RUNNING, PENDING, WAITING }

/**
 * OASX `_PanelToolbar`: a teal "view" chip, the count text and a 28dp refresh square.
 * The task list has no search field upstream — search lives in the catalog only.
 */
@Composable
internal fun OasxPanelToolbar(
    label: String,
    countText: String,
    onRefresh: (() -> Unit)? = null
) {
    val teal = oasxTeal()
    Row(
        Modifier.fillMaxWidth().padding(start = 14.dp, end = 14.dp, top = 12.dp, bottom = 10.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Surface(
            shape = RoundedCornerShape(OasDesignTokens.Radius.button),
            color = oasxTealDim(),
            border = BorderStroke(1.dp, teal.copy(alpha = 0.45f))
        ) {
            Box(Modifier.height(OasDesignTokens.Size.chip + 2.dp).padding(horizontal = 12.dp), contentAlignment = Alignment.Center) {
                Text(label, fontSize = 12.5.sp, fontWeight = FontWeight.SemiBold, color = teal)
            }
        }
        Spacer(Modifier.width(8.dp))
        Text(
            countText,
            fontSize = 12.sp,
            color = oasxText3(),
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f)
        )
        if(onRefresh != null) {
            Surface(
                onClick = onRefresh,
                modifier = Modifier.size(OasDesignTokens.Size.iconButton),
                shape = RoundedCornerShape(OasDesignTokens.Radius.button),
                color = oasxSurface2(),
                border = BorderStroke(1.dp, oasxBorder())
            ) {
                Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    Icon(Icons.Default.Refresh, "刷新", modifier = Modifier.size(16.dp), tint = oasxText2())
                }
            }
        }
    }
}

@Composable
fun TaskStatusPanel(controller: OasController, onEdit: (String) -> Unit, onDevice: () -> Unit, dayIndex: Int = 0) {
    var editingTimeFor by remember { mutableStateOf<TaskItem?>(null) }

    val enabled = remember(controller.tasks, controller.active, dayIndex) {
        val today = LocalDate.now()
        val list = controller.tasks
            .filter { it.enabled && it.runnable && dashboardDayIndex(it, today) == dayIndex }
        list.sortedWith(compareBy<TaskItem> { bucketPriority(bucketOf(it)) }.thenBy { it.nextRun })
    }

    Column(Modifier.fillMaxSize()) {
        OasxPanelToolbar(
            label = "任务",
            countText = "共 ${enabled.size} 项",
            onRefresh = { controller.refresh() }
        )
        if(!controller.connected || !controller.environmentReady) {
            Box(Modifier.padding(horizontal = 12.dp)) { DeviceReadinessCard(controller, onDevice) }
            Spacer(Modifier.height(8.dp))
        }
        LazyColumn(Modifier.weight(1f).fillMaxWidth(), contentPadding = PaddingValues(start = 8.dp, end = 8.dp, bottom = 8.dp)) {
            if(enabled.isEmpty()) {
                item {
                    EmptyPanel("暂无已启用任务", "在总览页勾选加入计划")
                }
            } else {
                // 不设 item key：quickWait/quickRun 把队首任务挪到队尾时，
                // LazyColumn 不会为了追这一行把视口滚下去（上游 1.0.3 的修法）。
                items(enabled.size) { index ->
                    val task = enabled[index]
                    TaskStatusRow(
                        task = task,
                        // OASX marks the head of the queue as the row that will run next.
                        selected = index == 0,
                        locked = task.running || task.id in controller.pending || controller.bulkMode != "none",
                        onToggleEnabled = { controller.setEnabled(task, !task.enabled) },
                        onQuickRun = { controller.quickRun(task) },
                        onQuickWait = { controller.quickWait(task) },
                        onEditTask = { onEdit(task.id) },
                        onClickTime = { editingTimeFor = task }
                    )
                }
            }
        }
    }

    editingTimeFor?.let { task ->
        TaskDateTimeDialog(
            initial = parseOasxDateTime(task.nextRun) ?: LocalDateTime.now(),
            title = task.title,
            onDismiss = { editingTimeFor = null },
            onConfirm = { value ->
                controller.setNextRun(task, value.format(DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss")))
                editingTimeFor = null
            }
        )
    }
}

/**
 * OASX `_TaskRowTile`: a 44dp single line with a 15dp enable circle, a 44dp HH:mm column,
 * the task name, and four 13dp glyphs (type, run, wait, params).
 *
 * The selection bar used to be an inline 2dp box; upstream lays it over the left inset
 * with a Stack so the row content does not shift by 10px when it becomes selected.
 */
@Composable
private fun TaskStatusRow(
    task: TaskItem,
    selected: Boolean,
    locked: Boolean,
    onToggleEnabled: () -> Unit,
    onQuickRun: () -> Unit,
    onQuickWait: () -> Unit,
    onEditTask: () -> Unit,
    onClickTime: () -> Unit
) {
    val bucket = bucketOf(task)
    val teal = oasxTeal()
    val canSchedule = task.schedulable && !locked
    val typeIconRes = when(bucket) {
        OverviewBucket.RUNNING -> R.drawable.ic_oasx_flash_on
        OverviewBucket.PENDING -> R.drawable.ic_oasx_layers
        OverviewBucket.WAITING -> R.drawable.ic_oasx_schedule
    }
    val typeColor = when(bucket) {
        OverviewBucket.RUNNING -> oasxStateGreen()
        OverviewBucket.PENDING -> oasxStateYellow()
        OverviewBucket.WAITING -> oasxText3()
    }

    Box(
        Modifier
            .fillMaxWidth()
            .padding(bottom = 3.dp)
            .height(OasDesignTokens.Size.row)
            .clip(RoundedCornerShape(OasDesignTokens.Radius.menu))
            .background(if(selected) oasxSelectedBg() else androidx.compose.ui.graphics.Color.Transparent)
            .border(
                1.dp,
                if(selected) oasxSelectedBorder() else androidx.compose.ui.graphics.Color.Transparent,
                RoundedCornerShape(OasDesignTokens.Radius.menu)
            ),
        contentAlignment = Alignment.CenterStart
    ) {
        Row(
            Modifier.fillMaxSize().padding(horizontal = 10.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            // 15dp glyph padded to a 25dp hit area — the icon alone is too small to tap.
            Box(
                // Always clickable: mutateSchedule() explains why a running/pending/bulk
                // task cannot be toggled instead of the tap looking dead (OASX parity).
                Modifier.size(25.dp).clickable(onClick = onToggleEnabled),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    painterResource(if(task.enabled) R.drawable.ic_oasx_check_circle else R.drawable.ic_oasx_unchecked),
                    if(task.enabled) "禁用 ${task.title}" else "启用 ${task.title}",
                    modifier = Modifier.size(15.dp),
                    tint = if(locked) oasxStateGreen() else teal
                )
            }
            Spacer(Modifier.width(3.dp))
            Text(
                formatOasxClockOnly(task.nextRun).ifBlank { "--:--" },
                fontSize = 12.sp,
                color = oasxText3(),
                maxLines = 1,
                modifier = Modifier
                    .width(44.dp)
                    .clickable(enabled = canSchedule, onClick = onClickTime)
            )
            Row(Modifier.weight(1f), verticalAlignment = Alignment.CenterVertically) {
                Text(
                    task.title,
                    fontSize = 13.sp,
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f, fill = false)
                )
                if(task.running) {
                    Surface(
                        shape = RoundedCornerShape(5.dp),
                        color = oasxStateGreen().copy(alpha = 0.12f),
                        modifier = Modifier.padding(start = 6.dp)
                    ) {
                        Box(Modifier.padding(horizontal = 6.dp, vertical = 1.dp)) {
                            Text("运行中", fontSize = 10.5.sp, color = oasxStateGreen())
                        }
                    }
                }
            }
            Spacer(Modifier.width(6.dp))
            // Unfilled type glyph, then the three 26dp quick-action squares.
            Box(Modifier.size(22.dp), contentAlignment = Alignment.Center) {
                Icon(painterResource(typeIconRes), null, modifier = Modifier.size(13.dp), tint = typeColor)
            }
            RowActionIcon(R.drawable.ic_oasx_flash_on, "立即运行", canSchedule, onQuickRun)
            RowActionIcon(R.drawable.ic_oasx_schedule, "置为等待", canSchedule, onQuickWait)
            RowActionIcon(R.drawable.ic_oasx_tune, "打开任务参数", true, onEditTask)
        }
        if(selected) {
            Box(
                Modifier
                    .padding(start = 4.dp)
                    .width(2.dp)
                    .height(18.dp)
                    .background(teal, RoundedCornerShape(2.dp))
            )
        }
    }
}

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
        !enabled -> oasxText3().copy(alpha = 0.30f)
        active -> activeTint
        else -> oasxText3()
    }
    Surface(
        onClick = onClick,
        enabled = enabled,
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

@Composable
private fun TaskActionButtons(
    canQuickSchedule: Boolean,
    onQuickRun: () -> Unit,
    onQuickWait: () -> Unit,
    onOpenParams: () -> Unit
) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        RowActionIcon(R.drawable.ic_oasx_flash_on, "立即运行", canQuickSchedule, onQuickRun)
        RowActionIcon(R.drawable.ic_oasx_schedule, "置为等待", canQuickSchedule, onQuickWait)
        RowActionIcon(R.drawable.ic_oasx_tune, "打开任务参数", true, onOpenParams)
    }
}

/** 26dp 圆角方块快捷键，对齐 OASX _RowIconButton(filled: true)：surface2 底 + 13dp 图标。 */
@Composable
private fun RowActionIcon(iconRes: Int, label: String, enabled: Boolean, onClick: () -> Unit) {
    Surface(
        onClick = onClick,
        enabled = enabled,
        modifier = Modifier.padding(start = 3.dp).size(26.dp),
        shape = RoundedCornerShape(OasDesignTokens.Radius.button),
        color = oasxSurface2()
    ) {
        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            Icon(
                painterResource(iconRes),
                label,
                modifier = Modifier.size(13.dp),
                tint = if(enabled) oasxText3() else oasxText3().copy(alpha = 0.30f)
            )
        }
    }
}

@Composable
private fun TaskDateTimeDialog(
    initial: LocalDateTime,
    title: String,
    onDismiss: () -> Unit,
    onConfirm: (LocalDateTime) -> Unit
) {
    OasxWheelDateTimeSheet(
        initial = initial,
        title = "设置 $title 执行时间",
        onDismiss = onDismiss,
        onConfirm = onConfirm
    )
}

private fun parseOasxDateTime(value: String): LocalDateTime? = try {
    if(value.isBlank() || value == "null") null else LocalDateTime.parse(value.trim().replace(' ', 'T'))
} catch(_: Exception) { null }

fun isTaskDueOrNow(value: String): Boolean {
    val dt = parseOasxDateTime(value) ?: return true
    return !dt.isAfter(LocalDateTime.now())
}

private fun bucketOf(task: TaskItem): OverviewBucket = when {
    task.running -> OverviewBucket.RUNNING
    isTaskDueOrNow(task.nextRun) -> OverviewBucket.PENDING
    else -> OverviewBucket.WAITING
}

private fun bucketPriority(bucket: OverviewBucket): Int = when(bucket) {
    OverviewBucket.RUNNING -> 0
    OverviewBucket.PENDING -> 1
    OverviewBucket.WAITING -> 2
}

fun formatOasxClockOnly(value: String): String {
    val dt = parseOasxDateTime(value) ?: return ""
    // OASX shows HH:mm in list rows and preset previews; seconds only add noise there.
    return dt.format(DateTimeFormatter.ofPattern("HH:mm"))
}

private fun formatOasxNextRun(value: String): String {
    val dt = parseOasxDateTime(value) ?: return if(value.isBlank() || value == "null") "未设置时间" else value
    return dt.format(DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss"))
}

@Composable
fun LoadingPanel(text: String) {
    Row(Modifier.fillMaxWidth().padding(24.dp), horizontalArrangement = Arrangement.Center, verticalAlignment = Alignment.CenterVertically) {
        CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp)
        Spacer(Modifier.width(12.dp))
        Text(text, style = MaterialTheme.typography.bodyMedium)
    }
}

@Composable
fun EmptyPanel(title: String, detail: String) {
    Column(Modifier.fillMaxWidth().padding(vertical = 32.dp, horizontal = 16.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        Icon(Icons.AutoMirrored.Filled.List, null, Modifier.size(32.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
        Text(title, style = MaterialTheme.typography.titleSmall, modifier = Modifier.padding(top = 12.dp))
        if(detail.isNotBlank()) Text(detail, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(top = 8.dp))
    }
}

@Composable
fun ErrorPanel(detail: String, retry: () -> Unit) {
    OasCard {
        Column(Modifier.padding(16.dp)) {
            Text(detail, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
            TextButton(onClick = retry) { Text("重试") }
        }
    }
}
