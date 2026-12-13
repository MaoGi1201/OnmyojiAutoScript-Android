package com.oas.android.engine;

import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.ServiceConnection;
import android.os.IBinder;
import com.oas.android.IConfigEngine;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import org.json.JSONArray;
import org.json.JSONObject;

/**
 * Main-process handle for the :config process.
 *
 * Every UI call goes through here. The service is bound on first use and the
 * binding is kept while the UI is open; if the process dies the next call binds
 * again instead of failing forever.
 */
public final class ConfigEngineClient {
    private static final long CONNECT_TIMEOUT_SECONDS = 30;
    /**
     * How long Python and the OAS modules stay loaded after the last call ends.
     *
     * Five minutes. Restarting means a fresh interpreter and the whole OAS module tree,
     * which the user feels as a pause before the settings page paints. The countdown
     * starts only once no call is in flight: the first unpack of the 57 MB runtime takes
     * longer than this, and killing the process mid-call would look exactly like "the
     * engine failed".
     */
    private static final long IDLE_MILLIS = 5 * 60 * 1000L;

    /**
     * Calls that change the schedule. After any of them the running scheduler has to
     * rebuild its queue and push a frame, otherwise the next frame still carries the
     * previous queue and the UI looks like the edit did nothing. The desktop server
     * does this inline in script_router.sync_next_run(); here the writer and the frame
     * channel are different processes, so it is relayed through {@link SchedulerBridge}.
     */
    private static final java.util.Set<String> SCHEDULE_METHODS = new java.util.HashSet<>(java.util.Arrays.asList(
        "set_task_next_run", "quick_run_task", "quick_wait_task", "bulk_quick_schedule", "set_task_enabled",
        // The task settings page edits "下一次运行时间" in the same form as the rest of the
        // task config, so a time change arrives as save_task_config. Without it here the
        // queue is never rebuilt and the edit looks ignored.
        "save_task_config"));

    private final Context context;
    private final Object lock = new Object();
    private final android.os.Handler handler = new android.os.Handler(android.os.Looper.getMainLooper());
    private long lastUse;
    /** Calls in flight. The idle timer never unbinds while this is not zero. */
    private int active;
    private boolean closed;
    private IConfigEngine remote;
    private ServiceConnection connection;
    private final Runnable idleClose = this::closeIfIdle;

    /** Unbinds once the last call has been finished for IDLE_MILLIS; the service then kills its process. */
    private void closeIfIdle() {
        synchronized (lock) {
            if (closed) return;
            // A call still running means the process is working, not idle: check again
            // later. Unbinding here would kill the process under the running call.
            if (active > 0) { handler.postDelayed(idleClose, IDLE_MILLIS); return; }
            // postDelayed can fire a few milliseconds before the elapsed check is
            // satisfied (lastUse is stamped after the post). Waiting the rest out
            // instead of returning is what lets the process exit at all.
            long idle = android.os.SystemClock.elapsedRealtime() - lastUse;
            if (idle < IDLE_MILLIS) { handler.postDelayed(idleClose, IDLE_MILLIS - idle); return; }
            remote = null;
            unbindLocked();
        }
    }
    /** One latch per in-flight bind; shared by every caller that arrives meanwhile. */
    private CountDownLatch pending;

    public ConfigEngineClient(Context context) { this.context = context.getApplicationContext(); }

    /** Calls one bootstrap function. Arguments may be String, Boolean, Integer or null. */
    public String call(String method, Object... args) {
        synchronized (lock) { active++; }
        try {
            IConfigEngine engine = connect();
            JSONArray array = new JSONArray();
            for (Object value : args) array.put(value == null ? JSONObject.NULL : value);
            String reply;
            try {
                reply = engine.call(method, array.toString());
            } catch (android.os.RemoteException error) {
                synchronized (lock) { remote = null; pending = null; unbindLocked(); }
                throw new IllegalStateException("配置进程已断开，请重试：" + error.getMessage(), error);
            }
            if (reply != null) {
                if (SCHEDULE_METHODS.contains(method)) {
                    // The file is written; make the running scheduler re-read it and
                    // publish a fresh queue before the caller renders anything.
                    com.oas.android.script.SchedulerBridge.refresh();
                }
                return reply;
            }
            // The service reports failures this way: Binder cannot copy a Python
            // exception back, so the message has to be fetched separately.
            String reason = null;
            try { reason = engine.lastError(method); } catch (android.os.RemoteException ignored) { }
            throw new IllegalStateException(reason == null || reason.isEmpty()
                ? "配置进程调用失败：" + method : reason);
        } finally {
            // The idle countdown starts when the last call *ends*, not when it starts.
            boolean idle;
            synchronized (lock) { idle = --active == 0; }
            if (idle) scheduleIdleClose();
        }
    }

    private IConfigEngine connect() {
        CountDownLatch ready;
        synchronized (lock) {
            if (closed) throw new IllegalStateException("配置通道已关闭");
            if (remote != null) { lastUse = android.os.SystemClock.elapsedRealtime(); return remote; }
            if (pending == null) {
                // bindService delivers onServiceConnected on the main thread, so the
                // wait must happen outside this lock: holding it here deadlocks the
                // whole app the moment the UI thread enters the callback. This method
                // must therefore never be called from the UI thread.
                pending = new CountDownLatch(1);
                final CountDownLatch signal = pending;
                connection = new ServiceConnection() {
                    @Override public void onServiceConnected(ComponentName name, IBinder binder) {
                        IConfigEngine value = IConfigEngine.Stub.asInterface(binder);
                        synchronized (lock) { remote = value; pending = null; }
                        signal.countDown();
                    }

                    @Override public void onServiceDisconnected(ComponentName name) {
                        synchronized (lock) { remote = null; }
                    }
                };
                Intent intent = new Intent(context, ConfigEngineService.class);
                if (!context.bindService(intent, connection, Context.BIND_AUTO_CREATE)) {
                    connection = null;
                    pending = null;
                    throw new IllegalStateException("无法启动配置进程");
                }
            }
            ready = pending;
        }
        try {
            if (!ready.await(CONNECT_TIMEOUT_SECONDS, TimeUnit.SECONDS)) {
                synchronized (lock) { pending = null; unbindLocked(); }
                throw new IllegalStateException("配置进程启动超时");
            }
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("等待配置进程被中断", interrupted);
        }
        IConfigEngine engine;
        synchronized (lock) { engine = remote; lastUse = android.os.SystemClock.elapsedRealtime(); }
        if (engine == null) throw new IllegalStateException("配置进程未返回连接");
        return engine;
    }

    private void scheduleIdleClose() {
        handler.removeCallbacks(idleClose);
        handler.postDelayed(idleClose, IDLE_MILLIS);
    }

    public boolean isAlive() {
        IConfigEngine engine;
        synchronized (lock) { engine = remote; }
        if (engine == null) return false;
        try { return engine.isAlive(); } catch (android.os.RemoteException error) { return false; }
    }

    /** Releases the binding. The service stops when nothing is bound to it. */
    public void close() {
        handler.removeCallbacks(idleClose);
        synchronized (lock) {
            closed = true;
            pending = null;
            unbindLocked();
        }
    }

    private void unbindLocked() {
        if (connection == null) return;
        try { context.unbindService(connection); } catch (IllegalArgumentException ignored) { }
        connection = null;
    }
}
