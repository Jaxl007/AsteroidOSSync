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

import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.graphics.Typeface;
import android.os.Build;
import android.os.Bundle;
import android.view.Gravity;
import android.view.ViewGroup;
import android.widget.LinearLayout;
import android.widget.TextView;

import androidx.core.app.NotificationCompat;
import androidx.core.app.NotificationManagerCompat;
import androidx.core.widget.NestedScrollView;

import com.google.android.material.button.MaterialButton;
import com.google.android.material.card.MaterialCardView;

import org.asteroidos.sync.R;
import org.json.JSONArray;
import org.json.JSONObject;

import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.time.format.TextStyle;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.NavigableMap;
import java.util.TreeMap;

/** Insight screens (overview, readiness, strain, night SpO2, breathing, experiments, barometer), all computed from raw data. */
public class InsightsActivity extends HealthBase {
    public static final String EXTRA_SCREEN = "screen";
    public static final String HUB = "hub", READINESS = "readiness", STRAIN = "strain", SPO2 = "spo2night", RESP = "resp",
            EXPERIMENTS = "experiments", BARO = "baro";
    static final int C_READY = 0xFF7EE787, C_BARO = 0xFF8FA3BF, C_RESP = 0xFF56D4F5;
    static final int EXP_DAYS = 120;

    private String screen;
    private LinearLayout content;
    private LocalDate day;   // night shown (SpO2)
    private int gen;
    private final ZoneId zone = ZoneId.systemDefault();

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        screen = getIntent().getStringExtra(EXTRA_SCREEN);
        if (screen == null) screen = HUB;
        day = LocalDate.now();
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
        NestedScrollView scroll = new NestedScrollView(this);
        content = new LinearLayout(this);
        content.setOrientation(LinearLayout.VERTICAL);
        content.setPadding(px(14), px(6), px(14), px(28));
        scroll.addView(content);
        root.addView(scroll, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1));
        setContentView(root);
        rebuild();
    }

    private String title() {
        switch (screen) {
            case STRAIN: return "Strain check";
            case SPO2: return "Night SpO2";
            case RESP: return "Breathing rate";
            case EXPERIMENTS: return "Experiments";
            case BARO: return "Barometer";
            case READINESS: return "Readiness";
            default: return "Insights";
        }
    }

    /** Night stats are computed off the UI thread (cached in memory), then the screen is drawn. */
    private void rebuild() {
        final int g = ++gen;
        content.removeAllViews();
        content.addView(text("Working it out…", 14, MUTED, null));
        int days = screen.equals(READINESS) || screen.equals(HUB) ? 75 : screen.equals(STRAIN) || screen.equals(EXPERIMENTS) ? EXP_DAYS + 30
                : screen.equals(BARO) ? 0 : 31;
        new Thread(() -> {
            if (days > 0) InsightsAnalyzer.nights(store, LocalDate.now(), days, zone);
            runOnUiThread(() -> {
                if (g != gen || isFinishing()) return;
                content.removeAllViews();
                switch (screen) {
                    case STRAIN: strain(); break;
                    case SPO2: spo2(); break;
                    case RESP: resp(); break;
                    case EXPERIMENTS: experiments(); break;
                    case BARO: baro(); break;
                    case READINESS: readiness(); break;
                    default: hub();
                }
            });
        }, "insights").start();
    }

    private LinearLayout section(String label, int color) {
        MaterialCardView c = card();
        LinearLayout b = body(c);
        if (label != null) b.addView(label(label, color));
        content.addView(c, marginBottom(cardParams()));
        return b;
    }

    private TextView note(String s) {
        return spaced(text(s, 12, MUTED, null), 6);
    }

    static String f1(double v) { return String.format(Locale.US, "%.1f", v); }

    static String f0(double v) { return String.format(Locale.US, "%.0f", v); }

    static String signed(double v, int digits) { return String.format(Locale.US, "%+." + digits + "f", v); }

    static int readyColor(int s) { return s >= 75 ? C_READY : s >= InsightsAnalyzer.READY_LOW ? 0xFFF5D547 : 0xFFFF5C7A; }

    private static String dayName(LocalDate d) {
        return DateTimeFormatter.ofPattern("EEE d MMM", Locale.getDefault()).format(d);
    }

    // ---------------------------------------------------------------- overview

    /** Important findings first (same as the notifications), then one row per insight screen. */
    private void hub() {
        long now = System.currentTimeMillis() / 1000;
        List<InsightsAnalyzer.Alert> al = InsightsAnalyzer.important(store, LocalDate.now(), zone, now);
        for (InsightsAnalyzer.Alert a : al) content.addView(alertCard(this, a), marginBottom(cardParams()));
        if (al.isEmpty()) section(null, C_READY).addView(text("All normal", 16, TEXT, null));
        InsightsAnalyzer.Readiness r = InsightsAnalyzer.readiness(store, LocalDate.now(), zone);
        NavigableMap<Long, double[]> baro = InsightsAnalyzer.baroRows(store, now - 2 * 86400, now + 60);
        Double fl = InsightsAnalyzer.floors(baro, zone).get(LocalDate.now());
        InsightsAnalyzer.NightStats n = InsightsAnalyzer.night(store, LocalDate.now(), zone);
        String[][] items = {
                {"Readiness", r.score >= 0 ? r.score + " / 100" : r.parts.isEmpty() ? "no sleep last night" : "calibrating", READINESS},
                {"Strain check", "", STRAIN},
                {"Night SpO2 screening", n != null && n.spo2.n > 0 ? "min " + f0(n.spo2.min) + " % · " + f1(n.spo2.odi) + "/h" : "", SPO2},
                {"Breathing rate", n != null && !Double.isNaN(n.resp) ? f1(n.resp) + " /min" : "", RESP},
                {"Experiments (tags)", "", EXPERIMENTS},
                {"Barometer & floors", baro.isEmpty() ? "" : (fl == null ? 0 : (int) Math.floor(fl)) + " floors today", BARO}};
        LinearLayout b = section(null, C_READY);
        b.addView(note("Computed on the phone from the raw synced data, against your own baselines."));
        for (String[] it : items) {
            LinearLayout row = new LinearLayout(this);
            row.setGravity(Gravity.CENTER_VERTICAL);
            row.setPadding(0, px(10), 0, px(10));
            row.setBackground(androidx.core.content.ContextCompat.getDrawable(this, R.drawable.health_ripple));
            row.addView(text(it[0], 15, TEXT, null), weight());
            row.addView(text(it[1] + "  ›", 13, MUTED, null));
            row.setOnClickListener(v -> startActivity(new Intent(this, InsightsActivity.class).putExtra(EXTRA_SCREEN, it[2])));
            b.addView(row);
        }
        List<String> tags = store.tags(LocalDate.now());
        LinearLayout row = new LinearLayout(this);
        MaterialButton tag = outlined(tags.isEmpty() ? "Tag today" : "Tags: " + String.join(", ", tags), C_READY);
        tag.setOnClickListener(v -> tagDialog(LocalDate.now(), this::rebuild));
        row.addView(tag, weight());
        row.addView(new android.view.View(this), new LinearLayout.LayoutParams(px(8), 1));
        MaterialButton raw = outlined("Export raw data", MUTED);
        raw.setOnClickListener(v -> exportRaw());
        row.addView(raw, weight());
        b.addView(spaced(row, 6));
    }

    /** Prominent card for an important finding; tap opens its screen. */
    static MaterialCardView alertCard(HealthBase a, InsightsAnalyzer.Alert al) {
        MaterialCardView c = a.card();
        c.setStrokeColor(0xFFFF9E57);
        LinearLayout b = a.body(c);
        b.addView(a.label(al.title, 0xFFFF9E57));
        b.addView(a.text(al.text, 14, TEXT, null));
        c.setRippleColor(android.content.res.ColorStateList.valueOf(0x22FFFFFF));
        c.setOnClickListener(v -> a.startActivity(new Intent(a, InsightsActivity.class).putExtra(EXTRA_SCREEN, al.screen)));
        return c;
    }

    // ---------------------------------------------------------------- readiness

    private void readiness() {
        InsightsAnalyzer.Readiness r = InsightsAnalyzer.readiness(store, LocalDate.now(), zone);
        LinearLayout b = section("This morning", C_READY);
        if (r.parts.isEmpty()) {
            b.addView(text("No sleep detected last night", 16, TEXT, null));
            b.addView(note("Readiness needs a night of sleep with heart-rate data."));
        } else {
            LinearLayout hero = new LinearLayout(this);
            hero.setGravity(Gravity.BOTTOM);
            hero.addView(text(r.score >= 0 ? r.score + "" : "—", 48, r.score >= 0 ? readyColor(r.score) : TEXT, Typeface.create("sans-serif-light", Typeface.NORMAL)));
            hero.addView(text(r.score >= 0 ? " / 100" : "  calibrating, " + Math.min(r.baselineNights, 5) + "/5 nights", 16, MUTED, null), padBottom(px(9)));
            b.addView(hero);
            b.addView(note("70 = your usual, with 7 h 30 of sleep. Each contributor is compared with your own previous 60 nights as a z-score (SD units), but sleep duration with 7 h 30, so that short nights never become the norm; "
                    + "the weighted mean (HRV 35 %, resting HR 30 %, duration 20 %, regularity 15 %, each clipped at ±2.5 SD) moves the score 15 points per SD. Sleep stages are not counted: compared with a ring, the watch's were no better than chance."));
        }
        for (InsightsAnalyzer.Contributor c : r.parts) {
            LinearLayout cb = section(null, C_READY);
            LinearLayout row = new LinearLayout(this);
            row.setGravity(Gravity.CENTER_VERTICAL);
            row.addView(text(c.name, 15, TEXT, null), weight());
            String v = Double.isNaN(c.value) ? "no data" : (c.unit.equals("h") ? hours(c.value) : f1(c.value) + " " + c.unit);
            row.addView(text(v, 16, TEXT, Typeface.create("sans-serif-medium", Typeface.NORMAL)));
            cb.addView(row);
            String d = "";
            boolean aimed = !Double.isNaN(c.target);
            if (aimed) d += "target " + hours(c.target);
            if (!Double.isNaN(c.mean60)) d += (aimed ? " · " : "") + "60-night mean " + f1(c.mean60);
            if (!Double.isNaN(c.z)) {
                boolean good = c.sign * c.z >= 0;
                d += " · " + signed(c.z, 1) + " SD" + (Math.abs(c.z) < 0.5 ? (aimed ? " (on target)" : " (usual)") : good ? " (better)" : " (worse)");
            }
            if (!Double.isNaN(c.delta7)) d += " · vs 7 nights " + signed(c.delta7, 1);
            if (!d.isEmpty()) cb.addView(spaced(text(d.startsWith(" · ") ? d.substring(3) : d, 13,
                    Double.isNaN(c.z) || Math.abs(c.z) < 0.5 ? MUTED : c.sign * c.z > 0 ? C_READY : 0xFFFF9E57, null), 4));
            cb.addView(note(c.how + (c.sign > 0 ? "; higher is better" : "; lower is better")));
        }
        // two weeks of mornings
        float[] v = new float[14];
        String[] l = new String[14];
        for (int i = 0; i < 14; i++) {
            LocalDate d = LocalDate.now().minusDays(13 - i);
            v[i] = Math.max(0, InsightsAnalyzer.readiness(store, d, zone).score);
            l[i] = d.getDayOfWeek().getDisplayName(TextStyle.NARROW, Locale.getDefault());
        }
        LinearLayout hb = section("Last 14 mornings", C_READY);
        hb.addView(new ChartView(this).bars(v, l, 13, C_READY), chartParams(110));
        hb.addView(note("Recomputed from the stored raw data each time, so improvements to the method re-score history."));
    }

    // ---------------------------------------------------------------- strain

    private void strain() {
        List<InsightsAnalyzer.Strain> s = InsightsAnalyzer.strain(store, LocalDate.now(), EXP_DAYS, zone);
        LinearLayout b = section("Now", C_HR);
        boolean warn = !s.isEmpty() && s.get(0).warning && !s.get(0).date.isBefore(LocalDate.now().minusDays(1));
        b.addView(text(warn ? "Your body looks strained" : "Nothing unusual", 20, warn ? 0xFFFF9E57 : TEXT, null));
        if (warn) b.addView(spaced(text(s.get(0).why, 14, TEXT, null), 4));
        b.addView(note("A night is flagged when resting HR is ≥ 1 SD (or ≥ 3 bpm) above your previous 30 nights AND HRV is ≥ 1 SD lower, "
                + "skin temperature ≥ 0.5 °C higher or breathing ≥ 1.5 /min faster (vs 13 nights: beat data is kept 14 days). Two flagged nights in a row raise the warning. "
                + "Often seen before a cold, after alcohol, hard training or poor sleep. Not a diagnosis."));
        LinearLayout h = section("Flagged nights · " + EXP_DAYS + " days", C_HR);
        if (s.isEmpty()) h.addView(text("None", 14, MUTED, null));
        for (InsightsAnalyzer.Strain x : s) {
            h.addView(spaced(text(dayName(x.date) + (x.warning ? " · 2nd night in a row" : ""), 14, x.warning ? 0xFFFF9E57 : TEXT, null), 8));
            h.addView(text(x.why, 13, MUTED, null));
        }
    }

    // ---------------------------------------------------------------- night SpO2

    private void spo2() {
        LinearLayout nav = new LinearLayout(this);
        nav.setGravity(Gravity.CENTER_VERTICAL);
        android.widget.ImageButton prev = iconButton(R.drawable.ic_health_back, v -> { day = day.minusDays(1); rebuild(); });
        android.widget.ImageButton next = iconButton(R.drawable.ic_health_back, v -> { day = day.plusDays(1); rebuild(); });
        next.setRotation(180);
        next.setEnabled(day.isBefore(LocalDate.now()));
        next.setAlpha(next.isEnabled() ? 1f : 0.3f);
        TextView lbl = text("Night to " + dayName(day), 16, TEXT, null);
        lbl.setGravity(Gravity.CENTER);
        nav.addView(prev);
        nav.addView(lbl, weight());
        nav.addView(next);
        content.addView(nav);
        InsightsAnalyzer.NightStats n = InsightsAnalyzer.night(store, day, zone);
        LinearLayout b = section("Screening", C_SPO2);
        if (n == null || n.spo2.n == 0) {
            b.addView(text(n == null ? "No sleep detected this night" : "No SpO2 readings during sleep", 16, TEXT, null));
        } else {
            InsightsAnalyzer.Spo2Night s = n.spo2;
            LinearLayout st = new LinearLayout(this);
            st.addView(stat(f0(s.min) + " %", "lowest"), weight());
            st.addView(stat(f1(s.pctBelow90) + " %", "of readings < 90"), weight());
            st.addView(stat(f1(s.odi) + " /h", "drops (ODI-like)"), weight());
            b.addView(st);
            LinearLayout st2 = new LinearLayout(this);
            st2.addView(stat(s.n + "", "readings"), weight());
            st2.addView(stat(s.drops + "", "drops ≥ 3 pts"), weight());
            st2.addView(stat(s.surges + "", "with HR surge"), weight());
            b.addView(spaced(st2, 10));
            List<long[]> marks = new ArrayList<>();
            for (long t : s.dropTimes) marks.add(new long[]{t - 120, t + 120});
            b.addView(new ChartView(this).line(store.range("spo2", n.night.start, n.night.end), 0, n.night.start, n.night.end, 3600, 80, 100, "%", C_SPO2)
                    .bands(marks, 0x55FF5C7A), chartParams(130));
            b.addView(new ChartView(this).line(store.hrDetailed(n.night.start, n.night.end), 0, n.night.start, n.night.end, 1200, Float.NaN, Float.NaN, "bpm", C_HR)
                    .bands(marks, 0x55FF5C7A), chartParams(100));
            b.addView(note("Median " + f0(s.median) + " %. A drop = readings ≥ 3 points below the night's median (one per run); "
                    + "per hour of sleep window. HR surge = HR within ±2 min rising ≥ 6 bpm over the 10 min before. "
                    + (s.n < s.hours * 4 ? "Sparse readings undercount drops." : "")));
        }
        b.addView(spaced(text("Screening, not a diagnosis. Enable 'Night SpO2 screening' in the dashboard settings for denser data; "
                + "frequent drops with HR surges are worth discussing with a doctor.", 13, 0xFFF5D547, null), 10));
        LinearLayout h = section("Last 14 nights", C_SPO2);
        for (int i = 0; i < 14; i++) {
            LocalDate d = LocalDate.now().minusDays(i);
            InsightsAnalyzer.NightStats x = InsightsAnalyzer.night(store, d, zone);
            if (x == null || x.spo2.n == 0) continue;
            TextView t = text(dayName(d) + " · min " + f0(x.spo2.min) + " % · <90: " + f0(x.spo2.pctBelow90) + " % · "
                    + f1(x.spo2.odi) + "/h · " + x.spo2.n + " readings", 13, d.equals(day) ? C_SPO2 : TEXT, null);
            t.setPadding(0, px(6), 0, px(6));
            t.setOnClickListener(v -> { day = d; rebuild(); });
            h.addView(t);
        }
        if (h.getChildCount() == 1) h.addView(text("No data yet", 14, MUTED, null));
    }

    // ---------------------------------------------------------------- breathing

    private void resp() {
        TreeMap<Long, double[]> trend = new TreeMap<>();
        InsightsAnalyzer.NightStats last = null;
        List<InsightsAnalyzer.NightStats> ns = InsightsAnalyzer.nights(store, LocalDate.now(), 30, zone);
        for (InsightsAnalyzer.NightStats s : ns)
            if (s != null && !Double.isNaN(s.resp)) { trend.put(s.night.end, new double[]{s.resp}); last = s; }
        LinearLayout b = section("Nightly median", C_RESP);
        if (last == null) {
            b.addView(text("No data yet", 16, TEXT, null));
        } else {
            LinearLayout hero = new LinearLayout(this);
            hero.setGravity(Gravity.BOTTOM);
            hero.addView(text(f1(last.resp), 40, TEXT, Typeface.create("sans-serif-light", Typeface.NORMAL)));
            hero.addView(text(" breaths/min · " + dayName(last.date), 15, MUTED, null), padBottom(px(7)));
            b.addView(hero);
            LinearLayout st = new LinearLayout(this);
            st.addView(stat(Double.isNaN(last.respRsa) ? "—" : f1(last.respRsa), "from heartbeats (" + last.rsaWindows + " windows)"), weight());
            st.addView(stat(Double.isNaN(last.respSlate) ? "—" : f1(last.respSlate), "watch sensor"), weight());
            b.addView(spaced(st, 8));
            List<Double> vals = new ArrayList<>();
            for (double[] v : trend.values()) vals.add(v[0]);
            b.addView(note("30-night average " + f1(InsightsAnalyzer.mean(vals)) + " /min."));
        }
        if (trend.size() >= 2)
            b.addView(new ChartView(this).line(trend, 0, LocalDate.now().minusDays(30).atStartOfDay(zone).toEpochSecond(),
                    System.currentTimeMillis() / 1000, 3 * 86400, Float.NaN, Float.NaN, "/min", C_RESP), chartParams(130));
        b.addView(note("Heart rate speeds up as you breathe in (respiratory sinus arrhythmia). Each sleep HRV window's beat intervals "
                + "are resampled at 4 Hz, detrended, and the strongest rhythm between 6 and 30 /min is taken; windows under 40 beats "
                + "or without a clear peak are skipped. Merged with the watch sensor's own value when present."));
    }

    // ---------------------------------------------------------------- experiments

    private void experiments() {
        LinearLayout t = section("Tag a day", C_STRESS);
        t.addView(text("Tags describe the day; the night after it is compared.", 13, MUTED, null));
        LinearLayout row = new LinearLayout(this);
        for (int i = 0; i < 2; i++) {
            LocalDate d = LocalDate.now().minusDays(i);
            List<String> tags = store.tags(d);
            MaterialButton bt = outlined((i == 0 ? "Today" : "Yesterday") + (tags.isEmpty() ? "" : " (" + tags.size() + ")"), C_STRESS);
            bt.setOnClickListener(v -> tagDialog(d, this::rebuild));
            if (i > 0) row.addView(new android.view.View(this), new LinearLayout.LayoutParams(px(8), 1));
            row.addView(bt, weight());
        }
        t.addView(spaced(row, 6));
        LinkedHashSet<String> used = new LinkedHashSet<>();
        for (List<String> l : store.allTags().values()) used.addAll(l);
        if (used.isEmpty()) {
            section(null, C_STRESS).addView(text("No tags yet. Tag days (alcohol, late caffeine, hard workout …) and after a few of each "
                    + "this shows how your nights differ.", 14, MUTED, null));
        }
        for (String tag : used) {
            double[][][] e = InsightsAnalyzer.experiment(store, tag, LocalDate.now(), EXP_DAYS, zone);
            LinearLayout b = section(tag, C_STRESS);
            for (int k = 0; k < 4; k++) {
                double[] c = InsightsAnalyzer.compare(e[k][0], e[k][1]);
                b.addView(spaced(text(InsightsAnalyzer.METRICS[k], 14, TEXT, null), k == 0 ? 0 : 8));
                if (c == null) {
                    b.addView(text("not enough data (" + e[k][0].length + " tagged / " + e[k][1].length + " other nights; need 3 each)", 13, MUTED, null));
                    continue;
                }
                double ma = InsightsAnalyzer.mean(e[k][0]), mb = InsightsAnalyzer.mean(e[k][1]);
                boolean h = InsightsAnalyzer.UNITS[k].equals("h");
                b.addView(text((h ? hours(ma) : f1(ma) + " " + InsightsAnalyzer.UNITS[k]) + " vs " + (h ? hours(mb) : f1(mb) + " " + InsightsAnalyzer.UNITS[k])
                        + " (" + signed(c[0], 1) + ", d = " + signed(c[1], 1) + ", n " + e[k][0].length + "/" + e[k][1].length + ")", 13, TEXT, null));
                b.addView(text(InsightsAnalyzer.confidence(c[3]) + String.format(Locale.US, " (p = %.2f)", c[3]), 12,
                        c[3] < 0.05 ? C_STRESS : MUTED, null));
            }
        }
        LinearLayout n = section(null, C_STRESS);
        n.addView(text("Night after a tagged day vs all other nights of the last " + EXP_DAYS + " days. d = difference in SD units "
                + "(0.2 small, 0.5 medium, 0.8 large); p from a 4000-shuffle permutation test: how often random labels give a gap this big. "
                + "Many tags × metrics means some will look significant by chance.", 12, MUTED, null));
        MaterialButton raw = outlined("Export all raw data (JSON)", C_STRESS);
        raw.setOnClickListener(v -> exportRaw());
        n.addView(raw, chartParams(48));
    }

    // ---------------------------------------------------------------- barometer

    /** Sea-level reference from a workout GPS altitude within an hour of {@code t}, else the standard 1013.25 hPa. */
    double seaRef(NavigableMap<Long, double[]> baro, long t) {
        for (JSONObject w : store.workouts()) {
            long s = w.optLong("start") / 1000;
            if (s > t + 3600 || s + w.optLong("duration") < t - 3600) continue;
            JSONArray gps = w.optJSONArray("gps");
            for (int i = 0; gps != null && i < gps.length(); i++) {
                JSONArray p = gps.optJSONArray(i);
                if (p == null || p.length() < 4 || p.optDouble(3, 0) == 0 || Double.isNaN(p.optDouble(3))) continue;
                long pt = s + p.optLong(0);
                Map.Entry<Long, double[]> b = baro.floorEntry(pt + 300);
                if (Math.abs(pt - t) <= 3600 && b != null && pt + 300 - b.getKey() <= 900)
                    return InsightsAnalyzer.seaLevel(b.getValue()[0], p.optDouble(3));
            }
        }
        return InsightsAnalyzer.STD_HPA;
    }

    private void baro() {
        long now = System.currentTimeMillis() / 1000;
        NavigableMap<Long, double[]> week = InsightsAnalyzer.baroRows(store, now - 7 * 86400, now + 60);
        LinearLayout b = section("Now", C_BARO);
        if (week.isEmpty()) {
            b.addView(text("No data yet", 16, TEXT, null));
            return;
        }
        Map.Entry<Long, double[]> last = week.lastEntry();
        double p0 = seaRef(week, last.getKey()), ch = InsightsAnalyzer.pressureChange(week, now, 3 * 3600);
        LinearLayout st = new LinearLayout(this);
        st.addView(stat(String.format(java.util.Locale.US, "%.2f inHg", last.getValue()[0] / 33.8639), "at " + clock(last.getKey())), weight());
        st.addView(stat(f0(InsightsAnalyzer.altitude(last.getValue()[0], p0)) + " m", p0 == InsightsAnalyzer.STD_HPA ? "altitude (std)" : "altitude (GPS-set)"), weight());
        st.addView(stat(Double.isNaN(ch) ? "—" : signed(ch / 33.8639, 2) + " " + arrow(ch), "inHg in 3 h"), weight());
        b.addView(st);
        if (ch <= -InsightsAnalyzer.STORM_HPA)
            b.addView(spaced(text("Storm indicator: pressure fell " + String.format(Locale.US, "%.2f", -ch / 33.8639) + " inHg in 3 hours", 14, 0xFFFF9E57, null), 8));
        b.addView(note("Altitude from the standard atmosphere; set from a workout's GPS altitude when one is within the hour, "
                + "otherwise sea level = 29.92 inHg, so weather shifts it. A fall of ≥ 0.09 inHg in 3 h often precedes a storm."));
        TreeMap<Long, double[]> inHg = new TreeMap<>();
        for (Map.Entry<Long, double[]> e : week.entrySet()) inHg.put(e.getKey(), new double[]{e.getValue()[0] / 33.8639});
        LinearLayout c = section("Pressure · 24 h", C_BARO);
        c.addView(new ChartView(this).line(inHg.tailMap(now - 86400, true), 0, now - 86400, now, 1800, Float.NaN, Float.NaN, "inHg", C_BARO), chartParams(130));
        c.addView(spaced(label("Pressure · 7 days", C_BARO), 12));
        c.addView(new ChartView(this).line(inHg, 0, now - 7 * 86400, now, 3 * 3600, Float.NaN, Float.NaN, "inHg", C_BARO), chartParams(130));
        TreeMap<LocalDate, Double> fl = InsightsAnalyzer.floors(week, zone);
        float[] v = new float[7];
        String[] l = new String[7];
        for (int i = 0; i < 7; i++) {
            LocalDate d = LocalDate.now().minusDays(6 - i);
            v[i] = (float) Math.floor(fl.getOrDefault(d, 0.0));
            l[i] = d.getDayOfWeek().getDisplayName(TextStyle.NARROW, Locale.getDefault());
        }
        LinearLayout f = section("Floors climbed · 7 days", C_STEPS);
        f.addView(new ChartView(this).bars(v, l, 6, C_STEPS), chartParams(110));
        f.addView(note("Between 5-minute samples, a rise of ≥ 2.5 m while walking (≥ 15 steps), or ≥ 3 m when steps are unknown, "
                + "counts as climbing; 3 m = 1 floor. Lifts with no steps don't count."));
    }

    static String arrow(double ch) {
        return Double.isNaN(ch) ? "" : ch <= -1 ? "↓" : ch >= 1 ? "↑" : "→";
    }

    // ---------------------------------------------------------------- notification

    private static final String CHANNEL = "health_insights";
    static final String PREFS = "insights", PREF_NOTIFY = "notify", PREF_NIGHT_DONE = "night_done";

    static boolean notifyEnabled(Context ctx) {
        return ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getBoolean(PREF_NOTIFY, true);
    }

    /** The phone was unlocked in the morning and last night isn't complete here yet: worth a sync for the readiness alert. */
    public static boolean wantsMorningSync(Context ctx) {
        int h = java.time.LocalTime.now().getHour();
        return h >= 5 && h < 13 && notifyEnabled(ctx) && !LocalDate.now().toString().equals(
                ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(PREF_NIGHT_DONE, ""));
    }

    /** After a sync: one notification per important finding kind per day (last-notified date kept per kind). */
    public static void checkAfterSync(Context ctx) {
        if (!notifyEnabled(ctx)) return;
        new Thread(() -> {
            try {
                String today = LocalDate.now().toString();
                List<InsightsAnalyzer.Alert> al = InsightsAnalyzer.important(HealthStore.get(ctx), LocalDate.now(),
                        ZoneId.systemDefault(), System.currentTimeMillis() / 1000);
                SharedPreferences sp = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
                HealthStore store = HealthStore.get(ctx);
                if (InsightsAnalyzer.nightOver(store, InsightsAnalyzer.night(store, LocalDate.now(), ZoneId.systemDefault())))
                    sp.edit().putString(PREF_NIGHT_DONE, today).apply();
                JSONObject last = new JSONObject(sp.getString("last_notified", "{}"));
                if (al.isEmpty() || !NotificationManagerCompat.from(ctx).areNotificationsEnabled()) return;
                NotificationManager nm = (NotificationManager) ctx.getSystemService(Context.NOTIFICATION_SERVICE);
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O)
                    nm.createNotificationChannel(new NotificationChannel(CHANNEL, "Health insights", NotificationManager.IMPORTANCE_DEFAULT));
                for (InsightsAnalyzer.Alert a : al) {
                    if (today.equals(last.optString(a.kind))) continue;
                    int id = 7301 + InsightsAnalyzer.KINDS.indexOf(a.kind);
                    PendingIntent pi = PendingIntent.getActivity(ctx, id, new Intent(ctx, InsightsActivity.class).putExtra(EXTRA_SCREEN, a.screen),
                            PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
                    nm.notify(id, new NotificationCompat.Builder(ctx, CHANNEL)
                            .setSmallIcon(R.drawable.ic_stat_name)
                            .setContentTitle(a.title)
                            .setContentText(a.text)
                            .setStyle(new NotificationCompat.BigTextStyle().bigText(a.text))
                            .setContentIntent(pi)
                            .setAutoCancel(true)
                            .build());
                    last.put(a.kind, today);
                }
                sp.edit().putString("last_notified", last.toString()).apply();
            } catch (RuntimeException | org.json.JSONException e) {
                android.util.Log.w("Insights", "insight check failed", e);
            }
        }, "insights-check").start();
    }
}
