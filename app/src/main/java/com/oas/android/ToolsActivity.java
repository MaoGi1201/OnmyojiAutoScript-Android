package com.oas.android;

import android.Manifest;
import android.app.Activity;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.graphics.Bitmap;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.os.Build;
import android.os.Bundle;
import android.view.View;
import android.widget.Button;
import android.widget.CheckBox;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Spinner;
import android.widget.ArrayAdapter;
import com.oas.android.vision.ScreenRecognizer;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;

public final class ToolsActivity extends Activity {
    // OASX light palette: gray page, white cards, teal accent (same as settings).
    private static final int INK = Color.parseColor("#1F2430"), MUTED = Color.parseColor("#5A6472"),
            BG = Color.parseColor("#F7F8FA"), CARD = Color.parseColor("#FFFFFF"),
            LINE = Color.parseColor("#E1E5EB"), TEAL = Color.parseColor("#0E9E7A");
    private final ExecutorService worker = Executors.newSingleThreadExecutor();
    private final AtomicBoolean busy = new AtomicBoolean();
    private final StringBuilder history = new StringBuilder();
    private DeviceSession session;
    private TextView output;
    private boolean destroyed;

    @Override public void onCreate(Bundle state) {
        super.onCreate(state);
        session = ((OasApp) getApplication()).session;
        LinearLayout root = new LinearLayout(this); root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(BG);
        root.setFocusableInTouchMode(true);
        ScrollView scroll = new ScrollView(this); scroll.setFillViewport(true); scroll.addView(root); setContentView(scroll);
        scroll.setOnApplyWindowInsetsListener((v, insets) -> { v.setPadding(0, insets.getSystemWindowInsetTop(), 0, insets.getSystemWindowInsetBottom()); return insets; });
        root.setPadding(dp(16), dp(16), dp(16), dp(24));
        button(root,"‹ 返回",this::finish);
        text(root, "OASA / 设置 / 高级工具", 11, MUTED, true);
        text(root, "高级工具", 22, INK, true);
        text(root, BuildConfig.VERSION_NAME + "  ·  Shizuku 免 root  ·  720p 虚拟屏", 13, MUTED, false);
        text(root, "连接、虚拟屏与触控在设置的“设备”里配置。", 12, MUTED, false);

        LinearLayout tasks = card(root, "识别与任务");
        button(tasks,"全部任务与完整配置",()->startActivity(new Intent(this,EngineActivity.class).putExtra("package",gamePackage())));
        text(tasks, "日常、战斗与副本都由引擎在脚本进程运行；在任务页配置与启动。", 13, MUTED, false);
        button(tasks, "识别画面文字", () -> startTask("ocr-text"));
        button(tasks, "识别当前页面", () -> {
            if (session.primaryMode) { startTask("recognize"); return; }
            run("页面识别", () -> {
            Bitmap frame = session.screenshot();
            try (ScreenRecognizer recognizer = new ScreenRecognizer(this)) {
                List<ScreenRecognizer.Match> matches = recognizer.recognize(frame);
                StringBuilder result = new StringBuilder(); boolean found = false;
                for (ScreenRecognizer.Match match : matches) { result.append(match).append('\n'); found |= match.matched(); }
                frame.recycle(); frame = null;
                return (found ? "识别结果\n" : "未匹配到已支持页面\n") + result;
            } finally { if (frame != null) frame.recycle(); }
            });
        });
        button(tasks, "停止任务", () -> { stopService(new Intent(this, MonitorService.class)); session.update("正在停止任务"); });
        button(tasks, "查看最近任务结果", this::loadTaskResult);
        text(tasks, "未知页面会停止并保留截图。已迁移范围与待测项目见说明，完整任务请从任务页配置与运行。", 12, MUTED, false);

        LinearLayout diagnostics = card(root, "运行记录");
        output = text(diagnostics, "准备就绪。连接与运行环境在设置的“设备”里配置。", 12, MUTED, false); output.setTextIsSelectable(true);
        button(diagnostics, "检查设备状态", () -> run("设备状态", () -> session.requireBridge().status()));
        button(diagnostics, "导出诊断记录", () -> {
            Intent intent = new Intent(Intent.ACTION_CREATE_DOCUMENT).setType("text/plain").addCategory(Intent.CATEGORY_OPENABLE)
                    .putExtra(Intent.EXTRA_TITLE, "oas-android-diagnostics.txt"); startActivityForResult(intent, 5);
        });
        button(diagnostics, "开源组件与许可证", () -> run("开源声明", () -> {
            try (java.io.InputStream input = getAssets().open("THIRD_PARTY.txt")) { return readText(input); }
        }));
        button(diagnostics, "查看完整 AGPL 许可证", () -> run("完整许可证", () -> {
            try (java.io.InputStream input = getAssets().open("LICENSE.txt")) { return readText(input); }
        }));
        root.requestFocus();
    }

    /** Package chosen in 设置 → 设备; the fields that used to live in card 02 are gone. */
    private String gamePackage() {
        return getSharedPreferences("MainActivity", 0).getString("package", detectGamePackage());
    }

    private String detectGamePackage() {
        // Prefer a game actually installed on this device; retain any explicit saved selection.
        String[] candidates = {"com.netease.onmyoji", "com.netease.onmyoji.wyzymnqsd_cps",
                "com.netease.onmyoji.bili", "com.netease.onmyoji.mi", "com.netease.onmyoji.huawei",
                "com.netease.onmyoji.vivo", "com.netease.onmyoji.nearme.gamecenter",
                "com.netease.onmyoji.m4399", "com.tencent.tmgp.yys.zqb"};
        for (String candidate : candidates) {
            try { getPackageManager().getApplicationInfo(candidate, 0); return candidate; }
            catch (PackageManager.NameNotFoundException ignored) { }
        }
        return "com.netease.onmyoji";
    }

    private void startTask(String action) {
        try {
            if (busy.get() || session.taskActive.get()) { append("上一操作或任务仍在执行，请先停止或等待结束"); return; }
            session.requireBridge();
            if (Build.VERSION.SDK_INT >= 33 && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED)
                requestPermissions(new String[]{Manifest.permission.POST_NOTIFICATIONS}, 3);
            startForegroundService(new Intent(this, MonitorService.class).setAction(action)
                    .putExtra("package", gamePackage()));
            append("已启动任务，进度显示在连接状态；完成后可查看最近任务结果");
        } catch (Exception e) { append("无法开始：" + e.getMessage()); }
    }

    private void loadTaskResult() {
        append(getSharedPreferences("task_records", 0).getString("last", "尚无任务记录"));
    }
    private interface Operation { String run() throws Exception; }
    private void run(String label, Operation operation) {
        if (!busy.compareAndSet(false, true)) { append("上一项操作仍在执行，请稍候"); return; }
        if (!session.taskActive.compareAndSet(false, true)) { busy.set(false); append("任务仍在运行，请先停止或等待结束"); return; }
        append(label + "…");
        worker.submit(() -> {
            try { String result = operation.run(); runOnUiThread(() -> { if (!destroyed) append(result); }); }
            catch (Exception e) {
                android.util.Log.e("OAS", label, e);
                runOnUiThread(() -> { if (!destroyed) append(label + "失败：" + e.getMessage()); });
            } finally { session.taskActive.set(false); busy.set(false); }
        });
    }
    private void append(String text) {
        history.append(text).append("\n\n");
        if (history.length() > 20000) history.delete(0, history.length() - 16000);
        if (output != null) output.setText(history);
    }
    public static String readText(java.io.InputStream input) throws java.io.IOException {
        java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream();
        byte[] buffer = new byte[4096]; int count;
        while ((count = input.read(buffer)) != -1) out.write(buffer, 0, count);
        return out.toString("UTF-8");
    }
    @Override protected void onActivityResult(int request, int result, Intent data) {
        super.onActivityResult(request, result, data);
        if (request == 5 && result == RESULT_OK && data != null && data.getData() != null) {
            try (OutputStream stream = getContentResolver().openOutputStream(data.getData())) {
                // The full report: device + Shizuku state + every buffered line, including the
                // [连接] diagnostics. A support case needs the evidence, not just the verdict.
                stream.write(session.diagnosticsReport().getBytes(StandardCharsets.UTF_8));
                append("诊断记录已导出（含运行日志与连接诊断）");
            } catch (Exception e) { append("导出失败：" + e.getMessage()); }
        }
    }
    private int dp(int value) { return (int) (value * getResources().getDisplayMetrics().density + .5f); }
    private TextView text(LinearLayout parent, String value, int size, int color, boolean bold) {
        TextView text = new TextView(this); text.setText(value); text.setTextSize(size); text.setTextColor(color); text.setLineSpacing(dp(3), 1);
        if (bold) text.setTypeface(Typeface.DEFAULT, Typeface.BOLD);
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(-1, -2); params.bottomMargin = dp(8); parent.addView(text, params); return text;
    }
    private LinearLayout card(LinearLayout parent, String title) {
        LinearLayout card = new LinearLayout(this); card.setOrientation(LinearLayout.VERTICAL); card.setPadding(dp(14), dp(6), dp(14), dp(10));
        GradientDrawable background = new GradientDrawable(); background.setColor(CARD); background.setCornerRadius(dp(12));
        background.setStroke(Math.max(1, dp(1)), LINE); card.setBackground(background);
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(-1, -2); params.topMargin = dp(12); parent.addView(card, params);
        TextView header=text(card,title+" ▸",15,INK,true);
        LinearLayout body=new LinearLayout(this);body.setOrientation(LinearLayout.VERTICAL);card.addView(body);body.setVisibility(View.GONE);
        header.setMinHeight(dp(48));header.setGravity(android.view.Gravity.CENTER_VERTICAL);header.setOnClickListener(v->{boolean expand=body.getVisibility()==View.GONE;body.setVisibility(expand?View.VISIBLE:View.GONE);header.setText(title+(expand?" ▾":" ▸"));});
        return body;
    }
    private void button(LinearLayout parent, String label, Runnable action) {
        Button button = new Button(this); button.setText(label); button.setAllCaps(false); button.setTextSize(14); button.setTextColor(TEAL);
        button.setTypeface(Typeface.DEFAULT, Typeface.BOLD); button.setStateListAnimator(null); button.setElevation(0);
        // Ripple + pressed colour: a flat custom background alone gives no tap feedback.
        GradientDrawable normal = new GradientDrawable(); normal.setColor(Color.parseColor("#EDEFF3")); normal.setCornerRadius(dp(10));
        GradientDrawable pressed = new GradientDrawable(); pressed.setColor(Color.parseColor("#D6EDE6")); pressed.setCornerRadius(dp(10));
        android.graphics.drawable.StateListDrawable states = new android.graphics.drawable.StateListDrawable();
        states.addState(new int[]{android.R.attr.state_pressed}, pressed);
        states.addState(new int[]{}, normal);
        button.setBackground(new android.graphics.drawable.RippleDrawable(
                android.content.res.ColorStateList.valueOf(Color.parseColor("#330E9E7A")), states, null));
        button.setOnClickListener(v -> action.run());
        LinearLayout.LayoutParams buttonParams = new LinearLayout.LayoutParams(-1, dp(46));
        buttonParams.bottomMargin = dp(8);
        parent.addView(button, buttonParams);
    }
    @Override protected void onDestroy() {
        destroyed = true; worker.shutdownNow();
        super.onDestroy();
    }
}
