/*
 * AsteroidOSSync
 * Copyright (c) 2026 AsteroidOS
 *
 * This program is free software: you can redistribute it and/or modify
 * it under the terms of the GNU General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 */

package org.asteroidos.sync.health;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RectF;
import android.graphics.Shader;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewConfiguration;

import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.NavigableMap;

/**
 * Small dependency-free charts: time line with gradient fill (optionally coloured by zone),
 * labelled bars, min/avg/max range bars and a sleep timeline. Lines and range bars can be
 * scrubbed: touch or drag to read the value under the finger.
 */
public class ChartView extends View {
    private enum Mode { NONE, LINE, BARS, RANGE, SLEEP, STAGES }

    /** Tooltip text for the selected point (row = that point's values; for range bars {min, avg, max}). */
    public interface Tip { String text(long t, double[] row); }

    private static final int AXIS = 0x66FFFFFF, GRID = 0x14FFFFFF;
    private final float dp;
    private final int slop;
    private final Paint stroke = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint fill = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint text = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint grid = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint band = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final DateTimeFormatter hhmm = DateTimeFormatter.ofPattern("HH:mm");
    private final DateTimeFormatter weekday = DateTimeFormatter.ofPattern("EEE");
    private final DateTimeFormatter dayMonth = DateTimeFormatter.ofPattern("d MMM");

    private Mode mode = Mode.NONE;
    private int color = Color.WHITE, color2 = Color.GRAY;
    // line
    private final List<float[]> pts = new ArrayList<>();   // {t - x0, y}, NaN t = gap
    private final List<Long> ptT = new ArrayList<>();      // epoch of each pt (null for gaps)
    private final List<double[]> ptRow = new ArrayList<>();
    private long x0, x1;
    private float yMin, yMax;
    private String unit = "";
    private final List<long[]> bands = new ArrayList<>();
    private boolean dots, elapsed;
    private float[] zoneLo;
    private int[] zoneColor;
    // bars / range bars
    private float[] bars;
    private float[][] ranges;   // {min, avg, max} or null per bucket
    private long[] bucketT;
    private String[] barLabels;
    private int highlight = -1;
    // sleep
    private boolean[] sleep;
    private long sleepStart;
    private byte[] stages;
    private boolean[] stageOff;   // minutes to leave blank (off the wrist)
    static final int C_REM = 0xFF6CCFF6, C_LIGHT = 0xFFC0B6FF, C_DEEP = 0xFF7D6BF5, C_AWAKE = 0xFFFFC46B, C_UNSTAGED = 0xFF4A5060;
    // scrubbing
    private Tip tip;
    private int sel = -1;
    private float downX, downY;
    private boolean dragging;

    public ChartView(Context ctx) {
        super(ctx);
        dp = ctx.getResources().getDisplayMetrics().density;
        slop = ViewConfiguration.get(ctx).getScaledTouchSlop();
        stroke.setStyle(Paint.Style.STROKE);
        stroke.setStrokeWidth(2.2f * dp);
        stroke.setStrokeCap(Paint.Cap.ROUND);
        stroke.setStrokeJoin(Paint.Join.ROUND);
        text.setColor(AXIS);
        text.setTextSize(11 * dp);
        grid.setColor(GRID);
        grid.setStrokeWidth(dp);
        band.setColor(0x22F5A524);
    }

    /**
     * Line of column {@code col} over [from, to) epoch seconds. Gaps longer than {@code gapS}
     * break the line. NaN lo/hi = auto range (padded).
     */
    public ChartView line(NavigableMap<Long, double[]> rows, int col, long from, long to, long gapS,
                          float lo, float hi, String unit, int color) {
        mode = Mode.LINE;
        this.color = color;
        this.unit = unit;
        x0 = from;
        x1 = to;
        pts.clear();
        ptT.clear();
        ptRow.clear();
        sel = -1;
        float mn = Float.MAX_VALUE, mx = -Float.MAX_VALUE;
        long prev = Long.MIN_VALUE;
        for (Map.Entry<Long, double[]> e : rows.entrySet()) {
            double v = e.getValue().length > col ? e.getValue()[col] : Double.NaN;
            if (Double.isNaN(v) || v <= 0 && !unit.equals("mA"))
                continue;
            if (prev != Long.MIN_VALUE && e.getKey() - prev > gapS) {
                pts.add(new float[]{Float.NaN, 0});
                ptT.add(null);
                ptRow.add(null);
            }
            pts.add(new float[]{e.getKey() - from, (float) v});
            ptT.add(e.getKey());
            ptRow.add(e.getValue());
            mn = Math.min(mn, (float) v);
            mx = Math.max(mx, (float) v);
            prev = e.getKey();
        }
        if (mn > mx) { mn = 0; mx = 1; }
        float pad = Math.max(1, (mx - mn) * 0.15f);
        yMin = Float.isNaN(lo) ? mn - pad : lo;
        yMax = Float.isNaN(hi) ? mx + pad : hi;
        dots = pts.size() < 40;
        invalidate();
        return this;
    }

    /** Shaded time spans behind a line (e.g. charging), epoch seconds; each call adds a set in its own colour. */
    public ChartView bands(List<long[]> spans, int argb) {
        for (long[] sp : spans) bands.add(new long[]{sp[0], sp[1], argb});
        invalidate();
        return this;
    }

    /** Colour line segments by zone: value >= lowerBounds[i] uses colors[i] (bounds ascending). */
    public ChartView zones(float[] lowerBounds, int[] colors) {
        zoneLo = lowerBounds;
        zoneColor = colors;
        invalidate();
        return this;
    }

    /** X axis as time since the start (m:ss / h:mm) instead of clock time. */
    public ChartView elapsedAxis() {
        elapsed = true;
        invalidate();
        return this;
    }

    public ChartView scrub(Tip tip) {
        this.tip = tip;
        return this;
    }

    /** Bar start times, passed to the scrub Tip. */
    public ChartView barTimes(long[] t) {
        bucketT = t;
        return this;
    }

    public ChartView bars(float[] values, String[] labels, int highlight, int color) {
        mode = Mode.BARS;
        sel = -1;
        bars = values;
        barLabels = labels;
        this.highlight = highlight;
        this.color = color;
        invalidate();
        return this;
    }

    /** One capsule per bucket from min to max with an average tick; null bucket = no data. */
    public ChartView range(float[][] buckets, long[] bucketStart, String[] labels, float lo, float hi, String unit, int color) {
        mode = Mode.RANGE;
        ranges = buckets;
        bucketT = bucketStart;
        barLabels = labels;
        this.unit = unit;
        this.color = color;
        sel = -1;
        float mn = Float.MAX_VALUE, mx = -Float.MAX_VALUE;
        for (float[] b : buckets)
            if (b != null) { mn = Math.min(mn, b[0]); mx = Math.max(mx, b[2]); }
        if (mn > mx) { mn = 0; mx = 1; }
        float pad = Math.max(1, (mx - mn) * 0.12f);
        yMin = Float.isNaN(lo) ? mn - pad : lo;
        yMax = Float.isNaN(hi) ? mx + pad : hi;
        invalidate();
        return this;
    }

    public ChartView sleep(boolean[] asleep, long start, int asleepColor, int awakeColor) {
        mode = Mode.SLEEP;
        sleep = asleep;
        sleepStart = start;
        color = asleepColor;
        color2 = awakeColor;
        invalidate();
        return this;
    }

    /** Hypnogram: one lane each for awake, REM, light and deep; asleep without a stage is a grey block in the light lane. */
    public ChartView stages(SleepAnalyzer.Night n) {
        mode = Mode.STAGES;
        stages = n.stage;
        stageOff = n.offWrist;
        sleepStart = n.start;
        sel = -1;
        setContentDescription("Sleep stages: REM " + n.remMin + " min, light " + n.lightMin + " min, deep " + n.deepMin + " min, awake " + n.awakeMin + " min");
        invalidate();
        return this;
    }

    static String stageName(int s) {
        return s == SleepAnalyzer.AWAKE ? "Awake" : s == SleepAnalyzer.REM ? "REM" : s == SleepAnalyzer.LIGHT ? "Light"
                : s == SleepAnalyzer.DEEP ? "Deep" : "Asleep";
    }

    private static int stageColor(int s) {
        return s == SleepAnalyzer.AWAKE ? C_AWAKE : s == SleepAnalyzer.REM ? C_REM : s == SleepAnalyzer.LIGHT ? C_LIGHT
                : s == SleepAnalyzer.DEEP ? C_DEEP : C_UNSTAGED;
    }

    private String time(long epoch) {
        return hhmm.format(Instant.ofEpochSecond(epoch).atZone(ZoneId.systemDefault()));
    }

    private String axisTime(long epoch) {
        if (elapsed) {
            long s = epoch - x0;
            return s >= 3600 ? String.format(Locale.US, "%d:%02d h", s / 3600, s % 3600 / 60) : String.format(Locale.US, "%d:%02d", s / 60, s % 60);
        }
        long span = x1 - x0;
        DateTimeFormatter f = span > 10 * 86400 ? dayMonth : span > 2 * 86400 ? weekday : hhmm;
        return f.format(Instant.ofEpochSecond(epoch).atZone(ZoneId.systemDefault()));
    }

    // ---------------------------------------------------------------- touch

    @Override
    public boolean onTouchEvent(MotionEvent e) {
        if (tip == null || mode == Mode.NONE || mode == Mode.SLEEP)
            return super.onTouchEvent(e);
        switch (e.getActionMasked()) {
            case MotionEvent.ACTION_DOWN:
                downX = e.getX();
                downY = e.getY();
                dragging = false;
                return true;
            case MotionEvent.ACTION_MOVE:
                float dx = Math.abs(e.getX() - downX), dy = Math.abs(e.getY() - downY);
                if (!dragging && dx > slop && dx > dy) {
                    dragging = true;
                    getParent().requestDisallowInterceptTouchEvent(true);
                }
                if (!dragging && dy > slop)
                    return false;   // vertical: let the page scroll
                if (dragging)
                    select(e.getX());
                return true;
            case MotionEvent.ACTION_UP:
                if (!dragging)
                    select(e.getX());
                dragging = false;
                return true;
            default:
                dragging = false;
                return true;
        }
    }

    private void select(float x) {
        int best = -1;
        if (mode == Mode.LINE) {
            float left = 2 * dp, w = getWidth() - gutter() - left, span = Math.max(1, x1 - x0), bestD = Float.MAX_VALUE;
            for (int i = 0; i < pts.size(); i++) {
                if (Float.isNaN(pts.get(i)[0])) continue;
                float d = Math.abs(left + w * pts.get(i)[0] / span - x);
                if (d < bestD) { bestD = d; best = i; }
            }
        } else if (mode == Mode.BARS) {
            int i = (int) (x / (getWidth() / (float) bars.length));
            best = i >= 0 && i < bars.length ? i : -1;
        } else if (mode == Mode.STAGES) {
            int i = (int) ((x - stageLeft()) / (getWidth() - stageLeft()) * stages.length);
            best = i >= 0 && i < stages.length && !stageOff[i] ? i : -1;
        } else if (ranges != null && ranges.length > 0) {
            int i = (int) (x / ((getWidth() - gutter()) / ranges.length));
            best = i >= 0 && i < ranges.length && ranges[i] != null ? i : -1;
        }
        if (best != sel) {
            sel = best;
            if (best >= 0) performHapticFeedback(android.view.HapticFeedbackConstants.CLOCK_TICK);
            invalidate();
        }
    }

    // ---------------------------------------------------------------- drawing

    @Override
    protected void onDraw(Canvas c) {
        switch (mode) {
            case LINE: drawLine(c); break;
            case BARS: drawBars(c); break;
            case RANGE: drawRange(c); break;
            case SLEEP: drawSleep(c); break;
            case STAGES: drawStages(c); break;
            default: break;
        }
    }

    /** Right gutter wide enough for the top y label ("124 bpm"). */
    private float gutter() {
        return Math.max(34 * dp, text.measureText(axisNum(yMax) + " " + unit) + 10 * dp);
    }

    /** Axis number: whole units, or 2 decimals for narrow ranges (inHg). */
    private String axisNum(float v) {
        return yMax - yMin < 5 ? String.format(Locale.US, "%.2f", v) : String.valueOf(Math.round(v));
    }

    private int zoneOf(float v) {
        int z = -1;
        if (zoneLo != null)
            for (int i = 0; i < zoneLo.length; i++)
                if (v >= zoneLo[i]) z = i;
        return z;
    }

    private void yAxis(Canvas c, float left, float right, float top, float h) {
        text.setTextAlign(Paint.Align.LEFT);
        text.setColor(AXIS);
        for (int i = 0; i <= 2; i++) {
            float y = top + h * i / 2f;
            c.drawLine(left, y, right, y, grid);
            float v = yMax - (yMax - yMin) * i / 2f;
            c.drawText(axisNum(v) + (i == 0 ? " " + unit : ""), right + 6 * dp, y + 4 * dp, text);
        }
    }

    private void drawLine(Canvas c) {
        final float left = 2 * dp, right = getWidth() - gutter(), top = (tip != null ? 34 : 8) * dp, bottom = getHeight() - 18 * dp;
        final float w = right - left, h = bottom - top;
        final float span = Math.max(1, x1 - x0);
        for (long[] b : bands) {
            float a = left + w * Math.max(0, b[0] - x0) / span, z = left + w * Math.min(span, b[1] - x0) / span;
            band.setColor((int) b[2]);
            if (z > a) c.drawRect(a, top, z, bottom, band);
        }
        if (zoneLo != null) {   // faint zone bands
            for (int i = 0; i < zoneLo.length; i++) {
                float lo = Math.max(yMin, zoneLo[i]), hi = Math.min(yMax, i + 1 < zoneLo.length ? zoneLo[i + 1] : yMax);
                if (hi <= lo || zoneLo[i] <= 0) continue;   // no band for zone 0 (rest)
                fill.setStyle(Paint.Style.FILL);
                fill.setColor((zoneColor[i] & 0x00FFFFFF) | 0x10000000);
                c.drawRect(left, bottom - h * (hi - yMin) / (yMax - yMin), right, bottom - h * (lo - yMin) / (yMax - yMin), fill);
            }
        }
        yAxis(c, left, right, top, h);
        for (int i = 0; i <= 4; i++) {
            float x = left + w * i / 4f;
            text.setTextAlign(i == 0 ? Paint.Align.LEFT : i == 4 ? Paint.Align.RIGHT : Paint.Align.CENTER);
            c.drawText(axisTime(x0 + (long) (span * i / 4f)), x, getHeight() - 3 * dp, text);
        }
        if (pts.isEmpty()) {
            text.setTextAlign(Paint.Align.CENTER);
            c.drawText("No data", left + w / 2, top + h / 2, text);
            return;
        }
        Path line = new Path(), area = new Path();
        boolean pen = false;
        float firstX = 0, lastX = 0, px = 0, py = 0, pv = 0;
        for (float[] p : pts) {
            if (Float.isNaN(p[0])) {
                if (pen) { area.lineTo(lastX, bottom); area.lineTo(firstX, bottom); area.close(); }
                pen = false;
                continue;
            }
            float x = left + w * p[0] / span;
            float y = bottom - h * (Math.max(yMin, Math.min(yMax, p[1])) - yMin) / (yMax - yMin);
            if (!pen) { line.moveTo(x, y); area.moveTo(x, y); firstX = x; pen = true; }
            else {
                line.lineTo(x, y);
                area.lineTo(x, y);
                if (zoneLo != null) {   // zone-coloured segment
                    int z = zoneOf(Math.max(pv, p[1]));
                    stroke.setColor(z >= 0 ? zoneColor[z] : color);
                    c.drawLine(px, py, x, y, stroke);
                }
            }
            px = x; py = y; pv = p[1];
            lastX = x;
        }
        if (pen) { area.lineTo(lastX, bottom); area.lineTo(firstX, bottom); area.close(); }
        fill.setStyle(Paint.Style.FILL);
        fill.setShader(new LinearGradient(0, top, 0, bottom, (color & 0x00FFFFFF) | (zoneLo != null ? 0x30000000 : 0x66000000), color & 0x00FFFFFF, Shader.TileMode.CLAMP));
        c.drawPath(area, fill);
        fill.setShader(null);
        if (zoneLo == null) {
            stroke.setColor(color);
            c.drawPath(line, stroke);
        }
        if (dots) {
            for (float[] p : pts) {
                if (Float.isNaN(p[0])) continue;
                int z = zoneOf(p[1]);
                fill.setColor(z >= 0 ? zoneColor[z] : color);
                c.drawCircle(left + w * p[0] / span, bottom - h * (Math.max(yMin, Math.min(yMax, p[1])) - yMin) / (yMax - yMin), 3 * dp, fill);
            }
        }
        if (sel >= 0 && sel < pts.size() && ptT.get(sel) != null) {
            float[] p = pts.get(sel);
            float x = left + w * p[0] / span, y = bottom - h * (Math.max(yMin, Math.min(yMax, p[1])) - yMin) / (yMax - yMin);
            int z = zoneOf(p[1]);
            marker(c, x, y, top, bottom, z >= 0 ? zoneColor[z] : color, tip.text(ptT.get(sel), ptRow.get(sel)));
        }
    }

    /** Crosshair + dot + rounded tooltip pinned above the plot. */
    private void marker(Canvas c, float x, float y, float top, float bottom, int col, String label) {
        grid.setColor(0x55FFFFFF);
        c.drawLine(x, top, x, bottom, grid);
        grid.setColor(GRID);
        if (!Float.isNaN(y)) {
            fill.setColor(0xFF0D1117);
            c.drawCircle(x, y, 6 * dp, fill);
            fill.setColor(col);
            c.drawCircle(x, y, 4 * dp, fill);
        }
        text.setTextAlign(Paint.Align.LEFT);
        text.setColor(Color.WHITE);
        text.setTextSize(12 * dp);
        float tw = text.measureText(label), pad = 9 * dp, bh = 24 * dp;
        float bx = Math.max(0, Math.min(getWidth() - tw - 2 * pad, x - tw / 2 - pad));
        RectF r = new RectF(bx, top - bh - 6 * dp, bx + tw + 2 * pad, top - 6 * dp);
        fill.setColor(0xFF2A3240);
        c.drawRoundRect(r, bh / 2, bh / 2, fill);
        c.drawText(label, r.left + pad, r.centerY() + 4 * dp, text);
        text.setTextSize(11 * dp);
        text.setColor(AXIS);
    }

    private void drawBars(Canvas c) {
        if (bars == null || bars.length == 0) return;
        final float top = (tip != null ? 34 : 18) * dp, bottom = getHeight() - 20 * dp, h = bottom - top;
        final float slot = getWidth() / (float) bars.length, bw = Math.min(slot * 0.56f, 28 * dp);
        final int highlight = sel >= 0 ? sel : this.highlight;
        float max = 1;
        for (float v : bars) max = Math.max(max, v);
        text.setTextAlign(Paint.Align.CENTER);
        RectF r = new RectF();
        for (int i = 0; i < bars.length; i++) {
            float cx = slot * i + slot / 2, bh = Math.max(3 * dp, h * bars[i] / max);
            r.set(cx - bw / 2, bottom - bh, cx + bw / 2, bottom);
            fill.setStyle(Paint.Style.FILL);
            fill.setColor(i == highlight ? color : (color & 0x00FFFFFF) | 0x55000000);
            c.drawRoundRect(r, bw / 2.5f, bw / 2.5f, fill);
            text.setColor(i == highlight ? Color.WHITE : AXIS);
            if (barLabels != null) c.drawText(barLabels[i], cx, getHeight() - 4 * dp, text);
            if (i == highlight && bars[i] > 0 && sel < 0) c.drawText(compact(bars[i]), cx, bottom - bh - 5 * dp, text);
        }
        text.setColor(AXIS);
        if (sel >= 0 && tip != null && bucketT != null)
            marker(c, slot * sel + slot / 2, Float.NaN, top, bottom, color, tip.text(bucketT[sel], new double[]{bars[sel]}));
    }

    private void drawRange(Canvas c) {
        if (ranges == null || ranges.length == 0) return;
        final float right = getWidth() - gutter(), top = (tip != null ? 34 : 8) * dp, bottom = getHeight() - 18 * dp, h = bottom - top;
        yAxis(c, 0, right, top, h);
        final float slot = right / ranges.length, bw = Math.max(3 * dp, Math.min(slot * 0.5f, 14 * dp));
        RectF r = new RectF();
        text.setTextAlign(Paint.Align.CENTER);
        boolean any = false;
        for (int i = 0; i < ranges.length; i++) {
            float cx = slot * i + slot / 2;
            if (barLabels != null && !barLabels[i].isEmpty()) {
                text.setColor(i == sel ? Color.WHITE : AXIS);
                c.drawText(barLabels[i], cx, getHeight() - 3 * dp, text);
            }
            float[] b = ranges[i];
            if (b == null) continue;
            any = true;
            float yLo = bottom - h * (Math.max(yMin, b[0]) - yMin) / (yMax - yMin);
            float yHi = bottom - h * (Math.min(yMax, b[2]) - yMin) / (yMax - yMin);
            if (yLo - yHi < bw) { float m = (yLo + yHi) / 2; yLo = m + bw / 2; yHi = m - bw / 2; }
            r.set(cx - bw / 2, yHi, cx + bw / 2, yLo);
            fill.setStyle(Paint.Style.FILL);
            fill.setColor(sel < 0 || i == sel ? color : (color & 0x00FFFFFF) | 0x66000000);
            c.drawRoundRect(r, bw / 2, bw / 2, fill);
            float ya = bottom - h * (Math.max(yMin, Math.min(yMax, b[1])) - yMin) / (yMax - yMin);
            fill.setColor(0xCC0D1117);
            c.drawCircle(cx, ya, bw / 4, fill);
        }
        text.setColor(AXIS);
        if (!any) {
            c.drawText("No data", right / 2, top + h / 2, text);
            return;
        }
        if (sel >= 0 && ranges[sel] != null) {
            float[] b = ranges[sel];
            marker(c, slot * sel + slot / 2, Float.NaN, top, bottom, color,
                    tip.text(bucketT[sel], new double[]{b[0], b[1], b[2]}));
        }
    }

    static String compact(float v) {
        return v >= 10000 ? String.format(Locale.US, "%.1fk", v / 1000) : String.valueOf(Math.round(v));
    }

    private float stageLeft() { return text.measureText("Awake") + 8 * dp; }

    private void drawStages(Canvas c) {
        if (stages == null || stages.length == 0) return;
        final float left = stageLeft(), top = (tip != null ? 34 : 4) * dp, bottom = getHeight() - 20 * dp, lane = (bottom - top) / 4;
        final float step = (getWidth() - left) / stages.length;
        text.setTextAlign(Paint.Align.LEFT);
        for (int k = 0; k < 4; k++) {
            float y = top + lane * (k + 0.5f);
            c.drawLine(left, y, getWidth(), y, grid);
            c.drawText(stageName(SleepAnalyzer.AWAKE + k), 0, y + 4 * dp, text);
        }
        fill.setStyle(Paint.Style.FILL);
        RectF r = new RectF();
        for (int i = 0; i < stages.length; ) {
            int j = i;
            while (j < stages.length && stages[j] == stages[i] && stageOff[j] == stageOff[i]) j++;
            if (!stageOff[i]) {
                int k = stages[i] == SleepAnalyzer.UNSTAGED ? 2 : stages[i] - SleepAnalyzer.AWAKE;
                fill.setColor(stageColor(stages[i]));
                r.set(left + i * step, top + lane * k + 2 * dp, Math.max(left + j * step, left + i * step + dp), top + lane * (k + 1) - 2 * dp);
                c.drawRoundRect(r, 2 * dp, 2 * dp, fill);
            }
            i = j;
        }
        c.drawText(time(sleepStart), left, getHeight() - 3 * dp, text);
        text.setTextAlign(Paint.Align.RIGHT);
        c.drawText(time(sleepStart + stages.length * 60L), getWidth(), getHeight() - 3 * dp, text);
        if (sel >= 0 && tip != null)
            marker(c, left + (sel + 0.5f) * step, Float.NaN, top, bottom, 0, tip.text(sleepStart + sel * 60L, new double[]{stages[sel]}));
    }

    private void drawSleep(Canvas c) {
        if (sleep == null || sleep.length == 0) return;
        final float top = 4 * dp, bottom = getHeight() - 20 * dp, mid = top + (bottom - top) * 0.42f;
        final float w = getWidth(), step = w / sleep.length;
        fill.setStyle(Paint.Style.FILL);
        RectF r = new RectF();
        int i = 0;
        while (i < sleep.length) {   // merge runs into rounded blocks
            int j = i;
            while (j < sleep.length && sleep[j] == sleep[i]) j++;
            boolean s = sleep[i];
            fill.setColor(s ? color : color2);
            r.set(i * step, s ? mid : top, j * step, s ? bottom : mid - 2 * dp);
            c.drawRoundRect(r, 4 * dp, 4 * dp, fill);
            i = j;
        }
        text.setTextAlign(Paint.Align.LEFT);
        c.drawText(time(sleepStart), 0, getHeight() - 3 * dp, text);
        text.setTextAlign(Paint.Align.RIGHT);
        c.drawText(time(sleepStart + sleep.length * 60L), w, getHeight() - 3 * dp, text);
    }
}
