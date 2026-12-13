package com.oas.android.engine;

import com.oas.android.IDeviceBridge;

/**
 * The config process reads and writes OAS settings; it never touches the device.
 *
 * Screenshots, taps, display and Shizuku all stay in the main process and
 * :script, so a device call from here is a bug, not a fallback.
 */
final class ConfigHost implements PythonHostContext {

    @Override public IDeviceBridge requireBridge() {
        throw new IllegalStateException("配置进程不访问设备");
    }

    @Override public void update(String text) {
        android.util.Log.i("OAS_CONFIG", text == null ? "" : text);
    }

    @Override public void notifyStateChanged() { }

    @Override public boolean isPrimaryMode() { return false; }
}
