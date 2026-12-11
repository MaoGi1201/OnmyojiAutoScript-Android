package com.oas.android.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material3.Checkbox
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExposedDropdownMenuBox
import androidx.compose.material3.ExposedDropdownMenuDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.MenuAnchorType
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import org.json.JSONArray
import org.json.JSONObject

/**
 * 多选枚举（后端 `List[Enum]`，例如活动爬塔的 `task_sequence`）。
 *
 * 外壳与同表单的单选枚举（`OasxEnumDropdown`）保持同一套渲染：只读
 * `OutlinedTextField` + `ExposedDropdownMenu`，圆角、内边距、字号都用 M3 默认值，
 * 不另起 Dialog 和自绘 Surface —— 否则多选和单选在同一条表单里像两个 App。
 *
 * 口径对齐桌面 OASX：
 *  - 闭合态把已选项按存储顺序用「、」连成一行，空值走 placeholder；
 *  - 展开面板勾选，点「完成」才提交，划走/取消等于放弃这次改动；
 *  - 已选区每行一个「↑」按钮，逐次上移；**顺序即执行顺序**（后端数组顺序就是
 *    执行顺序），所以勾选只追加到末尾、取消只摘掉，不重排。
 */

private val MultiEnumRowHeight = 48.dp

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun OasxMultiEnumField(
    selected: List<String>,
    options: List<String>,
    labelOf: (String) -> String,
    onCommit: (List<String>) -> Unit
) {
    var expanded by remember { mutableStateOf(false) }
    // Draft resets whenever the panel opens, so an abandoned edit never leaks back.
    var draft by remember(expanded, selected) { mutableStateOf(selected.toList()) }
    val summary = formatMultiSelect(selected, labelOf)

    ExposedDropdownMenuBox(
        expanded = expanded,
        onExpandedChange = { expanded = it },
        modifier = Modifier.fillMaxWidth()
    ) {
        OutlinedTextField(
            value = summary,
            onValueChange = {},
            readOnly = true,
            singleLine = true,
            placeholder = { Text("未选择") },
            trailingIcon = { ExposedDropdownMenuDefaults.TrailingIcon(expanded = expanded) },
            shape = RoundedCornerShape(8.dp),
            modifier = Modifier
                .fillMaxWidth()
                .menuAnchor(MenuAnchorType.PrimaryNotEditable)
        )
        ExposedDropdownMenu(
            expanded = expanded,
            onDismissRequest = {
                expanded = false
                draft = selected.toList()
            }
        ) {
            val unknown = selected.filter { it !in options }
            val remaining = options.filter { it !in draft }

            Text(
                if (draft.isEmpty()) "已选：未选择" else "已选 ${draft.size} 项（↑ 上移调整顺序）",
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.primary,
                modifier = Modifier.padding(start = 12.dp, end = 12.dp, top = 8.dp, bottom = 2.dp)
            )
            if (draft.isEmpty()) {
                Text(
                    "勾选下方选项后按「完成」",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(start = 12.dp, end = 12.dp, bottom = 6.dp)
                )
            } else {
                MultiEnumSelectedRows(
                    items = draft,
                    labelOf = labelOf,
                    onRemove = { value -> draft = draft.filter { it != value } },
                    onMove = { from, to ->
                        if (from != to && to in draft.indices) {
                            val next = draft.toMutableList()
                            next.add(to, next.removeAt(from))
                            draft = next
                        }
                    }
                )
            }
            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.6f))
            Text(
                "可选项",
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.primary,
                modifier = Modifier.padding(start = 12.dp, end = 12.dp, top = 6.dp, bottom = 2.dp)
            )
            Column(Modifier.heightIn(max = 220.dp).verticalScroll(rememberScrollState())) {
                remaining.forEach { value ->
                    DropdownMenuItem(
                        text = { Text(labelOf(value), maxLines = 1, overflow = TextOverflow.Ellipsis) },
                        onClick = { if (value !in draft) draft = draft + value },
                        trailingIcon = { Checkbox(checked = false, onCheckedChange = null) }
                    )
                }
                unknown.forEach { value ->
                    DropdownMenuItem(
                        text = { Text(labelOf(value), maxLines = 1, overflow = TextOverflow.Ellipsis) },
                        onClick = { draft = draft.filter { it != value } },
                        trailingIcon = { Checkbox(checked = true, onCheckedChange = null) }
                    )
                }
                if (remaining.isEmpty() && unknown.isEmpty()) {
                    Text(
                        "该枚举没有其它可选项",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(start = 12.dp, end = 12.dp, top = 6.dp, bottom = 8.dp)
                    )
                }
            }

            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.6f))
            Row(
                Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 4.dp),
                horizontalArrangement = Arrangement.End,
                verticalAlignment = Alignment.CenterVertically
            ) {
                TextButton(onClick = {
                    expanded = false
                    draft = selected.toList()
                }) { Text("取消") }
                Spacer(Modifier.width(4.dp))
                TextButton(onClick = {
                    expanded = false
                    if (draft != selected) onCommit(draft)
                }) { Text("完成") }
            }
        }
    }
}

/** 已选区：与菜单项同高，每行一个「上移」按钮，首行禁用。 */
@Composable
private fun MultiEnumSelectedRows(
    items: List<String>,
    labelOf: (String) -> String,
    onRemove: (String) -> Unit,
    onMove: (Int, Int) -> Unit
) {
    Column(Modifier.fillMaxWidth()) {
        items.forEachIndexed { index, value ->
            Row(
                modifier = Modifier.fillMaxWidth().height(MultiEnumRowHeight),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    labelOf(value),
                    Modifier.weight(1f).padding(start = 12.dp, end = 4.dp),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    style = MaterialTheme.typography.bodyMedium
                )
                IconButton(
                    onClick = { if (index > 0) onMove(index, index - 1) },
                    enabled = index > 0,
                    modifier = Modifier.size(36.dp)
                ) {
                    Icon(
                        Icons.Default.KeyboardArrowUp,
                        contentDescription = "上移",
                        modifier = Modifier.size(20.dp),
                        tint = if (index > 0) MaterialTheme.colorScheme.onSurfaceVariant
                        else MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.38f)
                    )
                }
                Box(Modifier.padding(end = 4.dp)) {
                    Checkbox(checked = true, onCheckedChange = { onRemove(value) })
                }
            }
        }
    }
}

/**
 * 多选值的解析，口径对齐后端 `module/config/multi_select.py::normalize_multi_select`：
 * `null`/空串 → 空；数组（含嵌套）→ 展平；`[...]`/`"..."` 文本 → 先当 JSON；
 * 其余文本按中英文逗号、分号、换行切分。同一份配置在 `/args`、导入 JSON、
 * 手写 YAML 之间来回时不会读丢。
 */
fun parseMultiSelectValue(value: Any?): List<String> {
    if (value == null || value == JSONObject.NULL) return emptyList()
    if (value is JSONArray) {
        val result = mutableListOf<String>()
        for (i in 0 until value.length()) result += parseMultiSelectValue(value.opt(i))
        return result
    }
    if (value is Collection<*>) {
        val result = mutableListOf<String>()
        value.forEach { result += parseMultiSelectValue(it) }
        return result
    }
    val text = value.toString().trim()
    if (text.isEmpty()) return emptyList()
    if (text.startsWith("[") || text.startsWith("\"")) {
        try {
            return parseMultiSelectValue(if (text.startsWith("[")) JSONArray(text) else text.trim('"'))
        } catch (_: Throwable) {
            // 不是合法 JSON 就按普通文本走分隔符，别把用户输入整段吞掉。
        }
    }
    return text.split(Regex("[,，;；\n\r]+")).map { it.trim() }.filter { it.isNotEmpty() }
}

/** 闭合态文案：按存储顺序用「、」连接，逐项走翻译表。 */
fun formatMultiSelect(values: List<String>, labelOf: (String) -> String): String =
    if (values.isEmpty()) "" else values.joinToString("、") { labelOf(it) }
