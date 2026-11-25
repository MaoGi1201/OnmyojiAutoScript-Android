package com.oas.android.vision;

import android.content.Context;
import android.graphics.Bitmap;
import org.json.JSONArray;
import org.json.JSONObject;

/**
 * Fixed-ROI single-line recogniser.
 *
 * Recognition is delegated to the engine's RapidOCR (PP-OCRv6, 18k multilingual dictionary) —
 * the in-Java v2 recogniser plus its 6623-char Chinese dictionary are gone, which is also why
 * {@code assets/oas/models} no longer ships.
 */
public final class LineOcr implements AutoCloseable {
    public static final class Text {
        public final String text; public final double confidence;
        Text(String text, double confidence) { this.text = text; this.confidence = confidence; }
        @Override public String toString() { return text + " (" + String.format(java.util.Locale.ROOT, "%.3f", confidence) + ")"; }
    }

    static Text text(String value, double confidence) { return new Text(value, confidence); }

    private final Context context;
    private final JSONArray rules;

    public LineOcr(Context context) throws Exception {
        this.context = context.getApplicationContext();
        if (!org.opencv.android.OpenCVLoader.initLocal()) throw new IllegalStateException("无法加载 OpenCV");
        try (java.io.InputStream input = context.getAssets().open("oas/catalog.json")) {
            rules = new JSONObject(com.oas.android.MainActivity.readText(input)).getJSONArray("ocr");
        }
    }

    public Text read(Bitmap frame, String id) throws Exception {
        if (frame.getWidth() != 1280 || frame.getHeight() != 720) throw new IllegalArgumentException("OCR 需要 1280×720 原图");
        for (int i = 0; i < rules.length(); i++) {
            JSONObject rule = rules.getJSONObject(i);
            if (!id.equals(rule.getString("id"))) continue;
            JSONArray roi = rule.getJSONArray("roi");
            Bitmap crop = Bitmap.createBitmap(frame, roi.getInt(0), roi.getInt(1), roi.getInt(2), roi.getInt(3));
            try { return readLine(crop); } finally { crop.recycle(); }
        }
        throw new IllegalArgumentException("Unknown OCR rule: " + id);
    }

    public synchronized Text readLine(Bitmap bitmap) throws Exception {
        JSONObject result = new JSONObject(RapidOcr.lineJson(context, bitmap));
        return new Text(result.optString("text", ""), result.optDouble("score", 0));
    }

    @Override public void close() { }
}
