package com.oas.android.script

import com.oas.android.api.OasScriptState
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/** Main-process WS-equivalent state/schedule registry (contract §4.6). */
class ScriptRegistryTest {

    @Before fun setUp() = ScriptRegistry.reset()

    @After fun tearDown() = ScriptRegistry.reset()

    @Test fun stateFramesFollowSetState() {
        assertEquals("{\"state\":0}", ScriptRegistry.stateFrame("android"))
        ScriptRegistry.setState("android", OasScriptState.RUNNING)
        assertEquals("{\"state\":1}", ScriptRegistry.stateFrame("android"))
        assertEquals("android", ScriptRegistry.runningPreset())
        ScriptRegistry.setState("android", OasScriptState.WARNING)
        assertEquals("{\"state\":2}", ScriptRegistry.stateFrame("android"))
        assertNull(ScriptRegistry.runningPreset())
    }

    @Test fun blankPresetKeyFallsBackToAndroid() {
        ScriptRegistry.setState("", OasScriptState.RUNNING)
        assertEquals(OasScriptState.RUNNING, ScriptRegistry.state("android"))
        assertEquals("android", ScriptRegistry.runningPreset())
    }

    @Test fun publishScheduleEmitsScheduleFrameAndClears() {
        val frames = mutableListOf<String>()
        val listener: (String, String) -> Unit = { _, frame -> frames.add(frame) }
        ScriptRegistry.addListener(listener)
        try {
            val schedule = JSONObject()
                .put("running", JSONObject())
                .put("pending", JSONArray()
                    .put(JSONObject().put("name", "Orochi").put("next_run", "2026-12-18 01:00:00")))
                .put("waiting", JSONArray())
            ScriptRegistry.publishSchedule("CDB", schedule)

            val frame = ScriptRegistry.scheduleFrame("CDB")
            assertNotNull(frame)
            val parsed = JSONObject(frame!!).getJSONObject("schedule")
            assertTrue(parsed.getJSONObject("running").length() == 0)
            assertEquals("Orochi", parsed.getJSONArray("pending").getJSONObject(0).getString("name"))
            assertEquals(0, parsed.getJSONArray("waiting").length())
            assertTrue(frames.isNotEmpty())
            assertTrue(frames.last().contains("\"schedule\""))

            val stored = ScriptRegistry.schedule("CDB")
            assertNotNull(stored)
            assertNull(stored!!.running)
            assertEquals("Orochi", stored.pending.single().name)

            ScriptRegistry.clearSchedule("CDB")
            assertNull(ScriptRegistry.schedule("CDB"))
            assertNull(ScriptRegistry.scheduleFrame("CDB"))
        } finally {
            ScriptRegistry.removeListener(listener)
        }
    }

    @Test fun publishScheduleWithRunningTask() {
        val schedule = JSONObject()
            .put("running", JSONObject().put("name", "TalismanPass").put("next_run", "2026-12-18 00:19:00"))
            .put("pending", JSONArray())
            .put("waiting", JSONArray())
        ScriptRegistry.publishSchedule("android", schedule)
        val frame = JSONObject(ScriptRegistry.scheduleFrame("android")!!).getJSONObject("schedule")
        assertEquals("TalismanPass", frame.getJSONObject("running").getString("name"))
        assertEquals("2026-12-18 00:19:00", frame.getJSONObject("running").getString("next_run"))
    }

    @Test fun getReturnsInactiveDefaultForUnknownPreset() {
        val state = ScriptRegistry.get("never-seen")
        assertEquals("never-seen", state.preset)
        assertEquals(OasScriptState.INACTIVE, state.state)
        assertNull(state.schedule)
    }
}
