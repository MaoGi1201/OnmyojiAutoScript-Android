package com.oas.android.engine;

import com.oas.android.IDeviceBridge;

/**
 * The four capabilities PythonHost needs from its owning process.
 *
 * Implemented by DeviceSession in the main process and ScriptSession in the
 * :script process. Keeping this narrow is what lets the same PythonHost and
 * the same OAS device layer run unchanged in either process.
 */
public interface PythonHostContext {
    IDeviceBridge requireBridge();
    void update(String text);
    void notifyStateChanged();
    boolean isPrimaryMode();
    /** Publish one complete state snapshot (desktop state_queue equivalent); no-op outside :script. */
    default void publishState(String json) { }
}
