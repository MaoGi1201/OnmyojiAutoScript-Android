// SPDX-License-Identifier: AGPL-3.0-only
package com.oas.android.vision;

import android.content.Context;
import android.graphics.Bitmap;
import java.io.ByteArrayOutputStream;

/**
 * Single entry point for OCR on the Java side.
 *
 * The Java stack used to carry its own PaddleOCR copies (v3 det / v2 rec + 6623-char Chinese
 * dictionary), which read JP kana badly and cost 11 MB of assets. Everything now delegates to
 * the engine's RapidOCR + PP-OCRv6 pipeline, so both halves of the app see the same text.
 *
 * No interpreter runs here any more: the image goes to the :vision process as a PNG descriptor
 * and only text comes back. Callers keep the same two methods.
 */
public final class RapidOcr {
    private static VisionEngineClient client;

    private RapidOcr() {}

    private static synchronized VisionEngineClient client(Context context) {
        if (client == null) client = new VisionEngineClient(context.getApplicationContext());
        return client;
    }

    private static byte[] png(Bitmap bitmap) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        bitmap.compress(Bitmap.CompressFormat.PNG, 100, out);
        return out.toByteArray();
    }

    /** Detect + recognise all lines; JSON array of {text, score, corners}. */
    static String boxesJson(Context context, Bitmap bitmap) throws Exception {
        return client(context).call("boxes", png(bitmap));
    }

    /** Recognise one already-cropped line; JSON object {text, score}. */
    static String lineJson(Context context, Bitmap bitmap) throws Exception {
        return client(context).call("line", png(bitmap));
    }
}
