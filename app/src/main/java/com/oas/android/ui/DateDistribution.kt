// OASX 0.3.25 dashboard_home_tasks.dart (_DateDistributionCard) adapted for native Android.
package com.oas.android.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.temporal.ChronoUnit

/** OASX 的日期桶：0 = 今天（含逾期与解析失败），1..7 = 之后第 N 天，-1 = 超出 7 天窗口。 */
internal fun dashboardDayIndex(task: TaskItem, today: LocalDate): Int {
    if(task.running || task.nextRun.isBlank()) return 0
    val date = try {
        LocalDateTime.parse(task.nextRun.replace(' ', 'T')).toLocalDate()
    } catch(_: Exception) {
        return 0
    }
    if(!date.isAfter(today)) return 0
    val index = ChronoUnit.DAYS.between(today, date).toInt()
    return if(index in 1..7) index else -1
}

/** 今天起连续 8 天的任务计数，口径与 OASX buildDashboardDayCounts 一致。 */
internal fun dashboardDayCounts(tasks: List<TaskItem>, today: LocalDate): IntArray {
    val counts = IntArray(8)
    tasks.forEach { task ->
        val index = dashboardDayIndex(task, today)
        if(index in counts.indices) counts[index]++
    }
    return counts
}

private fun dayLabel(offset: Int, today: LocalDate): String {
    if(offset == 0) return "今天"
    return when(today.plusDays(offset.toLong()).dayOfWeek.value) {
        1 -> "周一"; 2 -> "周二"; 3 -> "周三"; 4 -> "周四"
        5 -> "周五"; 6 -> "周六"; else -> "周日"
    }
}

/** 日期分布卡：今天起 8 天的任务数量一览，点选即筛选下方队列。 */
@Composable
internal fun DateDistributionCard(
    tasks: List<TaskItem>,
    selected: Int,
    onSelect: (Int) -> Unit
) {
    val today = LocalDate.now()
    val counts = remember(tasks, today) { dashboardDayCounts(tasks, today) }
    val total = counts.sum()
    val scheme = MaterialTheme.colorScheme
    val teal = oasxTeal()

    Surface(
        modifier = Modifier.fillMaxWidth().height(114.dp),
        shape = RoundedCornerShape(OasDesignTokens.Radius.card),
        color = oasxCard(),
        border = BorderStroke(1.dp, oasxBorder())
    ) {
        Column(Modifier.fillMaxSize().padding(horizontal = 14.dp, vertical = 12.dp)) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text("任务日期分布", fontSize = 13.5.sp, fontWeight = FontWeight.Bold)
                Spacer(Modifier.width(8.dp))
                Text("未来7天", fontSize = 12.sp, color = oasxText3())
                Spacer(Modifier.weight(1f))
                Text("共 $total 项", fontSize = 12.sp, color = oasxText3())
            }
            Spacer(Modifier.height(12.dp))
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.Top) {
                for(index in counts.indices) {
                    val isSelected = index == selected
                    Column(
                        Modifier.weight(1f),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.Top
                    ) {
                        Text(
                            dayLabel(index, today),
                            fontSize = 11.sp,
                            color = if(isSelected) teal else oasxText3()
                        )
                        Spacer(Modifier.height(7.dp))
                        Surface(
                            onClick = { onSelect(index) },
                            modifier = Modifier.size(30.dp),
                            shape = RoundedCornerShape(OasDesignTokens.Radius.button),
                            color = if(isSelected) oasxTealDim() else oasxSurface2(),
                            border = if(isSelected) BorderStroke(1.dp, teal.copy(alpha = 0.35f)) else null
                        ) {
                            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                                Text(
                                    counts[index].toString(),
                                    fontSize = 13.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    color = if(isSelected) teal else oasxText2()
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}
