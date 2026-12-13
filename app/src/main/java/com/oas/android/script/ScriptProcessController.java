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
 * The scheduler process exists only while this binding does. One binding per
 * run, dropped on every exit path:
 *
 * - stop() asks the service to kill its own process, then unbinds;
 * - if the process dies on its own (finished, crashed, kill), the death
 *   recipient drops the binding, so the system does not recreate an idle
 *   :script process;
 * - if the main process dies first, Android drops the binding, the service is
 *   destroyed and its onDestroy kills the process. No orphan scheduler keeps
 *   touching the device.
 *
 * A generation counter makes late callbacks from a previous binding harmless.
 */
public final class ScriptProcessController {
    private final Context context;
    private final Object lock = new Object();
    private IScriptController controller;
    private IBinder remoteBinder;
    private IBinder.DeathRecipient deathRecipient;
    private ServiceConnection connection;
    private Listener listener;
    private int generation;
    /** True once this generation already reported onGone. */
    private boolean gone;

    public ScriptProcessController(Context context) { this.context = context.getApplicationContext(); }

    /** Callback the script process uses to report state back to the main process. */
    public interface Listener {
        void onState(String json);
        void onLog(String line);
        void onError(String message, String traceback);
        void onGone();
    }

    public void start(IDeviceBridge bridge, String preset, String gamePackage, int dpi,
                      boolean primaryMode, Listener listener) {
        stop();
        final Listener events = listener;
        final IBinder bridgeBinder = bridge == null ? null : bridge.asBinder();
        final int run;
        synchronized (lock) {
            run = ++generation;
            gone = false;
            this.listener = events;
        }
        final IScriptCallback.Stub cb = new IScriptCallback.Stub() {
            @Override public void onState(String json) { safe(() -> events.onState(json)); }
            @Override public void onLog(String line) { safe(() -> events.onLog(line)); }
            @Override public void onError(String message, String traceback) { safe(() -> events.onError(message, traceback)); }
        };
        ServiceConnection conn = new ServiceConnection() {
            @Override public void onServiceConnected(ComponentName name, IBinder binder) {
                IScriptController remote = IScriptController.Stub.asInterface(binder);
                IBinder.DeathRecipient death = () -> gone(run, events);
                try {
                    binder.linkToDeath(death, 0);
                } catch (RemoteException error) {
                    gone(run, events);
                    return;
                }
                synchronized (lock) {
                    if (run != generation) {
                        try { binder.unlinkToDeath(death, 0); } catch (RuntimeException ignored) { }
                        return;
                    }
                    controller = remote;
                    remoteBinder = binder;
                    deathRecipient = death;
                }
                try {
                    if (bridgeBinder == null || !bridgeBinder.isBinderAlive()) {
                        throw new IllegalStateException("设备桥不可用，无法启动脚本进程");
                    }
                    if (!remote.start(preset, gamePackage, dpi, primaryMode, cb, bridgeBinder)) {
                        gone(run, events);
                    }
                } catch (RemoteException | IllegalStateException error) {
                    safe(() -> events.onError("启动脚本进程失败: " + error.getMessage(),
                            android.util.Log.getStackTraceString(error)));
                    gone(run, events);
                }
            }

            @Override public void onServiceDisconnected(ComponentName name) {
                gone(run, events);
            }
        };
        synchronized (lock) { if (run == generation) connection = conn; }
        if (!context.bindService(new Intent(context, ScriptService.class), conn, Context.BIND_AUTO_CREATE)) {
            gone(run, events);
        }
    }

    /** The run ended or the process died: drop the binding so nothing restarts it. */
    private void gone(int run, Listener events) {
        synchronized (lock) {
            if (run != generation || gone) return;
            gone = true;
            releaseLocked();
            listener = null;
        }
        safe(events::onGone);
    }

    /** Kills the scheduler process and releases the binding. */
    public void stop() {
        IScriptController remote;
        IBinder binder;
        IBinder.DeathRecipient death;
        ServiceConnection conn;
        synchronized (lock) {
            generation++;
            gone = true;
            remote = controller;
            binder = remoteBinder;
            death = deathRecipient;
            conn = connection;
            controller = null;
            remoteBinder = null;
            deathRecipient = null;
            connection = null;
            listener = null;
        }
        if (binder != null && death != null) {
            try { binder.unlinkToDeath(death, 0); } catch (RuntimeException ignored) { }
        }
        if (remote != null) {
            try { remote.stop(); } catch (RemoteException ignored) { }
        }
        if (conn != null) {
            try { context.unbindService(conn); } catch (IllegalArgumentException ignored) { }
        }
    }

    public boolean isAlive() {
        IScriptController remote;
        synchronized (lock) { remote = controller; }
        if (remote == null) return false;
        try { return remote.isAlive(); } catch (RemoteException e) { return false; }
    }

    /**
     * Ask the running scheduler to rebuild its queue from disk and push one frame.
     *
     * Mirrors the desktop server's sync_next_run(): update_scheduler() then
     * broadcast_state(). Returns false when no run is active, which is the normal
     * case for a settings-only edit and needs no fallback.
     */
    public boolean refresh() {
        IScriptController remote;
        synchronized (lock) { remote = controller; }
        if (remote == null) return false;
        try {
            return remote.refreshSchedule();
        } catch (RemoteException error) {
            return false;
        }
    }

    private void releaseLocked() {
        if (remoteBinder != null && deathRecipient != null) {
            try { remoteBinder.unlinkToDeath(deathRecipient, 0); } catch (RuntimeException ignored) { }
        }
        if (connection != null) {
            try { context.unbindService(connection); } catch (IllegalArgumentException ignored) { }
        }
        controller = null;
        remoteBinder = null;
        deathRecipient = null;
        connection = null;
    }

    private static void safe(Runnable action) {
        try { action.run(); } catch (Throwable ignored) { }
    }
}
