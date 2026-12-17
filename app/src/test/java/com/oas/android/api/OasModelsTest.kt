package com.oas.android.api

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** JSON -> model parsing for the contract responses used by notifications/errors/schedule. */
class OasModelsTest {

    @Test fun errorLogMetaListParsesByDirectoryKey() {
        val json = JSONObject()
            .put("items", JSONObject()
                .put("Orochi_20261217_100000", JSONObject()
                    .put("id", "Orochi_20261217_100000")
                    .put("task", "Orochi")
                    .put("taskLabel", "八岐大蛇")
                    .put("summary", "画面卡死")
                    .put("errorType", "GameStuckError")
                    .put("message", "stuck")
                    .put("config", "android")
                    .put("timeText", "12-17 10:00:00")
                    .put("finishedAt", "2026-12-17T10:00:00")
                    .put("imageCount", 2))
                .put("RealmRaid_20261217_103630", JSONObject()
                    .put("id", "RealmRaid_20261217_103630")
                    .put("task", "RealmRaid")
                    .put("taskLabel", "个人突破")
                    .put("summary", "Network error")
                    .put("errorType", "Exception")
                    .put("config", "CDB")
                    .put("timeText", "12-17 10:36:30")
                    .put("imageCount", 1)))
        val list = OasErrorLogMetaList.fromJson(json)
        assertEquals(2, list.items.size)
        val first = list.items.getValue("Orochi_20261217_100000")
        assertEquals("八岐大蛇", first.taskLabel)
        assertEquals("画面卡死", first.summary)
        assertEquals("GameStuckError", first.errorType)
        assertEquals(2, first.imageCount)
        val second = list.items.getValue("RealmRaid_20261217_103630")
        assertEquals("个人突破", second.taskLabel)
        assertEquals("CDB", second.config)
        assertEquals("12-17 10:36:30", second.timeText)
    }

    @Test fun errorLogMetaListWithoutItemsIsEmpty() {
        assertTrue(OasErrorLogMetaList.fromJson(JSONObject()).items.isEmpty())
        assertTrue(OasErrorLogMetaList.fromJson(JSONObject().put("items", JSONObject())).items.isEmpty())
    }

    @Test fun scheduleFromJsonParsesRunningPendingWaiting() {
        val json = JSONObject()
            .put("running", JSONObject().put("name", "TalismanPass").put("next_run", "2026-12-18 00:19:00"))
            .put("pending", JSONArray()
                .put(JSONObject().put("name", "Orochi").put("next_run", "2026-12-18 01:00:00"))
                .put(JSONObject().put("name", "EvoZone").put("next_run", "2026-12-18 02:00:00")))
            .put("waiting", JSONArray()
                .put(JSONObject().put("name", "KekkaiUtilize").put("next_run", "2026-12-18 00:18:00")))
        val schedule = OasSchedule.fromJson(json)!!
        assertEquals("TalismanPass", schedule.running?.name)
        assertEquals("2026-12-18 00:19:00", schedule.running?.nextRun)
        assertEquals(listOf("Orochi", "EvoZone"), schedule.pending.map { it.name })
        assertEquals(listOf("KekkaiUtilize"), schedule.waiting.map { it.name })
    }

    @Test fun scheduleFromJsonTreatsEmptyRunningObjectAsIdle() {
        val json = JSONObject()
            .put("running", JSONObject())
            .put("pending", JSONArray())
            .put("waiting", JSONArray())
        val schedule = OasSchedule.fromJson(json)!!
        assertNull(schedule.running)
        assertTrue(schedule.pending.isEmpty())
        assertTrue(schedule.waiting.isEmpty())
    }

    @Test fun scheduleFromJsonNullReturnsNull() {
        assertNull(OasSchedule.fromJson(null))
    }

    @Test fun scriptStateWireMapping() {
        assertEquals(OasScriptState.INACTIVE, OasScriptState.fromWire(0))
        assertEquals(OasScriptState.RUNNING, OasScriptState.fromWire(1))
        assertEquals(OasScriptState.WARNING, OasScriptState.fromWire(2))
        assertEquals(OasScriptState.UPDATING, OasScriptState.fromWire(3))
        assertEquals(OasScriptState.INACTIVE, OasScriptState.fromWire(99))
        assertEquals(1, OasScriptState.RUNNING.wire)
        assertFalse(OasScriptState.INACTIVE == OasScriptState.RUNNING)
    }

    @Test fun errorLogListParsesItemsAndNullableFields() {
        val json = JSONObject()
            .put("date", JSONObject.NULL)
            .put("script_name", JSONObject.NULL)
            .put("has_more", true)
            .put("items", JSONArray().put(JSONObject()
                .put("id", "Orochi_20261217_100000")
                .put("directory", "Orochi_20261217_100000")
                .put("script_name", "android")
                .put("timestamp_ms", 1797500000000L)
                .put("time", "12-17 10:00:00")
                .put("legacy", false)
                .put("log_size", 1234)
                .put("image_count", 1)))
        val list = OasErrorLogList.fromJson(json)
        assertNull(list.date)
        assertNull(list.scriptName)
        assertTrue(list.hasMore)
        assertEquals(1, list.items.size)
        assertEquals("android", list.items[0].scriptName)
        assertEquals(1797500000000L, list.items[0].timestampMs)
        assertEquals(1234L, list.items[0].logSize)
        assertEquals(1, list.items[0].imageCount)
    }
}
