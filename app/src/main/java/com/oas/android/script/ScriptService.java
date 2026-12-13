package com.oas.android.script;

import android.app.Service;
import android.content.Intent;
import android.os.IBinder;
import android.os.Process;
import android.os.RemoteException;
import com.chaquo.python.PyObject;
import com.oas.android.IScriptCallback;
import com.oas.android.IScriptController;
import com.oas.android.IDeviceBridge;
import com.oas.android.engine.TaskEngine;
import com.oas.android.engine.PythonHost;
import java.io.File;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Runs the OAS scheduler in the dedicated :script process.
 *
 * The main process starts this service with its live IDeviceBridge binder. This
 * service then starts Chaquopy in THIS process and hands the host to the
 * original OAS Script.loop(), which runs in its own process just like the
 * desktop ScriptProcess. Stopping is Process.killProcess(): no GIL cooperation,
 * no shared taskActive flag, no ANR.
 */
public final class ScriptService extends Service {
    private final AtomicBoolean active = new AtomicBoolean();
    private volatile ScriptSession session;
    /** Bootstrap module of this process; refreshSchedule() calls into it. */
    private volatile PyObject bootstrap;

    @Override public void onCreate() {
        super.onCreate();
        android.util.Log.i("OAS_SCRIPT", "ScriptService created in pid=" + Process.myPid());
    }

    private final IScriptController.Stub controller = new IScriptController.Stub() {
        @Override public boolean start(String preset, String gamePackage, int dpi,
                                       boolean primaryMode, IScriptCallback callback, IBinder bridgeBinder) {
            if (!active.compareAndSet(false, true)) {
                android.util.Log.w("OAS_SCRIPT", "start ignored: already running");
                return false;
            }
            new Thread(() -> {
                try {
                    session = new ScriptSession(bridgeBinder, callback, gamePackage, primaryMode);
                    PythonHost host = new PythonHost(session, gamePackage, dpi);
                    host.begin(() -> active.get(), 0L);
                    PyObject engine = TaskEngine.initialize(ScriptService.this, host);
                    bootstrap = engine;
                    File root = new File(ScriptService.this.getFilesDir(), "oas-engine");
                    engine.callAttr("start_scheduler", root.getAbsolutePath(), host, preset == null ? "android" : preset);
                } catch (Throwable error) {
                    android.util.Log.e("OAS_SCRIPT", "scheduler crashed", error);
                    // PyException carries the Python traceback in its message; the Java
                    // stack only says which callAttr threw it. Keep both so the log page
                    // shows the real Python frame instead of just chaquopy internals.
                    String detail = String.valueOf(error);
                    if (error instanceof com.chaquo.python.PyException) {
                        detail = error.getMessage() == null ? detail : error.getMessage();
                    }
                    if (session != null) session.reportError(detail,
                            android.util.Log.getStackTraceString(error));
                } finally {
                    // Anything that ends the scheduler ends this process. A stale
                    // interpreter must never be reused by the next start.
                    Process.killProcess(Process.myPid());
                }
            }, "oas-script-main").start();
            return true;
        }

        @Override public void stop() {
            android.util.Log.i("OAS_SCRIPT", "stop -> killProcess " + Process.myPid());
            active.set(false);
            Process.killProcess(Process.myPid());
        }

        @Override public boolean isAlive() { return active.get(); }

        @Override public void selectPreset(String preset) {
            // The original Script.loop() reloads config on should_reload(); the main
            // process writes the config file, so preset switching needs no IPC call.
            android.util.Log.i("OAS_SCRIPT", "selectPreset (config file is shared): " + preset);
        }

        /**
         * Rebuild the queue and push one frame after :config wrote a schedule change.
         *
         * Deliberately not guarded by a lock: the scheduler thread is inside loop() for
         * the whole run, so a lock here would never be acquired. Safe without one because
         * the Python side builds a throwaway Config (never touches script.config), takes
         * _config_lock around the read, and publishState is an ordinary binder call.
         */
        @Override public boolean refreshSchedule() {
            PyObject api = bootstrap;
            if (api == null) {
                android.util.Log.w("OAS_SCRIPT", "refreshSchedule: scheduler not started");
                return false;
            }
            try {
                Object result = api.callAttr("refresh_schedule").toJava(Object.class);
                return Boolean.TRUE.equals(result);
            } catch (Throwable error) {
                android.util.Log.e("OAS_SCRIPT", "refreshSchedule failed", error);
                return false;
            }
        }
    };

    @Override public IBinder onBind(Intent intent) { return controller; }

    @Override public void onDestroy() {
        // The binding was dropped while the scheduler still ran, e.g. the main
        // process died. Kill this process too: an interpreter with a half-live
        // scheduler must never keep touching the device without a UI.
        boolean running = active.getAndSet(false);
        super.onDestroy();
        if (running) Process.killProcess(Process.myPid());
    }
}
