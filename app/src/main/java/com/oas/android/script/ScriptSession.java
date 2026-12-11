package com.oas.android.script;

import android.os.IBinder;
import android.os.RemoteException;
import com.oas.android.IDeviceBridge;
import com.oas.android.IScriptCallback;

/**
 * Script-process device session.
 *
 * Unlike the main process DeviceSession this one does NOT bind Shizuku, own a
 * virtual display, or touch the UI. It only holds the IDeviceBridge binder
 * handed over by the main process, so every device operation still goes
 * through the same privileged shell process as before.
 */
public final class ScriptSession implements com.oas.android.engine.PythonHostContext {
    private final IDeviceBridge bridge;
    private final IScriptCallback callback;
    private final String gamePackage;
    public volatile String message = "脚本运行中";
    public volatile boolean primaryMode;

    public ScriptSession(IBinder bridgeBinder, IScriptCallback callback, String gamePackage, boolean primaryMode) {
        this.bridge = IDeviceBridge.Stub.asInterface(bridgeBinder);
        this.callback = callback;
        this.gamePackage = gamePackage;
        this.primaryMode = primaryMode;
    }

    public IDeviceBridge bridge() {
        if (bridge == null || !bridge.asBinder().isBinderAlive()) {
            throw new IllegalStateException("设备桥已断开");
        }
        return bridge;
    }

    @Override public IDeviceBridge requireBridge() { return bridge(); }
    @Override public boolean isPrimaryMode() { return primaryMode; }

    public String gamePackage() { return gamePackage; }

    public void log(String line) {
        android.util.Log.i("OAS_ENGINE", line);
        try { if (callback != null) callback.onLog(line); } catch (RemoteException ignored) { }
    }

    public void update(String text) {
        message = text;
        log(text);
        notifyStateChanged();
    }

    public void notifyStateChanged() {
        try {
            if (callback != null) {
                callback.onState("{\"message\":" + quote(message) + ",\"package\":" + quote(gamePackage) + "}");
            }
        } catch (RemoteException ignored) { }
    }

    /** Push a raw scheduler snapshot; the main process hands it straight to the UI. */
    @Override public void publishSchedule(String json) {
        try {
            if (callback != null) callback.onSchedule(json);
        } catch (RemoteException ignored) { }
    }

    public void reportError(String message, String traceback) {
        try { if (callback != null) callback.onError(message, traceback); } catch (RemoteException ignored) { }
    }

    private static String quote(String value) {
        if (value == null) return "\"\"";
        StringBuilder out = new StringBuilder(value.length() + 2).append('"');
        for (int i = 0; i < value.length(); i++) {
            char c = value.charAt(i);
            switch (c) {
                case '"': out.append("\\\""); break;
                case '\\': out.append("\\\\"); break;
                case '\n': out.append("\\n"); break;
                case '\r': out.append("\\r"); break;
                default:
                    if (c < 0x20) out.append(String.format("\\u%04x", (int) c));
                    else out.append(c);
            }
        }
        return out.append('"').toString();
    }
}
