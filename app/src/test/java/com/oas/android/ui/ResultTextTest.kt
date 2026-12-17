package com.oas.android.ui

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Test

/** 最近运行结果 / 运行状态文案（设置页与主页共用）。 */
class ResultTextTest {

    @Test fun resultStatusTextMapsKnownStatuses() {
        assertEquals("已完成", resultStatusText("finished"))
        assertEquals("已停止", resultStatusText("cancelled"))
        assertEquals("失败", resultStatusText("failed"))
        assertEquals("疑似卡死", resultStatusText("stuck"))
        assertEquals("画面卡死", resultStatusText("game_stuck"))
        assertEquals("需要人工处理", resultStatusText("takeover"))
        assertEquals("运行异常", resultStatusText("fatal"))
        assertEquals("运行异常", resultStatusText("game_bug"))
        assertEquals("运行异常", resultStatusText("page_unknown"))
        assertEquals("游戏未运行", resultStatusText("restarting"))
        assertEquals("unknown_state", resultStatusText("unknown_state"))
    }

    @Test fun blankRawShowsEmptyHint() {
        assertEquals("最近一次还没有运行记录", resultText(""))
        assertEquals("最近一次还没有运行记录", resultText("   "))
    }

    @Test fun invalidJsonFallsBackToRawText() {
        assertEquals("not json", resultText("not json"))
    }

    @Test fun formatsTaskDetailAndRunsWithLabels() {
        val raw = JSONObject()
            .put("task", "Orochi")
            .put("status", "finished")
            .put("detail", "Orochi：任务完成")
            .put("runs", org.json.JSONArray()
                .put(JSONObject().put("task", "Orochi").put("status", "finished"))
                .put(JSONObject().put("task", "TalismanPass").put("status", "failed")))
            .toString()
        val labels = JSONObject().put("Orochi", "八岐大蛇").put("TalismanPass", "花合战")
        assertEquals(
            "八岐大蛇 · 已完成\nOrochi：任务完成\n• 八岐大蛇 · 已完成\n• 花合战 · 失败",
            resultText(raw, labels),
        )
    }

    @Test fun fallsBackToTaskIdWithoutLabels() {
        val raw = JSONObject().put("task", "Orochi").put("status", "finished").toString()
        assertEquals("Orochi · 已完成", resultText(raw, null))
    }
}
