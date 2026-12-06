package com.oas.android;

import android.content.ContentProvider;
import android.content.ContentValues;
import android.database.Cursor;
import android.net.Uri;
import android.os.Binder;
import android.os.Bundle;
import android.os.IBinder;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Receiver for a shell UID 2000 DeviceBridge.
 *
 * Two channels:
 * - `attach` (one-shot, token verified): the first launch after activation.
 * - `offer` (heartbeat): the long-lived bridge re-publishes itself every few seconds, so the app
 *   can recover it on a cold start without touching 5555/adb. This is what keeps the connection
 *   usable after wireless debugging is switched off.
 */
public final class BridgeAttachProvider extends ContentProvider {
    private static final ConcurrentHashMap<String, CompletableFuture<IBinder>> PENDING = new ConcurrentHashMap<>();

    /** Latest heartbeat-published bridge; consumed once by DeviceSession. */
    private static volatile IBinder offered;
    private static final Object OFFER_LOCK = new Object();

    static CompletableFuture<IBinder> expect(String token) {
        CompletableFuture<IBinder> future = new CompletableFuture<>();
        PENDING.put(token, future);
        return future;
    }

    static void cancel(String token) {
        CompletableFuture<IBinder> future = PENDING.remove(token);
        if (future != null) future.cancel(true);
    }

    /** Takes the last heartbeat-published bridge, clearing it so a dead ref is never reused. */
    public static IBinder takeOffered() {
        synchronized (OFFER_LOCK) {
            IBinder bridge = offered;
            offered = null;
            return bridge;
        }
    }

    @Override public boolean onCreate() { return true; }

    @Override public Bundle call(String method, String arg, Bundle extras) {
        if (Binder.getCallingUid() != 2000) throw new SecurityException("Shell UID 2000 required");
        if (extras == null) throw new IllegalArgumentException("Unsupported operation");
        if ("offer".equals(method)) {
            IBinder heartbeat = extras.getBinder("bridge");
            if (heartbeat == null) throw new IllegalArgumentException("Missing bridge");
            synchronized (OFFER_LOCK) { offered = heartbeat; }
            Bundle reply = new Bundle();
            reply.putBoolean("attached", true);
            return reply;
        }
        if (!"attach".equals(method)) throw new IllegalArgumentException("Unsupported operation");
        String token = extras.getString("token");
        IBinder bridge = extras.getBinder("bridge");
        if (token == null || bridge == null) throw new IllegalArgumentException("Missing bridge handshake");
        CompletableFuture<IBinder> waiter = PENDING.remove(token);
        if (waiter == null) throw new SecurityException("Invalid or expired handshake token");
        waiter.complete(bridge);
        Bundle reply = new Bundle();
        reply.putBoolean("attached", true);
        return reply;
    }

    @Override public Cursor query(Uri u, String[] p, String s, String[] a, String o) { throw new UnsupportedOperationException(); }
    @Override public String getType(Uri u) { return null; }
    @Override public Uri insert(Uri u, ContentValues v) { throw new UnsupportedOperationException(); }
    @Override public int delete(Uri u, String s, String[] a) { throw new UnsupportedOperationException(); }
    @Override public int update(Uri u, ContentValues v, String s, String[] a) { throw new UnsupportedOperationException(); }
}
