package com.oas.android.api

import org.json.JSONArray
import org.json.JSONObject

/**
 * Kotlin models mirroring the OAS/OASX contract (docs/oasx-contract.md §4).
 * Field names stay camelCase; JSON keys are mapped explicitly in fromJson().
 */

internal fun unwrapJson(value: Any?): Any? = when (value) {
    null, JSONObject.NULL -> null
    is JSONObject -> {
        val out = LinkedHashMap<String, Any?>()
        val keys = value.keys()
        while (keys.hasNext()) {
            val key = keys.next()
            out[key] = unwrapJson(value.opt(key))
        }
        out
    }
    is JSONArray -> (0 until value.length()).map { unwrapJson(value.opt(it)) }
    else -> value
}

internal fun jsonStringList(array: JSONArray?): List<String> =
    if (array == null) emptyList() else (0 until array.length()).map { array.optString(it) }

data class OasConfigImportResult(val name: String, val file: String) {
    companion object {
        fun fromJson(json: JSONObject) = OasConfigImportResult(
            name = json.optString("name"),
            file = json.optString("file"),
        )
    }
}

data class OasTaskImportResult(
    val configName: String,
    val taskName: String,
    val file: String,
    val updated: Boolean,
) {
    companion object {
        fun fromJson(json: JSONObject) = OasTaskImportResult(
            configName = json.optString("config_name"),
            taskName = json.optString("task_name"),
            file = json.optString("file"),
            updated = json.optBoolean("updated"),
        )
    }
}

/** One entry of GET /{script}/{task}/args (OASX ArgumentModel). */
data class OasArgument(
    val name: String,
    val title: String,
    val description: String?,
    val defaultValue: Any?,
    val value: Any?,
    val type: String,
    val enumEnum: List<String>?,
    val minimum: Any?,
    val maximum: Any?,
) {
    companion object {
        fun fromJson(json: JSONObject): OasArgument {
            val enumArray = json.optJSONArray("enumEnum")
            return OasArgument(
                name = json.optString("name"),
                title = json.optString("title"),
                description = if (json.has("description") && !json.isNull("description")) json.optString("description") else null,
                defaultValue = unwrapJson(json.opt("default")),
                value = unwrapJson(json.opt("value")),
                type = json.optString("type", "string"),
                enumEnum = if (enumArray == null) null else jsonStringList(enumArray),
                minimum = unwrapJson(json.opt("minimum")),
                maximum = unwrapJson(json.opt("maximum")),
            )
        }
    }
}

data class OasLogPosition(val fileName: String?, val offset: Long?, val lineNo: Int?) {
    companion object {
        fun fromJson(json: JSONObject?): OasLogPosition? {
            if (json == null) return null
            return OasLogPosition(
                fileName = if (json.has("file_name") && !json.isNull("file_name")) json.optString("file_name") else null,
                offset = if (json.has("offset") && !json.isNull("offset")) json.optLong("offset") else null,
                lineNo = if (json.has("line_no") && !json.isNull("line_no")) json.optInt("line_no") else null,
            )
        }
    }
}

data class OasLogWindowLimits(val limitLines: Int, val limitBytes: Int, val maxLineBytes: Int) {
    companion object {
        fun fromJson(json: JSONObject?) = OasLogWindowLimits(
            limitLines = json?.optInt("limit_lines") ?: 0,
            limitBytes = json?.optInt("limit_bytes") ?: 0,
            maxLineBytes = json?.optInt("max_line_bytes") ?: 0,
        )
    }
}

data class OasLogLine(
    val fileName: String,
    val lineNo: Int,
    val offset: Long,
    val byteLength: Long,
    val text: String,
    val lineTruncated: Boolean,
) {
    val key: String get() = "$fileName:$lineNo:$offset"

    companion object {
        fun fromJson(json: JSONObject) = OasLogLine(
            fileName = json.optString("file_name"),
            lineNo = json.optInt("line_no"),
            offset = json.optLong("offset"),
            byteLength = json.optLong("byte_length"),
            text = json.optString("text"),
            lineTruncated = json.optBoolean("line_truncated"),
        )
    }
}

data class OasLogWindow(
    val scriptName: String,
    val from: OasLogPosition?,
    val to: OasLogPosition?,
    val olderCursor: String?,
    val liveCursor: String,
    val hasOlder: Boolean,
    val reachedStart: Boolean,
    val limits: OasLogWindowLimits,
    val lines: List<OasLogLine>,
) {
    companion object {
        fun fromJson(json: JSONObject): OasLogWindow {
            val window = json.optJSONObject("window")
            val lines = json.optJSONArray("lines")
            return OasLogWindow(
                scriptName = json.optString("script_name"),
                from = OasLogPosition.fromJson(window?.optJSONObject("from")),
                to = OasLogPosition.fromJson(window?.optJSONObject("to")),
                olderCursor = if (json.has("older_cursor") && !json.isNull("older_cursor")) json.optString("older_cursor") else null,
                liveCursor = json.optString("live_cursor"),
                hasOlder = json.optBoolean("has_older"),
                reachedStart = json.optBoolean("reached_start"),
                limits = OasLogWindowLimits.fromJson(json.optJSONObject("limits")),
                lines = if (lines == null) emptyList() else (0 until lines.length()).map {
                    OasLogLine.fromJson(lines.getJSONObject(it))
                },
            )
        }
    }
}

data class OasErrorLogItem(
    val id: String,
    val directory: String,
    val scriptName: String?,
    val timestampMs: Long,
    val time: String,
    val legacy: Boolean,
    val logSize: Long,
    val imageCount: Int,
) {
    companion object {
        fun fromJson(json: JSONObject) = OasErrorLogItem(
            id = json.optString("id"),
            directory = json.optString("directory"),
            scriptName = if (json.has("script_name") && !json.isNull("script_name")) json.optString("script_name") else null,
            timestampMs = json.optLong("timestamp_ms"),
            time = json.optString("time"),
            legacy = json.optBoolean("legacy"),
            logSize = json.optLong("log_size"),
            imageCount = json.optInt("image_count"),
        )
    }
}

data class OasErrorLogList(
    val date: String?,
    val scriptName: String?,
    val items: List<OasErrorLogItem>,
    val nextCursor: String?,
    val hasMore: Boolean,
) {
    companion object {
        fun fromJson(json: JSONObject): OasErrorLogList {
            val items = json.optJSONArray("items")
            return OasErrorLogList(
                date = if (json.has("date") && !json.isNull("date")) json.optString("date") else null,
                scriptName = if (json.has("script_name") && !json.isNull("script_name")) json.optString("script_name") else null,
                items = if (items == null) emptyList() else (0 until items.length()).map {
                    OasErrorLogItem.fromJson(items.getJSONObject(it))
                },
                nextCursor = if (json.has("next_cursor") && !json.isNull("next_cursor")) json.optString("next_cursor") else null,
                hasMore = json.optBoolean("has_more"),
            )
        }
    }
}

/** GET /android/logs/errors/meta item (Android extension: meta.json next to each error dir). */
data class OasErrorLogMeta(
    val id: String,
    val task: String,
    val taskLabel: String,
    val summary: String,
    val errorType: String,
    val message: String,
    val config: String,
    val timeText: String,
    val finishedAt: String,
    val imageCount: Int,
) {
    companion object {
        fun fromJson(json: JSONObject) = OasErrorLogMeta(
            id = json.optString("id"),
            task = json.optString("task"),
            taskLabel = json.optString("taskLabel"),
            summary = json.optString("summary"),
            errorType = json.optString("errorType"),
            message = json.optString("message"),
            config = json.optString("config"),
            timeText = json.optString("timeText"),
            finishedAt = json.optString("finishedAt"),
            imageCount = json.optInt("imageCount"),
        )
    }
}

data class OasErrorLogMetaList(val items: Map<String, OasErrorLogMeta>) {
    companion object {
        fun fromJson(json: JSONObject): OasErrorLogMetaList {
            val raw = json.optJSONObject("items")
            val items = linkedMapOf<String, OasErrorLogMeta>()
            if (raw != null) for (key in raw.keys()) {
                val item = raw.optJSONObject(key) ?: continue
                items[key] = OasErrorLogMeta.fromJson(item)
            }
            return OasErrorLogMetaList(items)
        }
    }
}

data class OasErrorLogText(
    val fileName: String,
    val content: String,
    val size: Long,
    val limitBytes: Int,
    val truncated: Boolean,
) {
    companion object {
        fun fromJson(json: JSONObject?) = OasErrorLogText(
            fileName = json?.optString("file_name") ?: "log.txt",
            content = json?.optString("content") ?: "",
            size = json?.optLong("size") ?: 0L,
            limitBytes = json?.optInt("limit_bytes") ?: 0,
            truncated = json?.optBoolean("truncated") ?: false,
        )
    }
}

data class OasErrorImageInfo(
    val name: String,
    val size: Long,
    val modifiedTime: String,
    val url: String,
) {
    companion object {
        fun fromJson(json: JSONObject) = OasErrorImageInfo(
            name = json.optString("name"),
            size = json.optLong("size"),
            modifiedTime = json.optString("modified_time"),
            url = json.optString("url"),
        )
    }
}

data class OasErrorLogDetail(
    val id: String,
    val directory: String,
    val scriptName: String?,
    val timestampMs: Long,
    val time: String,
    val legacy: Boolean,
    val log: OasErrorLogText,
    val images: List<OasErrorImageInfo>,
) {
    companion object {
        fun fromJson(json: JSONObject): OasErrorLogDetail {
            val images = json.optJSONArray("images")
            return OasErrorLogDetail(
                id = json.optString("id"),
                directory = json.optString("directory"),
                scriptName = if (json.has("script_name") && !json.isNull("script_name")) json.optString("script_name") else null,
                timestampMs = json.optLong("timestamp_ms"),
                time = json.optString("time"),
                legacy = json.optBoolean("legacy"),
                log = OasErrorLogText.fromJson(json.optJSONObject("log")),
                images = if (images == null) emptyList() else (0 until images.length()).map {
                    OasErrorImageInfo.fromJson(images.getJSONObject(it))
                },
            )
        }
    }
}

data class OasStatsBattle(val count: Int, val avgDurationSeconds: Double) {
    companion object {
        fun fromJson(json: JSONObject?): OasStatsBattle? {
            if (json == null) return null
            return OasStatsBattle(json.optInt("count"), json.optDouble("avg_duration_seconds", 0.0))
        }
    }
}

data class OasTaskRunStats(
    val startTime: String,
    val endTime: String,
    val durationSeconds: Double,
    val battle: OasStatsBattle?,
) {
    companion object {
        fun fromJson(json: JSONObject) = OasTaskRunStats(
            startTime = json.optString("start_time"),
            endTime = json.optString("end_time"),
            durationSeconds = json.optDouble("duration_seconds", 0.0),
            battle = OasStatsBattle.fromJson(json.optJSONObject("battle")),
        )
    }
}

data class OasTaskStats(
    val runCount: Int,
    val totalDurationSeconds: Double,
    val battle: OasStatsBattle?,
    val runs: List<OasTaskRunStats>,
) {
    companion object {
        fun fromJson(json: JSONObject): OasTaskStats {
            val runs = json.optJSONArray("runs")
            return OasTaskStats(
                runCount = json.optInt("run_count"),
                totalDurationSeconds = json.optDouble("total_duration_seconds", 0.0),
                battle = OasStatsBattle.fromJson(json.optJSONObject("battle")),
                runs = if (runs == null) emptyList() else (0 until runs.length()).map {
                    OasTaskRunStats.fromJson(runs.getJSONObject(it))
                },
            )
        }
    }
}

data class OasStatsDay(
    val scriptName: String,
    val totalRuntimeSeconds: Double,
    val totalTaskRunCount: Int,
    val totalBattleCount: Int,
    val tasks: Map<String, OasTaskStats>,
) {
    companion object {
        fun fromJson(json: JSONObject): OasStatsDay {
            val tasksJson = json.optJSONObject("tasks")
            val tasks = LinkedHashMap<String, OasTaskStats>()
            if (tasksJson != null) {
                val keys = tasksJson.keys()
                while (keys.hasNext()) {
                    val key = keys.next()
                    val value = tasksJson.optJSONObject(key)
                    if (value != null) tasks[key] = OasTaskStats.fromJson(value)
                }
            }
            return OasStatsDay(
                scriptName = json.optString("script_name"),
                totalRuntimeSeconds = json.optDouble("total_runtime_seconds", 0.0),
                totalTaskRunCount = json.optInt("total_task_run_count"),
                totalBattleCount = json.optInt("total_battle_count"),
                tasks = tasks,
            )
        }
    }
}

data class OasStatsDates(val scriptName: String, val dates: List<String>) {
    companion object {
        fun fromJson(json: JSONObject) = OasStatsDates(
            scriptName = json.optString("script_name"),
            dates = jsonStringList(json.optJSONArray("dates")),
        )
    }
}

data class OasStatsUpdate(
    val scriptName: String,
    val totalRuntimeSeconds: Double,
    val totalTaskRunCount: Int,
    val totalBattleCount: Int,
    val changedTasks: Map<String, OasTaskStats>,
    val removedTasks: List<String>,
) {
    companion object {
        fun fromJson(json: JSONObject): OasStatsUpdate {
            val changedJson = json.optJSONObject("changed_tasks")
            val changed = LinkedHashMap<String, OasTaskStats>()
            if (changedJson != null) {
                val keys = changedJson.keys()
                while (keys.hasNext()) {
                    val key = keys.next()
                    val value = changedJson.optJSONObject(key)
                    if (value != null) changed[key] = OasTaskStats.fromJson(value)
                }
            }
            return OasStatsUpdate(
                scriptName = json.optString("script_name"),
                totalRuntimeSeconds = json.optDouble("total_runtime_seconds", 0.0),
                totalTaskRunCount = json.optInt("total_task_run_count"),
                totalBattleCount = json.optInt("total_battle_count"),
                changedTasks = changed,
                removedTasks = jsonStringList(json.optJSONArray("removed_tasks")),
            )
        }
    }
}

/** OASX ScriptState: 0 inactive / 1 running / 2 warning / 3 updating. */
enum class OasScriptState(val wire: Int) {
    INACTIVE(0), RUNNING(1), WARNING(2), UPDATING(3);

    companion object {
        fun fromWire(value: Int): OasScriptState = entries.firstOrNull { it.wire == value } ?: INACTIVE
    }
}

data class OasScheduleTask(val name: String, val nextRun: String)

data class OasSchedule(
    val running: OasScheduleTask?,
    val pending: List<OasScheduleTask>,
    val waiting: List<OasScheduleTask>,
) {
    companion object {
        private fun parseTask(json: JSONObject?): OasScheduleTask? {
            if (json == null) return null
            val name = json.optString("name")
            if (name.isEmpty()) return null
            return OasScheduleTask(name, json.optString("next_run"))
        }

        private fun parseList(array: JSONArray?): List<OasScheduleTask> =
            if (array == null) emptyList() else (0 until array.length()).mapNotNull { index ->
                parseTask(array.optJSONObject(index))
            }

        /** Parses the desktop `{"running":{},"pending":[],"waiting":[]}` schedule payload. */
        fun fromJson(json: JSONObject?): OasSchedule? {
            if (json == null) return null
            return OasSchedule(
                running = parseTask(json.optJSONObject("running")),
                pending = parseList(json.optJSONArray("pending")),
                waiting = parseList(json.optJSONArray("waiting")),
            )
        }
    }
}

/** One event of the Binder form of an SSE stream (logs or stats). */
data class OasStreamEvent(val event: String, val data: JSONObject)

/** Result of one GET /logs/{script}/stream poll tick. */
data class OasLogStreamPoll(val events: List<OasStreamEvent>, val cursor: String?)

/** Result of one GET /stats/{script}/stream poll tick. */
data class OasStatsStreamPoll(val events: List<OasStreamEvent>)

// ---------------------------------------------------------------- income (assets)
/** GET /income/{script}/dates — snapshot dates, newest first. */
data class OasIncomeDates(val scriptName: String, val dates: List<String>) {
    companion object {
        fun fromJson(json: JSONObject) = OasIncomeDates(
            scriptName = json.optString("script_name"),
            dates = jsonStringList(json.optJSONArray("dates")),
        )
    }
}

/** One asset row: [value] < 0 means unread; [delta] null means no baseline. */
data class OasIncomeItem(val name: String, val value: Int, val delta: Int?) {
    val isUnread: Boolean get() = value < 0

    companion object {
        fun fromJson(json: JSONObject) = OasIncomeItem(
            name = json.optString("name"),
            value = if (json.isNull("value")) -1 else json.optInt("value", -1),
            delta = if (json.isNull("delta")) null else json.optInt("delta"),
        )
    }
}

/** GET /income/{script}?date= — one day's last snapshot and deltas vs the previous snapshot. */
data class OasIncomeDay(
    val scriptName: String,
    val date: String,
    val collectedAt: String,
    val baselineDate: String,
    val baselineCollectedAt: String,
    val items: List<OasIncomeItem>,
) {
    companion object {
        fun fromJson(json: JSONObject): OasIncomeDay {
            val items = mutableListOf<OasIncomeItem>()
            val array = json.optJSONArray("items")
            if (array != null) {
                for (i in 0 until array.length()) {
                    val item = array.optJSONObject(i) ?: continue
                    val parsed = OasIncomeItem.fromJson(item)
                    if (parsed.name.isNotEmpty()) items.add(parsed)
                }
            }
            return OasIncomeDay(
                scriptName = json.optString("script_name"),
                date = json.optString("date"),
                collectedAt = json.optString("collected_at"),
                baselineDate = json.optString("baseline_date"),
                baselineCollectedAt = json.optString("baseline_collected_at"),
                items = items,
            )
        }
    }
}

/** One recorded day in the history; values keyed by backend field, -1 when unread. */
data class OasIncomeRecord(val date: String, val values: Map<String, Int>) {
    companion object {
        fun fromJson(json: JSONObject): OasIncomeRecord {
            val values = LinkedHashMap<String, Int>()
            val obj = json.optJSONObject("values")
            if (obj != null) {
                val keys = obj.keys()
                while (keys.hasNext()) {
                    val key = keys.next()
                    if (!obj.isNull(key)) values[key] = obj.optInt(key, -1)
                }
            }
            return OasIncomeRecord(json.optString("date"), values)
        }
    }
}

/** GET /income/{script}/history?days=&end= — recorded days only, ascending. */
data class OasIncomeHistory(
    val scriptName: String,
    val days: Int,
    val start: String,
    val end: String,
    val records: List<OasIncomeRecord>,
) {
    companion object {
        fun fromJson(json: JSONObject): OasIncomeHistory {
            val records = mutableListOf<OasIncomeRecord>()
            val array = json.optJSONArray("records")
            if (array != null) {
                for (i in 0 until array.length()) {
                    val record = array.optJSONObject(i)?.let { OasIncomeRecord.fromJson(it) } ?: continue
                    if (record.date.isNotEmpty()) records.add(record)
                }
            }
            return OasIncomeHistory(
                scriptName = json.optString("script_name"),
                days = json.optInt("days", 7),
                start = json.optString("start"),
                end = json.optString("end"),
                records = records,
            )
        }
    }
}

/** One point of the asset trend curve (change null for the first point). */
data class OasIncomeTrendPoint(val date: String, val value: Int, val change: Int?)
