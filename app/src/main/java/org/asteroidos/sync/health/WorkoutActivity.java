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

import android.graphics.Typeface;
import android.os.Bundle;
import android.view.Gravity;
import android.view.ViewGroup;
import android.widget.LinearLayout;
import android.widget.TextView;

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
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TreeMap;

/**
 * Workouts: without {@link #EXTRA_START} the overview (running fitness, race predictions, training load, all
 * workouts); with it one workout (stats, run metrics, route, HR and speed, splits, zones).
 */
public class WorkoutActivity extends HealthBase {
    public static final String EXTRA_START = "start";
    private LinearLayout content;
    private double hrRest, hrMax;

    @Override
    protected void onRestart() {   // back from a detail screen, where it may have been deleted
        super.onRestart();
        if (!getIntent().hasExtra(EXTRA_START)) recreate();
    }

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        long now = System.currentTimeMillis() / 1000;
        hrRest = RunAnalyzer.restingHr(store, now);
        hrMax = RunAnalyzer.maxHr(store);
        long key = getIntent().getLongExtra(EXTRA_START, -1);
        JSONObject w = null;
        for (JSONObject o : store.workouts()) if (o.optLong("start") == key) w = o;

        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(BG);
        LinearLayout header = new LinearLayout(this);
        header.setGravity(Gravity.CENTER_VERTICAL);
        header.setPadding(px(8), px(14), px(12), px(6));
        header.addView(iconButton(R.drawable.ic_health_back, v -> finish()));
        LinearLayout titles = new LinearLayout(this);
        titles.setOrientation(LinearLayout.VERTICAL);
        titles.addView(text(w == null ? "Workouts" : w.optString("sport", "Workout"), 26, TEXT,
                Typeface.create("sans-serif-medium", Typeface.NORMAL)));
        if (w != null)
            titles.addView(text(DateTimeFormatter.ofPattern("EEEE d MMMM, HH:mm", Locale.getDefault())
                    .format(Instant.ofEpochMilli(key).atZone(ZoneId.systemDefault())), 13, MUTED, null));
        header.addView(titles, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        if (w != null) header.addView(deleteButton(key, "workout"));
        root.addView(header);

        NestedScrollView scroll = new NestedScrollView(this);
        content = new LinearLayout(this);
        content.setOrientation(LinearLayout.VERTICAL);
        content.setPadding(px(14), px(4), px(14), px(28));
        scroll.addView(content);
        root.addView(scroll, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1));
        setContentView(root);
        if (w == null) overview(now); else detail(w);
    }

    // ---------------------------------------------------------------- overview

    private void overview(long now) {
        List<JSONObject> ws = new ArrayList<>();
        for (JSONObject w : store.workouts()) if (w.optInt("duration") >= 60) ws.add(w);
        TreeMap<Long, double[]> est = new TreeMap<>();   // run start (s) -> {VO2max}
        String why = null;   // latest run's reason for no estimate
        for (JSONObject w : ws)   // newest first
            if (RunAnalyzer.isRun(w)) {
                RunAnalyzer.Run r = RunAnalyzer.analyze(w, hrRest, hrMax);
                if (!Double.isNaN(r.vo2max)) est.put(w.optLong("start") / 1000, new double[]{r.vo2max});
                else if (why == null) why = r.noVo2 != null ? r.noVo2 : "Not enough data";
            }
        double vo2 = RunAnalyzer.currentVo2max(est, now);

        // running fitness
        MaterialCardView c = card();
        LinearLayout b = body(c);
        b.addView(label("Running fitness", C_WORKOUT));
        if (Double.isNaN(vo2)) {
            b.addView(text("No VO2max estimate yet", 16, TEXT, null));
            b.addView(spaced(text(why != null ? "Latest run: " + why : est.isEmpty() ? "No runs recorded" : "No runs in the last 120 days", 14, MUTED, null), 4));
        } else {
            LinearLayout big = new LinearLayout(this);
            big.setGravity(Gravity.BOTTOM);
            big.addView(text(String.format(Locale.US, "%.0f", vo2), 44, TEXT, Typeface.create("sans-serif-medium", Typeface.NORMAL)));
            TextView u = text(" ml/kg/min  VO2max", 14, MUTED, null);
            u.setPadding(0, 0, 0, px(9));
            big.addView(u);
            b.addView(big);
            b.addView(chip(RunAnalyzer.category(vo2, store.profile("age", 30)), C_WORKOUT), padBottom(px(4)));
            if (est.size() >= 2)
                b.addView(new ChartView(this)
                        .line(est, 0, est.firstKey() - 86400, now, 365 * 86400L, Float.NaN, Float.NaN, "", C_WORKOUT)
                        .scrub((t, row) -> DateTimeFormatter.ofPattern("d MMM").format(Instant.ofEpochSecond(t).atZone(ZoneId.systemDefault()))
                                + " · " + String.format(Locale.US, "%.1f", row[0])), chartParams(150));
        }
        b.addView(spaced(text(String.format(Locale.US, "Estimated from %d run%s · resting HR %.0f · max HR %.0f bpm",
                est.size(), est.size() == 1 ? "" : "s", hrRest, hrMax), 12, MUTED, null), 8));
        content.addView(c, marginBottom(cardParams()));

        // race predictions
        if (!Double.isNaN(vo2)) {
            c = card();
            b = body(c);
            b.addView(label("Race predictions", C_WORKOUT));
            String[] names = {"5K", "10K", "Half marathon", "Marathon"};
            double[] dists = {5000, 10000, 21097.5, 42195};
            for (int i = 0; i < names.length; i++) {
                double s = RunAnalyzer.raceTime(vo2, dists[i]);
                LinearLayout row = new LinearLayout(this);
                row.setPadding(0, px(6), 0, px(6));
                row.addView(text(names[i], 15, TEXT, null), weight());
                row.addView(text(duration((int) Math.round(s)), 15, TEXT, Typeface.create("sans-serif-medium", Typeface.NORMAL)));
                TextView p = text(pace((int) Math.round(s), (int) dists[i]) + " /km", 13, MUTED, null);
                p.setGravity(Gravity.END);
                row.addView(p, new LinearLayout.LayoutParams(px(90), ViewGroup.LayoutParams.WRAP_CONTENT));
                b.addView(row);
            }
            b.addView(spaced(text("Daniels VDOT tables at your VO2max: what a well-trained runner of this fitness could race.", 12, MUTED, null), 6));
            content.addView(c, marginBottom(cardParams()));
        }

        // training load
        c = card();
        b = body(c);
        b.addView(label("Training load", C_WORKOUT));
        LocalDate today = LocalDate.now();
        float[] weeks = new float[8];
        String[] wl = new String[8];
        double acute = 0, chronic = 0;
        for (JSONObject w : ws) {
            long s = w.optLong("start") / 1000;
            double t = RunAnalyzer.trimp(HealthStore.workoutHr(w), hrRest, hrMax);
            long ago = now - s;
            if (ago < 7 * 86400L) acute += t;
            if (ago < 28 * 86400L) chronic += t / 4;
            long wk = ChronoUnit.WEEKS.between(Instant.ofEpochSecond(s).atZone(ZoneId.systemDefault()).toLocalDate(), today);
            if (wk >= 0 && wk < 8) weeks[7 - (int) wk] += (float) t;
        }
        for (int i = 0; i < 8; i++) wl[i] = i == 7 ? "now" : "-" + (7 - i) + "w";
        LinearLayout st = new LinearLayout(this);
        st.addView(stat(String.format(Locale.US, "%.0f", acute), "last 7 days"), weight());
        st.addView(stat(String.format(Locale.US, "%.0f", chronic), "weekly avg (4 w)"), weight());
        st.addView(stat(chronic > 0 ? String.format(Locale.US, "%.2f", acute / chronic) : "—", "ratio"), weight());
        b.addView(st);
        b.addView(spaced(text(loadStatus(acute, chronic), 14, TEXT, null), 10));
        b.addView(new ChartView(this).bars(weeks, wl, 7, C_WORKOUT), chartParams(130));
        b.addView(spaced(text("Load = TRIMP: minutes weighted by heart-rate reserve, all workouts with HR.", 12, MUTED, null), 6));
        content.addView(c, marginBottom(cardParams()));

        // all workouts
        c = card();
        b = body(c);
        b.addView(label("All workouts", C_WORKOUT));
        for (JSONObject w : ws) b.addView(workoutRow(w));
        if (ws.isEmpty()) b.addView(text("No workouts yet. Start one from the Workout app on the watch.", 14, MUTED, null));
        content.addView(c, marginBottom(cardParams()));
    }

    private static String loadStatus(double acute, double chronic) {
        if (chronic < 1) return acute > 0 ? "Building a baseline: keep logging workouts for 4 weeks." : "No workouts with HR in the last 4 weeks.";
        double r = acute / chronic;
        return r < 0.8 ? "Detraining: this week is well below your usual load."
                : r <= 1.3 ? "Productive: load is in the sweet spot for your recent training."
                : r <= 1.5 ? "High: load is ramping up quickly, keep an eye on recovery."
                : "Very high: a big spike over your usual load, injury risk rises.";
    }

    // ---------------------------------------------------------------- one workout

    private void detail(JSONObject w) {
        long start = w.optLong("start") / 1000;
        int dur = w.optInt("duration");
        RunAnalyzer.Run r = RunAnalyzer.analyze(w, hrRest, hrMax);

        MaterialCardView c = card();
        LinearLayout b = body(c);
        LinearLayout stats = new LinearLayout(this);
        stats.addView(stat(duration(dur), "duration"), weight());
        stats.addView(stat(w.optInt("avgHr") > 0 ? w.optInt("avgHr") + "" : "—", "avg bpm"), weight());
        stats.addView(stat(w.optInt("maxHr") > 0 ? w.optInt("maxHr") + "" : "—", "max bpm"), weight());
        stats.addView(stat(w.optInt("kcal") > 0 ? w.optInt("kcal") + "" : "—", "kcal"), weight());
        b.addView(stats);
        if (r.distanceM > 0) {
            LinearLayout gs = new LinearLayout(this);
            gs.addView(stat(km((int) r.distanceM), "distance"), weight());
            gs.addView(stat(pace(dur, (int) r.distanceM), "pace /km"), weight());
            gs.addView(stat(String.format(Locale.US, "%.1f", r.distanceM / 1000.0 / Math.max(1, dur) * 3600), "km/h"), weight());
            gs.addView(stat(r.gainM > 0 ? Math.round(r.gainM) + " m" : "—", "climb"), weight());
            b.addView(spaced(gs, 12));
        }
        LinearLayout ms = new LinearLayout(this);
        ms.addView(stat(w.optInt("steps") > 0 ? w.optInt("steps") + "" : "—", "steps"), weight());
        ms.addView(stat(Double.isNaN(r.cadenceSpm) ? "—" : Math.round(r.cadenceSpm) + "", "steps/min"), weight());
        ms.addView(stat(Double.isNaN(r.strideM) ? "—" : String.format(Locale.US, "%.2f m", r.strideM), "stride"), weight());
        ms.addView(stat(String.format(Locale.US, "%.0f", r.trimp), "load"), weight());
        b.addView(spaced(ms, 12));
        content.addView(c, marginBottom(cardParams()));

        if (RunAnalyzer.isRun(w)) {
            c = card();
            b = body(c);
            b.addView(label("Run analysis", C_WORKOUT));
            if (!Double.isNaN(r.vo2max)) {
                LinearLayout big = new LinearLayout(this);
                big.setGravity(Gravity.BOTTOM);
                big.addView(text(String.format(Locale.US, "%.0f", r.vo2max), 34, TEXT, Typeface.create("sans-serif-medium", Typeface.NORMAL)));
                TextView u = text(String.format(Locale.US, " VO2max  ± %.0f · %d steady windows", Math.max(1, r.vo2Spread / 2), r.windows), 13, MUTED, null);
                u.setPadding(0, 0, 0, px(7));
                big.addView(u);
                b.addView(big);
            } else {
                b.addView(text("No VO2max estimate", 16, TEXT, null));
                b.addView(text(r.noVo2 != null ? r.noVo2 : "Not enough data", 14, MUTED, null));
            }
            if (!Double.isNaN(r.decouplingPct))
                b.addView(spaced(text(String.format(Locale.US, "Aerobic decoupling %.1f %% — %s", r.decouplingPct,
                        r.decouplingPct < 5 ? "HR held steady against pace (good aerobic base)." : "HR drifted up against pace in the second half."),
                        14, TEXT, null), 10));
            content.addView(c, marginBottom(cardParams()));
        }

        TreeMap<Long, double[]> hr = HealthStore.workoutHr(w);
        long end = Math.max(start + dur, hr.isEmpty() ? start + dur : hr.lastKey() + 1);
        c = card();
        b = body(c);
        b.addView(label("Heart rate", C_HR));
        if (hr.isEmpty()) {
            b.addView(text("No per-second heart rate for this workout.", 13, MUTED, null));
        } else {
            float[] zb = zoneBounds();
            b.addView(new ChartView(this)
                    .line(hr, 0, start, end, 30, Float.NaN, Float.NaN, "bpm", 0xFF9AA4B2)
                    .zones(zb, ZONE_COLORS)
                    .elapsedAxis()
                    .scrub((t, row) -> duration((int) (t - start)) + " · " + (int) row[0] + " bpm"), chartParams(180));
            int[] zs = new int[zb.length];   // seconds per zone: each sample counts until the next one (at most 5 s)
            Long prev = null;
            double pv = 0;
            for (Map.Entry<Long, double[]> e : hr.entrySet()) {
                if (prev != null) zs[zoneOf(pv, zb)] += (int) Math.min(5, e.getKey() - prev);
                prev = e.getKey();
                pv = e.getValue()[0];
            }
            b.addView(spaced(text("Time in zones", 13, MUTED, null), 12));
            b.addView(zoneBars(zs, zb));
            b.addView(spaced(text("Zones from max HR " + Math.round(maxHr(zb)) + " bpm (220 − age)", 12, MUTED, null), 6));
        }
        content.addView(c, marginBottom(cardParams()));

        JSONArray gps = w.optJSONArray("gps");
        if (gps != null && gps.length() >= 2) {
            c = card();
            b = body(c);
            b.addView(label("Route", C_WORKOUT));
            b.addView(new RouteView(this, gps, C_WORKOUT), chartParams(280));
            MaterialButton gpx = new MaterialButton(this, null, com.google.android.material.R.attr.borderlessButtonStyle);
            gpx.setText("Export GPX");
            gpx.setTextColor(C_WORKOUT);
            gpx.setOnClickListener(v -> shareGpx(w, w.optString("sport", "Workout"), new TreeMap<>()));
            b.addView(gpx);
            content.addView(c, marginBottom(cardParams()));
        }

        if (!r.speedKmh.isEmpty()) {
            c = card();
            b = body(c);
            b.addView(label("Speed", C_WORKOUT));
            b.addView(new ChartView(this)
                    .line(r.speedKmh, 0, start, end, 30, 0, Float.NaN, "km/h", C_WORKOUT)
                    .elapsedAxis()
                    .scrub((t, row) -> duration((int) (t - start)) + " · " + String.format(Locale.US, "%.1f km/h", row[0])
                            + (row[0] > 1 ? " · " + pace(3600, (int) (row[0] * 1000)) + " /km" : "")), chartParams(160));
            content.addView(c, marginBottom(cardParams()));
        }

        if (!r.splits.isEmpty()) {
            c = card();
            b = body(c);
            b.addView(label("Splits", C_WORKOUT));
            LinearLayout h = new LinearLayout(this);
            h.addView(text("km", 12, MUTED, null), new LinearLayout.LayoutParams(px(48), ViewGroup.LayoutParams.WRAP_CONTENT));
            h.addView(text("pace", 12, MUTED, null), weight());
            h.addView(text("bpm", 12, MUTED, null), weight());
            h.addView(text("elev", 12, MUTED, null), weight());
            b.addView(h);
            double best = Double.MAX_VALUE;
            for (double[] s : r.splits) if (s.length == 3) best = Math.min(best, s[0]);
            for (int i = 0; i < r.splits.size(); i++) {
                double[] s = r.splits.get(i);
                boolean part = s.length > 3;
                LinearLayout row = new LinearLayout(this);
                row.setPadding(0, px(5), 0, px(5));
                row.addView(text(part ? String.format(Locale.US, "%.2f", s[3] / 1000) : String.valueOf(i + 1), 14, MUTED, null),
                        new LinearLayout.LayoutParams(px(48), ViewGroup.LayoutParams.WRAP_CONTENT));
                row.addView(text(pace((int) Math.round(s[0]), part ? (int) s[3] : 1000), 14, !part && s[0] == best ? C_WORKOUT : TEXT, null), weight());
                row.addView(text(Double.isNaN(s[1]) ? "—" : String.valueOf(Math.round(s[1])), 14, TEXT, null), weight());
                row.addView(text(String.format(Locale.US, "%+d m", Math.round(s[2])), 14, TEXT, null), weight());
                b.addView(row);
            }
            content.addView(c, marginBottom(cardParams()));
        }

    }
}
