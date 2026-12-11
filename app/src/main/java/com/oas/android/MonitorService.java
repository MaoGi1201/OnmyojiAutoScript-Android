package com.oas.android;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Intent;
import android.graphics.Bitmap;
import android.os.IBinder;
import com.oas.android.tasks.BattleTask;
import com.oas.android.tasks.DailyTasks;
import com.oas.android.tasks.TaskRuntime;
import com.oas.android.tasks.DungeonConfig;
import com.oas.android.tasks.DungeonTask;
import com.oas.android.tasks.Navigator;
import com.oas.android.vision.TextDetector;
import com.oas.android.vision.ScreenRecognizer;
import java.util.Arrays;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;

/** One foreground worker, one task owner, bounded runtime and persisted results. */
public final class MonitorService extends Service {
    public static final java.util.List<String> ACTIONS = java.util.Collections.unmodifiableList(Arrays.asList(
        "recognize", "navigate", "wait", "daily", "inspect", "mail", "affairs", "store", "income", "battle", "stop",
        "goto-main", "ocr-text", "dungeon", "dungeon-check", "engine", "engine-schedule"));
    private final AtomicBoolean running = new AtomicBoolean();
    private final ExecutorService worker = Executors.newSingleThreadExecutor();
    private DeviceSession session;
    private com.oas.android.script.ScriptProcessController scriptProcess;
    private final java.util.concurrent.CountDownLatch scriptDone = new java.util.concurrent.CountDownLatch(1);
    /** Result / stuck notices use their own id so they never overwrite the run notice. */
    private static final int RESULT_NOTIFICATION_ID = 2;
    /** A running task that publishes nothing for this long is treated as stuck. */
    private static final long STUCK_MILLIS = 5 * 60 * 1000L;
    private final android.os.Handler watchdogHandler = new android.os.Handler(android.os.Looper.getMainLooper());
    private volatile boolean stuckNotified;
    /** True once the scheduler reported a result frame for this run (avoids double notices). */
    private volatile boolean resultFrameSeen;
    @Override public void onCreate() {
        super.onCreate(); session = ((OasApp) getApplication()).session;
        scriptProcess = new com.oas.android.script.ScriptProcessController(this);
        getSystemService(NotificationManager.class).createNotificationChannel(
            new NotificationChannel("oas_tasks", "OASA 任务", NotificationManager.IMPORTANCE_LOW));
        getSystemService(NotificationManager.class).createNotificationChannel(
            new NotificationChannel("oas_results", "OASA 任务结果", NotificationManager.IMPORTANCE_DEFAULT));
    }
    @Override public int onStartCommand(Intent intent, int flags, int id) {
        String action = intent == null ? "" : intent.getAction();
        if ("stop".equals(action)) {
            running.set(false);
            // Stopping the scheduler is now a process kill, not a GIL-cooperative
            // signal. This is the desktop ScriptProcess.terminate() semantic.
            if (scriptProcess != null) scriptProcess.stop();
            scriptDone.countDown();
            stopSelf();
            return START_NOT_STICKY;
        }
        if (running.get()) { session.update("已有任务运行，请先停止或等待结束"); return START_NOT_STICKY; }
        Intent stop = new Intent(this, MonitorService.class).setAction("stop");
        PendingIntent stopAction = PendingIntent.getService(this, 1, stop, PendingIntent.FLAG_IMMUTABLE);
        PendingIntent open = PendingIntent.getActivity(this, 0, new Intent(this, MainActivity.class), PendingIntent.FLAG_IMMUTABLE);
        startForeground(1, new Notification.Builder(this, "oas_tasks").setSmallIcon(R.drawable.ic_stat_oasa)
            .setContentTitle("OASA · 任务运行中").setContentText("点击 OASA 查看进度，随时可以停止")
            .setContentIntent(open).addAction(new Notification.Action.Builder(null, "停止", stopAction).build()).build());
        if (!ACTIONS.contains(action) || !session.taskActive.compareAndSet(false, true)) {
            session.update("任务无法启动：无效任务或上一任务仍在停止中"); stopSelf(); return START_NOT_STICKY;
        }
        running.set(true);
        String packageName = intent.getStringExtra("package");
        int rounds = getSharedPreferences("tasks", 0).getInt("rounds", 1);
        boolean prepare = getSharedPreferences("tasks", 0).getBoolean("prepare", false);
        String engineTask=intent.getStringExtra("engineTask");
        String requestedPreset = intent.getStringExtra("preset");
        String preset = requestedPreset != null ? requestedPreset
            : getSharedPreferences("MainActivity", 0).getString("activePreset", "android");
        worker.submit(() -> execute(action, packageName, rounds, prepare, engineTask, preset));
        return START_NOT_STICKY;
    }
    /** True while the scheduler frame says a task is executing (not merely waiting for the next run). */
    private boolean hasRunningTask() {
        try {
            org.json.JSONObject frame = new org.json.JSONObject(session.scheduleSnapshot);
            Object running = frame.opt("running");
            return running instanceof org.json.JSONObject;
        } catch (Exception ignored) {
            return false;
        }
    }

    private String lastKnownTask() {
        try {
            org.json.JSONObject frame = new org.json.JSONObject(session.scheduleSnapshot);
            org.json.JSONObject running = frame.optJSONObject("running");
            if (running != null) {
                String name = running.optString("name", "");
                if (!name.isEmpty()) return name;
                String task = running.optString("task", "");
                if (!task.isEmpty()) return task;
            }
        } catch (Exception ignored) { }
        String message = session.message == null ? "" : session.message.trim();
        return message.length() > 40 ? message.substring(0, 40) : message;
    }

    private void notifyResult(String title, String text) {
        try {
            PendingIntent open = PendingIntent.getActivity(this, 0,
                new Intent(this, MainActivity.class), PendingIntent.FLAG_IMMUTABLE);
            Notification.Builder builder = new Notification.Builder(this, "oas_results")
                .setSmallIcon(R.drawable.ic_stat_oasa)
                .setContentTitle(title)
                .setContentText(text)
                .setStyle(new Notification.BigTextStyle().bigText(text))
                .setContentIntent(open)
                .setAutoCancel(true);
            getSystemService(NotificationManager.class).notify(RESULT_NOTIFICATION_ID, builder.build());
        } catch (Exception ignored) {
            // A failed notification must never take the run down with it.
        }
    }

    /**
     * Persist the outcome so 最近运行结果 shows it after a restart. Only the newest
     * outcome wins: a late "finished" from a dying thread must not overwrite a
     * "stuck" that was already reported.
     */
    private void persistOutcome(String status, String detail) {
        try {
            long now = System.currentTimeMillis();
            android.content.SharedPreferences prefs = getSharedPreferences("task_records", 0);
            if (now < prefs.getLong("lastAt", 0L)) return;
            String record = new org.json.JSONObject()
                .put("action", "engine-schedule").put("status", status).put("detail", detail)
                .put("screenshotAvailable", false)
                .put("finishedAt", new java.text.SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ssXXX", java.util.Locale.US).format(new java.util.Date(now)))
                .toString(2);
            write("last-task.json", record);
            prefs.edit().putString("last", record).putLong("lastAt", now).apply();
        } catch (Exception ignored) { }
    }

    private final Runnable stuckProbe = new Runnable() {
        @Override public void run() {
            if (!running.get()) return;
            long idle = android.os.SystemClock.elapsedRealtime() - session.lastActivityAt;
            if (idle >= STUCK_MILLIS && hasRunningTask()) {
                if (!stuckNotified) {
                    stuckNotified = true;
                    String detail = "疑似卡死：已 " + (idle / 60000) + " 分钟没有任何进展"
                        + (lastKnownTask().isEmpty() ? "" : "（最后状态：" + lastKnownTask() + "）");
                    session.update(detail);
                    persistOutcome("stuck", detail);
                    notifyResult("OASA · 疑似卡死", detail);
                    android.util.Log.w("OAS", detail);
                }
            } else {
                // Activity resumed (or nothing is executing): allow a later alarm again.
                stuckNotified = false;
            }
            watchdogHandler.postDelayed(this, 60000);
        }
    };

    /** "[OAS_RESULT] {status,task,error,message}" comes from android_host's exception funnel. */
    private void handleResultFrame(String line) {
        try {
            org.json.JSONObject json = new org.json.JSONObject(line.substring("[OAS_RESULT] ".length()).trim());
            String status = json.optString("status", "");
            String task = json.optString("task", "");
            String message = optText(json, "message");
            String errorType = json.optString("error", "");
            resultFrameSeen = true;
            String label = task.isEmpty() ? "任务" : task;
            String detail = message.isEmpty() ? (errorType.isEmpty() ? status : status + " · " + errorType) : message;
            if ("restarting".equals(status)) {
                // Transient: the scheduler just restarts the game and keeps going.
                session.update(label + "：游戏未在运行，已转 Restart");
                return;
            }
            persistOutcome(status, label + "：" + detail);
            String title;
            switch (status) {
                case "finished": title = "OASA · 任务完成"; break;
                case "game_stuck": title = "OASA · 画面卡死"; break;
                case "takeover": title = "OASA · 需要人工处理"; break;
                case "fatal": case "failed": case "game_bug": case "page_unknown":
                    title = "OASA · 运行异常"; break;
                default: title = "OASA · 运行结束";
            }
            notifyResult(title, label + "：" + detail);
        } catch (Exception error) {
            android.util.Log.w("OAS", "bad result frame: " + line, error);
        }
    }

    private static String optText(org.json.JSONObject json, String key) {
        String value = json.optString(key, "");
        value = value == null ? "" : value.trim();
        return value.length() > 300 ? value.substring(0, 300) : value;
    }

    private void execute(String action, String packageName, int rounds, boolean prepare, String engineTask, String preset) {
        TaskRuntime task = null;
        long powerTimeout=action.equals("engine-schedule")?0L:7800000L;
        // Outcome is captured here and reported in finally: the run notice has to be
        // replaced by a result no matter which branch ends the run.
        final String[] outcome = new String[]{"finished", ""};
        stuckNotified = false;
        resultFrameSeen = false;
        session.lastActivityAt = android.os.SystemClock.elapsedRealtime();
        watchdogHandler.postDelayed(stuckProbe, 60000);
        try (RuntimePowerGuard power=new RuntimePowerGuard(this,session,packageName,powerTimeout);
             ScreenRecognizer recognizer = action.startsWith("engine") ? null : new ScreenRecognizer(this)) {
            DungeonConfig dungeon=null;
            if(action.equals("dungeon")||action.equals("dungeon-check")){
                android.content.SharedPreferences options=getSharedPreferences("tasks",0);
                dungeon=new DungeonConfig(options.getString("dungeon_kind","orochi"),options.getInt("dungeon_variant",0),
                    options.getInt("dungeon_layer",10),options.getInt("dungeon_rounds",1),options.getInt("dungeon_minutes",10),
                    options.getBoolean("dungeon_lock",true),options.getBoolean("dungeon_stop_loss",true),action.equals("dungeon-check"));
            }
            long timeout=action.equals("engine-schedule")?0L:action.equals("engine")?7200000L:dungeon!=null&&!dungeon.inspect?dungeon.minutes*60000L+600000:action.equals("battle")||action.equals("wait")?600000:180000;
            task = new TaskRuntime(this, session, recognizer, running::get, timeout<=0?Long.MAX_VALUE/2:timeout);
            task.report.put("package", packageName);
            task.check();
            if (getSharedPreferences("MainActivity", 0).getBoolean("floatingBallEnabled", true)
                    && FloatingOverlayController.canDrawOverlays(this)) {
                FloatingOverlayController.show(this);
            }
            if (session.primaryMode) {
                session.requireBridge().launch(packageName);
                task.pause(700);
            }
            String detail,status="finished";
            switch (action) {
                case "recognize": detail = recognize(recognizer); break;
                case "navigate":
                    detail = com.oas.android.tasks.CourtyardRoundTrip.run(this, session, recognizer, running::get);
                    write("last-navigation.txt", detail); break;
                case "wait": detail = waitResult(task); break;
                case "battle": detail = BattleTask.run(task, rounds, prepare); break;
                case "goto-main": new Navigator(task).go("main");detail="已通过已知页面路径返回庭院";break;
                case "dungeon": case "dungeon-check": detail=new DungeonTask(task,dungeon).run();break;
                case "ocr-text": detail=readText(task);break;
                case "engine":case "engine-schedule":
                    // The OAS scheduler now runs in the dedicated :script process.
                    // This worker only starts it, forwards its state, and waits.
                    // Stopping kills that process; no Python runs in this process.
                    int dpi=getSharedPreferences("MainActivity",0).getInt("dpi",240);
                    final String enginePreset = "engine-schedule".equals(action) ? preset : engineTask;
                    final String[] lastState = new String[]{"{}"};
                    // UI refreshes only when session.stateVersion changes. The scheduler
                    // lives in another process now, so nothing bumped it and the home
                    // page stayed frozen. Tick it on state pushes, throttled because
                    // [SCHEDULE] is published often.
                    final java.util.concurrent.atomic.AtomicLong lastTick =
                        new java.util.concurrent.atomic.AtomicLong(0);
                    scriptProcess.start(session.requireBridge(), preset, packageName, dpi, session.primaryMode,
                        new com.oas.android.script.ScriptProcessController.Listener() {
                            @Override public void onState(String json) {
                                lastState[0] = json;
                                try {
                                    String message = new org.json.JSONObject(json).optString("message", "");
                                    if (!message.isEmpty()) session.update(message);
                                } catch (Exception ignored) { }
                                long now = android.os.SystemClock.elapsedRealtime();
                                if (now - lastTick.get() >= 2000 && lastTick.compareAndSet(lastTick.get(), now)) {
                                    session.notifyStateChanged();
                                }
                            }
                            @Override public void onSchedule(String json) {
                                // Same payload OASX reads from its schedule frame; keep it
                                // on the session so the UI can render real next_run values.
                                session.scheduleSnapshot = json;
                                // Schedule frames are the scheduler's heartbeat too: a hung
                                // task stops publishing them while still being "running".
                                session.lastActivityAt = android.os.SystemClock.elapsedRealtime();
                                session.notifyStateChanged();
                            }
                            @Override public void onLog(String line) {
                                if (line != null && line.startsWith("[OAS_RESULT] ")) { handleResultFrame(line); return; }
                                session.update(line);
                            }
                            @Override public void onError(String message, String traceback) {
                                session.update("脚本进程错误：" + message);
                                android.util.Log.e("OAS_SCRIPT", message + "\n" + traceback);
                            }
                            @Override public void onGone() { scriptDone.countDown(); }
                        });
                    // Block until the script process dies or the user stops. The
                    // foreground service stays alive so the notification remains.
                    // onGone() (binder death) counts scriptDone down; the timeout
                    // also lets us notice a user stop promptly.
                    while (running.get() && !scriptDone.await(500, java.util.concurrent.TimeUnit.MILLISECONDS)) {
                        // Script process still running; notification stays live.
                    }
                    scriptProcess.stop();
                    boolean wasStopped = !running.get();
                    org.json.JSONObject result = new org.json.JSONObject();
                    try { result = new org.json.JSONObject(lastState[0]); } catch (Exception ignored) { }
                    task.report.put("engine", result);
                    detail = wasStopped ? "计划运行已停止"
                            : result.optString("message", "脚本进程已结束");
                    status = wasStopped ? "cancelled" : "finished";
                    break;
                default: detail = new DailyTasks(task, action.equals("inspect"), packageName).run(action); break;
            }
            task.finish(action, status, detail);
            outcome[0] = status; outcome[1] = detail;
        } catch (Exception error) {
            boolean cancelled = error instanceof InterruptedException || !running.get();
            String detail = cancelled ? "任务已停止" : "任务停止：" + error.getMessage();
            outcome[0] = cancelled ? "cancelled" : "failed"; outcome[1] = detail;
            android.util.Log.e("OAS", detail, error);
            boolean interrupted = Thread.interrupted();
            try {
                if (task != null) task.finish(action, cancelled ? "cancelled" : "failed", detail);
                else {
                    String fallback = new org.json.JSONObject().put("action", action).put("status", cancelled ? "cancelled" : "failed")
                        .put("detail", detail).put("screenshotAvailable", false).put("finishedAt", java.time.Instant.now().toString()).toString(2);
                    write("last-task.json", fallback);
                    getSharedPreferences("task_records", 0).edit().putString("last", fallback).apply();
                    session.update(detail);
                }
            } catch (Exception saving) { session.update(detail + "；记录保存失败：" + saving.getMessage()); }
            if (interrupted) Thread.currentThread().interrupt();
        } finally {
            watchdogHandler.removeCallbacks(stuckProbe);
            running.set(false);
            session.taskActive.set(false);
            session.notifyStateChanged();
            if ("engine".equals(action) || "engine-schedule".equals(action)) {
                // Only the scheduler run reports a result: the one-shot tools already
                // write their own records and the user is looking at the screen.
                String status = outcome[0] == null ? "finished" : outcome[0];
                String detail = outcome[1] == null || outcome[1].isEmpty()
                    ? ("finished".equals(status) ? "计划运行已结束" : status)
                    : outcome[1];
                if (!resultFrameSeen && !"stuck".equals(status)) persistOutcome(status, detail);
                if (!resultFrameSeen) {
                    String title = "cancelled".equals(status) ? "OASA · 已停止"
                        : "failed".equals(status) ? "OASA · 运行异常" : "OASA · 运行结束";
                    notifyResult(title, detail);
                }
            }
            stopSelf();
        }
    }
    private String recognize(ScreenRecognizer recognizer) throws Exception {
        Bitmap frame = session.screenshot();
        try {
            StringBuilder result = new StringBuilder("页面识别完成\n");
            for (ScreenRecognizer.Match match : recognizer.recognize(frame)) result.append(match).append('\n');
            try (java.io.FileOutputStream stream = openFileOutput("last-capture.png", 0)) { frame.compress(Bitmap.CompressFormat.PNG, 100, stream); }
            write("last-recognition.txt", result.toString()); return result.toString();
        } finally { frame.recycle(); }
    }
    private String readText(TaskRuntime task)throws Exception{
        Bitmap frame=session.screenshot();org.json.JSONArray results=new org.json.JSONArray();
        try(TextDetector detector=new TextDetector(this)){
            for(TextDetector.Box box:detector.read(frame)){
                task.check();results.put(new org.json.JSONObject().put("text",box.text.text).put("confidence",box.text.confidence)
                    .put("centerX",box.centerX()).put("centerY",box.centerY()));
            }
        }finally{frame.recycle();}
        task.report.put("text",results);return "画面文字识别完成，共 "+results.length()+" 处，详见任务结果";
    }
    private String waitResult(TaskRuntime task) throws Exception {
        String previous = ""; int confirmations = 0;
        task.log("只观察结算：不点击，最长等待 10 分钟");
        while (true) {
            java.util.Map<String, ScreenRecognizer.Match> hits = task.scan("I_FALSE", "I_WIN", "I_REWARD");
            String current = hits.containsKey("I_FALSE") ? "I_FALSE" : hits.containsKey("I_WIN") ? "I_WIN" : hits.containsKey("I_REWARD") ? "I_REWARD" : "";
            confirmations = !current.isEmpty() && current.equals(previous) ? confirmations + 1 : current.isEmpty() ? 0 : 1;
            previous = current;
            if (confirmations >= 2) return "结算观察完成：" + hits.get(current).label + "（连续两帧，不代表已完成收尾）";
            task.pause(800);
        }
    }
    private void write(String filename, String value) throws Exception {
        try (java.io.FileOutputStream output = openFileOutput(filename, 0)) { output.write(value.getBytes(java.nio.charset.StandardCharsets.UTF_8)); }
    }
    @Override public void onTaskRemoved(Intent rootIntent) {
        FloatingOverlayController.hide();
        super.onTaskRemoved(rootIntent);
    }
    @Override public void onDestroy() {
        running.set(false);
        // Kill the script process; the scheduler no longer lives in this process.
        if (scriptProcess != null) scriptProcess.stop();
        scriptDone.countDown();
        worker.shutdownNow();
        session.taskActive.set(false);
        session.notifyStateChanged();
        stopForeground(STOP_FOREGROUND_REMOVE); super.onDestroy();
    }
    @Override public IBinder onBind(Intent intent) { return null; }
}
