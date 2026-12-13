package com.oas.android.vision;

import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.ServiceConnection;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.ParcelFileDescriptor;
import android.os.SystemClock;
import com.oas.android.IVisionEngine;
import java.io.IOException;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

/**
 * Main-process handle for the :vision process.
 *
 * The service is bound on the first OCR call and unbound after the idle window,
 * so the Python interpreter and the ONNX models leave memory when no task reads
 * text. Calls are serialized here as well: one RapidOCR instance cannot serve two
 * images at once.
 *
 * The PNG travels through an anonymous pipe, not a file in cacheDir: a background
 * thread writes the frame while the service reads the other end, so nothing touches
 * the disk and no stale image is left behind when the process dies.
 */
public final class VisionEngineClient {
    private static final long CONNECT_TIMEOUT_SECONDS = 60;
    /**
     * Fallback only. The normal path is {@link #release()}, called by the caller as soon
     * as a recognition finishes: this process exists for two diagnostic buttons, and its
     * interpreter plus ONNX models (about 390 MB) only go back to the system when the
     * process dies. The window is short so a missed release still frees memory quickly,
     * but not so short that a second recognition right after the first pays the 2.4 s
     * model load again.
     */
    private static final long IDLE_MILLIS = 60 * 1000L;

    private final Context context;
    private final Object lock = new Object();
    private final Object callLock = new Object();
    private final Handler handler = new Handler(Looper.getMainLooper());
    private final ExecutorService uploads = Executors.newCachedThreadPool(task -> {
        Thread thread = new Thread(task, "oas-vision-upload");
        thread.setDaemon(true);
        return thread;
    });
    private long lastUse;
    /** Calls in flight. The idle timer never unbinds while this is not zero. */
    private int active;
    private IVisionEngine remote;
    private ServiceConnection connection;
    /** One latch per in-flight bind; shared by every caller that arrives meanwhile. */
    private CountDownLatch pending;
    private boolean closed;
    private final Runnable idleClose = this::closeIfIdle;

    public VisionEngineClient(Context context) {
        this.context = context.getApplicationContext();
    }

    /** Unbinds once the last call has been finished for IDLE_MILLIS; the service then kills its process. */
    private void closeIfIdle() {
        synchronized (lock) {
            if (closed) return;
            // A call still running means the process is working, not idle: check again
            // later. Unbinding here would kill the process under the running call.
            if (active > 0) { handler.postDelayed(idleClose, IDLE_MILLIS); return; }
            // Fires a few milliseconds before lastUse + IDLE by construction, so
            // wait the remainder out instead of dropping the only timer.
            long idle = SystemClock.elapsedRealtime() - lastUse;
            if (idle < IDLE_MILLIS) { handler.postDelayed(idleClose, IDLE_MILLIS - idle); return; }
            remote = null;
            unbindLocked();
        }
    }

    /** Runs one OCR call with tightly packed RGB pixels; returns the JSON text. */
    String call(String method, byte[] pixels, int width, int height) throws Exception {
        synchronized (callLock) {
            synchronized (lock) { active++; }
            try {
                IVisionEngine engine = connect();
                // A pipe buffers only 64 KB, so the image has to be written while the
                // service reads it, from another thread: writing first would block.
                ParcelFileDescriptor[] pipe = ParcelFileDescriptor.createPipe();
                uploads.execute(() -> write(pipe[1], pixels));
                String reply;
                try {
                    reply = "line".equals(method)
                        ? engine.line(pipe[0], width, height)
                        : engine.boxes(pipe[0], width, height);
                } catch (android.os.RemoteException error) {
                    synchronized (lock) { remote = null; pending = null; unbindLocked(); }
                    throw new IllegalStateException("视觉进程已断开，请重试：" + error.getMessage(), error);
                } finally {
                    closeQuietly(pipe[0]);
                }
                if (reply != null) return reply;
                String reason = null;
                try { reason = engine.lastError(method); } catch (android.os.RemoteException ignored) { }
                throw new IllegalStateException(reason == null || reason.isEmpty()
                    ? "视觉进程调用失败：" + method : reason);
            } finally {
                // The idle countdown starts when the last call *ends*, not when it starts.
                boolean idle;
                synchronized (lock) { idle = --active == 0; }
                if (idle) scheduleIdleClose();
            }
        }
    }

    /** Feeds one image into the pipe and closes the write end, whatever happens. */
    private static void write(ParcelFileDescriptor target, byte[] pixels) {
        try (ParcelFileDescriptor.AutoCloseOutputStream output =
                 new ParcelFileDescriptor.AutoCloseOutputStream(target)) {
            output.write(pixels);
        } catch (IOException ignored) {
            // The service returned before reading everything: the call itself reports
            // the failure, so there is nothing to add here.
        }
    }

    private static void closeQuietly(ParcelFileDescriptor descriptor) {
        if (descriptor == null) return;
        try { descriptor.close(); } catch (IOException ignored) { }
    }

    private IVisionEngine connect() {
        CountDownLatch ready;
        synchronized (lock) {
            if (closed) throw new IllegalStateException("视觉通道已关闭");
            if (remote != null) { lastUse = SystemClock.elapsedRealtime(); return remote; }
            if (pending == null) {
                // bindService delivers onServiceConnected on the main thread, so the
                // wait must happen outside this lock: holding it here deadlocks the
                // whole app the moment the UI thread enters the callback. This method
                // must therefore never be called from the UI thread.
                pending = new CountDownLatch(1);
                final CountDownLatch signal = pending;
                connection = new ServiceConnection() {
                    @Override public void onServiceConnected(ComponentName name, IBinder binder) {
                        IVisionEngine value = IVisionEngine.Stub.asInterface(binder);
                        synchronized (lock) { remote = value; pending = null; }
                        signal.countDown();
                    }

                    @Override public void onServiceDisconnected(ComponentName name) {
                        synchronized (lock) { remote = null; }
                    }
                };
                Intent intent = new Intent(context, VisionService.class);
                if (!context.bindService(intent, connection, Context.BIND_AUTO_CREATE)) {
                    connection = null;
                    pending = null;
                    throw new IllegalStateException("无法启动视觉进程");
                }
            }
            ready = pending;
        }
        try {
            if (!ready.await(CONNECT_TIMEOUT_SECONDS, TimeUnit.SECONDS)) {
                synchronized (lock) { pending = null; unbindLocked(); }
                throw new IllegalStateException("视觉进程启动超时");
            }
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("等待视觉进程被中断", interrupted);
        }
        IVisionEngine engine;
        synchronized (lock) { engine = remote; lastUse = SystemClock.elapsedRealtime(); }
        if (engine == null) throw new IllegalStateException("视觉进程未返回连接");
        return engine;
    }

    private void scheduleIdleClose() {
        handler.removeCallbacks(idleClose);
        handler.postDelayed(idleClose, IDLE_MILLIS);
    }

    /** Releases the binding now; the service kills its process when nothing is bound. */
    public void close() {
        handler.removeCallbacks(idleClose);
        synchronized (lock) {
            closed = true;
            pending = null;
            unbindLocked();
        }
        uploads.shutdownNow();
    }

    /**
     * Drops the binding as soon as the caller is finished, instead of waiting for the
     * idle window. The service then kills its process and the interpreter plus ONNX
     * models go back to the system. Safe to call when nothing is bound.
     *
     * Unlike {@link #close()} this leaves the client reusable: the next call binds again.
     */
    public void release() {
        handler.removeCallbacks(idleClose);
        synchronized (lock) {
            if (active > 0) return;
            remote = null;
            unbindLocked();
        }
    }

    private void unbindLocked() {
        if (connection == null) return;
        try { context.unbindService(connection); } catch (IllegalArgumentException ignored) { }
        connection = null;
    }
}
