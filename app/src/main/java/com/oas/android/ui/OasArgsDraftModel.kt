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
        // CustomTask 的 task_list 控制字段必须最后提交：task_types/append_entry 会重建
        // 条目并切换 selected_entry，先提交它们会把同批的 entry 参数写错条目。
        val ordered = groupNames.sortedBy { if (it == "task_list") 1 else 0 }
        for (group in ordered) {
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

internal fun jsonEquivalent(a: Any?, b: Any?): Boolean {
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

internal val TIME_PATTERN = Regex("^\\d{1,2}:\\d{2}:\\d{2}$")
internal val TIME_DELTA_PATTERN = Regex("^\\d{2} \\d{2}:\\d{2}:\\d{2}$")
internal val DATE_TIME_PATTERN = Regex("^\\d{4}-\\d{2}-\\d{2} \\d{2}:\\d{2}:\\d{2}$")
