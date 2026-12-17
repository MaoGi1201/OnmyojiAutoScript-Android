package com.oas.android;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;

import org.json.JSONObject;
import org.junit.Test;

/** Wording rules for task result notifications (Chinese task name + Chinese status). */
public class ResultNoticeTest {

    private static JSONObject frame(String status, String task, String taskLabel,
                                    String error, String message) throws Exception {
        JSONObject json = new JSONObject();
        json.put("status", status);
        json.put("task", task);
        if (taskLabel != null) json.put("taskLabel", taskLabel);
        if (error != null) json.put("error", error);
        json.put("message", message == null ? "" : message);
        return json;
    }

    @Test public void taskEndCompletionUsesChineseTaskNameAndStatus() throws Exception {
        ResultNotice notice = ResultNotice.describe(
                frame("finished", "TalismanPass", "花合战", "TaskEnd", ""));
        assertNotNull(notice);
        assertEquals("finished", notice.status);
        assertEquals("OASA · 任务完成", notice.title);
        assertEquals("花合战：任务完成", notice.text);
        assertNull(notice.restartMessage);
    }

    @Test public void oldRuntimeTaskEndMessageIsDropped() throws Exception {
        // Pre-Step-16 runtimes forwarded TaskEnd('TalismanPass') as message.
        ResultNotice notice = ResultNotice.describe(
                frame("finished", "TalismanPass", "花合战", "TaskEnd", "TalismanPass"));
        assertEquals("花合战：任务完成", notice.text);
    }

    @Test public void messageEqualToTaskIsDroppedForFinished() throws Exception {
        ResultNotice notice = ResultNotice.describe(
                frame("finished", "Orochi", "八岐大蛇", "", "Orochi"));
        assertEquals("八岐大蛇：任务完成", notice.text);
    }

    @Test public void gotoMainSuccessIsSilent() throws Exception {
        assertNull(ResultNotice.describe(
                frame("finished", "GotoMain", "返回庭院", "TaskEnd", "")));
    }

    @Test public void gotoMainFailureStillReports() throws Exception {
        ResultNotice notice = ResultNotice.describe(
                frame("game_stuck", "GotoMain", "返回庭院", "GameStuckError", "画面卡住"));
        assertNotNull(notice);
        assertEquals("OASA · 画面卡死", notice.title);
        assertEquals("返回庭院：画面卡住", notice.text);
    }

    @Test public void gameStuckWithEmptyMessageUsesChineseLabelOnce() throws Exception {
        ResultNotice notice = ResultNotice.describe(
                frame("game_stuck", "Orochi", "八岐大蛇", "GameStuckError", ""));
        assertEquals("OASA · 画面卡死", notice.title);
        assertEquals("八岐大蛇：画面卡死", notice.text);
    }

    @Test public void failedScriptErrorCombinesStatusAndError() throws Exception {
        ResultNotice notice = ResultNotice.describe(
                frame("failed", "TalismanPass", "花合战", "ScriptError", ""));
        assertEquals("OASA · 运行异常", notice.title);
        assertEquals("花合战：任务失败 · 脚本错误", notice.text);
    }

    @Test public void takeoverTitleAndText() throws Exception {
        ResultNotice notice = ResultNotice.describe(
                frame("takeover", "TalismanPass", "花合战", "RequestHumanTakeover", ""));
        assertEquals("OASA · 需要人工处理", notice.title);
        assertEquals("花合战：需要人工处理", notice.text);
    }

    @Test public void restartingIsTransientSessionMessage() throws Exception {
        ResultNotice notice = ResultNotice.describe(
                frame("restarting", "Orochi", "八岐大蛇", "GameNotRunningError", ""));
        assertNotNull(notice);
        assertEquals("", notice.title);
        assertEquals("八岐大蛇：游戏未在运行，已转重启", notice.restartMessage);
    }

    @Test public void missingTaskLabelFallsBackToTaskId() throws Exception {
        ResultNotice notice = ResultNotice.describe(
                frame("finished", "Orochi", null, "TaskEnd", ""));
        assertEquals("Orochi：任务完成", notice.text);
    }

    @Test public void missingTaskAndLabelFallsBackToGenericWord() throws Exception {
        ResultNotice notice = ResultNotice.describe(
                frame("finished", "", null, "TaskEnd", ""));
        assertEquals("任务：任务完成", notice.text);
    }

    @Test public void statusLabelsAreChinese() {
        assertEquals("任务完成", ResultNotice.statusLabel("finished"));
        assertEquals("已停止", ResultNotice.statusLabel("cancelled"));
        assertEquals("任务失败", ResultNotice.statusLabel("failed"));
        assertEquals("疑似卡死", ResultNotice.statusLabel("stuck"));
        assertEquals("画面卡死", ResultNotice.statusLabel("game_stuck"));
        assertEquals("需要人工处理", ResultNotice.statusLabel("takeover"));
        assertEquals("脚本错误", ResultNotice.statusLabel("fatal"));
        assertEquals("游戏异常", ResultNotice.statusLabel("game_bug"));
        assertEquals("页面无法识别", ResultNotice.statusLabel("page_unknown"));
        assertEquals("游戏未运行", ResultNotice.statusLabel("restarting"));
        assertEquals("something_new", ResultNotice.statusLabel("something_new"));
    }

    @Test public void errorLabelsAreChinese() {
        assertEquals("任务结束", ResultNotice.errorLabel("TaskEnd"));
        assertEquals("画面卡死", ResultNotice.errorLabel("GameStuckError"));
        assertEquals("画面卡死", ResultNotice.errorLabel("GameTooManyClickError"));
        assertEquals("游戏未运行", ResultNotice.errorLabel("GameNotRunningError"));
        assertEquals("游戏异常", ResultNotice.errorLabel("GameBugError"));
        assertEquals("页面无法识别", ResultNotice.errorLabel("GamePageUnknownError"));
        assertEquals("脚本错误", ResultNotice.errorLabel("ScriptError"));
        assertEquals("需要人工处理", ResultNotice.errorLabel("RequestHumanTakeover"));
        assertEquals("UnknownError", ResultNotice.errorLabel("UnknownError"));
    }
}
