package com.oas.android.api

import android.content.Context
import android.content.Intent
import com.oas.android.MonitorService
import com.oas.android.OasApp
import com.oas.android.script.ScriptRegistry

/**
 * Main-process counterpart of the OASX WebSocket endpoints:
 *   /{script_name}/start, /{script_name}/stop, WS get_state / get_schedule.
 *
 * start/stop go through MonitorService (the server-side ScriptProcess); state
 * and schedule come from [ScriptRegistry] and can be observed as the same
 * `{state}` / `{schedule}` frames the desktop WS delivers.
 */
class OasScriptApi(private val context: Context) {

    /** WS command `get_state` -> OASX ScriptState (0..3). */
    fun getState(preset: String): OasScriptState = ScriptRegistry.state(preset)

    /** WS command `get_schedule` -> current schedule snapshot (null before first frame). */
    fun getSchedule(preset: String): OasSchedule? = ScriptRegistry.schedule(preset)

    /** WS `{"state": n}` frame. */
    fun stateFrame(preset: String): String = ScriptRegistry.stateFrame(preset)

    /** WS `{"schedule": {...}}` frame, or null when no schedule has been published. */
    fun scheduleFrame(preset: String): String? = ScriptRegistry.scheduleFrame(preset)

    /** Subscribe to contract frames: (preset, frameJson). Returns the listener for removal. */
    fun addListener(listener: (preset: String, frame: String) -> Unit): (String, String) -> Unit {
        ScriptRegistry.addListener(listener)
        return listener
    }

    fun removeListener(listener: (String, String) -> Unit) {
        ScriptRegistry.removeListener(listener)
    }

    /** GET /{script_name}/start equivalent. */
    fun startScript(preset: String) {
        val session = (context.applicationContext as? OasApp)?.session
        session?.requireBridge()
        val prefs = context.getSharedPreferences("MainActivity", 0)
        val pkg = prefs.getString("package", "com.netease.onmyoji") ?: "com.netease.onmyoji"
        context.startForegroundService(
            Intent(context, MonitorService::class.java)
                .setAction("engine-schedule")
                .putExtra("package", pkg)
                .putExtra("preset", preset)
        )
    }

    /** GET /{script_name}/stop equivalent (kills the script process). */
    fun stopScript(preset: String) {
        context.stopService(Intent(context, MonitorService::class.java))
    }
}
