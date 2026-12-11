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
}
