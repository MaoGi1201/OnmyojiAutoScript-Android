// OASX args/index.dart, argument_view.dart & task_parameter_panel.dart adapted for native Android.
//
// Data source: GET /{script}/{task}/args (ConfigModel.script_task) and per-field
// PUT /{script}/{task}/{group}/{arg}/value (script_set_arg). No whole-form save and no
// schema round-trip any more — see docs/oasx-contract.md §3/§4.1.
package com.oas.android.ui

import android.content.res.Configuration
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.oas.android.R
import com.oas.android.api.OasArgument
import org.json.JSONObject
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter

@Composable
fun OasxTaskParameterPanel(
    controller: OasController,
    id: String,
    onBack: () -> Unit,
    showTopTitleBar: Boolean
) {
    val definitionGroups = controller.argGroups
    val revision = controller.editorRevision
    val task = controller.tasks.find { it.id == id }
    val title = task?.title ?: when(id) { "GlobalGame" -> "全局配置"; "Script" -> "脚本"; else -> id }
    val hiddenGroups = if(id == "Script") setOf("device") else emptySet()
    val hiddenFields = if(id == "Script") mapOf("optimization" to setOf("close_emulator_limit_time", "emulator_startup_lead_time")) else emptyMap()
    val model = remember(id, definitionGroups, revision) {
        if(definitionGroups.isEmpty()) null
        else OasArgsDraftModel(definitionGroups, controller.labels, revision, hiddenGroups, hiddenFields)
    }
    var localError by remember(id) { mutableStateOf("") }
    var showImportDialog by remember { mutableStateOf(false) }
    val version = model?.version ?: 0
    val dirtyCount = remember(model, version) { model?.dirty?.size ?: 0 }

    fun save(runAfter: Boolean) {
        val currentModel = model ?: return
        try {
            localError = ""
            val changes = currentModel.changes()
            controller.saveEditorArgs(id, changes, runAfter) {
                currentModel.commit()
                if(runAfter) onBack()
            }
        } catch(problem: Throwable) {
            localError = problem.message ?: "配置输入无效"
        }
    }

    Column(Modifier.fillMaxSize()) {
        // OASX TaskParameterPanel header row
        Row(
            Modifier
                .fillMaxWidth()
                .padding(
                    horizontal = if(showTopTitleBar) 8.dp else 0.dp,
                    vertical = if(showTopTitleBar) 6.dp else 2.dp
                ),
            verticalAlignment = Alignment.CenterVertically
        ) {
            IconButton(onClick = onBack, modifier = Modifier.size(40.dp)) {
                Icon(Icons.AutoMirrored.Filled.ArrowBack, "返回")
            }
            Spacer(Modifier.width(4.dp))
            Text(
                title,
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.Medium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f)
            )
            if(id != "GlobalGame" && id != "Script") {
                IconButton(onClick = { showImportDialog = true }, enabled = !controller.editorBusy, modifier = Modifier.size(34.dp)) {
                    Icon(painterResource(R.drawable.ic_oasx_download), "导入任务 JSON", modifier = Modifier.size(18.dp))
                }
                IconButton(onClick = { controller.exportTaskJson(id, copyOnly = false) }, enabled = !controller.editorBusy, modifier = Modifier.size(34.dp)) {
                    Icon(painterResource(R.drawable.ic_oasx_upload), "导出任务 JSON", modifier = Modifier.size(18.dp))
                }
                IconButton(onClick = { controller.exportTaskJson(id, copyOnly = true) }, enabled = !controller.editorBusy, modifier = Modifier.size(34.dp)) {
                    Icon(painterResource(R.drawable.ic_oasx_copy), "复制任务 JSON", modifier = Modifier.size(18.dp))
                }
            }
            if(dirtyCount > 0) {
                TextButton(
                    onClick = { save(false) },
                    enabled = model != null && !controller.editorBusy
                ) { Text("保存") }
            }
            if(task?.runnable == true) {
                FilledTonalButton(
                    onClick = { save(true) },
                    enabled = model != null && !controller.active && !controller.busy && !controller.editorBusy && controller.connected && controller.environmentReady,
                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp)
                ) {
                    Icon(Icons.Default.PlayArrow, null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(4.dp))
                    Text("运行此任务")
                }
            }
        }

        val error = localError.ifBlank { controller.editorError }
        if(error.isNotBlank()) {
            Text(
                error,
                modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.error
            )
        }
        if(model == null && error.isBlank()) {
            Box(Modifier.weight(1f).fillMaxWidth()) { LoadingPanel("正在载入配置…") }
        } else if(model != null) {
            LazyColumn(
                modifier = Modifier.weight(1f).fillMaxWidth(),
                contentPadding = PaddingValues(start = 6.dp, end = 6.dp, top = 4.dp, bottom = 12.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                items(model.groupNames, key = { "$id-$revision-$it" }) { groupName ->
                    OasxArgGroupCard(
                        model = model,
                        groupName = groupName,
                        args = definitionGroups[groupName].orEmpty(),
                        customTaskEntries = controller.customTaskEntries,
                        busy = controller.editorBusy,
                        onRemoveCustomTaskEntry = controller::removeCustomTaskEntry
                    )
                }
            }
        }

        // OASX ArgsDraftBar when changes are staged
        if(dirtyCount > 0 && model != null) {
            Surface(
                color = MaterialTheme.colorScheme.surfaceContainerHigh,
                border = BorderStroke(0.5.dp, MaterialTheme.colorScheme.outlineVariant)
            ) {
                Row(
                    Modifier.fillMaxWidth().navigationBarsPadding().imePadding().padding(horizontal = 12.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        "待保存更改: $dirtyCount",
                        style = MaterialTheme.typography.bodyMedium,
                        modifier = Modifier.weight(1f),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    TextButton(onClick = { model.discard(); localError = "" }) { Text("取消") }
                    Spacer(Modifier.width(8.dp))
                    Button(
                        onClick = { save(false) },
                        enabled = !controller.editorBusy,
                        shape = RoundedCornerShape(10.dp)
                    ) { Text("保存配置") }
                }
            }
        }
    }

    if(showImportDialog) {
        TaskJsonImportDialog(
            taskTitle = title,
            onPickFile = { onFile -> controller.onPickJsonFile?.invoke { _, text -> onFile(text) } },
            onDismiss = { showImportDialog = false },
            onConfirm = { text ->
                showImportDialog = false
                controller.importTaskJson(id, text)
            }
        )
    }
}

@Composable
private fun TaskJsonImportDialog(
    taskTitle: String,
    onPickFile: ((String) -> Unit) -> Unit,
    onDismiss: () -> Unit,
    onConfirm: (String) -> Unit
) {
    var jsonText by remember { mutableStateOf("") }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("导入 $taskTitle JSON") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text("粘贴任务 JSON 文本，或从文件选择 .json 配置。", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                OutlinedTextField(
                    value = jsonText,
                    onValueChange = { jsonText = it },
                    placeholder = { Text("{\"scheduler\": ...}") },
                    minLines = 3,
                    maxLines = 6,
                    shape = RoundedCornerShape(8.dp),
                    modifier = Modifier.fillMaxWidth()
                )
                OutlinedButton(
                    onClick = { onPickFile { picked -> onConfirm(picked) } },
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(8.dp)
                ) {
                    Icon(painterResource(R.drawable.ic_oasx_download), null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(6.dp))
                    Text("选择 JSON 文件")
                }
            }
        },
        confirmButton = {
            Button(onClick = { onConfirm(jsonText) }, enabled = jsonText.isNotBlank()) { Text("导入") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("取消") } }
    )
}

@Composable
private fun OasxArgGroupCard(
    model: OasArgsDraftModel,
    groupName: String,
    args: List<OasArgument>,
    customTaskEntries: List<Pair<String, String>> = emptyList(),
    busy: Boolean = false,
    onRemoveCustomTaskEntry: (String) -> Unit = {}
) {
    // OASX ExpansionTile defaults initiallyExpanded = true.
    var expanded by remember(groupName) { mutableStateOf(true) }
    val hidden = model.hiddenFields[groupName].orEmpty()
    val visible = remember(args, hidden) { args.filter { it.name !in hidden } }

    // CustomTask 的编排控件：任务清单多选排序、追加同类任务、选择编辑条目、删除条目。
    // 选中条目的独立参数分组由后端合并进同一页，继续走下方通用卡片。
    if(groupName == "task_list" && visible.any { it.name == "task_types" }) {
        OasxCustomTaskListCard(
            model = model,
            groupName = groupName,
            args = visible,
            entries = customTaskEntries,
            busy = busy,
            onRemoveEntry = onRemoveCustomTaskEntry
        )
        return
    }

    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(10.dp),
        color = MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.24f)
    ) {
        Column(Modifier.fillMaxWidth()) {
            Row(
                Modifier
                    .fillMaxWidth()
                    .clickable { expanded = !expanded }
                    .padding(horizontal = 14.dp, vertical = 12.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    model.label(groupName),
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Medium,
                    modifier = Modifier.weight(1f)
                )
                Icon(
                    painterResource(if(expanded) R.drawable.ic_oasx_expand_less else R.drawable.ic_oasx_expand_more),
                    null,
                    modifier = Modifier.size(22.dp),
                    tint = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            if(expanded) {
                HorizontalDivider(
                    modifier = Modifier.padding(horizontal = 12.dp),
                    thickness = 0.8.dp,
                    color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.7f)
                )
                Column(
                    Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 10.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    visible.forEach { arg ->
                        key(arg.name) {
                            OasxArgField(model = model, group = groupName, arg = arg)
                        }
                    }
                }
            }
        }
    }
}

/** CustomTask 编排控件：对齐桌面 CustomTask.oasx_args 的 task_list 组。 */
@Composable
private fun OasxCustomTaskListCard(
    model: OasArgsDraftModel,
    groupName: String,
    args: List<OasArgument>,
    entries: List<Pair<String, String>>,
    busy: Boolean,
    onRemoveEntry: (String) -> Unit
) {
    var expanded by remember(groupName) { mutableStateOf(true) }
    val byName = remember(args) { args.associateBy { it.name } }
    val typesArg = byName["task_types"]
    val appendArg = byName["append_entry"]
    val selectedArg = byName["selected_entry"]
    val selectedLabel = if(selectedArg == null) "" else model.valueOf(groupName, selectedArg)?.toString().orEmpty()

    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(10.dp),
        color = MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.24f)
    ) {
        Column(Modifier.fillMaxWidth()) {
            Row(
                Modifier
                    .fillMaxWidth()
                    .clickable { expanded = !expanded }
                    .padding(horizontal = 14.dp, vertical = 12.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    "自定义任务列表",
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Medium,
                    modifier = Modifier.weight(1f)
                )
                Icon(
                    painterResource(if(expanded) R.drawable.ic_oasx_expand_less else R.drawable.ic_oasx_expand_more),
                    null,
                    modifier = Modifier.size(22.dp),
                    tint = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            if(expanded) {
                HorizontalDivider(
                    modifier = Modifier.padding(horizontal = 12.dp),
                    thickness = 0.8.dp,
                    color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.7f)
                )
                Column(
                    Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 10.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    if(typesArg != null) {
                        OasxArgumentLayout(
                            title = model.label(typesArg.title),
                            description = model.descriptionOf(typesArg),
                            control = {
                                OasxMultiEnumField(
                                    selected = parseMultiSelectValue(model.valueOf(groupName, typesArg)),
                                    options = typesArg.enumEnum.orEmpty(),
                                    labelOf = { model.label(it) },
                                    onCommit = { model.stage(groupName, typesArg, it) }
                                )
                            }
                        )
                    }
                    if(appendArg != null) {
                        val current = model.valueOf(groupName, appendArg)?.toString().orEmpty()
                        val options = appendArg.enumEnum.orEmpty().map { it to model.label(it) }
                        OasxArgumentLayout(
                            title = model.label(appendArg.title),
                            description = model.descriptionOf(appendArg),
                            control = {
                                OasxEnumDropdown(
                                    selectedLabel = options.firstOrNull { it.first == current }?.second ?: model.label(current),
                                    options = options,
                                    onSelect = { raw -> if(raw != current) model.stage(groupName, appendArg, raw) }
                                )
                            }
                        )
                    }
                    if(selectedArg != null && entries.size > 1) {
                        val current = model.valueOf(groupName, selectedArg)?.toString().orEmpty()
                        val options = selectedArg.enumEnum.orEmpty().map { it to it }
                        OasxArgumentLayout(
                            title = model.label(selectedArg.title),
                            description = model.descriptionOf(selectedArg),
                            control = {
                                OasxEnumDropdown(
                                    selectedLabel = current,
                                    options = options,
                                    onSelect = { raw -> if(raw != current) model.stage(groupName, selectedArg, raw) }
                                )
                            }
                        )
                    }
                    if(entries.isNotEmpty()) {
                        Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                            Text(
                                "任务条目",
                                style = MaterialTheme.typography.labelMedium,
                                color = MaterialTheme.colorScheme.primary
                            )
                            entries.forEach { (entryId, label) ->
                                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                                    Text(
                                        label,
                                        style = MaterialTheme.typography.bodyMedium,
                                        color = if(label == selectedLabel) MaterialTheme.colorScheme.primary
                                        else MaterialTheme.colorScheme.onSurface,
                                        modifier = Modifier.weight(1f)
                                    )
                                    IconButton(
                                        onClick = { onRemoveEntry(entryId) },
                                        enabled = !busy,
                                        modifier = Modifier.size(36.dp)
                                    ) {
                                        Icon(
                                            Icons.Default.Delete,
                                            "删除任务条目",
                                            modifier = Modifier.size(18.dp),
                                            tint = MaterialTheme.colorScheme.error
                                        )
                                    }
                                }
                            }
                        }
                    }
                    Text(
                        "任务清单、追加与编辑条目修改后点「保存配置」生效；删除条目立即生效。",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
        }
    }
}
