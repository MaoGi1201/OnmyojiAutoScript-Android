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

/** One pending per-field edit: PUT /{script}/{task}/{group}/{arg}/value. */
data class OasArgChange(val group: String, val name: String, val type: String, val value: Any?)

/**
 * Draft state for the task parameter panel (OASX ArgsController draft mode):
 * edits stay local until "保存配置", then only the touched fields are PUT.
 */
class OasArgsDraftModel(
    val groups: Map<String, List<OasArgument>>,
    val labels: JSONObject,
    val revision: Int,
    hiddenGroups: Set<String> = emptySet(),
    hiddenFields: Map<String, Set<String>> = emptyMap(),
) {
    val groupNames: List<String> = groups.keys.filter { it !in hiddenGroups }
    val hiddenFields: Map<String, Set<String>> = hiddenFields
    val dirty = mutableStateMapOf<String, Any?>()
    val invalid = mutableStateMapOf<String, String>()
    var version by mutableIntStateOf(0)
        private set

    fun label(key: String): String {
        if (key.isEmpty()) return key
        val direct = labels.optString(key, "")
        if (direct.isNotBlank() && direct != key) return direct
        // OAS titles are display forms ("Next Run") while the i18n table uses
        // snake_case keys ("next_run"), same lookup OASX's `.tr` performs.
        val snake = key.trim().lowercase().replace(Regex("[^a-z0-9]+"), "_").trim('_')
        if (snake.isNotEmpty()) {
            val translated = labels.optString(snake, "")
            if (translated.isNotBlank() && translated != snake) return translated
        }
        return direct.ifBlank { key }
    }

    fun descriptionOf(arg: OasArgument): String? {
        val raw = arg.description?.trim().orEmpty()
        if (raw.isEmpty()) return null
        val translated = labels.optString(raw, "").trim()
        if (translated.isEmpty() || translated == raw || translated.endsWith("_help")) return null
        return translated
    }

    fun key(group: String, name: String) = "$group.$name"

    fun valueOf(group: String, arg: OasArgument): Any? {
        val k = key(group, arg.name)
        return if (dirty.containsKey(k)) dirty[k] else arg.value
    }

    fun errorOf(group: String, name: String): String? = invalid[key(group, name)]

    fun stage(group: String, arg: OasArgument, value: Any?) {
        val k = key(group, arg.name)
        invalid.remove(k)
        if (jsonEquivalent(arg.value, value)) dirty.remove(k) else dirty[k] = value
        version++
    }

    fun markInvalid(group: String, name: String, reason: String) {
        val k = key(group, name)
        if (invalid[k] != reason) invalid[k] = reason
        version++
    }

    fun clearInvalid(group: String, name: String) {
        if (invalid.remove(key(group, name)) != null) version++
    }

    fun discard() {
        dirty.clear(); invalid.clear(); version++
    }

    fun commit() {
        dirty.clear(); invalid.clear(); version++
    }

    /** Dirty fields in display order; throws when a field failed client-side validation. */
    fun changes(): List<OasArgChange> {
        if (invalid.isNotEmpty()) throw IllegalArgumentException(invalid.values.first())
        val out = mutableListOf<OasArgChange>()
        for (group in groupNames) {
            val hidden = hiddenFields[group].orEmpty()
            for (arg in groups[group].orEmpty()) {
                if (arg.name in hidden) continue
                val k = key(group, arg.name)
                if (dirty.containsKey(k)) out += OasArgChange(group, arg.name, arg.type, dirty[k])
            }
        }
        return out
    }
}

private fun jsonEquivalent(a: Any?, b: Any?): Boolean {
    val aNull = a == null || a == JSONObject.NULL
    val bNull = b == null || b == JSONObject.NULL
    if (aNull || bNull) return aNull && bNull
    if (a is Collection<*> && b is Collection<*>) {
        if (a.size != b.size) return false
        return a.zip(b).all { (x, y) -> x.toString() == y.toString() }
    }
    if (a is Number && b is Number) return a.toDouble() == b.toDouble()
    return a.toString() == b.toString()
}

private val TIME_PATTERN = Regex("^\\d{1,2}:\\d{2}:\\d{2}$")
private val TIME_DELTA_PATTERN = Regex("^\\d{2} \\d{2}:\\d{2}:\\d{2}$")
private val DATE_TIME_PATTERN = Regex("^\\d{4}-\\d{2}-\\d{2} \\d{2}:\\d{2}:\\d{2}$")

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
                        args = definitionGroups[groupName].orEmpty()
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
    args: List<OasArgument>
) {
    // OASX ExpansionTile defaults initiallyExpanded = true.
    var expanded by remember(groupName) { mutableStateOf(true) }
    val hidden = model.hiddenFields[groupName].orEmpty()
    val visible = remember(args, hidden) { args.filter { it.name !in hidden } }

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

@Composable
private fun OasxArgField(
    model: OasArgsDraftModel,
    group: String,
    arg: OasArgument
) {
    val version = model.version
    val current = model.valueOf(group, arg)
    val title = model.label(arg.title)
    val description = model.descriptionOf(arg)
    val error = model.errorOf(group, arg.name)

    OasxArgumentLayout(
        title = title,
        description = description,
        control = {
            when(arg.type) {
                "boolean" -> {
                    Checkbox(
                        checked = current == true,
                        onCheckedChange = { checked -> model.stage(group, arg, checked) }
                    )
                }
                "enum" -> {
                    val options = arg.enumEnum.orEmpty().map { it to model.label(it) }
                    val currentStr = current?.toString().orEmpty()
                    val selectedLabel = options.firstOrNull { it.first == currentStr }?.second ?: model.label(currentStr)
                    OasxEnumDropdown(
                        selectedLabel = selectedLabel,
                        options = options,
                        onSelect = { raw -> model.stage(group, arg, raw) }
                    )
                }
                "multi_enum" -> {
                    val options = arg.enumEnum.orEmpty()
                    OasxMultiEnumField(
                        selected = parseMultiSelectValue(current),
                        options = options,
                        labelOf = { model.label(it) },
                        onCommit = { values -> model.stage(group, arg, values) }
                    )
                }
                "date_time" -> {
                    OasxArgDateTimeField(model, group, arg, current?.toString().orEmpty())
                }
                else -> {
                    OasxArgTextField(model, group, arg, current, error, version)
                }
            }
        }
    )
}

@Composable
private fun OasxArgTextField(
    model: OasArgsDraftModel,
    group: String,
    arg: OasArgument,
    current: Any?,
    error: String?,
    version: Int
) {
    val initialText = if(current == null || current == JSONObject.NULL) "" else current.toString()
    var text by remember(model.revision, group, arg.name) { mutableStateOf(initialText) }
    // External value changes (save reload, enum switch) refresh the box.
    LaunchedEffect(initialText) {
        if(initialText != text) text = initialText
    }
    val isPassword = arg.name.lowercase().matches(Regex(".*(password|token|secret).*"))
    val isMultiLine = arg.type == "multi_line"
    val keyboardType = when(arg.type) {
        "integer", "number" -> KeyboardType.Number
        else -> KeyboardType.Text
    }
    OutlinedTextField(
        value = text,
        onValueChange = { next ->
            text = next
            when(arg.type) {
                "integer" -> {
                    val parsed = next.trim().toLongOrNull()
                    if(parsed == null) model.markInvalid(group, arg.name, "${model.label(arg.title)} 需为整数")
                    else {
                        val min = (arg.minimum as? Number)?.toLong()
                        val max = (arg.maximum as? Number)?.toLong()
                        if((min != null && parsed < min) || (max != null && parsed > max)) {
                            model.markInvalid(group, arg.name, "${model.label(arg.title)} 超出范围")
                        } else {
                            model.clearInvalid(group, arg.name)
                            model.stage(group, arg, parsed)
                        }
                    }
                }
                "number" -> {
                    val parsed = next.trim().toDoubleOrNull()
                    if(parsed == null) model.markInvalid(group, arg.name, "${model.label(arg.title)} 需为数字")
                    else {
                        model.clearInvalid(group, arg.name)
                        model.stage(group, arg, parsed)
                    }
                }
                "time" -> {
                    if(!TIME_PATTERN.matches(next.trim())) model.markInvalid(group, arg.name, "时间格式应为 HH:mm:ss")
                    else { model.clearInvalid(group, arg.name); model.stage(group, arg, next.trim()) }
                }
                "time_delta" -> {
                    if(!TIME_DELTA_PATTERN.matches(next.trim())) model.markInvalid(group, arg.name, "格式应为 DD HH:mm:ss")
                    else { model.clearInvalid(group, arg.name); model.stage(group, arg, next.trim()) }
                }
                else -> {
                    model.clearInvalid(group, arg.name)
                    model.stage(group, arg, next)
                }
            }
        },
        isError = error != null,
        supportingText = error?.let { msg -> { Text(msg) } },
        singleLine = !isMultiLine,
        minLines = if(isMultiLine) 3 else 1,
        visualTransformation = if(isPassword) PasswordVisualTransformation() else VisualTransformation.None,
        keyboardOptions = KeyboardOptions(keyboardType = keyboardType),
        shape = RoundedCornerShape(8.dp),
        modifier = Modifier.fillMaxWidth()
    )
}

@Composable
private fun OasxArgDateTimeField(
    model: OasArgsDraftModel,
    group: String,
    arg: OasArgument,
    value: String
) {
    var showPicker by remember { mutableStateOf(false) }
    var text by remember(model.revision, group, arg.name) { mutableStateOf(value) }
    LaunchedEffect(value) { if(value != text && DATE_TIME_PATTERN.matches(value)) text = value }
    val error = model.errorOf(group, arg.name)
    OutlinedTextField(
        value = text,
        onValueChange = { next ->
            text = next
            if(!DATE_TIME_PATTERN.matches(next.trim())) {
                model.markInvalid(group, arg.name, "格式应为 yyyy-MM-dd HH:mm:ss")
            } else {
                model.clearInvalid(group, arg.name)
                model.stage(group, arg, next.trim())
            }
        },
        isError = error != null,
        supportingText = error?.let { msg -> { Text(msg) } },
        singleLine = true,
        shape = RoundedCornerShape(8.dp),
        trailingIcon = {
            IconButton(onClick = { showPicker = true }) {
                Icon(painterResource(R.drawable.ic_oasx_schedule), "选择日期时间", modifier = Modifier.size(20.dp))
            }
        },
        modifier = Modifier.fillMaxWidth()
    )
    if(showPicker) {
        val initial = remember(text) {
            try { LocalDateTime.parse(text.trim().replace(' ', 'T')) }
            catch(_: Exception) { LocalDateTime.now() }
        }
        OasxWheelDateTimeSheet(
            initial = initial,
            title = "选择执行时间",
            onDismiss = { showPicker = false },
            onConfirm = { picked ->
                val formatted = picked.format(DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss"))
                text = formatted
                model.clearInvalid(group, arg.name)
                model.stage(group, arg, formatted)
                showPicker = false
            }
        )
    }
}

@Composable
private fun OasxArgumentLayout(
    title: String,
    description: String?,
    control: @Composable () -> Unit
) {
    val landscape = LocalConfiguration.current.orientation == Configuration.ORIENTATION_LANDSCAPE
    if(landscape && title.isNotEmpty()) {
        Row(
            Modifier.fillMaxWidth().padding(bottom = 4.dp),
            verticalAlignment = Alignment.Top
        ) {
            Column(Modifier.weight(1f)) {
                Text(title, style = MaterialTheme.typography.bodyMedium)
                if(!description.isNullOrBlank()) {
                    Text(
                        description,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(top = 4.dp)
                    )
                }
            }
            Spacer(Modifier.width(12.dp))
            Box(Modifier.weight(1f)) { control() }
        }
    } else {
        Column(
            Modifier.fillMaxWidth().padding(bottom = 4.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            if(title.isNotEmpty()) Text(title, style = MaterialTheme.typography.bodyMedium)
            if(!description.isNullOrBlank()) {
                Text(description, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            control()
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun OasxEnumDropdown(
    selectedLabel: String,
    options: List<Pair<String, String>>,
    onSelect: (String) -> Unit
) {
    var expanded by remember { mutableStateOf(false) }
    ExposedDropdownMenuBox(
        expanded = expanded,
        onExpandedChange = { expanded = !expanded },
        modifier = Modifier.fillMaxWidth()
    ) {
        OutlinedTextField(
            value = selectedLabel,
            onValueChange = {},
            readOnly = true,
            singleLine = true,
            trailingIcon = { ExposedDropdownMenuDefaults.TrailingIcon(expanded = expanded) },
            shape = RoundedCornerShape(8.dp),
            modifier = Modifier
                .fillMaxWidth()
                .menuAnchor(MenuAnchorType.PrimaryNotEditable)
        )
        ExposedDropdownMenu(
            expanded = expanded,
            onDismissRequest = { expanded = false }
        ) {
            options.forEach { (rawValue, label) ->
                DropdownMenuItem(
                    text = { Text(label, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                    onClick = {
                        expanded = false
                        onSelect(rawValue)
                    }
                )
            }
        }
    }
}
