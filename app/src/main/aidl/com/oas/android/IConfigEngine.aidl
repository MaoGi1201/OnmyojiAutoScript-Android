package com.oas.android;

interface IConfigEngine {
    /**
     * Runs one bootstrap function. Returns the result as text, or null when the
     * call failed; ask lastError() for the reason.
     *
     * Binder cannot copy com.chaquo.python.PyException back to the caller, so a
     * thrown Python error would arrive here as a null reply instead of a message.
     * The failure is stored per method instead of thrown across the binder.
     */
    String call(String method, String argsJson);

    /** Reason of the last failed call to [method], or "" when it did not fail. */
    String lastError(String method);

    boolean isAlive();
}
