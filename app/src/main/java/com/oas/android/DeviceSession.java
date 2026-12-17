package com.oas.android;

import android.content.ComponentName;
import android.content.Context;
import android.content.ServiceConnection;
import android.content.pm.PackageManager;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.ParcelFileDescriptor;
import com.oas.android.bridge.DeviceBridge;
import rikka.shizuku.Shizuku;
import java.util.Set;
import java.util.concurrent.CopyOnWriteArraySet;

/** App-side binding; no shell execution or hidden APIs in the unprivileged app. */
public final class DeviceSession implements com.oas.android.engine.PythonHostContext {
    private final Context appContext;
    private final Object audioLock=new Object();
    private final com.oas.android.bridge.RawFrameReader rawReader=new com.oas.android.bridge.RawFrameReader();
    private final Handler main = new Handler(Looper.getMainLooper());
    private final Set<Runnable> listeners = new CopyOnWriteArraySet<>();
    private final java.util.ArrayDeque<String> recentLogs = new java.util.ArrayDeque<>(500);
    private final Shizuku.UserServiceArgs args;
    public volatile IDeviceBridge bridge;
    private volatile IDeviceBridge rootBridge;
    /** Authenticated loopback ADB session, kept alive so authorisation is asked only once. */
    private volatile com.oas.android.adb.AdbClient adbClient;
    public volatile String message = "尚未连接 Shizuku 服务";
    /**
     * Live scheduler snapshot pushed by the :script process ({"running":..,"pending":[..],"waiting":[..]}).
     * Mirrors what OASX reads from its schedule WebSocket frame, so the home list can
     * show the real next_run/running state without depending on main-process Python.
     */
    public volatile String scheduleSnapshot = "";
    public volatile boolean primaryMode;
    /**
     * Preset the running :script was started for; empty when nothing is running.
     *
     * The schedule frame says *which task* runs but never *which config* it belongs to, so
     * every surface used to assume "the config you are looking at == the config that runs".
     * Switching presets in the overlay therefore showed "运行中" on a config whose tasks were
     * all "待运行" - both simultaneously true.
     */
    public volatile String runningPreset = "";
    public final java.util.concurrent.atomic.AtomicBoolean taskActive = new java.util.concurrent.atomic.AtomicBoolean();
    /**
     * Last time the scheduler process published anything (log line, state frame, schedule).
     * MonitorService uses it to tell "a task is running" from "a task is stuck": a hang
     * freezes every one of those channels at once.
     */
    public volatile long lastActivityAt = android.os.SystemClock.elapsedRealtime();
    public final java.util.concurrent.atomic.AtomicInteger stateVersion = new java.util.concurrent.atomic.AtomicInteger();
    public volatile boolean binding;
    public static final String SHIZUKU_PACKAGE = "moe.shizuku.privileged.api";
    /** Which privileged process owns the bridge. A dead Shizuku binder must not kill a live ADB bridge. */
    public enum BridgeSource { NONE, SHIZUKU, EMBEDDED, DEBUG }
    public volatile BridgeSource bridgeSource = BridgeSource.NONE;
    private final ServiceConnection connection = new ServiceConnection() {
        @Override public void onServiceConnected(ComponentName name, IBinder binder) {
            new Thread(() -> attachShizuku(binder), "oas-shizuku-connect").start();
        }
        @Override public void onServiceDisconnected(ComponentName name) {
            if (bridgeSource == BridgeSource.SHIZUKU) {
                bridge = null; rootBridge = null; bridgeSource = BridgeSource.NONE;
                binding = false; update("Shizuku 服务已断开");
            }
        }
    };

    private void attachShizuku(IBinder rawBinder) {
        String token = null;
        long started = android.os.SystemClock.elapsedRealtime();
        try {
            diag("onServiceConnected：收到 Shizuku 用户服务 binder，开始校验");
            IDeviceBridge raw = IDeviceBridge.Stub.asInterface(rawBinder);
            int uid = new org.json.JSONObject(raw.status()).optInt("uid", -1);
            diag("用户服务 uid=" + uid + "（" + elapsed(started) + "）");
            if (uid == 2000) {
                rootBridge = null;
                bridge = raw;
                bridgeSource = BridgeSource.SHIZUKU;
                rawBinder.linkToDeath(() -> {
                    if (bridge != null && bridge.asBinder() == rawBinder) {
                        bridge = null; bridgeSource = BridgeSource.NONE;
                        binding = false; update("Shizuku 服务已断开，请重新连接");
                    }
                }, 0);
                binding = false;
                update("Shizuku 服务已连接 · 免 root");
                recover(raw);
                return;
            }
            if (uid != 0) throw new IllegalStateException("不支持的Shizuku 服务 UID：" + uid);
            rootBridge = raw;
            rawBinder.linkToDeath(() -> {
                if (rootBridge != null && rootBridge.asBinder() == rawBinder) {
                    rootBridge = null; bridge = null; bridgeSource = BridgeSource.NONE;
                    binding = false; update("Shizuku 服务已断开，请重新连接");
                }
            }, 0);
            token = newToken();
            java.util.concurrent.CompletableFuture<IBinder> waiter = BridgeAttachProvider.expect(token);
            diag("Root 用户服务：请求降权 Shell（spawnShellBridge），最多等 8s");
            raw.spawnShellBridge(appContext.getApplicationInfo().sourceDir, token);
            IBinder shellBinder = waiter.get(8, java.util.concurrent.TimeUnit.SECONDS);
            diag("降权 Shell binder 已到达（" + elapsed(started) + "）");
            IDeviceBridge shell = IDeviceBridge.Stub.asInterface(shellBinder);
            int shellUid = new org.json.JSONObject(shell.status()).optInt("uid", -1);
            if (shellUid != 2000) throw new IllegalStateException("降权后的 Shell 服务 UID 异常：" + shellUid);
            bridge = shell;
            bridgeSource = BridgeSource.SHIZUKU;
            shellBinder.linkToDeath(() -> {
                if (bridge != null && bridge.asBinder() == shellBinder) {
                    bridge = null; bridgeSource = BridgeSource.NONE;
                    binding = false; update("Shizuku 服务已断开，请重新连接");
                }
            }, 0);
            binding = false;
            update("Shizuku 服务已连接 · Root 降权 Shell");
            recover(shell);
        } catch (Throwable error) {
            if (token != null) BridgeAttachProvider.cancel(token);
            bridge = null; rootBridge = null; binding = false;
            if (bridgeSource == BridgeSource.SHIZUKU) bridgeSource = BridgeSource.NONE;
            Throwable cause = error instanceof java.util.concurrent.ExecutionException && error.getCause() != null ? error.getCause() : error;
            diag("连接 Shizuku 服务失败（" + elapsed(started) + "）· " + describe(cause)
                    + " · " + (cause instanceof java.util.concurrent.TimeoutException
                        ? "降权 Shell 8s 内没有回来，通常是 user service 进程起不来或被系统杀掉"
                        : "见上方 uid / spawnShellBridge 步骤"));
            update("连接 Shizuku 服务失败：" + cause.getMessage());
        }
    }

    DeviceSession(Context context) {
        appContext=context.getApplicationContext();
        args = new Shizuku.UserServiceArgs(new ComponentName(context, DeviceBridge.class))
                .daemon(false).processNameSuffix("oas_device").debuggable(BuildConfig.DEBUG).version(BuildConfig.VERSION_CODE);
        Shizuku.addBinderReceivedListenerSticky(() -> {
            try {
                boolean ping = Shizuku.pingBinder();
                int permission = Shizuku.checkSelfPermission();
                diag("Shizuku 就绪回调 · ping=" + ping + " perm=" + permission);
                if (ping && permission == PackageManager.PERMISSION_GRANTED) {
                    if (bridge == null) connect();
                    return;
                }
            } catch (Throwable ignored) {
                diag("Shizuku 就绪回调异常 · " + describe(ignored));
            }
            update("Shizuku 已启动，请授权并连接");
        });
        Shizuku.addBinderDeadListener(() -> {
            if (bridgeSource == BridgeSource.SHIZUKU) {
                bridge = null; rootBridge = null; bridgeSource = BridgeSource.NONE;
                binding = false; update("Shizuku 已停止，请重新启动");
                diag("Shizuku binder 死亡：服务已停止（不是应用侧主动断开）");
            }
        });
        Shizuku.addRequestPermissionResultListener((requestCode, result) -> {
            if (result == PackageManager.PERMISSION_GRANTED) { diag("授权结果：已允许（result=" + result + "），开始连接"); connect(); }
            else { diag("授权结果：被拒绝（result=" + result + "），无法建立通道"); update("未获得 Shizuku 授权 · " + advice()); }
        });
    }

    public boolean isShizukuInstalled() {
        try {
            appContext.getPackageManager().getPackageInfo(SHIZUKU_PACKAGE, 0);
            return true;
        } catch (Throwable ignored) { return false; }
    }

    /**
     * Connection diagnostics.
     *
     * Every branch of the Shizuku / embedded-ADB path used to report only its final
     * verdict ("连接超时", "授权失败"), so there was no way to tell *why* it never
     * connected: not installed, service not running, permission not granted, the
     * user-service binder never arriving, or the shell bridge dying during attach.
     * These lines go to the 信息 log panel (and logcat tag OAS_CONN) with the state
     * values that decide the branch, so a failure report carries its own evidence.
     */
    private void diag(String step) {
        String line = "[连接] " + step;
        android.util.Log.i("OAS_CONN", line);
        update(line);
    }

    private static String elapsed(long startedMs) {
        return (android.os.SystemClock.elapsedRealtime() - startedMs) + "ms";
    }

    /**
     * Emitted when adbd rejected our signature: from this point the connection is blocked on a
     * human tapping "allow" in a system dialog, which is otherwise invisible in a bug report.
     */
    private static final String AUTH_PROMPT_HINT =
        "adbd 不认这把密钥，已提交公钥：请在系统「允许 USB 调试」弹窗中点为允许（60 秒内）";

    /** Last time adbd asked the user to authorise this key; 0 when it never happened. */
    private volatile long lastAuthPromptAt = 0;

    private void authPrompted() {
        lastAuthPromptAt = android.os.SystemClock.elapsedRealtime();
        diag(AUTH_PROMPT_HINT);
    }

    private static String describe(Throwable error) {
        if (error == null) return "unknown";
        Throwable cause = error instanceof java.util.concurrent.ExecutionException && error.getCause() != null
                ? error.getCause() : error;
        String message = cause.getMessage();
        if (message == null || message.trim().isEmpty()) message = cause.getClass().getSimpleName();
        return cause.getClass().getSimpleName() + ": " + message;
    }

    private String shizukuState() {
        String ping;
        try { ping = String.valueOf(Shizuku.pingBinder()); } catch (Throwable e) { ping = "throw " + describe(e); }
        String perm;
        try { perm = String.valueOf(Shizuku.checkSelfPermission()); } catch (Throwable e) { perm = "throw " + describe(e); }
        String installed;
        try {
            android.content.pm.PackageInfo info = appContext.getPackageManager().getPackageInfo(SHIZUKU_PACKAGE, 0);
            installed = String.valueOf(info.versionName);
        } catch (Throwable e) { installed = "未安装"; }
        return "ping=" + ping + " perm=" + perm + " shizuku=" + installed
                + " bridgeSource=" + bridgeSource + " binding=" + binding;
    }

    public void addListener(Runnable listener) { listeners.add(listener); }
    public void removeListener(Runnable listener) { listeners.remove(listener); }
    public java.util.List<String> recentLogsSnapshot() {
        synchronized (recentLogs) { return new java.util.ArrayList<>(recentLogs); }
    }

    /**
     * Everything a remote helper needs to tell which step of the Shizuku chain failed.
     *
     * The exported file used to carry only the latest message plus the lines the tools page
     * had printed, so a bug report arrived with no evidence: the 50+ `[连接]` diagnostics and
     * the engine's own log lines live in recentLogs and never left the device.
     */
    public String diagnosticsReport() {
        android.content.SharedPreferences prefs = appContext.getSharedPreferences("MainActivity", 0);
        StringBuilder out = new StringBuilder();
        out.append("OAS Android ").append(appVersionName()).append('\n');
        out.append(android.os.Build.MANUFACTURER).append(' ').append(android.os.Build.MODEL)
           .append(" / Android ").append(android.os.Build.VERSION.RELEASE)
           .append(" / SDK ").append(android.os.Build.VERSION.SDK_INT).append('\n');
        out.append("ABI: ").append(String.join(",", android.os.Build.SUPPORTED_ABIS)).append('\n');
        out.append("游戏包名: ").append(prefs.getString("package", "(未设置)")).append('\n');
        out.append("预设: ").append(prefs.getString("activePreset", "android")).append('\n');
        out.append("显示模式: ").append(primaryMode ? "主屏" : "虚拟屏").append('\n');
        out.append('\n');
        out.append("===== 连接状态 =====\n");
        out.append("Shizuku: ").append(shizukuState()).append('\n');
        boolean bridgeAlive = false;
        try { bridgeAlive = bridge != null && bridge.asBinder().isBinderAlive(); } catch (Throwable ignored) { }
        out.append("桥接: ").append(bridgeAlive ? "存活" : "无").append('\n');
        out.append("任务运行中: ").append(taskActive.get()).append('\n');
        out.append("最后消息: ").append(message).append('\n');
        out.append("诊断建议: ").append(advice()).append('\n');
        out.append('\n');
        java.util.List<String> logs = recentLogsSnapshot();
        out.append("===== 运行日志（").append(logs.size()).append(" 条，含 [连接] 诊断）=====\n");
        for (String line : logs) out.append(line).append('\n');
        return out.toString();
    }

    private String appVersionName() {
        try {
            android.content.pm.PackageInfo info =
                appContext.getPackageManager().getPackageInfo(appContext.getPackageName(), 0);
            return String.valueOf(info.versionName);
        } catch (Throwable error) {
            return "unknown";
        }
    }

    /**
     * One sentence telling which Shizuku step is wrong, in the order the connect path
     * checks them. A non-technical user can read this instead of interpreting booleans;
     * a helper gets the same verdict before digging into the log tail.
     */
    private String advice() {
        // Most specific evidence first: if adbd just asked for authorisation, nothing else
        // can explain the failure better than "a dialog is waiting for a tap".
        if (lastAuthPromptAt > 0
                && android.os.SystemClock.elapsedRealtime() - lastAuthPromptAt < 120_000) {
            return "系统授权弹窗未确认 —— 在「允许 USB 调试」弹窗里点允许并勾选「一律允许」（60 秒内有效，超时需重新连接）";
        }
        boolean installed = isShizukuInstalled();
        boolean alive = false;
        int permission = -1;
        try { alive = Shizuku.pingBinder(); } catch (Throwable ignored) { }
        try { permission = Shizuku.checkSelfPermission(); } catch (Throwable ignored) { }
        if (!installed) return "未安装 Shizuku —— 先安装 Shizuku 并启动服务";
        if (!alive) return "Shizuku 服务未运行 —— 打开 Shizuku 点「启动」；重启手机后需重新启动，无线调试模式还要重新配对";
        if (permission != PackageManager.PERMISSION_GRANTED) return "未授权 —— 在系统弹窗里允许 OASA 使用 Shizuku";
        boolean bridgeAlive = false;
        try { bridgeAlive = bridge != null && bridge.asBinder().isBinderAlive(); } catch (Throwable ignored) { }
        if (!bridgeAlive) return "Shizuku 正常但桥接未建立 —— 到「设置 → 设备」点连接，再看 [连接] 日志停在哪一步";
        return "Shizuku 与桥接均正常 —— 若任务异常，看 [连接] 日志与虚拟屏状态";
    }

    /** Drops the buffered lines; the log page calls this when the user clears it. */
    public void clearRecentLogs() {
        synchronized (recentLogs) { recentLogs.clear(); }
    }
    @Override public boolean isPrimaryMode() { return primaryMode; }
    public void update(String text) {
        message = text;
        lastActivityAt = android.os.SystemClock.elapsedRealtime();
        if (text != null && !text.trim().isEmpty()) {
            String time = new java.text.SimpleDateFormat("HH:mm:ss", java.util.Locale.US).format(new java.util.Date());
            String line = text.matches("^\\d{2}:\\d{2}:\\d{2}.*") ? text : (time + " | " + text);
            synchronized (recentLogs) {
                if (recentLogs.size() >= 500) recentLogs.removeFirst();
                recentLogs.addLast(line);
            }
        }
        main.post(() -> { for (Runnable listener : listeners) listener.run(); });
    }

    public void connect() {
        long started = android.os.SystemClock.elapsedRealtime();
        try {
            diag("connect 开始 · " + shizukuState());
            if (!Shizuku.pingBinder()) {
                diag("pingBinder=false：Shizuku 服务未运行（已安装=" + isShizukuInstalled() + "），不再绑定");
                update(isShizukuInstalled() ? "Shizuku 未启动，请先在 Shizuku 中启动服务" : "未安装 Shizuku，请先安装并启动服务");
                return;
            }
            int permission = Shizuku.checkSelfPermission();
            if (permission != PackageManager.PERMISSION_GRANTED) {
                diag("授权未授予（checkSelfPermission=" + permission + "），已弹出授权请求");
                update("请在弹窗中允许 OASA 使用 Shizuku");
                Shizuku.requestPermission(1);
                return;
            }
            if (bridge != null && bridge.asBinder().isBinderAlive()) { diag("已有存活 bridge，跳过重建"); update("Shizuku 服务已连接"); return; }
            if (binding) { diag("上一次绑定仍在途（binding=true），本次跳过"); return; }
            binding = true; diag("bindUserService 发起绑定 · 等待 onServiceConnected");
            update("正在连接 Shizuku 服务…");
            Shizuku.bindUserService(args, connection);
            main.postDelayed(() -> {
                if (binding && bridge == null) {
                    binding = false;
                    diag("绑定 " + elapsed(started) + " 仍未拿到桥接进程 · " + shizukuState());
                    update("Shizuku 通道连接超时 · " + advice());
                }
            }, 12000);
        } catch (Throwable e) {
            binding = false;
            diag("connect 抛异常 · " + describe(e));
            update("连接失败：" + e.getMessage() + " · " + advice());
        }
    }

    /** 128-bit one-shot token guarding the provider hand-off. */
    private static String newToken() {
        byte[] bytes = new byte[16];
        new java.security.SecureRandom().nextBytes(bytes);
        StringBuilder hex = new StringBuilder(32);
        for (byte b : bytes) hex.append(String.format(java.util.Locale.ROOT, "%02x", b));
        return hex.toString();
    }

    /** Loopback adbd port; 5555 is what `adb tcpip 5555` pins it to. */
    public int embeddedAdbPort() {
        return appContext.getSharedPreferences("MainActivity", 0).getInt("embeddedAdbPort", 5555);
    }

    public boolean embeddedAdbAvailable() {
        int remembered = embeddedAdbPort();
        if (probePort(remembered)) return true;
        // The remembered port can go stale (adbd re-randomises on every wireless-debugging
        // toggle, and tcpip repins to 5555). Always treat 5555 as a candidate.
        if (remembered != 5555 && probePort(5555)) {
            appContext.getSharedPreferences("MainActivity", 0).edit()
                    .putInt("embeddedAdbPort", 5555).apply();
            return true;
        }
        return false;
    }

    private boolean probePort(int port) {
        java.net.Socket probe = new java.net.Socket();
        try {
            probe.connect(new java.net.InetSocketAddress("127.0.0.1", port), 1200);
            return true;
        } catch (Throwable ignored) {
            return false;
        } finally {
            try { probe.close(); } catch (Throwable ignored) { }
        }
    }

    /**
     * ColorOS kills any new process once MemFree drops below its "super critical" watermark
     * (1200 MB on 16 GB models, 1000 MB on 12 GB). It judges by MemFree, not MemAvailable, so
     * the system can report gigabytes of reclaimable cache while still refusing to start us.
     *
     * Checking first avoids a pointless authorisation prompt followed by a silent kill.
     */
    private boolean memoryAllowsBridge() {
        try {
            long freeKb = -1, totalKb = -1;
            for (String line : java.nio.file.Files.readAllLines(
                    java.nio.file.Paths.get("/proc/meminfo"))) {
                if (line.startsWith("MemFree:")) freeKb = parseMeminfoKb(line);
                else if (line.startsWith("MemTotal:")) totalKb = parseMeminfoKb(line);
                if (freeKb > 0 && totalKb > 0) break;
            }
            if (freeKb <= 0 || totalKb <= 0) return true;
            long thresholdMb = totalKb >= 15_000_000L ? 1200 : totalKb >= 11_000_000L ? 1000 : 800;
            long freeMb = freeKb / 1024;
            if (freeMb < thresholdMb) {
                android.util.Log.w("OAS", "MemFree " + freeMb + "MB below LMK watermark " + thresholdMb);
                // Warn only. The watermark is advisory: bridges have started fine at 744 MB,
                // so blocking here would prevent connections that would have worked.
                update("内存偏低（" + freeMb + "MB），正在尝试启动…");
            }
            return true;
        } catch (Throwable ignored) {
            return true;
        }
    }

    private long parseMeminfoKb(String line) {
        String[] parts = line.trim().split("\\s+");
        return parts.length >= 2 ? Long.parseLong(parts[1]) : -1;
    }

    /**
     * Starts the privileged bridge over loopback adbd instead of an external Shizuku manager.
     *
     * liboas_launcher.so forks, setsid()s and execs `app_process`, which loads ShellBridgeMain
     * from this APK; the bridge hands its binder back through [BridgeAttachProvider]. The
     * launcher writes a byte to a readiness pipe only after stdio is detached, so a launch
     * failure is visible immediately instead of after a 30s binder timeout. No stdin lifeline
     * is needed: app_process is exec'd directly and becomes its own session leader.
     */
    public void connectEmbedded() {
        if (binding) { diag("connectEmbedded 跳过：上一次连接仍在途（binding=true）"); return; }
        if (bridge != null && bridge.asBinder().isBinderAlive()) { update("Shizuku 服务已连接"); return; }
        binding = true;
        long started = android.os.SystemClock.elapsedRealtime();
        diag("内置 ADB 连接开始 · 先复用/建立 adb 会话");
        update("正在通过内置 ADB 连接…");
        new Thread(() -> {
            try {
                // Reuse the authenticated connection. AUTH only happens when the TCP session is
                // created, so keeping it open means the system dialog appears once per app launch
                // instead of on every bridge (re)start.
                com.oas.android.adb.AdbClient client = embeddedAdb();
                if (client == null) {
                    binding = false;
                    diag("内置 ADB 会话建立失败（" + elapsed(started) + "）：授权被拒或端口不可用");
                    update("内置 ADB 授权失败。请到开发者选项「撤销 USB 调试授权」后，"
                            + "重新用「配对码建立信任」激活一次。");
                    return;
                }
                diag("内置 ADB 会话就绪（" + elapsed(started) + "），检查内存余量");
                // Connect and authorise first (cheap), only then require headroom for the
                // bridge process. Blocking earlier would make it impossible to even grant
                // access while the device is under memory pressure.
                if (!memoryAllowsBridge()) {
                    binding = false;
                    diag("内存余量不足，放弃启动桥接进程（避免被 LMK 杀掉后留下僵尸通道）");
                    return;
                }
                diag("拉起桥接进程 /data/local/tmp 启动器（等待 8s 内的 OAS_BRIDGE_STARTED）");
                update("正在启动Shizuku 服务…");
                String token = newToken();
                java.util.concurrent.CompletableFuture<IBinder> waiter = BridgeAttachProvider.expect(token);
                String apk = appContext.getApplicationInfo().sourceDir;
                java.io.File launcher = new java.io.File(
                        appContext.getApplicationInfo().nativeLibraryDir, "liboas_launcher.so");
                if (!launcher.exists()) {
                    binding = false;
                    update("内置 launcher 缺失，请重新安装应用");
                    return;
                }
                // Kill any survivor from a previous session first: the bridge runs detached, so it
                // outlives an app update and a second copy would duplicate virtual-display owners.
                String cleanup = "for p in $(pidof 'com.oas.android:oas_shell'); do kill -9 $p; done; ";
                // The native launcher forks + setsid() + redirects stdio, installs the full shell
                // GID set, then writes '1' to a pipe. Its parent returns only after that byte
                // arrives, so a missing marker means the daemon failed to detach right now -
                // fail fast instead of waiting a blind 30s for a binder that will never arrive.
                // --context-only keeps the shell JVM from constructing an Application (MediaTek
                // ROMs inject into LoadedApk.makeApplication and crash before the handoff).
                final String marker = "OAS_BRIDGE_STARTED";
                String command = "mkdir -p /data/local/tmp/oas_cache/dalvik-cache; " + cleanup
                        + "'" + launcher.getAbsolutePath() + "' "
                        + "--apk='" + apk + "' "
                        + "--process-name='com.oas.android:oas_shell' "
                        + "--starter-class='com.oas.android.bridge.ShellBridgeMain' "
                        + "--token='" + token + "' "
                        + "--android-data='/data/local/tmp/oas_cache' "
                        + "--log-file='/data/local/tmp/oas_bridge.log' "
                        + "--context-only --daemonize "
                        + "&& printf '" + marker + "'";
                String output = null;
                com.oas.android.adb.AdbClient active = client;
                try {
                    output = client.shell(command, 8000);
                } catch (Throwable broken) {
                    android.util.Log.w("OAS", "shell channel broke while launching", broken);
                    // adbd restarted underneath us (tcpip, reboot, wireless toggle). The kept-alive
                    // socket still reports isConnected() == true because only the remote end went
                    // away, so rebuild the session once instead of failing the whole connect.
                    closeEmbedded();
                    com.oas.android.adb.AdbClient retry = embeddedAdb();
                    if (retry != null) {
                        active = retry;
                        try {
                            output = retry.shell(command, 8000);
                        } catch (Throwable again) {
                            android.util.Log.w("OAS", "shell retry broke too", again);
                        }
                    }
                }
                android.util.Log.i("OAS", "bridge launch output: " + (output == null ? "null" : output.trim()));
                // launcher and Java stderr share this file; it is the only evidence of an
                // execv or dalvik-cache failure after the adb session closes.
                String diagText = active.shell("cat /data/local/tmp/oas_bridge.log 2>/dev/null | tail -8", 4000);
                if (diagText != null && !diagText.trim().isEmpty()) {
                    android.util.Log.w("OAS", "bridge stderr:\n" + diagText.trim());
                }
                if (output == null || !output.trim().endsWith(marker)) {
                    binding = false;
                    String reason = diagText == null || diagText.trim().isEmpty()
                            ? "launcher 未能分离服务进程" : diagText.trim();
                    String[] lines = reason.split("\\n");
                    diag("内置 ADB 启动失败：命令未返回 " + marker + " · stderr=" + lines[lines.length - 1].trim());
                    update("内置 ADB 启动失败：" + lines[lines.length - 1].trim());
                    return;
                }
                diag("启动器已就绪（" + elapsed(started) + "），等待桥接 binder（最多 15s）");
                IBinder binder = waiter.get(15, java.util.concurrent.TimeUnit.SECONDS);
                diag("桥接 binder 已到达（" + elapsed(started) + "）");
                attachEmbeddedBinder(binder, "adb-handshake");
            } catch (Throwable error) {
                binding = false;
                Throwable cause = error instanceof java.util.concurrent.ExecutionException && error.getCause() != null
                        ? error.getCause() : error;
                diag("内置 ADB 启动失败（" + elapsed(started) + "）· " + describe(cause)
                        + (cause instanceof java.util.concurrent.TimeoutException
                            ? " · 桥接进程 15s 内没有回 binder（多数是被系统杀掉或 exec 失败，见 /data/local/tmp/oas_bridge.log）"
                            : ""));
                update("内置 ADB 启动失败：" + cause.getMessage());
            }
        }, "oas-embedded-adb").start();
    }

    /**
     * Attaches to a bridge binder obtained either from the one-shot handshake or from the
     * heartbeat, so both paths share the same validation and death handling.
     */
    private void attachEmbeddedBinder(IBinder binder, String source) throws Exception {
        IDeviceBridge service = IDeviceBridge.Stub.asInterface(binder);
        org.json.JSONObject info = new org.json.JSONObject(service.status());
        int uid = info.optInt("uid", -1);
        if (uid != 2000) throw new IllegalStateException("内置服务 UID 异常：" + uid);
        int version = info.optInt("version", -1);
        if (version != BuildConfig.VERSION_CODE)
            throw new IllegalStateException("桥接进程版本不一致（桥接 " + version + " / 当前 " + BuildConfig.VERSION_CODE + "），需要重建");
        android.util.Log.i("OAS", "bridge attached via " + source + ", uid=" + uid + ", version=" + version);
        diag("桥接已接管 · 来源=" + source + " uid=" + uid);
        bridge = service;
        bridgeSource = BridgeSource.EMBEDDED;
        binding = false;
        markBridgeRunning(true);
        binder.linkToDeath(() -> {
            if (bridge != null && bridge.asBinder() == binder) {
                bridge = null; bridgeSource = BridgeSource.NONE;
                binding = false; markBridgeRunning(false); update("内置 ADB 服务已断开，请重新连接");
            }
        }, 0);
        update("Shizuku 服务已连接 · 内置 ADB");
        recover(service);
    }

    /**
     * Remembers that the detached shell bridge may still be alive after the app process dies.
     * Closing OASA leaves the bridge (and its virtual display + game) running; a fresh app
     * process has no in-memory bridge reference, so it must wait for the bridge heartbeat
     * before dialling 5555 - otherwise connectEmbedded() kills the live bridge, destroys the
     * virtual display and the game with it.
     */
    private static final long HEARTBEAT_REATTACH_WAIT_MS = 5600;
    private static final String PREF_BRIDGE_RUNNING = "bridgeRunning";

    private void markBridgeRunning(boolean running) {
        appContext.getSharedPreferences("MainActivity", 0).edit().putBoolean(PREF_BRIDGE_RUNNING, running).apply();
    }

    private boolean wasBridgeRunning() {
        return appContext.getSharedPreferences("MainActivity", 0).getBoolean(PREF_BRIDGE_RUNNING, false);
    }

    /**
     * Waits briefly for the long-lived bridge to publish itself. A cold-started app has no binder
     * reference, and once wireless debugging is off there is no 5555 to re-launch it — this
     * heartbeat is the only way back to the already-running shell process.
     */
    private IBinder awaitOffered(long timeoutMs) {
        long deadline = System.currentTimeMillis() + timeoutMs;
        while (System.currentTimeMillis() < deadline) {
            IBinder offered = BridgeAttachProvider.takeOffered();
            if (offered != null && offered.isBinderAlive()) return offered;
            try { Thread.sleep(120); } catch (InterruptedException ignored) { return null; }
        }
        android.util.Log.w("OAS", "no bridge offer within " + timeoutMs + "ms");
        return null;
    }

    /** Returns a live authenticated loopback connection, opening one on first use. */
    private com.oas.android.adb.AdbClient embeddedAdb() {
        synchronized (this) {
            com.oas.android.adb.AdbClient current = adbClient;
            if (current != null && current.isConnected()) return current;
            if (current != null) { current.close(); adbClient = null; }
            // Prefer 5555: it is the pinned plaintext port. The remembered port may be a
            // leftover TLS endpoint from a previous activation, which accepts a TCP probe but
            // then rejects the handshake - the cause of "sometimes it won't connect".
            int port = probePort(5555) ? 5555 : embeddedAdbPort();
            diag("内置 ADB 端口选择：" + (port == 5555 ? "5555（固定明文端口可用）" : port + "（5555 不通，用记住的端口）"));
            com.oas.android.adb.AdbClient fresh =
                    new com.oas.android.adb.AdbClient("127.0.0.1", port, this::authPrompted);
            String failure = fresh.connect(new com.oas.android.adb.AdbKey(appContext), 6000);
            if (failure != null) {
                android.util.Log.w("OAS", "embedded adb connect failed: " + failure);
                diag("内置 ADB 握手失败 · 端口 " + port + " · " + failure);
                fresh.close();
                return null;
            }
            diag("内置 ADB 认证通过 · 端口 " + port);
            adbClient = fresh;
            return fresh;
        }
    }

    /** Drops the kept-alive connection, e.g. after the user turns wireless debugging off. */
    public void closeEmbedded() {
        synchronized (this) {
            if (adbClient != null) { adbClient.close(); adbClient = null; }
        }
    }

    /**
     * When 5555 is gone (fresh boot, wireless debugging toggled) discover the current connect
     * port over mDNS and pin it back to 5555. Needs a key the device already trusts — either
     * granted before or established by pairing.
     */
    /**
     * Reconnects through the port remembered from the previous activation and asks adbd to repin
     * itself to 5555 via `host:tcpip`.
     *
     * Covers the common case: the app was restarted while the device stayed up, so the port is
     * still the same one but may have lost its 5555 pinning.
     */
    private boolean pinViaRememberedPort() {
        int remembered = embeddedAdbPort();
        if (remembered == 5555 || !probePort(remembered)) return false;
        com.oas.android.adb.AdbClient client =
                new com.oas.android.adb.AdbClient("127.0.0.1", remembered, this::authPrompted);
        try {
            String failure = client.connect(new com.oas.android.adb.AdbKey(appContext), 8000);
            if (failure != null) {
                android.util.Log.w("OAS", "remembered port refused auth: " + failure);
                return false;
            }
            client.requestTcpip(5555);
            appContext.getSharedPreferences("MainActivity", 0).edit()
                    .putInt("embeddedAdbPort", 5555).apply();
            android.util.Log.i("OAS", "repinned from remembered port " + remembered);
            return true;
        } catch (Throwable error) {
            android.util.Log.w("OAS", "remembered port reuse failed", error);
            return false;
        } finally {
            client.close();
        }
    }

    /**
     * Discovers the wireless-debugging port, authenticates once, then pins adbd to 5555.
     *
     * The pin matters: the advertised port is random per activation and TLS-only, so it cannot
     * be remembered across reboots. `tcpip 5555` restarts adbd in plaintext mode on a fixed port,
     * which survives until the next reboot and is what every later launch dials. Same approach
     * as Shizuku-m.
     */
    private boolean pinPortViaDiscovery() {
        com.oas.android.adb.MdnsProbe.Endpoint endpoint =
                new com.oas.android.adb.MdnsProbe(appContext).find("_adb-tls-connect._tcp", 20000);
        if (endpoint == null) return false;
        com.oas.android.adb.AdbClient client =
                new com.oas.android.adb.AdbClient(endpoint.getHost(), endpoint.getPort(), this::authPrompted);
        try {
            String failure = client.connect(new com.oas.android.adb.AdbKey(appContext), 8000);
            if (failure != null) {
                android.util.Log.w("OAS", "discovered port refused auth: " + failure);
                return false;
            }
            client.requestTcpip(5555);
            // `tcpip` makes adbd tear down and come back on 5555. Dialling immediately always
            // hits ECONNREFUSED, which previously looked like "pinning failed" and pushed the
            // whole connect into the offline-failure branch. Poll until the port answers.
            boolean listening = false;
            for (int attempt = 0; attempt < 25; attempt++) {
                if (probePort(5555)) { listening = true; break; }
                try { Thread.sleep(200); } catch (InterruptedException ignored) { }
            }
            if (!listening) {
                android.util.Log.w("OAS", "adbd did not come back on 5555 after tcpip");
                return false;
            }
            appContext.getSharedPreferences("MainActivity", 0).edit()
                    .putInt("embeddedAdbPort", 5555).apply();
            android.util.Log.i("OAS", "pinned adbd to 5555");
            return true;
        } catch (Throwable error) {
            android.util.Log.w("OAS", "pinning port failed", error);
            return false;
        } finally {
            client.close();
        }
    }

    /**
     * Single entry point for the UI. The built-in loopback ADB chain is the primary path:
     * once the key is trusted and 5555 is pinned, it connects silently with no wireless
     * debugging, no pairing and no external manager app — the same offline self-connect
     * shizuku-m provides, but entirely inside this APK. External Shizuku is only a fallback.
     *
     * Probing happens off the main thread: connecting a socket there throws
     * NetworkOnMainThreadException, which would make every channel look unavailable.
     */
    public void connectAuto() {
        if (bridge != null && bridge.asBinder().isBinderAlive()) { diag("connectAuto 跳过：已有存活 bridge"); update("Shizuku 服务已连接"); return; }
        if (binding) { diag("connectAuto 跳过：binding=true 且 bridge 仍为空（上一次连接没走完，等它超时或重启应用）"); return; }
        binding = true;
        diag("connectAuto 开始 · 依次尝试：遗留 binder → 5555 → 记住的端口 → 心跳 → mDNS → Shizuku");
        update("正在检查免调试通道…");
        new Thread(() -> {
            try {
                // 0) A bridge from a previous session may still be running. Take any offer that
                //    already arrived, then knock once — the bridge answers only when knocked, so
                //    it never wakes this process while idle.
                IBinder offered = BridgeAttachProvider.takeOffered();
                if (offered != null && offered.isBinderAlive()) {
                    try {
                        diag("免调试通道：命中上一会话遗留的桥接 binder，直接接管");
                        attachEmbeddedBinder(offered, "heartbeat-pending");
                        return;
                    } catch (Throwable stale) {
                        android.util.Log.w("OAS", "pending bridge unusable, falling back", stale);
                        diag("免调试通道：遗留 binder 不可用 · " + describe(stale) + "，改为重新连接");
                        // connectEmbedded() refuses to run while binding is set.
                        binding = false;
                    }
                }
                // 0.5) Closing OASA does not kill the detached shell bridge: its virtual display
                //      and the game stay alive, and it re-publishes itself through the provider
                //      every 5s. Wait one heartbeat before touching 5555, because connectEmbedded()
                //      kills any existing oas_shell first - killing a live bridge destroys its
                //      virtual display and takes the game with it (user had to relaunch the game).
                if (offered == null && wasBridgeRunning()) {
                    diag("免调试通道：上次会话的桥接可能仍在运行，等待心跳（最多 5.6s，保留虚拟屏）");
                    update("正在查找已运行的服务…");
                    IBinder beat = awaitOffered(HEARTBEAT_REATTACH_WAIT_MS);
                    if (beat != null && beat.isBinderAlive()) {
                        try {
                            diag("免调试通道：命中桥接心跳，直接接管（保留原虚拟屏）");
                            attachEmbeddedBinder(beat, "heartbeat-wait");
                            return;
                        } catch (Throwable stale) {
                            android.util.Log.w("OAS", "heartbeat bridge unusable, falling back", stale);
                            diag("免调试通道：心跳 binder 不可用 · " + describe(stale) + "，改为重新连接");
                            binding = false;
                        }
                    } else {
                        diag("免调试通道：5.6s 内没有收到心跳，判定旧桥已退出");
                    }
                }
                // 1) 5555 already pinned: dial it with the persisted, trusted AdbKey.
                if (probePort(5555)) {
                    diag("免调试通道：5555 可连，走内置 ADB");
                    binding = false; connectEmbedded(); return;
                }
                diag("免调试通道：5555 不通，尝试复用上次的调试端口");
                // 2) Same boot, 5555 lost its pin: reuse the remembered port and repin it.
                update("正在复用上次的调试端口…");
                if (pinViaRememberedPort()) {
                    diag("免调试通道：上次端口可用并已重新固定到 5555");
                    binding = false; connectEmbedded(); return;
                }
                diag("免调试通道：没有可复用端口，查找仍在运行的桥接服务");
                // 3) Wireless debugging may be off entirely. The bridge from a previous session
                //    is still alive; wait for its next heartbeat (one full interval).
                update("正在查找已运行的服务…");
                IBinder beat = awaitOffered(5500);
                if (beat != null && beat.isBinderAlive()) {
                    try {
                        attachEmbeddedBinder(beat, "heartbeat-wait");
                        return;
                    } catch (Throwable stale) {
                        android.util.Log.w("OAS", "heartbeat bridge unusable, falling back", stale);
                        binding = false;
                    }
                }
                // 4) First activation: discover the wireless-debugging port and pin it to 5555.
                //    After this succeeds, steps 0-3 work offline for the rest of the boot cycle.
                diag("免调试通道：搜索无线调试端口（mDNS/配对记录）");
                update("正在搜索无线调试端口…");
                if (pinPortViaDiscovery()) { binding = false; connectEmbedded(); return; }
                // 4) Fallback: an external Shizuku service is already running in the background.
                boolean shizukuRunning = false;
                try { shizukuRunning = Shizuku.pingBinder(); } catch (Throwable ignored) { }
                diag("免调试通道：全部端口方案失败 · Shizuku 服务运行中=" + shizukuRunning);
                if (shizukuRunning) {
                    binding = false;
                    main.post(() -> {
                        try {
                            if (Shizuku.checkSelfPermission() != PackageManager.PERMISSION_GRANTED) {
                                update("请在弹窗中允许 OASA 使用 Shizuku");
                                Shizuku.requestPermission(1);
                            } else connect();
                        } catch (Throwable error) { update("Shizuku 通道异常：" + error.getMessage()); }
                    });
                    return;
                }
                binding = false;
                diag("免调试通道：无可用端口且 Shizuku 未运行，需要先激活一次");
                update("尚未激活免调试通道。请先开启「无线调试」并用「配对码建立信任」激活一次；"
                        + "之后关掉调试模式也能直接连接。");
            } catch (Throwable error) {
                binding = false;
                diag("connectAuto 抛异常 · " + describe(error));
                update("连接失败：" + error.getMessage());
            }
        }, "oas-connect-auto").start();
    }

    /**
     * Offline self-connect: probe only the ports that are already pinned/trusted. No mDNS
     * discovery, no pairing wizard and no external app — this is the equivalent of the
     * shizuku-m "offline self-connect" button, exposed directly by this APK.
     */
    public void connectEmbeddedAuto() {
        if (binding) { diag("离线自连跳过：binding=true 且有连接在途"); return; }
        if (bridge != null && bridge.asBinder().isBinderAlive()) { update("Shizuku 服务已连接"); return; }
        binding = true;
        diag("离线自连开始 · 只探测已固定的端口（5555 / 上次端口）");
        update("正在离线自连…");
        new Thread(() -> {
            try {
                if (probePort(5555)) { diag("离线自连：5555 可连"); binding = false; connectEmbedded(); return; }
                diag("离线自连：5555 不通，尝试上次端口");
                update("正在复用上次的调试端口…");
                if (pinViaRememberedPort()) { binding = false; connectEmbedded(); return; }
                binding = false;
                diag("离线自连失败：5555 与上次端口都不可用（重启后 5555 会失效，需要重新在线激活一次）");
                update("离线自连失败：5555 与上次端口均不可用。重启手机后 5555 会失效，"
                        + "需先在线激活一次（开启「无线调试」→「配对码建立信任」）。");
            } catch (Throwable error) {
                binding = false;
                diag("离线自连抛异常 · " + describe(error));
                update("离线自连失败：" + error.getMessage());
            }
        }, "oas-offline-connect").start();
    }

    /**
     * Pairs with adbd using the six-digit code from wireless debugging, then brings up the
     * bridge. Pairing is the only step that needs the user: afterwards the key is trusted, so
     * later connects authenticate silently and `tcpip 5555` pins the port.
     */
    /**
     * Launches the foreground service that carries the pairing notification.
     *
     * The code cannot be typed in-app: switching to this app backgrounds Settings, which closes
     * the pairing dialog and stops adbd's pairing service. The notification shade is a system
     * overlay, so the dialog survives while the user types in the RemoteInput.
     */
    public void startPairingDiscovery() {
        com.oas.android.bridge.PairingService.start(appContext);
        update("请在设置中打开配对码，然后从通知栏输入 6 位码");
    }

    public IDeviceBridge requireBridge() {        IDeviceBridge value = bridge;
        if (value == null || !value.asBinder().isBinderAlive()) throw new IllegalStateException("请先授权并连接 Shizuku 服务");
        return value;
    }

    // The debug provider is present only in debug APKs and accepts only shell/root callers.
    public void attachDebug(IBinder binder) {
        if (!BuildConfig.DEBUG || binder == null) throw new SecurityException("Debug connection is unavailable");
        bridge = IDeviceBridge.Stub.asInterface(binder);
        bridgeSource = BridgeSource.DEBUG;
        try { binder.linkToDeath(() -> {
            if (bridge != null && bridge.asBinder() == binder) {
                bridge = null; bridgeSource = BridgeSource.NONE; update("ADB 调试服务已断开");
            }
        }, 0); }
        catch (Exception e) { bridge = null; bridgeSource = BridgeSource.NONE; throw new IllegalStateException(e); }
        update("ADB 调试Shizuku 服务已连接 · 正式使用请通过 Shizuku 授权");
        recover(bridge);
    }

    /**
     * Allowed frame-rate values, clamped on read.
     *
     * The UI only offers 15/30/60 and 30/60, but the values live in SharedPreferences and
     * survive upgrades. A build that ever wrote something else - a stale default, a restored
     * backup, a hand-edited value - made every reconnect fail with "不支持的帧率" before the
     * bridge was even usable, and the only workaround was re-pairing Shizuku. Clamping fixes
     * the value instead of blaming the user.
     */
    public static int clampCaptureFps(int value) {
        return value == 15 || value == 30 || value == 60 ? value : 30;
    }

    public static int clampPreviewFps(int value) {
        return value == 30 || value == 60 ? value : 30;
    }

    private void recover(IDeviceBridge connected) {
        new Thread(()->{
            try {
                restoreAudio(connected);
                android.content.SharedPreferences options=appContext.getSharedPreferences("MainActivity",0);
                connected.configureRuntime(taskActive.get(),options.getBoolean("keepAwake",true),options.getBoolean("fpsEnabled",true));
                int rawCapture = options.getInt("captureFps", 30);
                int rawPreview = options.getInt("previewFps", 30);
                int capture = clampCaptureFps(rawCapture);
                int preview = clampPreviewFps(rawPreview);
                if (capture != rawCapture || preview != rawPreview) {
                    // Write the corrected values back so the next launch starts clean, and keep
                    // the original numbers: they are the only clue to which build wrote them.
                    options.edit().putInt("captureFps", capture).putInt("previewFps", preview).apply();
                    diag("帧率设置已修正为 " + capture + "/" + preview
                            + "（存储值 " + rawCapture + "/" + rawPreview + " 超出允许范围）");
                }
                connected.configureFrameRates(capture, preview);
            }catch(Exception error){update("设备已连接，系统状态恢复待重试："+error.getMessage());}
        },"oas-device-recovery").start();
    }

    public boolean isGameMuted(String pkg) {
        return appContext.getSharedPreferences("device_recovery",0).contains("audio:"+pkg);
    }
    public void setGameMuted(String pkg,boolean muted) throws Exception {
        synchronized(audioLock) {
            android.content.SharedPreferences journal=appContext.getSharedPreferences("device_recovery",0);
            IDeviceBridge device=requireBridge();String key="audio:"+pkg;
            if(muted) {
                if(journal.contains(key))return;
                org.json.JSONObject state=new org.json.JSONObject(device.gameAudioState(pkg));
                int previous=state.getInt("mode");
                if(!journal.edit().putInt(key,previous).commit())throw new IllegalStateException("无法保存游戏声音恢复记录");
                if(!device.setGameMuted(pkg,true,previous))throw new IllegalStateException("游戏静音失败，恢复记录已保留");
            } else if(journal.contains(key)) {
                if(device.setGameMuted(pkg,false,journal.getInt(key,0)))journal.edit().remove(key).commit();
                else throw new IllegalStateException("游戏声音尚未恢复，请重试");
            }
        }
    }
    public void restoreAudio() throws Exception {restoreAudio(requireBridge());}
    private void restoreAudio(IDeviceBridge device) throws Exception {
        synchronized(audioLock) {
            android.content.SharedPreferences journal=appContext.getSharedPreferences("device_recovery",0);
            Exception failure=null;
            for(java.util.Map.Entry<String,?> entry:journal.getAll().entrySet())if(entry.getKey().startsWith("audio:"))try {
                if(device.setGameMuted(entry.getKey().substring(6),false,(Integer)entry.getValue()))journal.edit().remove(entry.getKey()).commit();
            }catch(Exception error){failure=error;}
            if(failure!=null)throw failure;
        }
    }

    public void notifyStateChanged() {
        stateVersion.incrementAndGet();
        main.post(() -> { for (Runnable listener : listeners) listener.run(); });
    }

    /**
     * 截取当前虚拟屏画面，不做 1280×720 校验——画面页截图要的是真实分辨率。
     * 优先走原始帧通道，失败则回退到 screencap。
     */
    public Bitmap captureDisplay() throws Exception {
        byte[] raw=rawReader.read(requireBridge());
        if(raw!=null){
            Bitmap image=com.oas.android.bridge.RawFrameReader.bitmap(raw);
            if(image.getWidth()>0&&image.getHeight()>0)return image;
            image.recycle();
        }
        try (ParcelFileDescriptor descriptor = requireBridge().screenshot();
             ParcelFileDescriptor.AutoCloseInputStream stream = new ParcelFileDescriptor.AutoCloseInputStream(descriptor)) {
            Bitmap frame = BitmapFactory.decodeStream(stream);
            if (frame == null || frame.getWidth() <= 0 || frame.getHeight() <= 0) {
                if (frame != null) frame.recycle();
                throw new IllegalStateException("未收到有效的屏幕截图");
            }
            return frame;
        }
    }

    public Bitmap screenshot() throws Exception {
        byte[] raw=rawReader.read(requireBridge());
        if(raw!=null){
            Bitmap image=com.oas.android.bridge.RawFrameReader.bitmap(raw);
            if(image.getWidth()!=1280||image.getHeight()!=720){image.recycle();throw new IllegalStateException("识别需要 1280×720 原图");}
            return image;
        }
        try (ParcelFileDescriptor descriptor = requireBridge().screenshot();
             ParcelFileDescriptor.AutoCloseInputStream stream = new ParcelFileDescriptor.AutoCloseInputStream(descriptor)) {
            Bitmap frame = BitmapFactory.decodeStream(stream);
            if (frame == null || frame.getWidth() != 1280 || frame.getHeight() != 720) {
                if (frame != null) frame.recycle();
                throw new IllegalStateException("未收到有效的 1280×720 截图");
            }
            return frame;
        }
    }
}
