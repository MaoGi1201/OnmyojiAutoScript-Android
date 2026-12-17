package com.oas.android;

import org.json.JSONObject;

/**
 * Pure mapping from a :script {@code {result}} frame to the Chinese notification text.
 *
 * Kept free of Android dependencies so the wording rules are covered by JVM unit tests
 * ({@code ResultNoticeTest}); MonitorService only performs the side effects.
 */
public final class ResultNotice {
    public final String status;
    public final String title;
    /** "花合战：任务完成" - persisted outcome and notification body. */
    public final String text;
    /** Non-null for transient restarting frames: only a session log line, no notice. */
    public final String restartMessage;

    private ResultNotice(String status, String title, String text, String restartMessage) {
        this.status = status;
        this.title = title;
        this.text = text;
        this.restartMessage = restartMessage;
    }

    /** Chinese status text for notifications and persisted outcomes. */
    public static String statusLabel(String status) {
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
    public static String errorLabel(String errorType) {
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

    /**
     * Maps one result frame, or returns null when it must be ignored completely
     * (successful GotoMain idle housekeeping).
     */
    public static ResultNotice describe(JSONObject json) {
        String status = json.optString("status", "");
        String task = json.optString("task", "");
        String taskLabel = optText(json, "taskLabel");
        String message = optText(json, "message");
        String errorType = json.optString("error", "");
        // Idle housekeeping ("返回庭院") must not overwrite the last task's
        // completion notice; failures of GotoMain still surface below.
        if ("GotoMain".equals(task) && "finished".equals(status)) return null;
        // Old runtimes forwarded TaskEnd's argument (the task id) as `message`,
        // which turned the completion notice into "花合战：TalismanPass".
        if ("finished".equals(status) && ("TaskEnd".equals(errorType) || message.equals(task))) message = "";
        // android_host sends the Chinese task name in taskLabel; keep the raw
        // id only as a fallback for frames from an older runtime.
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
            return new ResultNotice(status, "", "", label + "：游戏未在运行，已转重启");
        }
        String title;
        switch (status) {
            case "finished": title = "OASA · 任务完成"; break;
            case "game_stuck": title = "OASA · 画面卡死"; break;
            case "takeover": title = "OASA · 需要人工处理"; break;
            case "fatal": case "failed": case "game_bug": case "page_unknown":
                title = "OASA · 运行异常"; break;
            default: title = "OASA · 运行结束";
        }
        return new ResultNotice(status, title, label + "：" + detail, null);
    }

    private static String optText(JSONObject json, String key) {
        String value = json.optString(key, "");
        value = value == null ? "" : value.trim();
        return value.length() > 300 ? value.substring(0, 300) : value;
    }
}
