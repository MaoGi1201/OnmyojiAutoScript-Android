package com.oas.android.api

import android.content.Context
import android.net.Uri
import android.util.Base64
import com.oas.android.engine.ConfigEngineClient
import com.oas.android.script.SchedulerBridge
import org.json.JSONArray
import org.json.JSONObject

/** Error raised by an OAS route; status/detail mirror FastAPI's HTTPException. */
class OasApiException(
    val status: Int,
    val detailText: String,
    val detail: Any? = null,
) : RuntimeException(detailText)

/**
 * Kotlin mirror of OASX's ApiClient (lib/api/api_client*.dart).
 *
 * Every method maps to one OAS FastAPI route, but the transport is the :config
 * Binder (bootstrap.oas_call) instead of HTTP. Request/response shapes are
 * identical to the desktop contract — see docs/oasx-contract.md §3/§4.
 */
class OasApi(private val engine: ConfigEngineClient) {

    constructor(context: Context) : this(ConfigEngineClient(context))

    // ------------------------------------------------------------------ transport
    private fun request(
        method: String,
        path: String,
        query: Map<String, Any?> = emptyMap(),
        body: Any? = null,
    ): Any? {
        val payload = JSONObject()
        payload.put("method", method)
        payload.put("path", path)
        if (query.isNotEmpty()) {
            val q = JSONObject()
            for ((key, value) in query) {
                if (value != null) q.put(key, value.toString())
            }
            payload.put("query", q)
        }
        if (body != null) {
            when (body) {
                is JSONObject, is JSONArray -> payload.put("body", body)
                is Map<*, *> -> payload.put("body", JSONObject(body))
                is Collection<*> -> payload.put("body", JSONArray(body))
                else -> payload.put("body", body)
            }
        }
        val replyText = try {
            engine.call("oas_call", payload.toString())
        } catch (error: RuntimeException) {
            throw OasApiException(503, error.message ?: "配置进程不可用", null)
        }
        val reply = try {
            JSONObject(replyText)
        } catch (error: RuntimeException) {
            throw OasApiException(500, "无效的契约响应：${replyText.take(200)}", null)
        }
        if (!reply.optBoolean("ok", false)) {
            val status = reply.optInt("status", 500)
            val detail = reply.opt("detail")
            throw OasApiException(status, detailMessage(detail), detail)
        }
        return reply.opt("body")
    }

    private fun detailMessage(detail: Any?): String = when (detail) {
        null, JSONObject.NULL -> "请求失败"
        is String -> detail
        is JSONObject -> {
            val message = detail.optString("message")
            val fields = detail.optJSONArray("fields")
            val summary = mutableListOf<String>()
            if (fields != null) {
                for (i in 0 until minOf(fields.length(), 3)) {
                    val field = fields.optJSONObject(i) ?: continue
                    val name = field.optString("field")
                    val msg = field.optString("message")
                    val part = listOf(name, msg).filter { it.isNotBlank() }.joinToString(" ")
                    if (part.isNotBlank()) summary.add(part)
                }
            }
            if (message.isNotBlank()) {
                if (summary.isEmpty()) message else "$message: ${summary.joinToString("; ")}"
            } else detail.toString()
        }
        is JSONArray -> {
            val parts = (0 until detail.length()).mapNotNull { index ->
                val item = detail.optJSONObject(index) ?: return@mapNotNull null
                val loc = item.optJSONArray("loc")
                val where = if (loc == null) "" else (0 until loc.length()).joinToString(".") { loc.opt(it).toString() }
                val msg = item.optString("msg")
                listOf(where, msg).filter { it.isNotBlank() }.joinToString(": ")
            }
            parts.joinToString("; ").ifBlank { detail.toString() }
        }
        else -> detail.toString()
    }

    private fun segment(value: String): String = Uri.encode(value)

    private fun parseStringList(body: Any?): List<String> {
        val array = body as? JSONArray ?: return emptyList()
        return jsonStringList(array)
    }

    private fun encodeQueryValue(value: Any?): String = when (value) {
        null -> ""
        is Collection<*> -> JSONArray(value).toString()
        is Array<*> -> JSONArray(value.toList()).toString()
        is Map<*, *> -> JSONObject(value).toString()
        is JSONArray, is JSONObject -> value.toString()
        else -> value.toString()
    }

    // ------------------------------------------------------------------ menu / config list
    /** GET /script_menu -> {group: [taskName, ...]} */
    fun getScriptMenu(): Map<String, List<String>> {
        val body = request("GET", "/script_menu") as? JSONObject ?: return emptyMap()
        val out = LinkedHashMap<String, List<String>>()
        val keys = body.keys()
        while (keys.hasNext()) {
            val key = keys.next()
            out[key] = jsonStringList(body.optJSONArray(key))
        }
        return out
    }

    /** GET /config_list -> [scriptName, ...] (OASX prepends "Home" in the UI itself). */
    fun getConfigList(): List<String> = parseStringList(request("GET", "/config_list"))

    /** GET /config_new_name */
    fun getNewConfigName(): String = request("GET", "/config_new_name")?.toString() ?: ""

    /** GET /config_all -> template candidates. */
    fun getConfigAll(): List<String> = parseStringList(request("GET", "/config_all"))

    /** POST /config_copy?file=&template= */
    fun configCopy(newName: String, template: String = "template"): List<String> =
        parseStringList(request("POST", "/config_copy", mapOf("file" to newName, "template" to template)))

    /** PUT /config?old_name=&new_name= */
    fun renameConfig(oldName: String, newName: String): Boolean =
        request("PUT", "/config", mapOf("old_name" to oldName, "new_name" to newName)) == true

    /** DELETE /config?name= */
    fun deleteConfig(name: String): Boolean =
        request("DELETE", "/config", mapOf("name" to name)) == true

    /** POST /config/import (multipart name + file replaced by JSON body). */
    fun importConfig(name: String, fileText: String): OasConfigImportResult {
        val body = JSONObject().put("name", name).put("file_text", fileText)
        val reply = request("POST", "/config/import", body = body) as? JSONObject
            ?: throw OasApiException(500, "无效的导入响应")
        return OasConfigImportResult.fromJson(reply)
    }

    /** GET /config/export?name= -> redacted JSON text. */
    fun exportConfig(name: String): String =
        request("GET", "/config/export", mapOf("name" to name))?.toString() ?: ""

    // ------------------------------------------------------------------ task JSON transfer
    /** POST /config/task/import */
    fun importTaskJson(
        configName: String,
        taskName: String,
        jsonText: String? = null,
        fileText: String? = null,
    ): OasTaskImportResult {
        val body = JSONObject().put("config_name", configName).put("task_name", taskName)
        if (jsonText != null) body.put("json_text", jsonText)
        if (fileText != null) body.put("file_text", fileText)
        val reply = request("POST", "/config/task/import", body = body) as? JSONObject
            ?: throw OasApiException(500, "无效的导入响应")
        return OasTaskImportResult.fromJson(reply)
    }

    /** GET /config/task/export?config_name=&task_name= -> redacted task JSON text. */
    fun exportTaskJson(configName: String, taskName: String): String =
        request("GET", "/config/task/export", mapOf("config_name" to configName, "task_name" to taskName))
            ?.toString() ?: ""

    /** GET /config/task/copy-json?config_name=&task_name= -> raw task JSON object. */
    fun copyTaskJson(configName: String, taskName: String): JSONObject =
        request("GET", "/config/task/copy-json", mapOf("config_name" to configName, "task_name" to taskName))
            as? JSONObject ?: JSONObject()

    /** PUT /config/task/copy */
    fun copyTask(taskName: String, destConfigName: String, sourceConfigName: String): Boolean =
        request("PUT", "/config/task/copy", mapOf(
            "task_name" to taskName,
            "dest_config_name" to destConfigName,
            "source_config_name" to sourceConfigName,
        )) == true

    /** PUT /config/task/group/copy */
    fun copyGroup(
        taskName: String,
        groupName: String,
        destConfigName: String,
        sourceConfigName: String,
    ): Boolean = request("PUT", "/config/task/group/copy", mapOf(
        "task_name" to taskName,
        "group_name" to groupName,
        "dest_config_name" to destConfigName,
        "source_config_name" to sourceConfigName,
    )) == true

    // ------------------------------------------------------------------ task args
    /** GET /{script_name}/{task}/args -> OASX ArgumentModel groups. */
    fun getScriptTask(scriptName: String, taskName: String): Map<String, List<OasArgument>> {
        val body = request("GET", "/${segment(scriptName)}/${segment(taskName)}/args") as? JSONObject
            ?: return emptyMap()
        return parseArgGroups(body)
    }

    private fun parseArgGroups(body: JSONObject): Map<String, List<OasArgument>> {
        val out = LinkedHashMap<String, List<OasArgument>>()
        val keys = body.keys()
        while (keys.hasNext()) {
            val key = keys.next()
            val items = body.optJSONArray(key) ?: continue
            out[key] = (0 until items.length()).mapNotNull { index ->
                items.optJSONObject(index)?.let { OasArgument.fromJson(it) }
            }
        }
        return out
    }

    /** PUT /{script_name}/{task}/{group}/{argument}/value?types=&value= */
    fun putScriptArg(
        scriptName: String,
        taskName: String,
        groupName: String,
        argumentName: String,
        type: String,
        value: Any?,
    ): Boolean {
        val path = "/${segment(scriptName)}/${segment(taskName)}/${segment(groupName)}/${segment(argumentName)}/value"
        val result = request("PUT", path, mapOf("types" to type, "value" to encodeQueryValue(value))) == true
        if (result && groupName == "scheduler") {
            // Desktop script_set_arg + OASX get_schedule: rebuild the queue and broadcast.
            SchedulerBridge.refresh()
        }
        return result
    }

    /** PUT /{script_name}/{task}/sync_next_run?target_dt= */
    fun syncScriptTaskNextRun(scriptName: String, taskName: String, targetDt: String): Boolean {
        val path = "/${segment(scriptName)}/${segment(taskName)}/sync_next_run"
        val result = request("PUT", path, mapOf("target_dt" to targetDt)) == true
        if (result) SchedulerBridge.refresh()
        return result
    }

    /**
     * POST /{script_name}/{task}/list — CustomTask 条目增删改序（桌面 script_router）。
     * body: {action: "list"|"add"|"reorder"|"remove", type, id, ids, preview, entries}
     */
    fun changeTaskList(scriptName: String, taskName: String, body: JSONObject): JSONObject? {
        val path = "/${segment(scriptName)}/${segment(taskName)}/list"
        return request("POST", path, body = body) as? JSONObject
    }

    /** POST /{script_name}/CustomTask/entry-args — 预览未保存条目的独立参数。 */
    fun customTaskEntryArgs(scriptName: String, entry: JSONObject): Map<String, List<OasArgument>> {
        val path = "/${segment(scriptName)}/CustomTask/entry-args"
        val body = request("POST", path, body = entry) as? JSONObject ?: return emptyMap()
        return parseArgGroups(body)
    }

    // ------------------------------------------------------------------ logs
    /** GET /logs/{script_name} */
    fun getScriptLogWindow(
        scriptName: String,
        cursor: String? = null,
        limitLines: Int = 500,
        limitBytes: Int = 262144,
    ): OasLogWindow {
        val query = linkedMapOf<String, Any?>(
            "limit_lines" to limitLines,
            "limit_bytes" to limitBytes,
        )
        if (!cursor.isNullOrBlank()) query["cursor"] = cursor
        val reply = request("GET", "/logs/${segment(scriptName)}", query) as? JSONObject
            ?: throw OasApiException(500, "无效的日志响应")
        return OasLogWindow.fromJson(reply)
    }

    /**
     * Binder form of GET /logs/{script_name}/stream (SSE on desktop): one poll tick
     * returns the same ready/append/rotate/heartbeat/error events for [cursor].
     */
    fun pollScriptLogStream(
        scriptName: String,
        cursor: String? = null,
        limitLines: Int = 500,
        limitBytes: Int = 262144,
    ): OasLogStreamPoll {
        val query = linkedMapOf<String, Any?>(
            "limit_lines" to limitLines,
            "limit_bytes" to limitBytes,
        )
        if (!cursor.isNullOrBlank()) query["cursor"] = cursor
        val reply = request("GET", "/logs/${segment(scriptName)}/stream", query) as? JSONObject
            ?: throw OasApiException(500, "无效的日志流响应")
        val events = parseStreamEvents(reply.optJSONArray("events"))
        val nextCursor = reply.optString("cursor").takeIf { it.isNotBlank() }
        return OasLogStreamPoll(events, nextCursor)
    }

    /**
     * Binder form of GET /stats/{script_name}/stream (SSE on desktop, today only):
     * first poll (or reset=true) yields `snapshot`, later polls yield `update` only
     * when the log file changed.
     */
    fun pollScriptStatisticsStream(
        scriptName: String,
        dateKey: String,
        reset: Boolean = false,
    ): OasStatsStreamPoll {
        val query = linkedMapOf<String, Any?>("date" to dateKey)
        if (reset) query["reset"] = "1"
        val reply = request("GET", "/stats/${segment(scriptName)}/stream", query) as? JSONObject
            ?: throw OasApiException(500, "无效的统计流响应")
        return OasStatsStreamPoll(parseStreamEvents(reply.optJSONArray("events")))
    }

    private fun parseStreamEvents(array: JSONArray?): List<OasStreamEvent> {
        if (array == null) return emptyList()
        return (0 until array.length()).mapNotNull { index ->
            val item = array.optJSONObject(index) ?: return@mapNotNull null
            val name = item.optString("event")
            if (name.isBlank()) return@mapNotNull null
            OasStreamEvent(name, item.optJSONObject("data") ?: JSONObject())
        }
    }

    /** GET /logs/errors */
    fun getScriptErrorLogs(
        date: String? = null,
        scriptName: String? = null,
        limit: Int = 100,
        cursor: String? = null,
    ): OasErrorLogList {
        val query = linkedMapOf<String, Any?>("limit" to limit)
        if (!date.isNullOrBlank()) query["date"] = date
        if (!scriptName.isNullOrBlank()) query["script_name"] = scriptName
        if (!cursor.isNullOrBlank()) query["cursor"] = cursor
        val reply = request("GET", "/logs/errors", query) as? JSONObject
            ?: throw OasApiException(500, "无效的错误日志响应")
        return OasErrorLogList.fromJson(reply)
    }

    /** GET /logs/errors/{error_id} */
    fun getScriptErrorLogDetail(errorId: String, logLimitBytes: Int = 262144): OasErrorLogDetail {
        val query = mapOf<String, Any?>("log_limit_bytes" to logLimitBytes)
        val reply = request("GET", "/logs/errors/${segment(errorId)}", query) as? JSONObject
            ?: throw OasApiException(500, "无效的错误日志详情")
        return OasErrorLogDetail.fromJson(reply)
    }

    /** GET /logs/errors/{error_id}/images/{image_name} -> PNG bytes (base64 over Binder). */
    fun getScriptErrorImage(errorId: String, imageName: String): ByteArray {
        val body = request("GET", "/logs/errors/${segment(errorId)}/images/${segment(imageName)}")?.toString()
            ?: throw OasApiException(500, "无效的图片响应")
        return Base64.decode(body, Base64.DEFAULT)
    }

    /**
     * DELETE /logs/errors/{error_id} (or DELETE /logs/errors when errorId is null).
     *
     * Android extension route: desktop OAS/OASX only expose list/detail/image, but the
     * Android error-log page keeps its delete button; the route returns the remaining
     * ErrorLogListResponse so callers can refresh without a second request.
     */
    fun deleteScriptErrorLog(errorId: String? = null): OasErrorLogList {
        val path = if (errorId.isNullOrBlank()) "/logs/errors" else "/logs/errors/${segment(errorId)}"
        val reply = request("DELETE", path) as? JSONObject
            ?: throw OasApiException(500, "无效的错误日志响应")
        return OasErrorLogList.fromJson(reply)
    }

    /**
     * GET /android/logs/errors/meta (Android extension route).
     *
     * Desktop /logs/errors carries only directory/time/image_count; the failed task
     * label and summary are written to each error directory's meta.json by
     * android_host._write_error_meta. Keyed by error directory id.
     */
    fun getScriptErrorLogMeta(): OasErrorLogMetaList {
        val reply = request("GET", "/android/logs/errors/meta") as? JSONObject
            ?: throw OasApiException(500, "无效的错误日志元信息响应")
        return OasErrorLogMetaList.fromJson(reply)
    }

    // ------------------------------------------------------------------ stats
    /** GET /stats/{script_name}/dates */
    fun getScriptStatisticsDates(scriptName: String): OasStatsDates {
        val reply = request("GET", "/stats/${segment(scriptName)}/dates") as? JSONObject
            ?: throw OasApiException(500, "无效的统计日期响应")
        return OasStatsDates.fromJson(reply)
    }

    /** GET /stats/{script_name}?date=YYYY-MM-DD */
    fun getScriptStatisticsDay(scriptName: String, dateKey: String): OasStatsDay {
        val reply = request("GET", "/stats/${segment(scriptName)}", mapOf("date" to dateKey)) as? JSONObject
            ?: throw OasApiException(500, "无效的统计响应")
        return OasStatsDay.fromJson(reply)
    }

    // ------------------------------------------------- income (assets): /income/*
    /** GET /income/{script}/dates — snapshot dates, newest first. */
    fun getScriptIncomeDates(scriptName: String): OasIncomeDates {
        val reply = request("GET", "/income/${segment(scriptName)}/dates") as? JSONObject
            ?: throw OasApiException(500, "无效的收益日期响应")
        return OasIncomeDates.fromJson(reply)
    }

    /** GET /income/{script}?date= — null when the backend has no snapshot for that day (404). */
    fun getScriptIncomeDay(scriptName: String, dateKey: String): OasIncomeDay? {
        val reply = try {
            request("GET", "/income/${segment(scriptName)}", mapOf("date" to dateKey))
        } catch (error: OasApiException) {
            if (error.status == 404) return null
            throw error
        } as? JSONObject ?: throw OasApiException(500, "无效的收益快照响应")
        return OasIncomeDay.fromJson(reply)
    }

    /** GET /income/{script}/history?days=&end= — recorded days only, ascending. */
    fun getScriptIncomeHistory(scriptName: String, days: Int = 7, endDate: String? = null): OasIncomeHistory {
        val query = linkedMapOf<String, Any?>("days" to days.coerceIn(1, 3650))
        if (!endDate.isNullOrBlank()) query["end"] = endDate.trim()
        val reply = request("GET", "/income/${segment(scriptName)}/history", query) as? JSONObject
            ?: throw OasApiException(500, "无效的收益历史响应")
        return OasIncomeHistory.fromJson(reply)
    }
}
