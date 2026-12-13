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
    /** One scheduled task as the scheduler reports it. [nextRun] may be empty. */
    data class Entry(val name: String, val nextRun: String)

    data class Frame(
        val runningTask: String = "",
        val times: Map<String, String> = emptyMap(),
        /** Order is the scheduler's own queue order, exactly as OASX renders it. */
        val pending: List<Entry> = emptyList(),
        val waiting: List<Entry> = emptyList()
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
            fun entries(key: String): List<Entry> {
                val arr = root.optJSONArray(key) ?: return emptyList()
                val values = ArrayList<Entry>(arr.length())
                for (i in 0 until arr.length()) {
                    val item = arr.optJSONObject(i) ?: continue
                    val id = item.optString("name")
                    if (id.isBlank()) continue
                    val next = item.optString("next_run").takeIf { it.isNotBlank() }
                    val normalised = next?.let { time(it) }.orEmpty()
                    if (normalised.isNotEmpty()) times[id] = normalised
                    values.add(Entry(id, normalised))
                }
                return values
            }
            Frame(name, times, entries("pending"), entries("waiting"))
        } catch (_: Throwable) {
            Frame()
        }
    }
}
