// SPDX-License-Identifier: AGPL-3.0-only
package com.oas.android.vision;

import android.content.Context;
import android.graphics.Bitmap;
import java.util.ArrayList;
import java.util.List;
import org.json.JSONArray;
import org.json.JSONObject;
import org.opencv.core.Point;

/**
 * Text line detector used by the Java task layer.
 *
 * Detection + recognition both run in the engine's RapidOCR (PP-OCRv6), so this class is now a
 * thin adapter: the previous in-Java DB decode and CTC recogniser were tied to the retired
 * v3/v2 models and misread Japanese kana.
 */
public final class TextDetector implements AutoCloseable {
    public static final class Box {
        public final Point[] corners;
        public final LineOcr.Text text;
        Box(Point[] corners, LineOcr.Text text) { this.corners = corners; this.text = text; }
        public int centerX() { return (int) ((corners[0].x + corners[2].x)/2); }
        public int centerY() { return (int) ((corners[0].y + corners[2].y)/2); }
    }

    private final Context context;

    public TextDetector(Context context) { this.context = context.getApplicationContext(); }

    public synchronized List<Box> read(Bitmap image) throws Exception {
        if (Thread.currentThread().isInterrupted()) throw new InterruptedException();
        JSONArray payload = new JSONArray(RapidOcr.boxesJson(context, image));
        List<Box> boxes = new ArrayList<>(payload.length());
        for (int i = 0; i < payload.length(); i++) {
            JSONObject item = payload.getJSONObject(i);
            String text = item.optString("text", "").trim();
            double score = item.optDouble("score", 0);
            // Same acceptance rule the Java decoder used, so callers see no behaviour change.
            if (text.isEmpty() || score < .5) continue;
            JSONArray corners = item.optJSONArray("corners");
            if (corners == null || corners.length() < 4) continue;
            Point[] points = new Point[4];
            for (int c = 0; c < 4; c++) {
                JSONArray point = corners.getJSONArray(c);
                points[c] = new Point(point.getDouble(0), point.getDouble(1));
            }
            boxes.add(new Box(points, LineOcr.text(text, score)));
        }
        return boxes;
    }

    public List<Box> read(Bitmap frame, String ruleId, Context context) throws Exception {
        Roi roi = findRoi(this.context, ruleId);
        Bitmap crop = Bitmap.createBitmap(frame, roi.x, roi.y, roi.width, roi.height);
        try { return read(crop); } finally { crop.recycle(); }
    }

    private static final class Roi { int x, y, width, height; }

    private static Roi findRoi(Context context, String id) throws Exception {
        org.json.JSONArray rules;
        try (java.io.InputStream input = context.getAssets().open("oas/catalog.json")) {
            rules = new JSONObject(com.oas.android.MainActivity.readText(input)).getJSONArray("ocr");
        }
        for (int i = 0; i < rules.length(); i++) {
            JSONObject rule = rules.getJSONObject(i);
            if (!rule.getString("id").equals(id)) continue;
            JSONArray roi = rule.getJSONArray("roi");
            Roi result = new Roi();
            result.x = roi.getInt(0); result.y = roi.getInt(1);
            result.width = roi.getInt(2); result.height = roi.getInt(3);
            return result;
        }
        throw new IllegalArgumentException("OCR rule not found: " + id);
    }

    @Override public void close() { }
}
