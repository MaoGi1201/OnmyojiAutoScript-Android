package com.oas.android.script;

/**
 * Main-process handle to the controller of the running scheduler, if any.
 *
 * Schedule edits are written by :config but the queue and the frame channel live in
 * :script. The desktop server does both halves in one method
 * (script_router.sync_next_run: update_scheduler + broadcast_state); here they sit in
 * different processes, so something has to bridge them.
 *
 * MonitorService owns the controller (one per run), so it registers and clears it here.
 * Callers that write a schedule just ask this class; when nothing is running the call
 * is a no-op, which is correct — the UI renders the dashboard straight off disk then.
 */
public final class SchedulerBridge {
    private static volatile ScriptProcessController controller;

    private SchedulerBridge() {}

    public static void attach(ScriptProcessController value) { controller = value; }

    public static void detach(ScriptProcessController value) {
        if (controller == value) controller = null;
    }

    /** True when a running scheduler accepted the refresh. */
    public static boolean refresh() {
        ScriptProcessController current = controller;
        return current != null && current.refresh();
    }
}
