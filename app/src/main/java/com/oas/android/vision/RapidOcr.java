// SPDX-License-Identifier: AGPL-3.0-only
package com.oas.android.vision;

import android.content.Context;
import android.graphics.Bitmap;

/**
 * Single entry point for OCR on the Java side.
 *
 * The Java stack used to carry its own PaddleOCR copies (v3 det / v2 rec + 6623-char Chinese
 * dictionary), which read JP kana badly and cost 11 MB of assets. Everything now delegates to
 * the engine's RapidOCR + PP-OCRv6 pipeline, so both halves of the app see the same text.
 *
 * No interpreter runs here any more: raw pixels go to the engine process as a descriptor and
 * only text comes back. Callers keep the same two methods.
 *
 * Pixels, not PNG: encoding a frame took 50-150 ms of single-core CPU per call and decoding it
 * took another 20-50 ms. Copying 2.7 MB of raw RGB costs a few milliseconds and keeps the CPU
 * cool, which matters because OCR runs several times per second during a task.
 */
public final class RapidOcr {
    private static VisionEngineClient client;

    private RapidOcr() {}

    private static synchronized VisionEngineClient client(Context context) {
        if (client == null) client = new VisionEngineClient(context.getApplicationContext());
        return client;
    }

    /**
     * Packs the bitmap as tightly packed RGB (3 bytes per pixel, row-major) and reports its
     * size through [size]. Alpha is dropped: OCR reads glyphs, not transparency.
     *
     * getPixels + a plain loop instead of copyPixelsToBuffer on purpose: the buffer layout of
     * the latter depends on Skia's internal channel order, and getting R and B swapped here
     * would silently degrade every recognition without an error.
     */
    private static byte[] rgb(Bitmap bitmap, int[] size) {
        int width = bitmap.getWidth(), height = bitmap.getHeight();
        int[] argb = new int[width * height];
        bitmap.getPixels(argb, 0, width, 0, 0, width, height);
        byte[] rgb = new byte[width * height * 3];
        for (int i = 0, j = 0; i < argb.length; i++) {
            int pixel = argb[i];
            rgb[j++] = (byte) (pixel >> 16);
            rgb[j++] = (byte) (pixel >> 8);
            rgb[j++] = (byte) pixel;
        }
        size[0] = width;
        size[1] = height;
        return rgb;
    }

    /** Detect + recognise all lines; JSON array of {text, score, corners}. */
    static String boxesJson(Context context, Bitmap bitmap) throws Exception {
        int[] size = new int[2];
        byte[] pixels = rgb(bitmap, size);
        return client(context).call("boxes", pixels, size[0], size[1]);
    }

    /** Recognise one already-cropped line; JSON object {text, score}. */
    static String lineJson(Context context, Bitmap bitmap) throws Exception {
        int[] size = new int[2];
        byte[] pixels = rgb(bitmap, size);
        return client(context).call("line", pixels, size[0], size[1]);
    }

    /**
     * Drops the vision binding once the caller is done, so the OCR process and its
     * ~390 MB leave memory immediately instead of sitting out an idle window.
     *
     * Only the tools page uses OCR, and only when the user asks for it; nothing else
     * should keep it warm. The next call binds again and pays the model load.
     */
    public static void release() {
        synchronized (RapidOcr.class) {
            if (client != null) client.release();
        }
    }
}
