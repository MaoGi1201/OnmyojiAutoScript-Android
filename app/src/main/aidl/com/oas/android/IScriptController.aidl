package com.oas.android;
import com.oas.android.IScriptCallback;

/**
 * Main process -> script process control channel.
 *
 * The script process owns the Chaquopy interpreter and the original OAS
 * Script.loop(). Stopping it is a process kill, not a cooperative signal: this
 * is what makes the Android scheduler match the desktop ScriptProcess model.
 */
interface IScriptController {
    /** Start the scheduler. Returns false if it is already running. */
    /**
     * @param primaryMode  true when driving the physical screen; false for virtual display.
     * @param bridgeBinder main process's live IDeviceBridge binder. The script process
     *                     reuses it instead of binding Shizuku again (no second auth).
     */
    boolean start(String preset, String gamePackage, int dpi, boolean primaryMode,
                  IScriptCallback callback, IBinder bridgeBinder);

    /** Kill the script process. The callback's binder death handles UI cleanup. */
    void stop();

    boolean isAlive();

    /** Push an updated preset/config selection to the running scheduler. */
    void selectPreset(String preset);

    /**
     * Re-read the config from disk, rebuild the queue and push one schedule frame.
     *
     * The desktop server does this inside sync_next_run() right after writing a
     * schedule change: update_scheduler() then broadcast_state(). Without it the
     * next frame still carries the previous queue and the UI looks like the edit
     * never happened. Android has no such path - the writer is :config, the frame
     * source is :script - so the main process relays a call here after a save.
     *
     * Returns false when no scheduler is running or the recompute failed.
     */
    boolean refreshSchedule();
}
