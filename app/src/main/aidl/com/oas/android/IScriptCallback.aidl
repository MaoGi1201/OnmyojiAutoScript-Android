package com.oas.android;

/**
 * Script process -> main process state channel.
 *
 * The script process reports scheduler state only; it never touches the UI or
 * the foreground service directly. All payloads are JSON so the two processes
 * share no in-memory objects.
 */
interface IScriptCallback {
    /**
     * Single state channel, matching the desktop ScriptProcess state_queue:
     * one complete {"state","message","schedule","result"} snapshot per loop.
     */
    void onState(String json);

    /** Log line from the OAS logger, forwarded to logcat and the UI log panel. */
    void onLog(String line);

    /** Fatal error from the script process, before it exits. */
    void onError(String message, String traceback);
}
