package com.oas.android;

import android.os.ParcelFileDescriptor;

interface IVisionEngine {
    /**
     * Detect and recognise every text line of one image.
     * Returns a JSON array of {text, score, corners}, or null when the call failed;
     * ask lastError() for the reason.
     *
     * Binder cannot copy a Python exception back to the caller, and a frame is
     * larger than the 1 MB transaction limit, so the image travels as a read-only
     * file descriptor and only text comes back.
     *
     * The descriptor carries tightly packed RGB ([width] * [height] * 3 bytes,
     * row-major, no header, no PNG wrapper): encoding and decoding a PNG cost more
     * single-core CPU than copying the raw pixels, and this runs several times a
     * second during a task.
     */
    String boxes(in ParcelFileDescriptor pixels, int width, int height);

    /** Recognise one already-cropped line; JSON object {text, score}. Same layout as boxes. */
    String line(in ParcelFileDescriptor pixels, int width, int height);

    /** Reason of the last failed call to [method], or "" when it did not fail. */
    String lastError(String method);

    boolean isAlive();
}
