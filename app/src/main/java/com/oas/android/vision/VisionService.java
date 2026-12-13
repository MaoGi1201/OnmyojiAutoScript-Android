package com.oas.android.vision;

import android.app.Service;
import android.content.Intent;
import android.os.IBinder;
import android.os.ParcelFileDescriptor;
import android.os.Process;
import com.chaquo.python.PyObject;
import com.chaquo.python.Python;
import com.chaquo.python.android.AndroidPlatform;
import com.oas.android.IVisionEngine;
import com.oas.android.engine.TaskEngine;
import java.io.ByteArrayOutputStream;
import java.io.File;
import org.json.JSONObject;

/**
 * Runs the OAS OCR (RapidOCR + PP-OCRv6) in the dedicated :vision process.
 *
 * The main process used to start a Chaquopy interpreter just to read text off a frame,
 * which made the UI process carry Python and the ONNX models. Now it only sends raw
 * RGB pixels and receives text.
 *
 * This process exists only for the two diagnostic buttons in the tools page. Whatever
 * automated task runs already has its own OCR inside :script, so nothing here should
 * stay warm: the client releases the binding as soon as a recognition finishes and this
 * service kills its process on unbind. That is the only way the roughly 390 MB of
 * interpreter and ONNX models go back to the system.
 */
public final class VisionService extends Service {
    private static final int MAX_IMAGE_BYTES = 16 * 1024 * 1024;

    private final Object pythonLock = new Object();
    private PyObject module;
    /** Last failure, keyed by method: Binder cannot rethrow PyException here. */
    private volatile String failedMethod = "";
    private volatile String failure = "";

    private final IVisionEngine.Stub binder = new IVisionEngine.Stub() {
        @Override public String boxes(ParcelFileDescriptor pixels, int width, int height) {
            return run("boxes", pixels, width, height);
        }

        @Override public String line(ParcelFileDescriptor pixels, int width, int height) {
            return run("line", pixels, width, height);
        }

        @Override public String lastError(String method) {
            return method != null && method.equals(failedMethod) ? failure : "";
        }

        @Override public boolean isAlive() {
            synchronized (pythonLock) { return module != null; }
        }
    };

    private String run(String method, ParcelFileDescriptor image, int width, int height) {
        synchronized (pythonLock) {
            long started = System.nanoTime();
            try {
                byte[] pixels = read(image);
                PyObject target = ensure();
                // Chaquopy maps byte[] straight onto Python bytes: no Base64 hop, so the
                // image is not copied again and does not grow by a third in memory.
                String reply = target.callAttr(method, pixels, width, height).toString();
                if (failedMethod.equals(method)) { failedMethod = ""; failure = ""; }
                // One line per call: the only way to tell whether a slow recognition is
                // the image path or the model, and to compare against the PNG version.
                long elapsed = (System.nanoTime() - started) / 1000000L;
                android.util.Log.i("OAS_VISION", method + " " + width + "x" + height
                    + " " + (pixels.length / 1024) + "KB in " + elapsed + " ms");
                return reply;
            } catch (Exception error) {
                failedMethod = method;
                failure = describe(error);
                android.util.Log.e("OAS_VISION", "call failed: " + method + ": " + failure, error);
                return null;
            }
        }
    }

    /** Reads the descriptor the caller handed over; closing it is our job. */
    private static byte[] read(ParcelFileDescriptor image) throws Exception {
        if (image == null) throw new IllegalArgumentException("缺少图像");
        try (ParcelFileDescriptor.AutoCloseInputStream input = new ParcelFileDescriptor.AutoCloseInputStream(image);
             ByteArrayOutputStream output = new ByteArrayOutputStream()) {
            byte[] buffer = new byte[16 * 1024];
            int count;
            while ((count = input.read(buffer)) != -1) {
                output.write(buffer, 0, count);
                if (output.size() > MAX_IMAGE_BYTES) throw new IllegalArgumentException("图像超过 16 MB");
            }
            return output.toByteArray();
        }
    }

    /** One readable line for the caller: Python's class prefix stays, the trace goes to the log. */
    private static String describe(Throwable error) {
        String message = error.getMessage();
        if (message == null || message.trim().isEmpty()) message = error.getClass().getSimpleName();
        return message.trim();
    }

    /** Extracted runtime plus a ready interpreter with the RapidOCR models loaded. */
    private PyObject ensure() throws Exception {
        if (module != null) return module;
        File root = TaskEngine.ensureRuntime(this);
        if (!Python.isStarted()) Python.start(new AndroidPlatform(getApplicationContext()));
        // The runtime zip holds the rapidocr package next to android_oas; bootstrap does
        // the same for the task engine. Without this line "import rapidocr" fails here.
        Python python = Python.getInstance();
        python.getModule("sys").get("path").callAttr("insert", 0, root.getAbsolutePath());
        python.getModule("os").callAttr("chdir", root.getAbsolutePath());
        PyObject bridge = python.getModule("android_oas.ocr_bridge");
        File models = new File(root, "rapidocr/models");
        // use_cls stays on: the UI is not locked to portrait/landscape, so a frame can
        // arrive upside down and the classifier is what turns it back.
        JSONObject params = new JSONObject()
            .put("Global.log_level", "error")
            .put("Global.use_vertical_padding", false)
            .put("Det.limit_side_len", 960)
            .put("Det.limit_type", "max")
            .put("Det.box_thresh", 0.4)
            .put("Det.unclip_ratio", 1.6)
            .put("Det.model_path", new File(models, "PP-OCRv6_det_small.onnx").getAbsolutePath())
            .put("Rec.model_path", new File(models, "PP-OCRv6_rec_small.onnx").getAbsolutePath())
            .put("Cls.model_path", new File(models, "ch_ppocr_mobile_v2.0_cls_mobile.onnx").getAbsolutePath());
        bridge.callAttr("init", params.toString());
        module = bridge;
        android.util.Log.i("OAS_VISION", "vision ready in pid=" + Process.myPid());
        return module;
    }

    @Override public IBinder onBind(Intent intent) { return binder; }

    @Override public void onDestroy() {
        synchronized (pythonLock) { module = null; }
        super.onDestroy();
        // Own process: killing it is what actually returns the interpreter and the
        // ONNX models (about 390 MB) to the system. Python never unloads modules, so
        // an idle-but-alive service would keep all of it.
        Process.killProcess(Process.myPid());
    }
}
