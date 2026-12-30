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

import android.app.TimePickerDialog;
import android.content.res.ColorStateList;
import android.graphics.Color;
import android.graphics.Typeface;
import android.os.Bundle;
import android.text.format.DateFormat;
import android.transition.TransitionManager;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.ImageButton;
import android.widget.LinearLayout;
import android.widget.TextView;

import androidx.core.widget.NestedScrollView;

import com.google.android.material.button.MaterialButton;
import com.google.android.material.button.MaterialButtonToggleGroup;
import com.google.android.material.card.MaterialCardView;

import org.asteroidos.sync.R;

import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.time.format.TextStyle;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.NavigableMap;
import java.util.TreeMap;

/** History of one metric (heart rate, battery, SpO2, steps or sleep) by day / week / month, with scrubbable charts. */
public class MetricActivity extends HealthBase {
    public static final String EXTRA_METRIC = "metric";
    public static final String HR = "hr", BATTERY = "battery", SPO2 = "spo2", STEPS = "steps", SLEEP = "sleep", STRESS = "stress";
    private static final int[] SPAN_DAYS = {1, 7, 30};
    private static final String[] SPAN_NAMES = {"Day", "Week", "Month"};

    private final ZoneId zone = ZoneId.systemDefault();
    private final DateTimeFormatter dayFmt = DateTimeFormatter.ofPattern("EEE d MMM", Locale.getDefault());
    private final DateTimeFormatter dayShort = DateTimeFormatter.ofPattern("d MMM", Locale.getDefault());
    private String metric;
    private int span;            // index into SPAN_DAYS
    private LocalDate anchor;    // last day shown
    private LinearLayout content;
    private TextView periodLabel;
    private ImageButton next;
    private MaterialButtonToggleGroup group;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        metric = getIntent().getStringExtra(EXTRA_METRIC);
        if (metric == null) metric = HR;
        span = savedInstanceState != null ? savedInstanceState.getInt("span") : metric.equals(STEPS) ? 1 : 0;
        anchor = savedInstanceState != null ? LocalDate.ofEpochDay(savedInstanceState.getLong("anchor")) : LocalDate.now();

        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(BG);

        LinearLayout header = new LinearLayout(this);
        header.setGravity(Gravity.CENTER_VERTICAL);
        header.setPadding(px(8), px(14), px(12), px(6));
        header.addView(iconButton(R.drawable.ic_health_back, v -> finish()));
        header.addView(text(title(), 26, TEXT, Typeface.create("sans-serif-medium", Typeface.NORMAL)),
                new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        root.addView(header);

        // Day / Week / Month
        group = new MaterialButtonToggleGroup(this);
        group.setSingleSelection(true);
        group.setSelectionRequired(true);
        for (int i = metric.equals(STEPS) ? 1 : 0; i < SPAN_NAMES.length; i++) {   // steps: week / month only
            MaterialButton b = toggleButton(i == 0 && metric.equals(SLEEP) ? "Night" : SPAN_NAMES[i], color());
            b.setTag(i);
            group.addView(b, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
            if (i == span) group.check(b.getId());
        }
        group.addOnButtonCheckedListener((g, id, checked) -> {
            if (!checked) return;
            span = (int) g.findViewById(id).getTag();
            rebuild();
        });
        LinearLayout.LayoutParams gp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        gp.setMargins(px(14), 0, px(14), 0);
        root.addView(group, gp);

        // < period >
        LinearLayout nav = new LinearLayout(this);
        nav.setGravity(Gravity.CENTER_VERTICAL);
        nav.setPadding(px(6), px(2), px(6), 0);
        ImageButton prev = iconButton(R.drawable.ic_health_back, v -> shift(-1));
        next = iconButton(R.drawable.ic_health_back, v -> shift(1));
        next.setRotation(180);
        periodLabel = text("", 16, TEXT, Typeface.create("sans-serif-medium", Typeface.NORMAL));
        periodLabel.setGravity(Gravity.CENTER);
        nav.addView(prev);
        nav.addView(periodLabel, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        nav.addView(next);
        root.addView(nav);

        NestedScrollView scroll = new NestedScrollView(this);
        content = new LinearLayout(this);
        content.setOrientation(LinearLayout.VERTICAL);
        content.setPadding(px(14), px(4), px(14), px(28));
        scroll.addView(content);
        root.addView(scroll, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1));
        setContentView(root);
        rebuild();
    }

    @Override
    protected void onSaveInstanceState(Bundle out) {
        super.onSaveInstanceState(out);
        out.putInt("span", span);
        out.putLong("anchor", anchor.toEpochDay());
    }

    private String title() {
        switch (metric) {
            case BATTERY: return "Battery";
            case SPO2: return "Blood oxygen";
            case STEPS: return "Steps";
            case SLEEP: return "Sleep";
            case STRESS: return "Stress";
            default: return "Heart rate";
        }
    }

    private int color() {
        switch (metric) {
            case BATTERY: return C_BATTERY;
            case SPO2: return C_SPO2;
            case STEPS: return C_STEPS;
            case SLEEP: return C_SLEEP;
            case STRESS: return C_STRESS;
            default: return C_HR;
        }
    }

    private void shift(int dir) {
        LocalDate n = anchor.plusDays((long) dir * SPAN_DAYS[span]);
        if (n.isAfter(LocalDate.now())) n = LocalDate.now();
        anchor = n;
        rebuild();
    }

    private long dayStart(LocalDate d) {
        return d.atStartOfDay(zone).toEpochSecond();
    }

    private ZonedDateTime at(long epoch) {
        return Instant.ofEpochSecond(epoch).atZone(zone);
    }

    private void rebuild() {
        LocalDate first = anchor.minusDays(SPAN_DAYS[span] - 1);
        LocalDate today = LocalDate.now();
        if (span == 0 && metric.equals(SLEEP))
            periodLabel.setText(anchor.equals(today) ? "Last night" : dayShort.format(anchor.minusDays(1)) + " – " + dayShort.format(anchor));
        else if (span == 0)
            periodLabel.setText(anchor.equals(today) ? "Today" : anchor.equals(today.minusDays(1)) ? "Yesterday" : dayFmt.format(anchor));
        else
            periodLabel.setText(dayShort.format(first) + " – " + (anchor.equals(today) ? "today" : dayShort.format(anchor)));
        next.setEnabled(anchor.isBefore(today));
        next.setAlpha(anchor.isBefore(today) ? 1f : 0.25f);
        content.removeAllViews();
        long from = dayStart(first), to = dayStart(anchor.plusDays(1));
        switch (metric) {
            case BATTERY: battery(from, to); break;
            case SPO2: spo2(from, to); break;
            case STRESS: stress(from, to); break;
            case STEPS: steps(first); break;
            case SLEEP: if (span == 0) night(); else sleepTrend(first); break;
            default: heart(from, to); break;
        }
    }

    // ---------------------------------------------------------------- shared

    /** Bucket rows of column 0 into {min, avg, max} per bucket of {@code bucketS} seconds starting at {@code from}. */
    private static float[][] buckets(NavigableMap<Long, double[]> rows, long from, long to, long bucketS) {
        int n = (int) ((to - from + bucketS - 1) / bucketS);
        float[][] out = new float[n][];
        double[] sum = new double[n];
        int[] cnt = new int[n];
        for (Map.Entry<Long, double[]> e : rows.entrySet()) {
            double v = e.getValue()[0];
            if (!(v > 0)) continue;
            int i = (int) ((e.getKey() - from) / bucketS);
            if (i < 0 || i >= n) continue;
            if (out[i] == null) out[i] = new float[]{(float) v, 0, (float) v};
            out[i][0] = Math.min(out[i][0], (float) v);
            out[i][2] = Math.max(out[i][2], (float) v);
            sum[i] += v;
            cnt[i]++;
        }
        for (int i = 0; i < n; i++)
            if (out[i] != null) out[i][1] = (float) (sum[i] / cnt[i]);
        return out;
    }

    private long[] bucketStarts(long from, int n, long bucketS) {
        long[] t = new long[n];
        for (int i = 0; i < n; i++) t[i] = from + i * bucketS;
        return t;
    }

    /** Axis labels for range buckets: weekday at midnight (week of 4 h buckets) or day of month every 5th day. */
    private String[] bucketLabels(long[] starts, long bucketS) {
        String[] l = new String[starts.length];
        for (int i = 0; i < starts.length; i++) {
            ZonedDateTime z = at(starts[i]);
            if (bucketS < 86400) l[i] = z.getHour() == 0 ? z.format(DateTimeFormatter.ofPattern("EEE", Locale.getDefault())) : "";
            else l[i] = (starts.length - 1 - i) % 5 == 0 ? String.valueOf(z.getDayOfMonth()) : "";
        }
        return l;
    }

    private String bucketName(long t, long bucketS) {
        if (bucketS >= 86400) return dayFmt.format(at(t));
        return at(t).format(DateTimeFormatter.ofPattern("EEE HH:mm", Locale.getDefault())) + "–" + clock(t + bucketS);
    }

    private MaterialCardView section(String label) {
        MaterialCardView c = card();
        LinearLayout b = body(c);
        b.addView(label(label, color()));
        content.addView(c, marginBottom(cardParams()));
        return c;
    }

    private LinearLayout bodyOf(MaterialCardView c) {
        return (LinearLayout) c.getChildAt(0);
    }

    private View statsRow(String[][] items) {
        LinearLayout row = new LinearLayout(this);
        for (String[] it : items) row.addView(stat(it[0], it[1]), weight());
        return row;
    }

    private LinearLayout listRow(LinearLayout parent, String title, String sub, String value, int valueColor) {
        LinearLayout row = new LinearLayout(this);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(0, px(9), 0, px(9));
        LinearLayout t = new LinearLayout(this);
        t.setOrientation(LinearLayout.VERTICAL);
        t.addView(text(title, 15, TEXT, null));
        if (sub != null && !sub.isEmpty()) t.addView(text(sub, 12, MUTED, null));
        row.addView(t, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        row.addView(text(value, 15, valueColor, Typeface.create("sans-serif-medium", Typeface.NORMAL)));
        if (parent.getChildCount() > 1) {
            View div = new View(this);
            div.setBackgroundColor(0x14FFFFFF);
            parent.addView(div, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, Math.max(1, px(0.5f))));
        }
        parent.addView(row);
        return row;
    }

    /** Card whose list is hidden until the header is tapped; returns the list container. */
    private LinearLayout collapsible(String label) {
        MaterialCardView c = card();
        LinearLayout b = body(c);
        LinearLayout head = new LinearLayout(this);
        head.setGravity(Gravity.CENTER_VERTICAL);
        head.addView(label(label, color()), new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        TextView chev = text("⌄", 18, MUTED, null);
        head.addView(chev);
        b.addView(head);
        LinearLayout list = new LinearLayout(this);
        list.setOrientation(LinearLayout.VERTICAL);
        list.addView(new View(this));   // so listRow draws a divider above every row
        list.setVisibility(View.GONE);
        b.addView(list);
        c.setRippleColor(ColorStateList.valueOf(0x22FFFFFF));
        c.setOnClickListener(v -> {
            TransitionManager.beginDelayedTransition(content);
            boolean open = list.getVisibility() != View.VISIBLE;
            list.setVisibility(open ? View.VISIBLE : View.GONE);
            chev.setRotation(open ? 180 : 0);
        });
        content.addView(c, marginBottom(cardParams()));
        return list;
    }

    /** Tapping a row shows (and hides) a view built on first tap below it. */
    private void expands(LinearLayout row, java.util.function.Supplier<View> detail) {
        LinearLayout parent = (LinearLayout) row.getParent();
        TextView chev = text("  ⌄", 14, MUTED, null);
        row.addView(chev);
        row.setBackgroundResource(rippleBg());
        View[] d = new View[1];
        row.setOnClickListener(v -> {
            TransitionManager.beginDelayedTransition(content);
            if (d[0] == null) { d[0] = detail.get(); parent.addView(d[0], parent.indexOfChild(row) + 1); }
            else d[0].setVisibility(d[0].getVisibility() == View.VISIBLE ? View.GONE : View.VISIBLE);
            chev.setRotation(d[0].getVisibility() == View.VISIBLE ? 180 : 0);
        });
    }

    private int rippleBg() {
        android.util.TypedValue tv = new android.util.TypedValue();
        getTheme().resolveAttribute(android.R.attr.selectableItemBackground, tv, true);
        return tv.resourceId;
    }

    /** Switch to the single-day (or night) view of {@code d}. */
    private void openDay(LocalDate d) {
        anchor = d;
        if (span == 0) { rebuild(); return; }
        group.check(group.getChildAt(0).getId());
    }

    private void empty(String what) {
        MaterialCardView c = section(title());
        bodyOf(c).addView(text("No " + what + " in this period", 16, TEXT, null));
        bodyOf(c).addView(spaced(text("Sync with the watch or pick another day.", 13, MUTED, null), 4));
    }

    private static String fmt(double v) {
        return String.valueOf(Math.round(v));
    }

    // ---------------------------------------------------------------- heart rate

    /** Median bpm per minute (background log + workout samples), so 1 Hz workouts don't outweigh the rest. */
    private TreeMap<Long, double[]> hrMinutes(long from, long to) {
        TreeMap<Long, List<Double>> m = new TreeMap<>();
        for (Map.Entry<Long, double[]> e : store.hrDetailed(from, to).entrySet())
            if (e.getValue()[0] > 0)
                m.computeIfAbsent(e.getKey() / 60 * 60, k -> new ArrayList<>()).add(e.getValue()[0]);
        TreeMap<Long, double[]> out = new TreeMap<>();
        for (Map.Entry<Long, List<Double>> e : m.entrySet()) {
            List<Double> v = e.getValue();
            v.sort(null);
            out.put(e.getKey(), new double[]{v.get(v.size() / 2)});
        }
        return out;
    }

    private void heart(long from, long to) {
        TreeMap<Long, double[]> mins = hrMinutes(from, to);
        if (mins.isEmpty()) { empty("heart-rate readings"); return; }
        double[] vals = new double[mins.size()];
        int k = 0;
        double sum = 0;
        for (double[] v : mins.values()) { vals[k++] = v[0]; sum += v[0]; }
        Arrays.sort(vals);
        float[] zb = zoneBounds();

        MaterialCardView c = section("Heart rate · " + SPAN_NAMES[span].toLowerCase(Locale.getDefault()));
        LinearLayout b = bodyOf(c);
        LinearLayout hero = new LinearLayout(this);
        hero.setGravity(Gravity.BOTTOM);
        hero.addView(text(fmt(sum / vals.length), 44, TEXT, Typeface.create("sans-serif-light", Typeface.NORMAL)));
        hero.addView(text(" bpm average", 16, MUTED, null), padBottom(px(8)));
        b.addView(hero);
        b.addView(spaced(statsRow(new String[][]{
                {fmt(vals[0]), "lowest"},
                {fmt(vals[vals.length / 10]), "resting"},
                {fmt(vals[vals.length - 1]), "highest"},
                {mins.size() >= 120 ? hours(mins.size() / 60.0) : mins.size() + " min", "measured"}}), 4));

        ChartView chart = new ChartView(this);
        if (span == 0) {
            chart.line(mins, 0, from, to, 1800, Float.NaN, Float.NaN, "bpm", C_HR)
                    .zones(zb, ZONE_COLORS)
                    .scrub((t, row) -> clock(t) + " · " + (int) row[0] + " bpm");
        } else {
            long bs = span == 1 ? 4 * 3600 : 86400;
            float[][] bk = buckets(mins, from, to, bs);
            long[] st = bucketStarts(from, bk.length, bs);
            chart.range(bk, st, bucketLabels(st, bs), Float.NaN, Float.NaN, "bpm", C_HR)
                    .scrub((t, r) -> bucketName(t, bs) + " · " + fmt(r[0]) + "–" + fmt(r[2]) + " · avg " + fmt(r[1]));
        }
        b.addView(chart, chartParams(span == 0 ? 210 : 190));
        b.addView(spaced(text(span == 0 ? "Touch and drag the chart to read any minute." : "Tap a bar for its range.", 12, MUTED, null), 8));

        // time in zones (minutes)
        int[] zs = new int[zb.length];
        for (double[] v : mins.values()) zs[zoneOf(v[0], zb)] += 60;
        MaterialCardView zc = section("Time in zones");
        bodyOf(zc).addView(zoneBars(zs, zb));
        bodyOf(zc).addView(spaced(text("Max HR " + Math.round(maxHr(zb)) + " bpm (220 − age)", 12, MUTED, null), 8));

        hrv(from, to);

        // breakdown: hourly for a day, daily otherwise (newest first)
        // hourly for a day (tap an hour for its minutes), daily otherwise (tap a day to open it); newest first
        LinearLayout lb = collapsible(span == 0 ? "By hour" : "By day");
        long bs = span == 0 ? 3600 : 86400;
        float[][] bk = buckets(mins, from, to, bs);
        for (int i = bk.length - 1; i >= 0; i--) {
            if (bk[i] == null) continue;
            long t = from + i * bs;
            String name = span == 0 ? clock(t) + " – " + clock(t + bs) : dayFmt.format(at(t));
            LinearLayout row = listRow(lb, name, "avg " + fmt(bk[i][1]) + " bpm", fmt(bk[i][0]) + "–" + fmt(bk[i][2]), C_HR);
            if (span == 0) {
                expands(row, () -> {
                    ChartView ch = new ChartView(this).line(mins.subMap(t, true, t + 3600, false), 0, t, t + 3600, 300,
                            Float.NaN, Float.NaN, "bpm", C_HR).zones(zb, ZONE_COLORS)
                            .scrub((tt, rr) -> clock(tt) + " · " + (int) rr[0] + " bpm");
                    ch.setLayoutParams(chartParams(150));
                    return ch;
                });
            } else {
                LocalDate d = at(t).toLocalDate();
                row.setBackgroundResource(rippleBg());
                row.setOnClickListener(v -> openDay(d));
            }
        }
    }

    // ---------------------------------------------------------------- battery

    private static boolean charging(double[] v) {
        return v.length > 1 && (v[1] == HealthStore.ST_CHARGING || v[1] == HealthStore.ST_FULL);
    }

    private void battery(long from, long to) {
        NavigableMap<Long, double[]> rows = store.range("battery", from, to);
        if (rows.isEmpty()) { empty("battery data"); return; }
        double used = 0, gained = 0, disS = 0, maSum = 0;
        int maN = 0;
        Map.Entry<Long, double[]> prev = null;
        List<long[]> bands = new ArrayList<>();
        long cs = -1;
        for (Map.Entry<Long, double[]> e : rows.entrySet()) {
            double[] v = e.getValue();
            if (prev != null && e.getKey() - prev.getKey() < 3600) {
                double d = v[0] - prev.getValue()[0];
                if (!charging(prev.getValue())) {
                    used += Math.max(0, -d);
                    disS += e.getKey() - prev.getKey();
                } else gained += Math.max(0, d);
            }
            if (!charging(v) && v.length > 2) { maSum += Math.abs(v[2]); maN++; }
            if (charging(v) && cs < 0) cs = e.getKey();
            if (!charging(v) && cs >= 0) { bands.add(new long[]{cs, e.getKey()}); cs = -1; }
            prev = e;
        }
        if (cs >= 0) bands.add(new long[]{cs, rows.lastKey()});

        MaterialCardView c = section("Battery · " + SPAN_NAMES[span].toLowerCase(Locale.getDefault()));
        LinearLayout b = bodyOf(c);
        double rate = disS > 1800 ? used / (disS / 3600) : Double.NaN;
        LinearLayout hero = new LinearLayout(this);
        hero.setGravity(Gravity.BOTTOM);
        hero.addView(text(Double.isNaN(rate) ? "—" : String.format(Locale.US, "%.1f", rate), 44, TEXT, Typeface.create("sans-serif-light", Typeface.NORMAL)));
        hero.addView(text(" %/h average drain", 16, MUTED, null), padBottom(px(8)));
        b.addView(hero);
        b.addView(spaced(statsRow(new String[][]{
                {fmt(used) + " %", "used"},
                {fmt(gained) + " %", "charged"},
                {hours(disS / 3600), "on battery"},
                {maN > 0 ? Math.round(maSum / maN) + " mA" : "—", "avg draw"}}), 4));
        ChartView chart = new ChartView(this)
                .line(rows, 0, from, to, 1800, 0, 100, "%", C_BATTERY)
                .bands(bands, 0x223DD6C3)
                .scrub((t, v) -> (span == 0 ? clock(t) : at(t).format(DateTimeFormatter.ofPattern("EEE HH:mm", Locale.getDefault())))
                        + " · " + (int) v[0] + " %" + (charging(v) ? " · charging" : v.length > 2 ? " · " + Math.round(Math.abs(v[2])) + " mA" : ""));
        b.addView(chart, chartParams(200));
        LinearLayout legend = new LinearLayout(this);
        legend.addView(dotLabel("Battery level", C_BATTERY));
        legend.addView(dotLabel("Charging", 0xFF2A7F75));
        b.addView(spaced(legend, 8));

        // sessions: runs of charging / discharging, newest first
        List<Object[]> sessions = new ArrayList<>();   // {start, end, capStart, capEnd, charging, maSum, maN}
        Object[] cur = null;
        for (Map.Entry<Long, double[]> e : rows.entrySet()) {
            double[] v = e.getValue();
            boolean ch = charging(v);
            if (cur == null || (boolean) cur[4] != ch || e.getKey() - (long) cur[1] > 3600) {
                if (cur != null) sessions.add(cur);
                cur = new Object[]{e.getKey(), e.getKey(), v[0], v[0], ch, 0.0, 0};
            }
            cur[1] = e.getKey();
            cur[3] = v[0];
            if (v.length > 2) { cur[5] = (double) cur[5] + Math.abs(v[2]); cur[6] = (int) cur[6] + 1; }
        }
        if (cur != null) sessions.add(cur);
        MaterialCardView lc = section("Sessions");
        LinearLayout lb = bodyOf(lc);
        int shown = 0;
        for (int i = sessions.size() - 1; i >= 0 && shown < 60; i--) {
            Object[] s = sessions.get(i);
            long st = (long) s[0], en = (long) s[1];
            if (en - st < 300) continue;
            boolean ch = (boolean) s[4];
            double a = (double) s[2], z = (double) s[3], h = (en - st) / 3600.0;
            String when = (span == 0 ? "" : dayShort.format(at(st)) + " · ") + clock(st) + " – " + clock(en) + " · " + hours(h);
            String sub = ch ? "Charging" : String.format(Locale.US, "On battery · %.1f %%/h", (a - z) / h)
                    + ((int) s[6] > 0 ? " · " + Math.round((double) s[5] / (int) s[6]) + " mA" : "");
            listRow(lb, when, sub, fmt(a) + " → " + fmt(z) + " %", ch ? C_STEPS : C_BATTERY);
            shown++;
        }
        if (shown == 0) lb.addView(text("No sessions longer than 5 minutes", 14, MUTED, null));
    }

    // ---------------------------------------------------------------- SpO2

    private void spo2(long from, long to) {
        NavigableMap<Long, double[]> rows = store.range("spo2", from, to);
        if (rows.isEmpty()) { empty("blood-oxygen readings"); return; }
        double sum = 0, lo = 101, hi = 0;
        for (double[] v : rows.values()) { sum += v[0]; lo = Math.min(lo, v[0]); hi = Math.max(hi, v[0]); }
        MaterialCardView c = section("Blood oxygen · " + SPAN_NAMES[span].toLowerCase(Locale.getDefault()));
        LinearLayout b = bodyOf(c);
        LinearLayout hero = new LinearLayout(this);
        hero.setGravity(Gravity.BOTTOM);
        hero.addView(text(fmt(sum / rows.size()), 44, TEXT, Typeface.create("sans-serif-light", Typeface.NORMAL)));
        hero.addView(text(" % average", 16, MUTED, null), padBottom(px(8)));
        b.addView(hero);
        b.addView(spaced(statsRow(new String[][]{
                {fmt(lo) + " %", "lowest"},
                {fmt(hi) + " %", "highest"},
                {String.valueOf(rows.size()), "readings"}}), 4));
        ChartView chart = new ChartView(this);
        if (span == 0) {
            chart.line(rows, 0, from, to, 3 * 3600, 85, 100, "%", C_SPO2)
                    .scrub((t, v) -> clock(t) + " · " + (int) v[0] + " %");
        } else {
            float[][] bk = buckets(rows, from, to, 86400);
            long[] st = bucketStarts(from, bk.length, 86400);
            chart.range(bk, st, bucketLabels(st, 86400), 85, 100, "%", C_SPO2)
                    .scrub((t, r) -> dayFmt.format(at(t)) + " · " + fmt(r[0]) + "–" + fmt(r[2]) + " %");
        }
        b.addView(chart, chartParams(190));
        b.addView(spaced(text("Readings below 90 % while resting are worth a closer look; single low readings are often a loose strap.", 12, MUTED, null), 8));

        MaterialCardView lc = section("Readings");
        LinearLayout lb = bodyOf(lc);
        int shown = 0;
        for (Map.Entry<Long, double[]> e : rows.descendingMap().entrySet()) {
            if (shown++ >= 100) break;
            int v = (int) e.getValue()[0];
            listRow(lb, (span == 0 ? "" : dayFmt.format(at(e.getKey())) + ", ") + clock(e.getKey()), null, v + " %",
                    v < 90 ? C_HR : v < 94 ? C_BATTERY : C_SPO2);
        }
    }

    // ---------------------------------------------------------------- HRV + stress

    /** Line for a day, daily min/avg/max otherwise, of one one-column series. */
    private ChartView trend(TreeMap<Long, double[]> s, long from, long to, float lo, float hi, String unit, int color) {
        ChartView chart = new ChartView(this);
        if (span == 0)
            return chart.line(s, 0, from, to, 3 * 3600, lo, hi, unit, color).scrub((t, v) -> clock(t) + " · " + fmt(v[0]) + " " + unit);
        float[][] bk = buckets(s, from, to, 86400);
        long[] st = bucketStarts(from, bk.length, 86400);
        return chart.range(bk, st, bucketLabels(st, 86400), lo, hi, unit, color)
                .scrub((t, r) -> dayFmt.format(at(t)) + " · " + fmt(r[0]) + "–" + fmt(r[2]) + " " + unit);
    }

    private static double avg(TreeMap<Long, double[]> s) {
        double sum = 0;
        for (double[] v : s.values()) sum += v[0];
        return s.isEmpty() ? Double.NaN : sum / s.size();
    }

    /** HRV section of the heart-rate page: RMSSD / SDNN from the watch's resting HRV windows. */
    private void hrv(long from, long to) {
        NavigableMap<Long, double[]> rows = store.range("hrv", from, to);
        if (rows.isEmpty()) return;
        TreeMap<Long, double[]> rmssd = column(rows, HealthStore.HRV_RMSSD), sdnn = column(rows, HealthStore.HRV_SDNN);
        TreeMap<Long, double[]> bpm = column(rows, HealthStore.HRV_BPM);
        MaterialCardView c = section("Heart rate variability");
        LinearLayout b = bodyOf(c);
        LinearLayout hero = new LinearLayout(this);
        hero.setGravity(Gravity.BOTTOM);
        hero.addView(text(fmt(avg(rmssd)), 44, TEXT, Typeface.create("sans-serif-light", Typeface.NORMAL)));
        hero.addView(text(" ms RMSSD average", 16, MUTED, null), padBottom(px(8)));
        b.addView(hero);
        int flags = 0;
        for (double[] v : rows.values()) if (v.length > HealthStore.HRV_ARR && v[HealthStore.HRV_ARR] > 0) flags++;
        b.addView(spaced(statsRow(new String[][]{
                {fmt(avg(sdnn)) + " ms", "SDNN"},
                {fmt(avg(bpm)), "resting bpm"},
                {String.valueOf(rows.size()), "readings"}}), 4));
        b.addView(trend(rmssd, from, to, 0, Float.NaN, "ms", C_HR), chartParams(170));
        b.addView(spaced(text("Measured from 50 beat-to-beat intervals while you're still (hourly at :30). Higher RMSSD = more "
                + "recovered; compare against your own trend, not other people."
                + (flags > 0 ? " Irregular-rhythm flag in " + flags + " reading" + (flags == 1 ? "" : "s") + ": a screening hint only, not a diagnosis." : ""),
                12, MUTED, null), 8));
    }

    private void stress(long from, long to) {
        NavigableMap<Long, double[]> rows = store.range("hrv", from, to);
        TreeMap<Long, double[]> s = column(rows, HealthStore.HRV_STRESS);
        if (s.isEmpty()) { empty("stress readings"); return; }
        double a = avg(s), lo = 101, hi = 0;
        for (double[] v : s.values()) { lo = Math.min(lo, v[0]); hi = Math.max(hi, v[0]); }
        MaterialCardView c = section("Stress · " + SPAN_NAMES[span].toLowerCase(Locale.getDefault()));
        LinearLayout b = bodyOf(c);
        LinearLayout hero = new LinearLayout(this);
        hero.setGravity(Gravity.BOTTOM);
        hero.addView(text(fmt(a), 44, TEXT, Typeface.create("sans-serif-light", Typeface.NORMAL)));
        hero.addView(text(" average · " + stressName(a), 16, MUTED, null), padBottom(px(8)));
        b.addView(hero);
        b.addView(spaced(statsRow(new String[][]{{fmt(lo), "lowest"}, {fmt(hi), "highest"}, {String.valueOf(s.size()), "readings"}}), 4));
        b.addView(trend(s, from, to, 0, 100, "", C_STRESS), chartParams(190));
        // time share per level
        int[] n = new int[4];
        for (double[] v : s.values()) n[v[0] < 26 ? 0 : v[0] < 51 ? 1 : v[0] < 76 ? 2 : 3]++;
        String[] names = {"Relaxed", "Normal", "Elevated", "High"};
        double[] mids = {10, 40, 60, 90};
        LinearLayout lv = new LinearLayout(this);
        for (int i = 0; i < 4; i++) lv.addView(stat(Math.round(n[i] * 100f / s.size()) + " %", names[i]), weight());
        b.addView(spaced(lv, 12));
        for (int i = 0; i < 4; i++) ((TextView) ((LinearLayout) lv.getChildAt(i)).getChildAt(0)).setTextColor(stressColor(mids[i]));
        b.addView(spaced(text("Stock Mobvoi stress index (0–100) from heart rate variability while you're still: "
                + "0–25 relaxed, 26–50 normal, 51–75 elevated, 76–100 high.", 12, MUTED, null), 8));

        Map.Entry<Long, double[]> last = rows.lastEntry();
        double[] l = last.getValue();
        if (l.length > HealthStore.HRV_PHY && l[HealthStore.HRV_PSY] >= 0) {
            MaterialCardView dc = section("Latest reading · " + clock(last.getKey()));
            bodyOf(dc).addView(statsRow(new String[][]{
                    {fmt(l[HealthStore.HRV_PSY]), "mental"},
                    {fmt(l[HealthStore.HRV_PHY]), "physical"},
                    {String.format(Locale.US, "%.2f", l[HealthStore.HRV_ANS]), "ANS balance"},
                    {fmt(l[HealthStore.HRV_BPM]), "bpm"}}));
            bodyOf(dc).addView(spaced(text("Mental / physical stress and autonomic balance as reported by the stock algorithm.", 12, MUTED, null), 8));
        }

        MaterialCardView lc = section("Readings");
        LinearLayout lb = bodyOf(lc);
        int shown = 0;
        for (Map.Entry<Long, double[]> e : rows.descendingMap().entrySet()) {
            double v = e.getValue().length > HealthStore.HRV_STRESS ? e.getValue()[HealthStore.HRV_STRESS] : Double.NaN;
            if (!(v >= 0)) continue;
            if (shown++ >= 100) break;
            listRow(lb, (span == 0 ? "" : dayFmt.format(at(e.getKey())) + ", ") + clock(e.getKey()),
                    stressName(v) + " · RMSSD " + fmt(e.getValue()[HealthStore.HRV_RMSSD]) + " ms", fmt(v), stressColor(v));
        }
    }

    // ---------------------------------------------------------------- steps

    private int stepsOn(LocalDate d) {
        double max = 0;
        for (double[] v : store.range("steps", dayStart(d), dayStart(d.plusDays(1))).values()) max = Math.max(max, v[0]);
        return (int) max;
    }

    private static String num(long v) {
        return String.format(Locale.getDefault(), "%,d", v);
    }

    private void steps(LocalDate first) {
        int n = SPAN_DAYS[span];
        float[] v = new float[n];
        String[] l = new String[n];
        long[] t = new long[n];
        long total = 0;
        int best = 0, days = 0;
        for (int i = 0; i < n; i++) {
            LocalDate d = first.plusDays(i);
            v[i] = stepsOn(d);
            t[i] = dayStart(d);
            total += (long) v[i];
            if (v[i] > 0) days++;
            if (v[i] > v[best]) best = i;
            l[i] = n <= 7 ? d.getDayOfWeek().getDisplayName(TextStyle.SHORT, Locale.getDefault())
                    : (n - 1 - i) % 5 == 0 ? String.valueOf(d.getDayOfMonth()) : "";
        }
        if (total == 0) { empty("steps"); return; }
        MaterialCardView c = section("Steps · " + SPAN_NAMES[span].toLowerCase(Locale.getDefault()));
        LinearLayout b = bodyOf(c);
        LinearLayout hero = new LinearLayout(this);
        hero.setGravity(Gravity.BOTTOM);
        hero.addView(text(num(total / Math.max(1, days)), 44, TEXT, Typeface.create("sans-serif-light", Typeface.NORMAL)));
        hero.addView(text(" daily average", 16, MUTED, null), padBottom(px(8)));
        b.addView(hero);
        b.addView(spaced(statsRow(new String[][]{
                {num(total), "total"},
                {num((long) v[best]), "best · " + first.plusDays(best).getDayOfWeek().getDisplayName(TextStyle.SHORT, Locale.getDefault())},
                {days + "/" + n, "days walked"}}), 4));
        b.addView(new ChartView(this).bars(v, l, n - 1, C_STEPS).barTimes(t)
                .scrub((tt, r) -> dayFmt.format(at(tt)) + " · " + num((long) r[0])), chartParams(190));
        LinearLayout lb = bodyOf(section("By day"));
        for (int i = n - 1; i >= 0; i--)
            if (v[i] > 0) listRow(lb, dayFmt.format(first.plusDays(i)), null, num((long) v[i]), C_STEPS);
    }

    // ---------------------------------------------------------------- sleep

    private static final int C_AWAKE = 0xFFFFC46B;

    private static String hm(int min) {
        return min >= 60 ? min / 60 + "h " + String.format(Locale.US, "%02d", min % 60) + "m" : min + " min";
    }

    /** Awake runs of >= 3 min inside the night as {start, end} epoch s. */
    private static List<long[]> awakeSpells(SleepAnalyzer.Night n) {
        List<long[]> out = new ArrayList<>();
        int i = 0;
        while (i < n.asleep.length) {
            int j = i;
            while (j < n.asleep.length && n.asleep[j] == n.asleep[i] && n.offWrist[j] == n.offWrist[i]) j++;
            if (!n.asleep[i] && j - i >= 3 && !n.offWrist[i]) out.add(new long[]{n.start + i * 60L, n.start + j * 60L});
            i = j;
        }
        return out;
    }

    /** Minutes after 18:00 of the evening before (for averaging bed/wake times across midnight). */
    private long eveningMin(long epoch, LocalDate morning) {
        return (epoch - morning.minusDays(1).atTime(18, 0).atZone(zone).toEpochSecond()) / 60;
    }

    private String eveningClock(double min) {
        return java.time.LocalTime.of(18, 0).plusMinutes(Math.round(min)).format(DateTimeFormatter.ofPattern("HH:mm"));
    }

    /** Ask for a clock time, mapped onto the night ending on {@code anchor} (afternoon/evening = the day before). */
    private void pickTime(String title, long current, int pivotHour, java.util.function.LongConsumer done) {
        ZonedDateTime z = at(current);
        boolean h24 = DateFormat.is24HourFormat(this);
        TimePickerDialog d = new TimePickerDialog(this, (v, h, m) -> {
            LocalDate day = h >= pivotHour ? anchor.minusDays(1) : anchor;
            long t = day.atTime(h, m).atZone(zone).toEpochSecond();
            if (!h24) {
                // 12-h picker keeps the AM/PM of the old value: setting 23:45 to "12:15" gave 12:15 PM = noon the day
                // before (12-04: 20 h 50 m in bed). Take the other half of the day when it is much closer to the old time.
                int h2 = (h + 12) % 24;
                long t2 = (h2 >= pivotHour ? anchor.minusDays(1) : anchor).atTime(h2, m).atZone(zone).toEpochSecond();
                if (Math.abs(t2 - current) + 3600 < Math.abs(t - current)) t = t2;
            }
            done.accept(t);
        }, z.getHour(), z.getMinute(), h24);
        d.setTitle(title);
        d.show();
    }

    private void editNight(long start, long end) {
        if (end - start < 15 * 60 || end - start > 18 * 3600) {
            android.widget.Toast.makeText(this, "That gives " + hm((int) ((end - start) / 60)) + " in bed; check AM/PM", android.widget.Toast.LENGTH_LONG).show();
            return;
        }
        store.setSleepEdit(anchor, new long[]{start, end});
        rebuild();
    }

    /** Training labels for a future sleep model: are the times right, wake-ups, how it felt. */
    private void labelCard(SleepAnalyzer.Night n) {
        org.json.JSONObject l = store.sleepLabel(anchor);
        LinearLayout b = bodyOf(section("Label this night"));
        b.addView(text("Helps train a better sleep model. Correct the times above first if they're off.", 13, MUTED, null));
        b.addView(spaced(text("Bed and wake times right?", 14, TEXT, null), 10));
        b.addView(choiceRow(new String[]{"Yes", "No"}, l == null || !l.has("ok") ? -1 : 1 - l.optInt("ok"),
                i -> store.setSleepLabel(anchor, "ok", 1 - i)), topMargin(4));
        b.addView(spaced(text("Times you woke up in the night", 14, TEXT, null), 10));
        b.addView(choiceRow(new String[]{"0", "1", "2", "3+"}, l == null ? -1 : l.optInt("wakes", -1),
                i -> store.setSleepLabel(anchor, "wakes", i)), topMargin(4));
        b.addView(spaced(text("How did you sleep? (1 = badly, 5 = great)", 14, TEXT, null), 10));
        b.addView(choiceRow(new String[]{"1", "2", "3", "4", "5"}, l == null ? -1 : l.optInt("quality", 0) - 1,
                i -> store.setSleepLabel(anchor, "quality", i + 1)), topMargin(4));
        MaterialButton export = toggleButton("Export sleep labels", C_SLEEP);
        export.setOnClickListener(v -> startActivity(android.content.Intent.createChooser(
                new android.content.Intent(android.content.Intent.ACTION_SEND).setType("application/json")
                        .putExtra(android.content.Intent.EXTRA_SUBJECT, "sleep-labels.json")
                        .putExtra(android.content.Intent.EXTRA_TEXT, store.sleepLabelsJson()), "Export sleep labels")));
        b.addView(export, topMargin(12));
        MaterialButton raw = toggleButton("Export all raw data (JSON)", C_SLEEP);
        raw.setOnClickListener(v -> exportRaw());
        b.addView(raw, topMargin(6));
    }

    /** A row of toggle buttons; the chosen one is filled. */
    private LinearLayout choiceRow(String[] labels, int selected, java.util.function.IntConsumer pick) {
        LinearLayout row = new LinearLayout(this);
        for (int i = 0; i < labels.length; i++) {
            final int k = i;
            MaterialButton btn = toggleButton(labels[i], C_SLEEP);
            if (i == selected) {
                btn.setBackgroundTintList(android.content.res.ColorStateList.valueOf(C_SLEEP));
                btn.setTextColor(0xFF000000);
            }
            btn.setOnClickListener(v -> { pick.accept(k); rebuild(); });
            if (i > 0) row.addView(new View(this), new LinearLayout.LayoutParams(px(6), 1));
            row.addView(btn, weight());
        }
        return row;
    }

    private void night() {
        SleepAnalyzer.Night n = SleepAnalyzer.analyze(store, anchor, zone);
        if (n == null || n.offWristNight) {
            MaterialCardView c = section("Sleep");
            LinearLayout b = bodyOf(c);
            b.addView(text(n != null ? "Watch off wrist — no sleep data" : "No sleep detected this night", 16, TEXT, null));
            b.addView(spaced(text("Sleep is worked out from wrist movement. If you slept with the watch on, enter the times and the night is analysed between them.", 13, MUTED, null), 4));
            MaterialButton add = toggleButton("Enter bed and wake time", C_SLEEP);
            add.setOnClickListener(v -> pickTime("Went to bed", anchor.minusDays(1).atTime(23, 0).atZone(zone).toEpochSecond(), 12,
                    s -> pickTime("Woke up", anchor.atTime(7, 0).atZone(zone).toEpochSecond(), 18, e -> editNight(s, e))));
            b.addView(add, topMargin(12));
            return;
        }
        int bed = n.asleep.length, worn = Math.max(1, n.edited ? bed : bed - n.offWristMin);
        float[] zb = zoneBounds();
        List<long[]> awake = awakeSpells(n);

        // --- summary
        MaterialCardView c = section("Sleep");
        LinearLayout b = bodyOf(c);
        LinearLayout hero = new LinearLayout(this);
        hero.setGravity(Gravity.BOTTOM);
        hero.addView(text(n.asleepMin / 60 + "", 44, TEXT, Typeface.create("sans-serif-light", Typeface.NORMAL)));
        hero.addView(text("h ", 18, MUTED, null), padBottom(px(8)));
        hero.addView(text(String.format(Locale.US, "%02d", n.asleepMin % 60), 44, TEXT, Typeface.create("sans-serif-light", Typeface.NORMAL)));
        hero.addView(text("m asleep", 18, MUTED, null), padBottom(px(8)));
        b.addView(hero);
        b.addView(text(clock(n.start) + " – " + clock(n.end) + (n.edited ? " · adjusted by you" : "")
                + (n.offWristMin > 0 ? (n.edited ? " · manual, watch off wrist " : " · off wrist ") + hm(n.offWristMin) : ""), 14, MUTED, null));
        b.addView(spaced(statsRow(new String[][]{
                {hm(worn), "in bed"},
                {hm(n.awakeMin), "awake"},
                {Math.round(100.0 * n.asleepMin / worn) + " %", "efficiency"}}), 12));
        b.addView(spaced(statsRow(new String[][]{
                {hm(n.latencyMin), "to fall asleep"},
                {String.valueOf(n.wakeups), n.wakeups == 1 ? "wake-up" : "wake-ups"},
                {hm(n.longestMin), "longest stretch"}}), 10));
        if (n.hasStages()) {
            b.addView(new ChartView(this).stages(n).scrub((t, r) -> clock(t) + " · " + ChartView.stageName((int) r[0])), chartParams(170));
            int un = n.asleepMin - n.stagedMin();
            stageRow(b, "REM", n.remMin, n.stagedMin(), ChartView.C_REM);
            stageRow(b, "Light", n.lightMin, n.stagedMin(), ChartView.C_LIGHT);
            stageRow(b, "Deep", n.deepMin, n.stagedMin(), ChartView.C_DEEP);
            if (un > 0) listRow(b, "Asleep, no stage", null, hm(un), MUTED);
            b.addView(spaced(text("Stages are the watch's own rough guess, mostly from how still you lie. Trust the time asleep more than the stages.", 12, MUTED, null), 6));
        } else {
            b.addView(new ChartView(this).sleep(n.asleep, n.start, C_SLEEP, C_AWAKE), chartParams(80));
            LinearLayout legend = new LinearLayout(this);
            legend.addView(dotLabel("Asleep", C_SLEEP));
            legend.addView(dotLabel("Awake", C_AWAKE));
            b.addView(spaced(legend, 6));
        }

        // adjust
        LinearLayout adj = new LinearLayout(this);
        MaterialButton bedB = toggleButton("Bedtime " + clock(n.start), C_SLEEP);
        bedB.setOnClickListener(v -> pickTime("Went to bed", n.start, 12, s -> editNight(s, n.end)));
        MaterialButton wakeB = toggleButton("Woke " + clock(n.end), C_SLEEP);
        wakeB.setOnClickListener(v -> pickTime("Woke up", n.end, 18, e -> editNight(n.start, e)));
        adj.addView(bedB, weight());
        adj.addView(new View(this), new LinearLayout.LayoutParams(px(8), 1));
        adj.addView(wakeB, weight());
        b.addView(adj, topMargin(12));
        if (n.edited) {
            MaterialButton reset = toggleButton("Use detected times", C_SLEEP);
            reset.setOnClickListener(v -> { store.setSleepEdit(anchor, null); rebuild(); });
            b.addView(reset);
        }
        b.addView(spaced(text("Times are estimated from wrist movement; tap to correct them. Everything below is recalculated.", 12, MUTED, null), 6));
        labelCard(n);

        // --- heart rate while asleep
        long pad = 30 * 60;
        TreeMap<Long, double[]> hr = hrMinutes(n.start - pad, n.end + pad);
        NavigableMap<Long, double[]> inBed = hr.subMap(n.start, true, n.end, false);
        MaterialCardView hc = section("Heart rate while asleep");
        LinearLayout hb = bodyOf(hc);
        if (inBed.isEmpty()) {
            hb.addView(text("No heart-rate readings this night", 15, TEXT, null));
        } else {
            double[] vals = inBed.values().stream().mapToDouble(r -> r[0]).sorted().toArray();
            double sum = 0;
            for (double x : vals) sum += x;
            LinearLayout hh = new LinearLayout(this);
            hh.setGravity(Gravity.BOTTOM);
            hh.addView(text(fmt(sum / vals.length), 40, TEXT, Typeface.create("sans-serif-light", Typeface.NORMAL)));
            hh.addView(text(" bpm average", 16, MUTED, null), padBottom(px(7)));
            hb.addView(hh);
            hb.addView(spaced(statsRow(new String[][]{
                    {fmt(vals[0]), "lowest"},
                    {fmt(vals[vals.length / 10]), "resting"},
                    {fmt(vals[vals.length - 1]), "highest"},
                    {hm(vals.length), "measured"}}), 4));
            hb.addView(new ChartView(this).line(hr, 0, n.start - pad, n.end + pad, 600, Float.NaN, Float.NaN, "bpm", C_HR)
                    .bands(awake, 0x26FFC46B)
                    .bands(java.util.Arrays.asList(new long[]{n.start - pad, n.start}, new long[]{n.end, n.end + pad}), 0x14FFFFFF)
                    .scrub((t, r) -> clock(t) + " · " + (int) r[0] + " bpm" + (t < n.start || t >= n.end ? " · out of bed"
                            : n.asleep[(int) Math.min(bed - 1, (t - n.start) / 60)] ? " · " + (n.hasStages() ? ChartView.stageName(n.stage[(int) Math.min(bed - 1, (t - n.start) / 60)]).toLowerCase(Locale.US) : "asleep") : " · awake")), chartParams(210));
            LinearLayout hl = new LinearLayout(this);
            hl.addView(dotLabel("Awake", 0xFF8A6A3A));
            hl.addView(dotLabel("Before / after", 0xFF3A3F47));
            hb.addView(spaced(hl, 8));
            int[] zs = new int[zb.length];
            for (double[] r : inBed.values()) zs[zoneOf(r[0], zb)] += 60;
            if (zs[0] < vals.length * 60) {   // only worth showing when not all rest
                hb.addView(spaced(text("Time in zones", 13, MUTED, null), 12));
                hb.addView(zoneBars(zs, zb));
            }
        }

        // --- movement
        NavigableMap<Long, double[]> act = store.range("activity", n.start, n.end);
        if (!act.isEmpty()) {
            MaterialCardView mc = section("Movement");
            LinearLayout mb = bodyOf(mc);
            int restless = 0;
            for (double x : n.activity) if (x >= 1000) restless++;
            mb.addView(statsRow(new String[][]{
                    {hm(restless), "restless"},
                    {hm(worn - restless), "still"},
                    {awake.size() + "", awake.size() == 1 ? "awake spell" : "awake spells"}}));
            int nb = (bed + 4) / 5;   // 5-minute bars, mean movement
            float[] mv = new float[nb];
            long[] mt = new long[nb];
            String[] ml = new String[nb];
            for (int i = 0; i < nb; i++) {
                double sum = 0;
                int k = 0;
                for (int j = i * 5; j < Math.min(bed, i * 5 + 5); j++) if (n.activity[j] >= 0) { sum += n.activity[j]; k++; }
                mv[i] = k > 0 ? (float) (sum / k) : 0;
                mt[i] = n.start + i * 300L;
                ZonedDateTime z = at(mt[i]);
                ml[i] = z.getMinute() < 5 && z.getHour() % 2 == 0 ? String.valueOf(z.getHour()) : "";
            }
            mb.addView(new ChartView(this).bars(mv, ml, -1, C_SLEEP).barTimes(mt)
                    .scrub((t, r) -> clock(t) + "–" + clock(t + 300) + " · " + (r[0] < 1000 ? "still" : r[0] < 5000 ? "some movement" : "moving")),
                    chartParams(150));
            mb.addView(spaced(text("Wrist movement per 5 minutes. Mostly-still stretches count as sleep.", 12, MUTED, null), 8));
        }

        // --- awake periods
        LinearLayout al = collapsible("Awake periods · " + awake.size());
        if (awake.isEmpty()) al.addView(spaced(text("No awake spells of 3 minutes or more", 14, MUTED, null), 6));
        for (long[] w : awake)
            listRow(al, clock(w[0]) + " – " + clock(w[1]), null, hm((int) ((w[1] - w[0]) / 60)), C_AWAKE);

        // --- blood oxygen
        NavigableMap<Long, double[]> ox = store.range("spo2", n.start, n.end);
        if (!ox.isEmpty()) {
            double sum = 0, lo = 101;
            for (double[] r : ox.values()) { sum += r[0]; lo = Math.min(lo, r[0]); }
            LinearLayout ob = bodyOf(section("Blood oxygen while asleep"));
            ob.addView(statsRow(new String[][]{{fmt(sum / ox.size()) + " %", "average"}, {fmt(lo) + " %", "lowest"}, {ox.size() + "", "readings"}}));
            for (Map.Entry<Long, double[]> e : ox.entrySet()) {
                int v = (int) e.getValue()[0];
                listRow(ob, clock(e.getKey()), null, v + " %", v < 90 ? C_HR : v < 94 ? C_BATTERY : C_SPO2);
            }
        }

        // --- vs the previous 7 nights
        int cnt = 0;
        double asl = 0, bedT = 0, wakeT = 0, hrs = 0;
        int hrN = 0;
        for (int i = 1; i <= 7; i++) {
            LocalDate d = anchor.minusDays(i);
            SleepAnalyzer.Night o = SleepAnalyzer.forDate(store, d, zone);
            if (o == null) continue;
            cnt++;
            asl += o.asleepMin;
            bedT += eveningMin(o.start, d);
            wakeT += eveningMin(o.end, d);
            if (o.avgHr > 0) { hrs += o.avgHr; hrN++; }
        }
        if (cnt > 0) {
            LinearLayout cb = bodyOf(section("Compared with the 7 nights before"));
            int diff = (int) Math.round(n.asleepMin - asl / cnt);
            listRow(cb, "Asleep", "average " + hm((int) Math.round(asl / cnt)), (diff >= 0 ? "+" : "−") + hm(Math.abs(diff)), diff >= 0 ? C_STEPS : C_AWAKE);
            listRow(cb, "Bedtime", "average " + eveningClock(bedT / cnt), clock(n.start), TEXT);
            listRow(cb, "Wake time", "average " + eveningClock(wakeT / cnt), clock(n.end), TEXT);
            if (hrN > 0 && n.avgHr > 0)
                listRow(cb, "Average heart rate", "average " + Math.round(hrs / hrN) + " bpm", n.avgHr + " bpm", C_HR);
        }
    }

    private void stageRow(LinearLayout b, String name, int min, int staged, int color) {
        listRow(b, name, Math.round(100f * min / staged) + " % of staged sleep", hm(min), color);
    }

    private void sleepTrend(LocalDate first) {
        int days = SPAN_DAYS[span];
        float[] v = new float[days];
        String[] l = new String[days];
        long[] t = new long[days];
        SleepAnalyzer.Night[] nights = new SleepAnalyzer.Night[days];
        int cnt = 0, hrN = 0, effSum = 0, stN = 0, rem = 0, light = 0, deep = 0;
        double asl = 0, bedT = 0, wakeT = 0, hrs = 0;
        for (int i = 0; i < days; i++) {
            LocalDate d = first.plusDays(i);
            SleepAnalyzer.Night n = nights[i] = SleepAnalyzer.forDate(store, d, zone);
            t[i] = dayStart(d);
            l[i] = days <= 7 ? d.getDayOfWeek().getDisplayName(TextStyle.SHORT, Locale.getDefault())
                    : (days - 1 - i) % 5 == 0 ? String.valueOf(d.getDayOfMonth()) : "";
            if (n == null) continue;
            v[i] = n.asleepMin / 60f;
            cnt++;
            asl += n.asleepMin;
            bedT += eveningMin(n.start, d);
            wakeT += eveningMin(n.end, d);
            effSum += Math.round(100f * n.asleepMin / Math.max(1, n.asleep.length - (n.edited ? 0 : n.offWristMin)));
            if (n.avgHr > 0) { hrs += n.avgHr; hrN++; }
            if (n.hasStages()) { rem += n.remMin; light += n.lightMin; deep += n.deepMin; stN++; }
        }
        if (cnt == 0) { empty("sleep"); return; }
        MaterialCardView c = section("Sleep · " + SPAN_NAMES[span].toLowerCase(Locale.getDefault()));
        LinearLayout b = bodyOf(c);
        LinearLayout hero = new LinearLayout(this);
        hero.setGravity(Gravity.BOTTOM);
        hero.addView(text(hm((int) Math.round(asl / cnt)), 40, TEXT, Typeface.create("sans-serif-light", Typeface.NORMAL)));
        hero.addView(text(" average asleep", 16, MUTED, null), padBottom(px(7)));
        b.addView(hero);
        b.addView(spaced(statsRow(new String[][]{
                {eveningClock(bedT / cnt), "bedtime"},
                {eveningClock(wakeT / cnt), "wake time"},
                {effSum / cnt + " %", "efficiency"},
                {hrN > 0 ? Math.round(hrs / hrN) + "" : "—", "sleep bpm"}}), 4));
        b.addView(new ChartView(this).bars(v, l, -1, C_SLEEP).barTimes(t)
                .scrub((tt, r) -> dayFmt.format(at(tt)) + " · " + (r[0] > 0 ? hm(Math.round((float) r[0] * 60)) : "no data")), chartParams(190));
        b.addView(spaced(text(cnt + " of " + days + " nights tracked. Tap a night below for the full breakdown.", 12, MUTED, null), 8));
        if (stN > 0) {
            LinearLayout sb = bodyOf(section("Average stages · " + stN + (stN == 1 ? " night" : " nights")));
            int staged = (rem + light + deep) / stN;
            stageRow(sb, "REM", rem / stN, staged, ChartView.C_REM);
            stageRow(sb, "Light", light / stN, staged, ChartView.C_LIGHT);
            stageRow(sb, "Deep", deep / stN, staged, ChartView.C_DEEP);
        }
        LinearLayout lb = bodyOf(section("Nights"));
        for (int i = days - 1; i >= 0; i--) {
            SleepAnalyzer.Night n = nights[i];
            if (n == null) continue;
            LocalDate d = first.plusDays(i);
            LinearLayout row = listRow(lb, dayFmt.format(d), clock(n.start) + " – " + clock(n.end) + " · "
                    + Math.round(100f * n.asleepMin / Math.max(1, n.asleep.length - (n.edited ? 0 : n.offWristMin))) + " % efficient" + (n.edited ? " · adjusted" : ""), hm(n.asleepMin), C_SLEEP);
            row.setBackgroundResource(rippleBg());
            row.setOnClickListener(x -> openDay(d));
        }
    }

    private LinearLayout.LayoutParams topMargin(int dpTop) {
        LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        p.topMargin = px(dpTop);
        return p;
    }

    // ---------------------------------------------------------------- widgets

    private MaterialButton toggleButton(String label, int accent) {
        MaterialButton mb = new MaterialButton(this, null, com.google.android.material.R.attr.materialButtonOutlinedStyle);
        mb.setId(View.generateViewId());
        mb.setText(label);
        mb.setTextColor(new ColorStateList(new int[][]{{android.R.attr.state_checked}, {}}, new int[]{Color.BLACK, TEXT}));
        mb.setBackgroundTintList(new ColorStateList(new int[][]{{android.R.attr.state_checked}, {}}, new int[]{accent, 0x00000000}));
        mb.setStrokeColor(ColorStateList.valueOf(0x33FFFFFF));
        return mb;
    }
}
