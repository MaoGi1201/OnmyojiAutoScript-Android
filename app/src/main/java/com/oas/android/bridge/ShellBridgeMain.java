// SPDX-License-Identifier: AGPL-3.0-only
package com.oas.android.bridge;

import android.content.AttributionSource;
import android.os.Binder;
import android.os.Bundle;
import android.os.IBinder;
import android.os.Looper;
import java.lang.reflect.Method;

/** Shell-UID (2000) bridge entrypoint forked by a Root-mode Shizuku process. */
public final class ShellBridgeMain {
    /**
     * Heartbeat cadence. The app cannot knock (SELinux denies an untrusted process both an
     * abstract socket to the shell domain and a loopback port bind), so the bridge must publish
     * itself. 5s trades a bounded cold-start wait for far fewer idle wake-ups than 3s.
     */
    private static final long OFFER_INTERVAL_MS = 5000;

    public static void main(String[] args) {
        try {
            if (args.length < 1 || args[0].isEmpty()) throw new IllegalArgumentException("Missing bridge token");
            if (android.os.Process.myUid() != 2000) throw new SecurityException("ShellBridgeMain must run as shell UID 2000");
            // Context-only is a startup contract, not a no-op marker: the shell JVM must never
            // construct an Application. MediaTek ROMs inject into LoadedApk.makeApplication and
            // crash before the binder can be handed back. DeviceBridge only needs a Looper and
            // a Binder, so no Application is created on this path by design.
            if (args.length > 1 && "--context-only".equals(args[1])) {
                android.util.Log.i("OAS", "shell bridge: context-only startup (no Application)");
            }
            Looper.prepareMainLooper();
            DeviceBridge bridge = new DeviceBridge();
            // No stdin lifeline on purpose. Watching stdin would force app_process back into a
            // `sh -c '... | app_process'` wrapper, making it a child of that shell: the session
            // cleanup then took it down too (plain SIGKILL, empty stderr). The native launcher
            // execs app_process directly with stdin on /dev/null, so it becomes its own session
            // leader. Orphaned bridges are removed by the cleanup step on the next connect.

            Bundle data = new Bundle();
            data.putString("token", args[0]);
            data.putBinder("bridge", bridge);
            Bundle reply = callProvider("attach", data);
            if (reply == null || !reply.getBoolean("attached")) throw new IllegalStateException("Shell bridge attach rejected");
            startHeartbeat(bridge);
            Looper.loop();
        } catch (Throwable error) {
            error.printStackTrace();
            System.exit(1);
        }
    }

    /**
     * Publishes the binder on a fixed cadence so a cold-started app can recover this bridge
     * without adb. The app cannot knock on dark: SELinux denies untrusted_app both an abstract
     * socket to the shell domain and a loopback port bind, so the bridge has to speak first.
     *
     * Calling the provider also restarts the app process if the system reclaimed it — that is
     * what keeps the hand-off channel alive with no foreground service.
     */
    private static void startHeartbeat(DeviceBridge bridge) {
        Thread heartbeat = new Thread(() -> {
            Bundle data = new Bundle();
            data.putBinder("bridge", bridge);
            while (true) {
                try {
                    Thread.sleep(OFFER_INTERVAL_MS);
                    callProvider("offer", data);
                } catch (InterruptedException done) {
                    return;
                } catch (Throwable ignored) {
                    // App process temporarily unavailable; the next beat retries.
                }
            }
        }, "oas-bridge-heartbeat");
        heartbeat.setDaemon(true);
        heartbeat.start();
    }

    private static Bundle callProvider(String providerMethod, Bundle data) throws Exception {
        IBinder activityBinder = (IBinder) Class.forName("android.os.ServiceManager")
                .getMethod("getService", String.class).invoke(null, "activity");
        Object activity = Class.forName("android.app.IActivityManager$Stub")
                .getMethod("asInterface", IBinder.class).invoke(null, activityBinder);
        IBinder token = new Binder();
        Object holder;
        try {
            holder = activity.getClass().getMethod("getContentProviderExternal", String.class, int.class, IBinder.class, String.class)
                    .invoke(activity, "com.oas.android.shizuku_bridge", 0, token, "OASA");
        } catch (NoSuchMethodException e) {
            holder = activity.getClass().getMethod("getContentProviderExternal", String.class, int.class, IBinder.class)
                    .invoke(activity, "com.oas.android.shizuku_bridge", 0, token);
        }
        if (holder == null) throw new IllegalStateException("OASA bridge provider unavailable");
        try {
            Object provider = holder.getClass().getField("provider").get(holder);
            for (Method method : provider.getClass().getMethods()) {
                if (!method.getName().equals("call")) continue;
                Class<?>[] types = method.getParameterTypes();
                if (types.length < 4 || types[types.length - 1] != Bundle.class) continue;
                if (android.os.Build.VERSION.SDK_INT >= 31 && !types[0].getName().equals("android.content.AttributionSource")) continue;
                if (android.os.Build.VERSION.SDK_INT >= 29 && types.length < 5) continue;
                Object[] values = new Object[types.length];
                values[values.length - 1] = data;
                values[values.length - 2] = null;
                values[values.length - 3] = providerMethod;
                if (types.length >= 5) values[values.length - 4] = "com.oas.android.shizuku_bridge";
                if (types[0] == String.class) values[0] = "com.android.shell";
                else if (android.os.Build.VERSION.SDK_INT >= 31) {
                    values[0] = new AttributionSource.Builder(android.os.Process.myUid())
                            .setPackageName("com.android.shell").build();
                }
                method.setAccessible(true);
                return (Bundle) method.invoke(provider, values);
            }
            throw new NoSuchMethodException("IContentProvider.call");
        } finally {
            try {
                activity.getClass().getMethod("removeContentProviderExternal", String.class, IBinder.class)
                        .invoke(activity, "com.oas.android.shizuku_bridge", token);
            } catch (ReflectiveOperationException ignored) { }
        }
    }
}
