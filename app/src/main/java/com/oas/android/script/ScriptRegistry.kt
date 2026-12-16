package com.oas.android.script

import com.oas.android.api.OasSchedule
import com.oas.android.api.OasScriptState
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.CopyOnWriteArrayList

/**
 * Main-process replica of OASX ScriptService/ScriptModel (docs/oasx-contract.md §4.6).
 *
 * One [PresetState] per preset, mirroring desktop ScriptProcess: the state
 * (0..3) is owned here (MonitorService sets RUNNING/INACTIVE, :script errors set
 * WARNING) and the schedule is pushed by :script frames. All UI surfaces should
 * read from here instead of deriving "running" from selection/taskActive.
 */
object ScriptRegistry {

    data class PresetState(
        val preset: String,
        val state: OasScriptState = OasScriptState.INACTIVE,
        val schedule: OasSchedule? = null,
    )

    private val states = LinkedHashMap<String, PresetState>()
    private val listeners = CopyOnWriteArrayList<(String, String) -> Unit>()

    private fun key(preset: String): String = preset.ifBlank { "android" }

    @Synchronized
    fun setState(preset: String, state: OasScriptState) {
        val name = key(preset)
        val current = states[name] ?: PresetState(name)
        if (current.state == state) return
        states[name] = current.copy(state = state)
        emit(name, stateFrame(name))
    }

    @Synchronized
    fun publishSchedule(preset: String, schedule: JSONObject) {
        val name = key(preset)
        val parsed = OasSchedule.fromJson(schedule) ?: return
        val current = states[name] ?: PresetState(name)
        states[name] = current.copy(schedule = parsed)
        emit(name, scheduleFrame(name) ?: return)
    }

    @Synchronized
    fun clearSchedule(preset: String) {
        val name = key(preset)
        val current = states[name] ?: return
        if (current.schedule == null) return
        states[name] = current.copy(schedule = null)
    }

    @Synchronized
    fun get(preset: String): PresetState = states[key(preset)] ?: PresetState(key(preset))

    @Synchronized
    fun state(preset: String): OasScriptState = get(preset).state

    @Synchronized
    fun schedule(preset: String): OasSchedule? = get(preset).schedule

    /** Preset currently in RUNNING state, or null when no script runs. */
    @Synchronized
    fun runningPreset(): String? =
        states.values.firstOrNull { it.state == OasScriptState.RUNNING }?.preset

    @Synchronized
    fun reset() {
        states.clear()
    }

    fun addListener(listener: (String, String) -> Unit) {
        listeners.addIfAbsent(listener)
    }

    fun removeListener(listener: (String, String) -> Unit) {
        listeners.remove(listener)
    }

    /** WS-equivalent `{"state": 0|1|2|3}` frame for one preset. */
    @Synchronized
    fun stateFrame(preset: String): String =
        JSONObject().put("state", get(preset).state.wire).toString()

    /** WS-equivalent `{"schedule": {running,pending,waiting}}` frame, or null before first frame. */
    @Synchronized
    fun scheduleFrame(preset: String): String? {
        val schedule = get(preset).schedule ?: return null
        return JSONObject().put("schedule", scheduleToJson(schedule)).toString()
    }

    private fun scheduleToJson(schedule: OasSchedule): JSONObject {
        val out = JSONObject()
        val running = schedule.running
        out.put("running", if (running == null) JSONObject() else taskToJson(running.name, running.nextRun))
        out.put("pending", taskListToJson(schedule.pending))
        out.put("waiting", taskListToJson(schedule.waiting))
        return out
    }

    private fun taskToJson(name: String, nextRun: String): JSONObject =
        JSONObject().put("name", name).put("next_run", nextRun)

    private fun taskListToJson(tasks: List<com.oas.android.api.OasScheduleTask>): JSONArray {
        val array = JSONArray()
        for (task in tasks) array.put(taskToJson(task.name, task.nextRun))
        return array
    }

    private fun emit(preset: String, frame: String) {
        for (listener in listeners) {
            try {
                listener(preset, frame)
            } catch (_: Throwable) {
            }
        }
    }
}
