package com.oas.android.script;

import android.os.IBinder;
import android.os.RemoteException;
import com.oas.android.IDeviceBridge;
import com.oas.android.IScriptCallback;
import org.json.JSONObject;

/**
 * Script-process device session.
 *
 * Unlike the main process DeviceSession this one does NOT bind Shizuku, own a
 * virtual display, or touch the UI. It only holds the IDeviceBridge binder
 * handed over by the main process, so every device operation still goes
 * through the same privileged shell process as before.
 *
 * State channel contract (docs/oasx-contract.md §4.6): only two frame kinds are
 * forwarded — {"state": 0..3} and {"schedule": {...}} — plus one-shot {"result"}
 * events. Nothing is merged into a sticky snapshot: a result must fire once, not
 * again on every following log line.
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

    /** PythonHost.log() entry: forward the line once through onLog. */
    public void update(String text) {
        message = text;
        log(text);
    }

    /**
     * Kept for PythonHostContext. The script process no longer owns the running
     * state (main-process ScriptRegistry does), and log lines already arrive via
     * onLog, so this must not emit a frame on every log line.
     */
    public void notifyStateChanged() { }

    /**
     * One-shot event channel: forwards only the keys present in this payload.
     * No sticky snapshot — `result` is delivered exactly once.
     */
    @Override public void publishState(String json) {
        try {
            JSONObject fields = new JSONObject(json);
            JSONObject out = new JSONObject();
            if (fields.has("schedule")) out.put("schedule", fields.get("schedule"));
            if (fields.has("result")) out.put("result", fields.get("result"));
            if (fields.has("state")) out.put("state", fields.get("state"));
            if (out.length() == 0) return;
            if (callback != null) callback.onState(out.toString());
        } catch (Exception ignored) { }
    }

    public void reportError(String message, String traceback) {
        try { if (callback != null) callback.onError(message, traceback); } catch (RemoteException ignored) { }
    }
}
