// SPDX-License-Identifier: AGPL-3.0-only
package com.oas.android.engine

import org.json.JSONObject

/**
 * One parser for the schedule frame carried by the single state channel.
 *
 * Desktop: Script.loop() -> state_queue -> ScriptProcess.broadcast_state -> OASX.
 * Android: :script -> IScriptCallback.onState -> MonitorService -> DeviceSession.scheduleSnapshot
 *          -> every UI surface. No UI is allowed to invent its own view of this frame.
 */
object ScriptSnapshot {
    data class Frame(
        val runningTask: String = "",
        val times: Map<String, String> = emptyMap()
    )

    /** ISO 'T'/microseconds in upstream frames -> "yyyy-MM-dd HH:mm:ss" used by the UI. */
    fun time(value: String): String = value.trim().replace('T', ' ').take(19)

    fun parse(frame: String): Frame {
        if (frame.isBlank()) return Frame()
        return try {
            val root = JSONObject(frame)
            val running = root.optJSONObject("running")
            val name = running?.optString("name").orEmpty()
            val times = HashMap<String, String>()
            running?.let { run ->
                run.optString("next_run").takeIf { it.isNotBlank() }
                    ?.let { if (name.isNotBlank()) times[name] = time(it) }
            }
            listOf("pending", "waiting").forEach { key ->
                val arr = root.optJSONArray(key) ?: return@forEach
                for (i in 0 until arr.length()) {
                    val item = arr.optJSONObject(i) ?: continue
                    val id = item.optString("name")
                    if (id.isBlank()) continue
                    item.optString("next_run").takeIf { it.isNotBlank() }?.let { times[id] = time(it) }
                }
            }
            Frame(name, times)
        } catch (_: Throwable) {
            Frame()
        }
    }
}
