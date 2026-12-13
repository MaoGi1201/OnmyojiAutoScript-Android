package com.oas.android.engine;

import android.app.Service;
import android.content.Intent;
import android.os.IBinder;
import android.os.Process;
import com.chaquo.python.PyObject;
import com.oas.android.IConfigEngine;
import org.json.JSONArray;
import org.json.JSONObject;

/**
 * Runs the OAS config model in the dedicated :config process.
 *
 * The main process only talks to this binder, so no Chaquopy interpreter, ONNX
 * session or OAS task module is loaded next to the UI, the foreground service or
 * the Shizuku connection. Calls are serialized: bootstrap protects its writes
 * with a lock, but the interpreter itself must not be entered from two threads.
 */
public final class ConfigEngineService extends Service {
    private final Object pythonLock = new Object();
    private PieModule module;
    /** Last failure, keyed by method: Binder cannot rethrow PyException here. */
    private volatile String failedMethod = "";
    private volatile String failure = "";

    /** Small holder so the synchronized block has one visible object to check. */
    private static final class PieModule {
        PyObject value;
    }

    private final IConfigEngine.Stub binder = new IConfigEngine.Stub() {
        @Override public String call(String method, String argsJson) {
            synchronized (pythonLock) {
                try {
                    PyObject target = ensure();
                    JSONArray args = new JSONArray(argsJson == null ? "[]" : argsJson);
                    Object[] values = new Object[args.length()];
                    for (int i = 0; i < args.length(); i++) {
                        Object value = args.get(i);
                        values[i] = value == JSONObject.NULL ? null : value;
                    }
                    PyObject result = target.callAttr(method, values);
                    if (failedMethod.equals(method)) { failedMethod = ""; failure = ""; }
                    if (result == null) return "null";
                    return result.toString();
                } catch (Exception error) {
                    failedMethod = method;
                    failure = describe(error);
                    android.util.Log.e("OAS_CONFIG", "call failed: " + method + ": " + failure, error);
                    return null;
                }
            }
        }

        @Override public String lastError(String method) {
            return method != null && method.equals(failedMethod) ? failure : "";
        }

        @Override public boolean isAlive() {
            synchronized (pythonLock) { return module != null && module.value != null; }
        }
    };

    /** One readable line for the UI: Python's class prefix stays, the trace goes to the log. */
    private static String describe(Throwable error) {
        String message = error.getMessage();
        if (message == null || message.trim().isEmpty()) message = error.getClass().getSimpleName();
        return message.trim();
    }

    /** Root of the extracted engine plus a ready interpreter. */
    private PyObject ensure() throws Exception {
        if (module == null) module = new PieModule();
        if (module.value != null) return module.value;
        // Read once, when this process starts. SharedPreferences are cached per
        // process, so a value the main process writes later is not seen here until
        // this process restarts. Accepted deliberately: this build serves one game
        // package with a fixed DPI. If that ever changes, pass pkg/dpi through the
        // binder (IConfigEngine.prepare) instead of reading them from the main
        // process's private preferences.
        String pkg = getSharedPreferences("MainActivity", 0)
            .getString("package", "com.netease.onmyoji.na");
        int dpi = getSharedPreferences("MainActivity", 0).getInt("dpi", 240);
        PythonHost host = new PythonHost(new ConfigHost(), pkg, dpi);
        module.value = TaskEngine.initialize(this, host);
        android.util.Log.i("OAS_CONFIG", "config engine ready in pid=" + Process.myPid());
        return module.value;
    }

    @Override public IBinder onBind(Intent intent) { return binder; }

    @Override public void onDestroy() {
        synchronized (pythonLock) { module = null; }
        super.onDestroy();
        // Own process: nothing else lives here, so killing it is the whole cleanup.
        Process.killProcess(Process.myPid());
    }
}
