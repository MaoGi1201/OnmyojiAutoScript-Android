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
                        appliedAction = controller.appliedActions[task.id],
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
internal fun TaskStatusRow(
    task: TaskItem,
    selected: Boolean,
    locked: Boolean,
    onToggleEnabled: () -> Unit,
    onQuickRun: () -> Unit,
    onQuickWait: () -> Unit,
    onEditTask: () -> Unit,
    onClickTime: () -> Unit,
    appliedAction: String? = null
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
            RowActionIcon(R.drawable.ic_oasx_flash_on, "立即运行", canSchedule, onQuickRun,
                active = appliedAction == "run", activeTint = oasxTeal())
            RowActionIcon(R.drawable.ic_oasx_schedule, "置为等待", canSchedule, onQuickWait,
                active = appliedAction == "wait", activeTint = oasxBlue())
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


@Composable
internal fun TaskActionButtons(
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
internal fun RowActionIcon(iconRes: Int, label: String, enabled: Boolean, onClick: () -> Unit,
                           active: Boolean = false, activeTint: Color = Color.Unspecified) {
    Surface(
        // Always clickable: a locked/running row must explain the refusal instead of
        // swallowing the tap silently (mutateSchedule notifies why).
        onClick = onClick,
        modifier = Modifier.padding(start = 3.dp).size(26.dp),
        shape = RoundedCornerShape(OasDesignTokens.Radius.button),
        color = oasxSurface2()
    ) {
        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            Icon(
                painterResource(iconRes),
                label,
                modifier = Modifier.size(13.dp),
                // OASX _TaskRowTile: the shortcut just applied (run/wait) stays tinted
                // teal/blue until another action or the run ends.
                tint = when {
                    active -> activeTint
                    enabled -> oasxText3()
                    else -> oasxText3().copy(alpha = 0.30f)
                }
            )
        }
    }
}

@Composable
internal fun TaskDateTimeDialog(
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
