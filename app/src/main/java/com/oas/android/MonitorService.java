package com.oas.android;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Intent;
import android.graphics.Bitmap;
import android.os.IBinder;
import com.oas.android.tasks.TaskRuntime;
import com.oas.android.vision.TextDetector;
import com.oas.android.vision.ScreenRecognizer;
import java.util.Arrays;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;

/** One foreground worker, one task owner, bounded runtime and persisted results. */
public final class MonitorService extends Service {
    public static final java.util.List<String> ACTIONS = java.util.Collections.unmodifiableList(Arrays.asList(
        "recognize", "ocr-text", "engine", "engine-schedule", "stop"));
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
    /** Last schedule frame written to logcat; only changes are logged. */
    private volatile String lastScheduleLogged = "";
    @Override public void onCreate() {
        super.onCreate(); session = ((OasApp) getApplication()).session;
        scriptProcess = new com.oas.android.script.ScriptProcessController(this);
        com.oas.android.script.SchedulerBridge.attach(scriptProcess);
        getSystemService(NotificationManager.class).createNotificationChannel(
            new NotificationChannel("oas_tasks", "OASA 任务", NotificationManager.IMPORTANCE_LOW));
        getSystemService(NotificationManager.class).createNotificationChannel(
            new NotificationChannel("oas_results", "OASA 任务结果", NotificationManager.IMPORTANCE_DEFAULT));
    }
    @Override public int onStartCommand(Intent intent, int flags, int id) {
        String action = intent == null ? "" : intent.getAction();
        if ("stop".equals(action)) {
            running.set(false);
            markInactive(null);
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
        String engineTask=intent.getStringExtra("engineTask");
        String requestedPreset = intent.getStringExtra("preset");
        String preset = requestedPreset != null ? requestedPreset
            : getSharedPreferences("MainActivity", 0).getString("activePreset", "android");
        session.runningPreset = preset;
        if ("engine".equals(action) || "engine-schedule".equals(action)) {
            // Desktop ScriptProcess.start(): set state RUNNING and broadcast {state:1}
            // before the child process starts publishing schedule frames.
            session.scheduleSnapshot = "";
            com.oas.android.script.ScriptRegistry.INSTANCE.clearSchedule(preset);
            com.oas.android.script.ScriptRegistry.INSTANCE.setState(preset,
                com.oas.android.api.OasScriptState.RUNNING);
        }
        worker.submit(() -> execute(action, packageName, engineTask, preset));
        return START_NOT_STICKY;
    }
    /** True while the scheduler frame says a task is executing (not merely waiting for the next run). */
    private boolean hasRunningTask() {
        try {
            // `running` is always present in the frame - it is an empty object when the
            // scheduler is between tasks. Testing only for "is a JSONObject" made this true
            // forever, so an idle scheduler tripped the 5-minute watchdog and reported 疑似卡死.
            org.json.JSONObject frame = new org.json.JSONObject(session.scheduleSnapshot);
            org.json.JSONObject running = frame.optJSONObject("running");
            return running != null && running.length() > 0;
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
                if (name.isEmpty()) name = running.optString("task", "");
                if (!name.isEmpty()) {
                    String label = runnerTaskLabel(name);
                    return label.isEmpty() ? name : label;
                }
            }
        } catch (Exception ignored) { }
        String message = session.message == null ? "" : session.message.trim();
        return message.length() > 40 ? message.substring(0, 40) : message;
    }

    /**
     * Chinese task name :script wrote to state/runner-state.json for the running
     * task. The schedule frame itself stays the desktop contract (English ids).
     */
    private String runnerTaskLabel(String taskId) {
        try {
            java.io.File file = new java.io.File(getFilesDir(), "oas-engine/state/runner-state.json");
            if (!file.isFile()) return "";
            String raw = new String(java.nio.file.Files.readAllBytes(file.toPath()),
                java.nio.charset.StandardCharsets.UTF_8);
            org.json.JSONObject state = new org.json.JSONObject(raw);
            if (!taskId.equals(state.optString("task", ""))) return "";
            return state.optString("label", "").trim();
        } catch (Exception ignored) {
            return "";
        }
    }

    /** Chinese status text for notifications and persisted outcomes. */
    private static String statusLabel(String status) {
        switch (status) {
            case "finished": return "任务完成";
            case "cancelled": return "已停止";
            case "failed": return "任务失败";
            case "game_stuck": return "画面卡死";
            case "takeover": return "需要人工处理";
            case "fatal": return "脚本错误";
            case "game_bug": return "游戏异常";
            case "page_unknown": return "页面无法识别";
            case "restarting": return "游戏未运行";
            case "stuck": return "疑似卡死";
            default: return status;
        }
    }

    /** Chinese label for the exception type forwarded by android_host. */
    private static String errorLabel(String errorType) {
        switch (errorType) {
            case "TaskEnd": return "任务结束";
            case "GameStuckError": case "GameTooManyClickError": return "画面卡死";
            case "GameNotRunningError": return "游戏未运行";
            case "GameBugError": return "游戏异常";
            case "GamePageUnknownError": return "页面无法识别";
            case "ScriptError": return "脚本错误";
            case "RequestHumanTakeover": return "需要人工处理";
            default: return errorType;
        }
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
                    // Notification + logcat only: OASX has no such line and it was landing
                    // in the user-facing log as if the task had failed.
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

    /** "result" field of the state frame, from android_host's exception funnel. */
    private void handleResult(org.json.JSONObject json) {
        try {
            String status = json.optString("status", "");
            String task = json.optString("task", "");
            String taskLabel = optText(json, "taskLabel");
            String message = optText(json, "message");
            String errorType = json.optString("error", "");
            // Idle housekeeping ("返回庭院") must not overwrite the last task's
            // completion notice; failures of GotoMain still surface below.
            if ("GotoMain".equals(task) && "finished".equals(status)) return;
            resultFrameSeen = true;
            // android_host sends the Chinese task name in taskLabel; keep the raw
            // id only as a fallback for frames from an older runtime.
            // Old runtimes forwarded TaskEnd's argument (the task id) as `message`,
            // which turned the completion notice into "花合战：TalismanPass".
            if ("finished".equals(status) && ("TaskEnd".equals(errorType) || message.equals(task))) message = "";
            String label = !taskLabel.isEmpty() ? taskLabel : (task.isEmpty() ? "任务" : task);
            String statusText = statusLabel(status);
            String detail;
            if (!message.isEmpty()) detail = message;
            else if ("finished".equals(status)) detail = statusText;
            else if (!errorType.isEmpty()) {
                String errorText = errorLabel(errorType);
                detail = errorText.equals(statusText) ? statusText : statusText + " · " + errorText;
            } else detail = statusText;
            if ("restarting".equals(status)) {
                // Transient: the scheduler just restarts the game and keeps going.
                session.update(label + "：游戏未在运行，已转重启");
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
            android.util.Log.w("OAS", "bad result frame: " + json, error);
        }
    }

    private static String optText(org.json.JSONObject json, String key) {
        String value = json.optString(key, "");
        value = value == null ? "" : value.trim();
        return value.length() > 300 ? value.substring(0, 300) : value;
    }

    private void execute(String action, String packageName, String engineTask, String preset) {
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
            long timeout="engine-schedule".equals(action)?0L:"engine".equals(action)?7200000L:180000L;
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
                    // state frames are published often.
                    final java.util.concurrent.atomic.AtomicLong lastTick =
                        new java.util.concurrent.atomic.AtomicLong(0);
                    scriptProcess.start(session.requireBridge(), preset, packageName, dpi, session.primaryMode,
                        new com.oas.android.script.ScriptProcessController.Listener() {
                            @Override public void onState(String json) {
                                // Single state channel (desktop state_queue): schedule
                                // snapshots, results and messages all arrive in one frame.
                                lastState[0] = json;
                                try {
                                    org.json.JSONObject frame = new org.json.JSONObject(json);
                                    // Contract frames (docs/oasx-contract.md §4.6): {schedule}
                                    // and one-shot {result}; log lines arrive through onLog.
                                    org.json.JSONObject schedule = frame.optJSONObject("schedule");
                                    if (schedule != null) {
                                        session.scheduleSnapshot = schedule.toString();
                                        com.oas.android.script.ScriptRegistry.INSTANCE.publishSchedule(preset, schedule);
                                        // Only changes are logged: enough to see whether the
                                        // scheduler retires a running task and when.
                                        if (!session.scheduleSnapshot.equals(lastScheduleLogged)) {
                                            lastScheduleLogged = session.scheduleSnapshot;
                                            android.util.Log.i("OAS_FRAME", lastScheduleLogged);
                                        }
                                        // Schedule frames are the scheduler's heartbeat too.
                                        session.lastActivityAt = android.os.SystemClock.elapsedRealtime();
                                    }
                                    org.json.JSONObject result = frame.optJSONObject("result");
                                    if (result != null) handleResult(result);
                                } catch (Exception ignored) { }
                                long now = android.os.SystemClock.elapsedRealtime();
                                if (now - lastTick.get() >= 2000 && lastTick.compareAndSet(lastTick.get(), now)) {
                                    session.notifyStateChanged();
                                }
                            }
                            @Override public void onLog(String line) {
                                if (line != null) session.update(line);
                            }
                            @Override public void onError(String message, String traceback) {
                                com.oas.android.script.ScriptRegistry.INSTANCE.setState(preset,
                                    com.oas.android.api.OasScriptState.WARNING);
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
                default: throw new IllegalArgumentException("未知任务：" + action);
            }
            task.finish(action, status, detail);
            outcome[0] = status; outcome[1] = detail;
        } catch (Exception error) {
            boolean cancelled = error instanceof InterruptedException || !running.get();
            String detail = cancelled ? "任务已停止" : "任务停止：" + error.getMessage();
            outcome[0] = cancelled ? "cancelled" : "failed"; outcome[1] = detail;
            // A user stop is not an error: the wait thread is interrupted on purpose.
            if (cancelled) android.util.Log.i("OAS", detail);
            else android.util.Log.e("OAS", detail, error);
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
            if ("engine".equals(action) || "engine-schedule".equals(action)) {
                com.oas.android.script.ScriptRegistry.INSTANCE.setState(preset,
                    com.oas.android.api.OasScriptState.INACTIVE);
            }
            session.taskActive.set(false); session.runningPreset = "";
            session.notifyStateChanged();
            if ("engine".equals(action) || "engine-schedule".equals(action)) {
                // Only the scheduler run reports a result: the one-shot tools already
                // write their own records and the user is looking at the screen.
                String status = outcome[0] == null ? "finished" : outcome[0];
                String detail = outcome[1] == null || outcome[1].isEmpty()
                    ? ("finished".equals(status) ? "计划运行已结束" : statusLabel(status))
                    : outcome[1];
                if (!resultFrameSeen && !"stuck".equals(status)) persistOutcome(status, detail);
                if (!resultFrameSeen) {
                    String title = "cancelled".equals(status) ? "OASA · 已停止"
                        : "failed".equals(status) ? "OASA · 运行异常" : "OASA · 运行结束";
                    notifyResult(title, detail);
                }
            }
            if ("recognize".equals(action) || "ocr-text".equals(action)) {
                // One-shot diagnostics: let the OCR process go now that the answer is in.
                // It holds about 390 MB of interpreter and ONNX models, and only a process
                // death returns that memory; no task needs it after this moment.
                com.oas.android.vision.RapidOcr.release();
            }
            stopSelf();
        }
    }
    /** Broadcast {state:0} for the given preset (or whichever preset is RUNNING). */
    private void markInactive(String preset) {
        try {
            if (preset != null && !preset.isEmpty()) {
                com.oas.android.script.ScriptRegistry.INSTANCE.setState(preset,
                    com.oas.android.api.OasScriptState.INACTIVE);
            } else {
                String current = com.oas.android.script.ScriptRegistry.INSTANCE.runningPreset();
                if (current != null) {
                    com.oas.android.script.ScriptRegistry.INSTANCE.setState(current,
                        com.oas.android.api.OasScriptState.INACTIVE);
                }
            }
        } catch (Throwable ignored) { }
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
        com.oas.android.script.SchedulerBridge.detach(scriptProcess);
        scriptDone.countDown();
        worker.shutdownNow();
        markInactive(null);
        session.taskActive.set(false); session.runningPreset = "";
        session.notifyStateChanged();
        stopForeground(STOP_FOREGROUND_REMOVE); super.onDestroy();
    }
    @Override public IBinder onBind(Intent intent) { return null; }
}
