package com.oas.android;

import android.os.ParcelFileDescriptor;

interface IVisionEngine {
    /**
     * Detect and recognise every text line of one PNG image.
     * Returns a JSON array of {text, score, corners}, or null when the call failed;
     * ask lastError() for the reason.
     *
     * Binder cannot copy a Python exception back to the caller, and a frame is
     * larger than the 1 MB transaction limit, so the image travels as a read-only
     * file descriptor and only text comes back.
     */
    String boxes(in ParcelFileDescriptor png);

    /** Recognise one already-cropped line; JSON object {text, score}. */
    String line(in ParcelFileDescriptor png);

    /** Reason of the last failed call to [method], or "" when it did not fail. */
    String lastError(String method);

    boolean isAlive();
}
