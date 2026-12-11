package com.oas.android;

/**
 * Script process -> main process state channel.
 *
 * The script process reports scheduler state only; it never touches the UI or
 * the foreground service directly. All payloads are JSON so the two processes
 * share no in-memory objects.
 */
interface IScriptCallback {
    /** State snapshot: running_task, message, statistics, current preset. */
    void onState(String json);

    /** Live scheduler snapshot: {"running":{..},"pending":[..],"waiting":[..]}. */
    void onSchedule(String json);

    /** Log line from the OAS logger, forwarded to logcat and the UI log panel. */
    void onLog(String line);

    /** Fatal error from the script process, before it exits. */
    void onError(String message, String traceback);
}
