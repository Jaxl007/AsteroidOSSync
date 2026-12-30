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

import com.google.android.material.card.MaterialCardView;

import org.asteroidos.sync.R;
import org.json.JSONArray;
import org.json.JSONObject;

import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TreeMap;

/**
 * Flights: without {@link #EXTRA_START} the logbook (totals, all flights); with it one flight (stats, route,
 * baro altitude with vertical speed, ground speed, HR, SpO2 spot checks, GPX export). Units: ft, fpm, kt, nm, inHg.
 */
public class FlightActivity extends HealthBase {
    public static final String EXTRA_START = "start";
    static final double KT = 1.94384, IN_HG = 33.8639;
    private LinearLayout content;

    @Override
    protected void onRestart() {   // back from a detail screen, where it may have been deleted
        super.onRestart();
        if (!getIntent().hasExtra(EXTRA_START)) recreate();
    }

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        long key = getIntent().getLongExtra(EXTRA_START, -1);
        JSONObject f = null;
        for (JSONObject o : store.flights()) if (o.optLong("start") == key) f = o;

        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(BG);
        LinearLayout header = new LinearLayout(this);
        header.setGravity(Gravity.CENTER_VERTICAL);
        header.setPadding(px(8), px(14), px(12), px(6));
        header.addView(iconButton(R.drawable.ic_health_back, v -> finish()));
        LinearLayout titles = new LinearLayout(this);
        titles.setOrientation(LinearLayout.VERTICAL);
        titles.addView(text(f == null ? "Flights" : "Flight", 26, TEXT, Typeface.create("sans-serif-medium", Typeface.NORMAL)));
        if (f != null)
            titles.addView(text(DateTimeFormatter.ofPattern("EEEE d MMMM, HH:mm", Locale.getDefault())
                    .format(Instant.ofEpochMilli(key).atZone(ZoneId.systemDefault()))
                    + "–" + clock(f.optLong("end", key + f.optLong("duration") * 1000) / 1000), 13, MUTED, null));
        header.addView(titles, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        if (f != null) header.addView(deleteButton(key, "flight"));
        root.addView(header);

        NestedScrollView scroll = new NestedScrollView(this);
        content = new LinearLayout(this);
        content.setOrientation(LinearLayout.VERTICAL);
        content.setPadding(px(14), px(4), px(14), px(28));
        scroll.addView(content);
        root.addView(scroll, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1));
        setContentView(root);
        if (f == null) logbook(); else detail(f);
    }

    // ---------------------------------------------------------------- logbook

    private void logbook() {
        List<JSONObject> fs = store.flights();
        MaterialCardView c = card();
        LinearLayout b = body(c);
        b.addView(label("Logbook", C_FLIGHT));
        long secs = 0;
        double m = 0;
        for (JSONObject f : fs) { secs += f.optLong("duration"); m += distanceM(f); }
        LinearLayout st = new LinearLayout(this);
        st.addView(stat(String.valueOf(fs.size()), "flights"), weight());
        st.addView(stat(String.format(Locale.US, "%.1f", secs / 3600.0), "block hours"), weight());
        st.addView(stat(String.format(Locale.US, "%.0f", m / 1852), "nm"), weight());
        b.addView(st);
        content.addView(c, marginBottom(cardParams()));

        c = card();
        b = body(c);
        b.addView(label("All flights", C_FLIGHT));
        for (JSONObject f : fs) b.addView(flightRow(f));
        if (fs.isEmpty()) b.addView(text("No flights yet.", 14, MUTED, null));
        content.addView(c, marginBottom(cardParams()));
    }

    /** Flight distance (m): the watch's figure, else summed from the GNSS track. */
    static double distanceM(JSONObject f) {
        if (f.optDouble("distance", 0) > 0) return f.optDouble("distance");
        JSONArray gps = f.optJSONArray("gps");
        double d = 0, la = Double.NaN, lo = Double.NaN;
        for (int i = 0; gps != null && i < gps.length(); i++) {
            JSONArray p = gps.optJSONArray(i);
            if (p == null || p.length() < 3) continue;
            double a = Math.toRadians(p.optDouble(1)), o = Math.toRadians(p.optDouble(2));
            if (!Double.isNaN(la)) {
                double h = Math.pow(Math.sin((a - la) / 2), 2) + Math.cos(la) * Math.cos(a) * Math.pow(Math.sin((o - lo) / 2), 2);
                d += 2 * 6371008.8 * Math.asin(Math.sqrt(h));
            }
            la = a;
            lo = o;
        }
        return d;
    }

    /** Column {@code col} of a [[s since start, v...], ...] array as epoch s -> {v * scale}. */
    static TreeMap<Long, double[]> series(JSONObject f, String key, int col, double scale) {
        TreeMap<Long, double[]> out = new TreeMap<>();
        JSONArray a = f.optJSONArray(key);
        long start = f.optLong("start") / 1000;
        for (int i = 0; a != null && i < a.length(); i++) {
            JSONArray r = a.optJSONArray(i);
            if (r != null && r.length() > col && !Double.isNaN(r.optDouble(col)))
                out.put(start + r.optLong(0), new double[]{r.optDouble(col) * scale});
        }
        return out;
    }

    // ---------------------------------------------------------------- one flight

    private void detail(JSONObject f) {
        long start = f.optLong("start") / 1000;
        int dur = f.optInt("duration");
        TreeMap<Long, double[]> alt = HealthStore.workoutBaroFt(f);
        TreeMap<Long, double[]> gs = series(f, "gps", 5, KT);
        TreeMap<Long, double[]> hr = HealthStore.workoutHr(f);
        TreeMap<Long, double[]> spo2 = series(f, "spo2s", 1, 1);
        long end = Math.max(start + dur, Math.max(alt.isEmpty() ? 0 : alt.lastKey() + 1, gs.isEmpty() ? 0 : gs.lastKey() + 1));

        double maxAlt = f.optDouble("maxAltFt", Double.NaN), maxGs = 0, sumGs = 0, minSpo2 = Double.NaN;
        int nGs = 0;
        if (Double.isNaN(maxAlt) && !alt.isEmpty()) {
            maxAlt = -1e9;
            for (double[] v : alt.values()) maxAlt = Math.max(maxAlt, v[0]);
        }
        for (double[] v : gs.values()) {
            maxGs = Math.max(maxGs, v[0]);
            if (v[0] > 40) { sumGs += v[0]; nGs++; }   // average over the airborne part, not taxi
        }
        for (double[] v : spo2.values()) if (v[0] > 0 && !(v[0] >= minSpo2)) minSpo2 = v[0];
        double dist = distanceM(f);

        MaterialCardView c = card();
        LinearLayout b = body(c);
        LinearLayout r1 = new LinearLayout(this);
        r1.addView(stat(duration(dur), "block time"), weight());
        r1.addView(stat(dist > 0 ? String.format(Locale.US, "%.1f", dist / 1852) : "—", "nm"), weight());
        r1.addView(stat(Double.isNaN(maxAlt) ? "—" : String.valueOf(Math.round(maxAlt)), "max ft"), weight());
        r1.addView(stat(String.format(Locale.US, "%.2f", f.optDouble("qnh", 1013.25) / IN_HG), f.has("qnh") ? "QNH inHg" : "std inHg"), weight());
        b.addView(r1);
        LinearLayout r2 = new LinearLayout(this);
        r2.addView(stat(nGs > 0 ? String.valueOf(Math.round(sumGs / nGs)) : "—", "avg GS kt"), weight());
        r2.addView(stat(maxGs > 0 ? String.valueOf(Math.round(maxGs)) : "—", "max GS kt"), weight());
        r2.addView(stat(f.optInt("avgHr") > 0 ? f.optInt("avgHr") + " / " + (f.optInt("maxHr") > 0 ? f.optInt("maxHr") : "—") : "—", "avg / max bpm"), weight());
        LinearLayout sp = (LinearLayout) stat(Double.isNaN(minSpo2) ? "—" : Math.round(minSpo2) + " %", "lowest SpO2");
        if (minSpo2 < 90) ((TextView) sp.getChildAt(0)).setTextColor(C_WARN);
        r2.addView(sp, weight());
        b.addView(spaced(r2, 12));
        content.addView(c, marginBottom(cardParams()));

        JSONArray gps = f.optJSONArray("gps");
        if (gps != null && gps.length() >= 2) {
            c = card();
            b = body(c);
            b.addView(label("Route", C_FLIGHT));
            b.addView(new RouteView(this, gps, C_FLIGHT), chartParams(280));
            content.addView(c, marginBottom(cardParams()));
        }

        c = card();
        b = body(c);
        b.addView(label("Altitude (baro)", C_FLIGHT));
        if (alt.size() < 2) {
            b.addView(text("No barometric altitude for this flight.", 13, MUTED, null));
        } else {
            double mn = 1e9;
            for (double[] v : alt.values()) mn = Math.min(mn, v[0]);
            b.addView(new ChartView(this)
                    .line(alt, 0, start, end, 30, Float.NaN, Float.NaN, "ft", C_FLIGHT)
                    .elapsedAxis()
                    .scrub((t, row) -> duration((int) (t - start)) + " · " + Math.round(row[0]) + " ft" + vs(alt, t, row[0])), chartParams(180));
            b.addView(spaced(text(String.format(Locale.US, "Max %d ft · min %d ft · QNH %.2f inHg%s", Math.round(maxAlt), Math.round(mn),
                    f.optDouble("qnh", 1013.25) / IN_HG, f.has("qnh") ? "" : " (std)"), 13, MUTED, null), 8));
        }
        content.addView(c, marginBottom(cardParams()));

        if (!gs.isEmpty()) {
            c = card();
            b = body(c);
            b.addView(label("Ground speed", C_FLIGHT));
            b.addView(new ChartView(this)
                    .line(gs, 0, start, end, 30, 0, Float.NaN, "kt", C_FLIGHT)
                    .elapsedAxis()
                    .scrub((t, row) -> duration((int) (t - start)) + " · " + Math.round(row[0]) + " kt"), chartParams(160));
            content.addView(c, marginBottom(cardParams()));
        }

        c = card();
        b = body(c);
        b.addView(label("Heart rate", C_HR));
        if (hr.isEmpty()) b.addView(text("No heart rate for this flight.", 13, MUTED, null));
        else b.addView(new ChartView(this)
                .line(hr, 0, start, end, 30, Float.NaN, Float.NaN, "bpm", C_HR)
                .elapsedAxis()
                .scrub((t, row) -> duration((int) (t - start)) + " · " + (int) row[0] + " bpm"), chartParams(160));
        content.addView(c, marginBottom(cardParams()));

        c = card();
        b = body(c);
        b.addView(label("SpO2", C_SPO2));
        if (spo2.isEmpty()) b.addView(text("No SpO2 readings", 13, MUTED, null));
        for (Map.Entry<Long, double[]> e : spo2.entrySet()) {
            LinearLayout row = new LinearLayout(this);
            row.setPadding(0, px(5), 0, px(5));
            row.addView(text(clock(e.getKey()) + "  +" + duration((int) (e.getKey() - start)), 14, MUTED, null), weight());
            Map.Entry<Long, double[]> a = alt.floorEntry(e.getKey());
            row.addView(text(a != null && e.getKey() - a.getKey() <= 30 ? Math.round(a.getValue()[0] / 100) * 100 + " ft" : "", 14, MUTED, null), weight());
            double v = e.getValue()[0];
            TextView pv = text(Math.round(v) + " %", 15, v < 90 ? C_WARN : TEXT, Typeface.create("sans-serif-medium", Typeface.NORMAL));
            pv.setGravity(Gravity.END);
            row.addView(pv, weight());
            b.addView(row);
        }
        if (!spo2.isEmpty())
            b.addView(spaced(text("Spot checks with baro altitude; below 90 % in red.", 12, MUTED, null), 6));
        content.addView(c, marginBottom(cardParams()));

        if (gps != null && gps.length() >= 2) {
            com.google.android.material.button.MaterialButton gpx = outlined("Export GPX", C_FLIGHT);
            gpx.setOnClickListener(v -> shareGpx(f, "Flight " + DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm")
                    .format(Instant.ofEpochSecond(start).atZone(ZoneId.systemDefault())), alt));
            content.addView(gpx, cardParams());
        }
    }

    /** Vertical speed (fpm, rounded to 10) over the last ~30 s, as " · +500 fpm", or "". */
    private static String vs(TreeMap<Long, double[]> alt, long t, double ft) {
        Map.Entry<Long, double[]> p = alt.floorEntry(t - 30);
        if (p == null || p.getKey() >= t) return "";
        return String.format(Locale.US, " · %+d fpm", Math.round((ft - p.getValue()[0]) * 60 / (t - p.getKey()) / 10) * 10);
    }
}
