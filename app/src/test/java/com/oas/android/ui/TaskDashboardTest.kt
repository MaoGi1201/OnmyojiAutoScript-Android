package com.oas.android.ui

import com.oas.android.engine.TaskDashboard
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Task rows must keep the scheduler frame's `running` slot (task screen badge, sort, lock). */
class TaskDashboardTest {

    private val catalog = JSONArray()
        .put(JSONObject().put("id", "RealmRaid").put("label", "个人突破").put("runnable", true).put("hasScheduler", true).put("groupId", "daily").put("groupLabel", "日常"))
        .put(JSONObject().put("id", "Exploration").put("label", "探索").put("runnable", true).put("hasScheduler", true).put("groupId", "daily").put("groupLabel", "日常"))
        .put(JSONObject().put("id", "KekkaiUtilize").put("label", "结界蹭卡").put("runnable", true).put("hasScheduler", true).put("groupId", "daily").put("groupLabel", "日常"))
        .toString()

    private val frame = JSONObject()
        .put("running", JSONObject().put("name", "RealmRaid").put("next_run", "2026-12-18 02:32:10"))
        .put("pending", JSONArray().put(JSONObject().put("name", "Exploration").put("next_run", "2026-12-18 02:32:09")))
        .put("waiting", JSONArray().put(JSONObject().put("name", "KekkaiUtilize").put("next_run", "2026-12-18 07:27:57")))
        .toString()

    @Test fun runningSlotSurvivesDashboardParse() {
        val raw = TaskDashboard.rows(catalog, frame, true).toString()
        val tasks = parseDashboardTasks(raw, "CDB-HJ", runActive = true)
        val running = tasks.single { it.id == "RealmRaid" }
        assertTrue(running.running)
        assertEquals("2026-12-18 02:32:10", running.nextRun)
        assertTrue(running.enabled)
        // The running task sorts first and carries the RUNNING bucket.
        assertEquals(OverviewBucket.RUNNING, bucketOf(running))
        assertEquals(0, bucketPriority(bucketOf(running)))
        assertFalse(tasks.single { it.id == "Exploration" }.running)
        assertFalse(tasks.single { it.id == "KekkaiUtilize" }.running)
    }

    @Test fun inactiveRunDropsStaleRunningFlag() {
        // Cached dashboard JSON from a killed run still says running=true; without an
        // active run the list must not resurrect the badge / lock / ordering.
        val stale = TaskDashboard.rows(catalog, frame, true).toString()
        val tasks = parseDashboardTasks(stale, "CDB-HJ", runActive = false)
        assertTrue(tasks.none { it.running })
    }

    @Test fun idleFrameHasNoRunningTask() {
        val idle = JSONObject()
            .put("running", JSONObject())
            .put("pending", JSONArray().put(JSONObject().put("name", "Exploration").put("next_run", "2026-12-18 02:32:09")))
            .put("waiting", JSONArray())
            .toString()
        val tasks = parseDashboardTasks(TaskDashboard.rows(catalog, idle, false).toString(), "CDB-HJ", runActive = false)
        assertTrue(tasks.none { it.running })
        assertTrue(tasks.single { it.id == "Exploration" }.enabled)
        assertFalse(tasks.single { it.id == "RealmRaid" }.enabled)
    }
}
