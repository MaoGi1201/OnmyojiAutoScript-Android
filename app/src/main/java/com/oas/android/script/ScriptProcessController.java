package com.oas.android.script;

import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.ServiceConnection;
import android.os.IBinder;
import android.os.RemoteException;
import com.oas.android.IDeviceBridge;
import com.oas.android.IScriptCallback;
import com.oas.android.IScriptController;

/**
 * Main-process facade for the :script process.
 *
 * Owns the bind connection, passes the live IDeviceBridge binder into the
 * script process, and turns "stop" into a process kill. This class is the only
 * place the main process knows the scheduler runs elsewhere.
 */
public final class ScriptProcessController {
    private final Context context;
    private volatile IScriptController controller;
    private volatile IScriptCallback callback;
    private final Object lock = new Object();

    public ScriptProcessController(Context context) { this.context = context.getApplicationContext(); }

    /** Callback the script process uses to report state back to the main process. */
    public interface Listener {
        void onState(String json);
        void onSchedule(String json);
        void onLog(String line);
        void onError(String message, String traceback);
        void onGone();
    }

    public void start(IDeviceBridge bridge, String preset, String gamePackage, int dpi,
                      boolean primaryMode, Listener listener) {
        stop();
        final IScriptCallback.Stub cb = new IScriptCallback.Stub() {
            @Override public void onState(String json) { safe(() -> listener.onState(json)); }
            @Override public void onSchedule(String json) { safe(() -> listener.onSchedule(json)); }
            @Override public void onLog(String line) { safe(() -> listener.onLog(line)); }
            @Override public void onError(String message, String traceback) { safe(() -> listener.onError(message, traceback)); }
        };
        callback = cb;
        Intent intent = new Intent(context, ScriptService.class);
        ServiceConnection connection = new ServiceConnection() {
            @Override public void onServiceConnected(ComponentName name, IBinder binder) {
                IScriptController remote = IScriptController.Stub.asInterface(binder);
                synchronized (lock) { controller = remote; }
                try {
                    if (bridge == null || !bridge.asBinder().isBinderAlive()) {
                        throw new IllegalStateException("设备桥不可用，无法启动脚本进程");
                    }
                    boolean ok = remote.start(preset, gamePackage, dpi, primaryMode, cb, bridge.asBinder());
                    if (!ok) safe(listener::onGone);
                } catch (RemoteException | IllegalStateException error) {
                    safe(() -> listener.onError("启动脚本进程失败: " + error.getMessage(),
                            android.util.Log.getStackTraceString(error)));
                }
            }
            @Override public void onServiceDisconnected(ComponentName name) {
                synchronized (lock) { controller = null; }
                safe(listener::onGone);
            }
        };
        context.bindService(intent, connection, Context.BIND_AUTO_CREATE);
    }

    public void stop() {
        IScriptController remote;
        synchronized (lock) {
            remote = controller;
            controller = null;
        }
        if (remote != null) {
            try { remote.stop(); } catch (RemoteException ignored) { }
        } else {
            // Service may be bound but not yet delivered its binder; stop the
            // process by explicit start/stopService as a fallback.
            context.stopService(new Intent(context, ScriptService.class));
        }
    }

    public boolean isAlive() {
        IScriptController remote;
        synchronized (lock) { remote = controller; }
        if (remote == null) return false;
        try { return remote.isAlive(); } catch (RemoteException e) { return false; }
    }

    private static void safe(Runnable action) {
        try { action.run(); } catch (Throwable ignored) { }
    }
}
