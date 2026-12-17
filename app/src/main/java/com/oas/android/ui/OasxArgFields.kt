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

@Composable
internal fun OasxArgField(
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
internal fun OasxArgTextField(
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
internal fun OasxArgDateTimeField(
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
internal fun OasxArgumentLayout(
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
internal fun OasxEnumDropdown(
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
