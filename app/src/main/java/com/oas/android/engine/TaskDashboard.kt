// SPDX-License-Identifier: AGPL-3.0-only
package com.oas.android.engine

import org.json.JSONArray
import org.json.JSONObject

/**
 * Builds the dashboard task rows the way OASX does: catalog metadata + scheduler frame.
 *
 * Desktop OASX derives its task list from the WS `{schedule}` frame only:
 *  - `enabled`   = the task appears in running / pending / waiting (`enabledTaskNamesFor`);
 *  - `nextRun`   = the frame's `next_run` for that task;
 *  - `running`   = the frame's `running.name` while the script is active.
 * The catalog itself comes from `GET /script_menu`; Android needs the extra runtime
 * flags (runnable / deferred / hasScheduler) and menu placement, which the local
 * `task_catalog` route serves. Per-preset state never comes from disk here: idle
 * uses the backend-computed `schedule_view` frame (same shape OAS get_schedule_data
 * pushes over WS), running uses the live frame from DeviceSession.scheduleSnapshot.
 */
object TaskDashboard {
    fun rows(catalogRaw: String, frameRaw: String, runActive: Boolean): JSONArray {
        val snapshot = ScriptSnapshot.parse(frameRaw)
        val scheduled = HashSet<String>()
        if (snapshot.runningTask.isNotBlank()) scheduled.add(snapshot.runningTask)
        for (entry in snapshot.pending) scheduled.add(entry.name)
        for (entry in snapshot.waiting) scheduled.add(entry.name)
        val meta = try { JSONArray(catalogRaw) } catch (_: Throwable) { JSONArray() }
        val rows = JSONArray()
        for (i in 0 until meta.length()) {
            val item = meta.optJSONObject(i) ?: continue
            val id = item.optString("id")
            if (id.isBlank()) continue
            val nextRun = snapshot.times[id] ?: ""
            rows.put(
                JSONObject()
                    .put("id", id)
                    .put("label", item.optString("label", id))
                    .put("enabled", id in scheduled)
                    .put("runnable", item.optBoolean("runnable", false))
                    .put("deferred", item.optBoolean("deferred", false))
                    .put("hasScheduler", item.optBoolean("hasScheduler", false))
                    .put("nextRun", nextRun)
                    .put("groupId", item.optString("groupId", ""))
                    .put("groupLabel", item.optString("groupLabel", ""))
                    .put("running", runActive && id == snapshot.runningTask)
            )
        }
        return rows
    }
}
