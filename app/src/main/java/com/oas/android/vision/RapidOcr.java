// SPDX-License-Identifier: AGPL-3.0-only
package com.oas.android.vision;

import android.content.Context;
import android.graphics.Bitmap;
import android.util.Base64;
import com.chaquo.python.PyObject;
import com.chaquo.python.Python;
import com.chaquo.python.android.AndroidPlatform;
import com.oas.android.engine.TaskEngine;
import java.io.ByteArrayOutputStream;
import org.json.JSONObject;

/**
 * Single entry point for OCR on the Java side.
 *
 * The Java stack used to carry its own PaddleOCR copies (v3 det / v2 rec + 6623-char Chinese
 * dictionary), which read JP kana badly and cost 11 MB of assets. Everything now delegates to
 * the engine's RapidOCR + PP-OCRv6 pipeline, so both halves of the app see the same text.
 */
public final class RapidOcr {
    private static PyObject bridge;

    private RapidOcr() {}

    private static synchronized PyObject bridge(Context context) throws Exception {
        if (bridge != null) return bridge;
        java.io.File root = TaskEngine.ensureRuntime(context);
        if (!Python.isStarted()) Python.start(new AndroidPlatform(context.getApplicationContext()));
        PyObject module = Python.getInstance().getModule("android_oas.ocr_bridge");
        java.io.File models = new java.io.File(root, "rapidocr/models");
        JSONObject params = new JSONObject()
            .put("Global.log_level", "error")
            .put("Global.use_vertical_padding", false)
            .put("Det.limit_side_len", 960)
            .put("Det.limit_type", "max")
            .put("Det.box_thresh", 0.4)
            .put("Det.unclip_ratio", 1.6)
            .put("Det.model_path", new java.io.File(models, "PP-OCRv6_det_small.onnx").getAbsolutePath())
            .put("Rec.model_path", new java.io.File(models, "PP-OCRv6_rec_small.onnx").getAbsolutePath())
            .put("Cls.model_path", new java.io.File(models, "ch_ppocr_mobile_v2.0_cls_mobile.onnx").getAbsolutePath());
        module.callAttr("init", params.toString());
        bridge = module;
        return bridge;
    }

    private static String pngBase64(Bitmap bitmap) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        bitmap.compress(Bitmap.CompressFormat.PNG, 100, out);
        return Base64.encodeToString(out.toByteArray(), Base64.NO_WRAP);
    }

    /** Detect + recognise all lines; JSON array of {text, score, corners}. */
    static String boxesJson(Context context, Bitmap bitmap) throws Exception {
        return bridge(context).callAttr("boxes", pngBase64(bitmap)).toString();
    }

    /** Recognise one already-cropped line; JSON object {text, score}. */
    static String lineJson(Context context, Bitmap bitmap) throws Exception {
        return bridge(context).callAttr("line", pngBase64(bitmap)).toString();
    }
}
