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

import android.content.Intent;
import android.content.res.ColorStateList;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.os.Bundle;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.ImageButton;
import android.widget.LinearLayout;
import android.widget.TextView;

import androidx.appcompat.app.AppCompatActivity;
import androidx.core.content.ContextCompat;

import com.google.android.material.card.MaterialCardView;

import org.asteroidos.sync.R;

import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.Locale;

/** Shared look of the health screens: palette, cards, text and layout helpers. */
abstract class HealthBase extends AppCompatActivity {
    static final int BG = 0xFF0D1117, CARD = 0xFF161B22, CARD_HI = 0xFF1F2630, TEXT = 0xFFF0F3F6, MUTED = 0xFF8B949E;
    static final int C_BATTERY = 0xFFF5A524, C_STEPS = 0xFF3DD6C3, C_HR = 0xFFFF5C7A, C_SLEEP = 0xFF9D8CFF,
            C_SPO2 = 0xFF58A6FF, C_WORKOUT = 0xFFFF9E57, C_STRESS = 0xFF7EE787, C_FLIGHT = 0xFF6CCFF6, C_WARN = 0xFFFF5C7A;
    /** Heart-rate zones 0-5: rest below 50 %, then 50/60/70/80/90 % of max HR. */
    static final String[] ZONE_NAMES = {"Rest", "Warm-up", "Fat burn", "Cardio", "Hard", "Peak"};
    static final int[] ZONE_COLORS = {0xFF8FA3BF, 0xFF58A6FF, 0xFF3DD6C3, 0xFFF5D547, 0xFFFF9E57, 0xFFFF5C7A};

    protected HealthStore store;
    protected float dp;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        dp = getResources().getDisplayMetrics().density;
        store = HealthStore.get(this);
        getWindow().setStatusBarColor(BG);
        getWindow().setNavigationBarColor(BG);
    }

    static float maxHr(float[] zoneBounds) {
        return zoneBounds[1] * 2;
    }

    /** Zone index (0-5) of a bpm. */
    static int zoneOf(double bpm, float[] zoneBounds) {
        int z = 0;
        for (int i = 1; i < zoneBounds.length; i++) if (bpm >= zoneBounds[i]) z = i;
        return z;
    }

    /** Zone lower bounds in bpm (zone 0 = 0) from the watch profile's age (220 - age). */
    float[] zoneBounds() {
        int age = store.profile("age", 0);
        float max = 220 - (age > 0 && age < 100 ? age : 30);
        return new float[]{0, max * .5f, max * .6f, max * .7f, max * .8f, max * .9f};
    }

    /** Stress level name and colour (stock 0-100 stress index). */
    static String stressName(double v) {
        return v < 26 ? "Relaxed" : v < 51 ? "Normal" : v < 76 ? "Elevated" : "High";
    }

    static int stressColor(double v) {
        return v < 26 ? 0xFF58A6FF : v < 51 ? C_STRESS : v < 76 ? 0xFFF5A524 : 0xFFFF5C7A;
    }

    /** Column {@code col} of each row as a one-column series (NaN / non-positive values dropped). */
    static java.util.TreeMap<Long, double[]> column(java.util.NavigableMap<Long, double[]> rows, int col) {
        java.util.TreeMap<Long, double[]> out = new java.util.TreeMap<>();
        for (java.util.Map.Entry<Long, double[]> e : rows.entrySet()) {
            double v = e.getValue().length > col ? e.getValue()[col] : Double.NaN;
            if (v > 0) out.put(e.getKey(), new double[]{v});
        }
        return out;
    }

    /** Card label with a "Details" hint on the right. */
    protected View labelRow(String s, int color) {
        LinearLayout r = new LinearLayout(this);
        r.setGravity(Gravity.CENTER_VERTICAL);
        r.addView(label(s, color), new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        TextView more = text("Details  ›", 12, MUTED, Typeface.create("sans-serif-medium", Typeface.NORMAL));
        more.setPadding(0, 0, 0, px(6));
        r.addView(more);
        return r;
    }

    /** Tapping the card opens the metric's history screen. */
    protected void opens(MaterialCardView c, String metric) {
        c.setRippleColor(ColorStateList.valueOf(0x22FFFFFF));
        c.setOnClickListener(v -> startActivity(new Intent(this, MetricActivity.class).putExtra(MetricActivity.EXTRA_METRIC, metric)));
    }

    /** Time per HR zone (seconds), zone 5 first, bars scaled to the largest zone. */
    protected View zoneBars(int[] secs, float[] bounds) {
        LinearLayout l = new LinearLayout(this);
        l.setOrientation(LinearLayout.VERTICAL);
        int max = 1, total = 0;
        for (int s : secs) { max = Math.max(max, s); total += s; }
        for (int i = secs.length - 1; i >= 0; i--) {
            LinearLayout row = new LinearLayout(this);
            row.setGravity(Gravity.CENTER_VERTICAL);
            row.setPadding(0, px(5), 0, px(5));
            LinearLayout names = new LinearLayout(this);
            names.setOrientation(LinearLayout.VERTICAL);
            names.addView(text("Zone " + i + " · " + ZONE_NAMES[i], 13, TEXT, null));
            names.addView(text((i == 0 ? "< " + Math.round(bounds[1]) : Math.round(bounds[i]) + (i + 1 < bounds.length ? "–" + (Math.round(bounds[i + 1]) - 1) : "+")) + " bpm", 11, MUTED, null));
            row.addView(names, new LinearLayout.LayoutParams(px(118), ViewGroup.LayoutParams.WRAP_CONTENT));
            LinearLayout track = new LinearLayout(this);
            GradientDrawable tbg = new GradientDrawable();
            tbg.setCornerRadius(px(6));
            tbg.setColor(CARD_HI);
            track.setBackground(tbg);
            View bar = new View(this);
            GradientDrawable bbg = new GradientDrawable();
            bbg.setCornerRadius(px(6));
            bbg.setColor(ZONE_COLORS[i]);
            bar.setBackground(bbg);
            track.addView(bar, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, secs[i]));
            track.addView(new View(this), new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, max - secs[i]));
            row.addView(track, new LinearLayout.LayoutParams(0, px(12), 1));
            TextView t = text(secs[i] >= 3600 ? hours(secs[i] / 3600.0) : duration(secs[i]), 13, secs[i] > 0 ? TEXT : MUTED, null);
            t.setGravity(Gravity.END);
            row.addView(t, new LinearLayout.LayoutParams(px(64), ViewGroup.LayoutParams.WRAP_CONTENT));
            l.addView(row);
        }
        return l;
    }

    /** One workout as a list row (sport badge, date, duration, distance / bpm, kcal); tap opens its page. */
    protected View deleteButton(long startMs, String what) {
        android.widget.ImageButton b = iconButton(org.asteroidos.sync.R.drawable.ic_health_delete, v ->
                new com.google.android.material.dialog.MaterialAlertDialogBuilder(this)
                        .setTitle("Delete this " + what + "?")
                        .setMessage("It is removed from the phone and the watch, with its heart rate and route. This cannot be undone.")
                        .setNegativeButton(android.R.string.cancel, null)
                        .setPositiveButton("Delete", (d, w) -> {
                            org.asteroidos.sync.connectivity.HealthService.deleteWorkout(this, startMs);
                            finish();
                        })
                        .show());
        b.setContentDescription("Delete " + what);
        return b;
    }

    protected View workoutRow(org.json.JSONObject w) {
        long key = w.optLong("start");
        LinearLayout row = new LinearLayout(this);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(0, px(10), 0, px(10));
        row.setBackground(ContextCompat.getDrawable(this, R.drawable.health_ripple));
        String sport = w.optString("sport", "");
        TextView badge = text(sport.isEmpty() ? "•" : sport.substring(0, 1).toUpperCase(Locale.ROOT), 15, 0xFF000000, Typeface.DEFAULT_BOLD);
        badge.setGravity(Gravity.CENTER);
        GradientDrawable bg = new GradientDrawable();
        bg.setShape(GradientDrawable.OVAL);
        bg.setColor(C_WORKOUT);
        badge.setBackground(bg);
        row.addView(badge, new LinearLayout.LayoutParams(px(38), px(38)));
        LinearLayout t = new LinearLayout(this);
        t.setOrientation(LinearLayout.VERTICAL);
        t.setPadding(px(14), 0, 0, 0);
        t.addView(text(w.optString("sport", "Workout"), 16, TEXT, null));
        t.addView(text(DateTimeFormatter.ofPattern("EEE d MMM, HH:mm", Locale.getDefault())
                .format(Instant.ofEpochMilli(key).atZone(ZoneId.systemDefault())), 13, MUTED, null));
        row.addView(t, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        LinearLayout r = new LinearLayout(this);
        r.setOrientation(LinearLayout.VERTICAL);
        r.setGravity(Gravity.END);
        r.addView(text(duration(w.optInt("duration")), 16, TEXT, null));
        String sub = (w.optInt("distance") > 0 ? km(w.optInt("distance")) : w.optInt("avgHr") > 0 ? w.optInt("avgHr") + " bpm" : "")
                + (w.optInt("kcal") > 0 ? " · " + w.optInt("kcal") + " kcal" : "");
        r.addView(text(sub.startsWith(" · ") ? sub.substring(3) : sub, 13, MUTED, null));
        row.addView(r);
        TextView chev = text("›", 20, MUTED, null);
        chev.setPadding(px(12), 0, 0, px(2));
        row.addView(chev);
        row.setOnClickListener(v -> startActivity(new Intent(this, WorkoutActivity.class).putExtra(WorkoutActivity.EXTRA_START, key)));
        return row;
    }

    /** One flight as a list row (date, off-block–on-block times, block time, nm · max ft); tap opens its page. */
    protected View flightRow(org.json.JSONObject f) {
        long key = f.optLong("start");
        LinearLayout row = new LinearLayout(this);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(0, px(10), 0, px(10));
        row.setBackground(ContextCompat.getDrawable(this, R.drawable.health_ripple));
        TextView badge = text("\u2708", 17, 0xFF000000, Typeface.DEFAULT_BOLD);
        badge.setGravity(Gravity.CENTER);
        GradientDrawable bg = new GradientDrawable();
        bg.setShape(GradientDrawable.OVAL);
        bg.setColor(C_FLIGHT);
        badge.setBackground(bg);
        row.addView(badge, new LinearLayout.LayoutParams(px(38), px(38)));
        LinearLayout t = new LinearLayout(this);
        t.setOrientation(LinearLayout.VERTICAL);
        t.setPadding(px(14), 0, 0, 0);
        t.addView(text(DateTimeFormatter.ofPattern("EEE d MMM", Locale.getDefault())
                .format(Instant.ofEpochMilli(key).atZone(ZoneId.systemDefault())), 16, TEXT, null));
        long end = f.optLong("end", key + f.optLong("duration") * 1000);
        t.addView(text(clock(key / 1000) + "–" + clock(end / 1000), 13, MUTED, null));
        row.addView(t, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        LinearLayout r = new LinearLayout(this);
        r.setOrientation(LinearLayout.VERTICAL);
        r.setGravity(Gravity.END);
        r.addView(text(duration(f.optInt("duration")), 16, TEXT, null));
        String sub = (f.optDouble("distance", 0) > 0 ? nm(f.optDouble("distance")) : "")
                + (f.optDouble("maxAltFt", 0) > 0 ? " · " + Math.round(f.optDouble("maxAltFt")) + " ft" : "");
        r.addView(text(sub.startsWith(" · ") ? sub.substring(3) : sub, 13, MUTED, null));
        row.addView(r);
        TextView chev = text("›", 20, MUTED, null);
        chev.setPadding(px(12), 0, 0, px(2));
        row.addView(chev);
        row.setOnClickListener(v -> startActivity(new Intent(this, FlightActivity.class).putExtra(FlightActivity.EXTRA_START, key)));
        return row;
    }

    static String nm(double m) {
        return String.format(Locale.US, "%.1f nm", m / 1852);
    }

    static String km(int m) {
        return String.format(Locale.US, "%.2f km", m / 1000.0);
    }

    /** Pace m'ss" per km of {@code m} metres in {@code s} seconds. */
    static String pace(int s, int m) {
        if (m < 50) return "—";
        int p = Math.round(s * 1000f / m);
        return p / 60 + "'" + String.format(Locale.US, "%02d", p % 60) + "\"";
    }

    static final String[] TAGS = {"Caffeine late", "Alcohol", "Late meal", "Hard workout", "Stress", "Sick", "Travel"};

    /** Pick the tags of day {@code d} (presets, the user's own earlier ones, or a new custom one). */
    protected void tagDialog(java.time.LocalDate d, Runnable done) {
        java.util.LinkedHashSet<String> names = new java.util.LinkedHashSet<>(java.util.Arrays.asList(TAGS));
        for (java.util.List<String> l : store.allTags().values()) names.addAll(l);
        java.util.List<String> cur = store.tags(d);
        names.addAll(cur);
        String[] items = names.toArray(new String[0]);
        boolean[] on = new boolean[items.length];
        for (int i = 0; i < items.length; i++) on[i] = cur.contains(items[i]);
        new com.google.android.material.dialog.MaterialAlertDialogBuilder(this)
                .setTitle("Tags · " + DateTimeFormatter.ofPattern("EEE d MMM", Locale.getDefault()).format(d))
                .setMultiChoiceItems(items, on, (dlg, i, c) -> on[i] = c)
                .setNegativeButton(android.R.string.cancel, null)
                .setNeutralButton("Custom…", (dlg, w) -> {
                    android.widget.EditText e = new android.widget.EditText(this);
                    e.setSingleLine();
                    new com.google.android.material.dialog.MaterialAlertDialogBuilder(this).setTitle("Custom tag").setView(e)
                            .setNegativeButton(android.R.string.cancel, null)
                            .setPositiveButton(android.R.string.ok, (d2, w2) -> {
                                String t = e.getText().toString().trim();
                                java.util.List<String> l = store.tags(d);
                                if (!t.isEmpty() && !l.contains(t)) { l.add(t); store.setTags(d, l); }
                                done.run();
                            }).show();
                })
                .setPositiveButton(android.R.string.ok, (dlg, w) -> {
                    java.util.List<String> l = new java.util.ArrayList<>();
                    for (int i = 0; i < items.length; i++) if (on[i]) l.add(items[i]);
                    store.setTags(d, l);
                    done.run();
                }).show();
    }

    /** Share the whole raw store (health.json) via the share sheet. */
    protected void exportRaw() {
        try {
            java.io.File dir = new java.io.File(getCacheDir(), "export");
            dir.mkdirs();
            java.io.File f = new java.io.File(dir, "health-raw-" + java.time.LocalDate.now() + ".json");
            store.exportRaw(f);
            android.net.Uri uri = androidx.core.content.FileProvider.getUriForFile(this, getPackageName() + ".fileprovider", f);
            startActivity(Intent.createChooser(new Intent(Intent.ACTION_SEND).setType("application/json")
                    .putExtra(Intent.EXTRA_STREAM, uri).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION), "Export all raw data"));
        } catch (java.io.IOException e) {
            android.widget.Toast.makeText(this, "Export failed: " + e.getMessage(), android.widget.Toast.LENGTH_LONG).show();
        }
    }

    /**
     * GPX 1.1 track (trkpt lat/lon, ele, time; HR as Garmin TrackPointExtension) shared via the share sheet. {@code altFt}
     * (epoch s -> {ft}, e.g. a flight's baro altitude) replaces the GNSS ellipsoid height when a sample is within 10 s.
     */
    protected void shareGpx(org.json.JSONObject w, String name, java.util.TreeMap<Long, double[]> altFt) {
        long start = w.optLong("start") / 1000;
        java.util.TreeMap<Long, double[]> hr = HealthStore.workoutHr(w);
        DateTimeFormatter iso = DateTimeFormatter.ISO_INSTANT;
        String sport = w.optString("sport", "Workout");
        StringBuilder g = new StringBuilder("<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n"
                + "<gpx version=\"1.1\" creator=\"AsteroidOS dace\" xmlns=\"http://www.topografix.com/GPX/1/1\" "
                + "xmlns:gpxtpx=\"http://www.garmin.com/xmlschemas/TrackPointExtension/v1\">\n"
                + "<metadata><time>" + iso.format(Instant.ofEpochSecond(start)) + "</time></metadata>\n<trk><name>"
                + name + "</name><type>" + sport.toLowerCase(Locale.ROOT) + "</type><trkseg>\n");
        org.json.JSONArray gps = w.optJSONArray("gps");
        for (int i = 0; gps != null && i < gps.length(); i++) {
            org.json.JSONArray p = gps.optJSONArray(i);
            if (p == null || p.length() < 4) continue;
            long t = start + p.optLong(0);
            java.util.Map.Entry<Long, double[]> a = altFt.floorEntry(t);
            double ele = a != null && t - a.getKey() <= 10 ? a.getValue()[0] / 3.28084 : p.optDouble(3);
            g.append(String.format(Locale.US, "<trkpt lat=\"%.7f\" lon=\"%.7f\"><ele>%.1f</ele><time>%s</time>",
                    p.optDouble(1), p.optDouble(2), ele, iso.format(Instant.ofEpochSecond(t))));
            java.util.Map.Entry<Long, double[]> h = hr.floorEntry(t);
            if (h != null && t - h.getKey() <= 10)
                g.append("<extensions><gpxtpx:TrackPointExtension><gpxtpx:hr>").append((int) h.getValue()[0])
                        .append("</gpxtpx:hr></gpxtpx:TrackPointExtension></extensions>");
            g.append("</trkpt>\n");
        }
        g.append("</trkseg></trk>\n</gpx>\n");
        try {
            java.io.File dir = new java.io.File(getCacheDir(), "gpx");
            dir.mkdirs();
            java.io.File f = new java.io.File(dir, sport.toLowerCase(Locale.ROOT) + "-"
                    + DateTimeFormatter.ofPattern("yyyyMMdd-HHmm").format(Instant.ofEpochSecond(start).atZone(ZoneId.systemDefault())) + ".gpx");
            try (java.io.FileOutputStream o = new java.io.FileOutputStream(f)) {
                o.write(g.toString().getBytes(java.nio.charset.StandardCharsets.UTF_8));
            }
            android.net.Uri uri = androidx.core.content.FileProvider.getUriForFile(this, getPackageName() + ".fileprovider", f);
            startActivity(Intent.createChooser(new Intent(Intent.ACTION_SEND).setType("application/gpx+xml")
                    .putExtra(Intent.EXTRA_STREAM, uri).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION), "Export GPX"));
        } catch (java.io.IOException e) {
            android.widget.Toast.makeText(this, "GPX export failed: " + e.getMessage(), android.widget.Toast.LENGTH_LONG).show();
        }
    }

    protected com.google.android.material.button.MaterialButton outlined(String label, int accent) {
        com.google.android.material.button.MaterialButton mb = new com.google.android.material.button.MaterialButton(
                this, null, com.google.android.material.R.attr.materialButtonOutlinedStyle);
        mb.setText(label);
        mb.setTextColor(accent);
        mb.setStrokeColor(ColorStateList.valueOf(0x33FFFFFF));
        return mb;
    }

    // ---------------------------------------------------------------- view helpers

    protected int px(float v) {
        return Math.round(v * dp);
    }

    protected TextView text(String s, float sp, int color, Typeface tf) {
        TextView t = new TextView(this);
        t.setText(s);
        t.setTextSize(sp);
        t.setTextColor(color);
        if (tf != null) t.setTypeface(tf);
        return t;
    }

    protected TextView label(String s, int color) {
        TextView t = text(s.toUpperCase(Locale.getDefault()), 12, color, Typeface.create("sans-serif-medium", Typeface.NORMAL));
        t.setLetterSpacing(0.08f);
        t.setPadding(0, 0, 0, px(6));
        return t;
    }

    protected View chip(String s, int color) {
        TextView t = text(s, 13, color, Typeface.create("sans-serif-medium", Typeface.NORMAL));
        t.setPadding(px(12), px(5), px(12), px(5));
        GradientDrawable bg = new GradientDrawable();
        bg.setCornerRadius(px(50));
        bg.setColor((color & 0x00FFFFFF) | 0x26000000);
        t.setBackground(bg);
        return t;
    }

    protected View stat(String value, String caption) {
        LinearLayout l = new LinearLayout(this);
        l.setOrientation(LinearLayout.VERTICAL);
        l.addView(text(value, 17, TEXT, Typeface.create("sans-serif-medium", Typeface.NORMAL)));
        l.addView(text(caption, 12, MUTED, null));
        return l;
    }

    protected View dotLabel(String s, int color) {
        LinearLayout l = new LinearLayout(this);
        l.setGravity(Gravity.CENTER_VERTICAL);
        l.setPadding(0, 0, px(16), 0);
        View dot = new View(this);
        GradientDrawable bg = new GradientDrawable();
        bg.setShape(GradientDrawable.OVAL);
        bg.setColor(color);
        dot.setBackground(bg);
        l.addView(dot, new LinearLayout.LayoutParams(px(8), px(8)));
        TextView t = text(s, 12, MUTED, null);
        t.setPadding(px(6), 0, 0, 0);
        l.addView(t);
        return l;
    }

    protected ImageButton iconButton(int icon, View.OnClickListener l) {
        ImageButton b = new ImageButton(this);
        b.setImageResource(icon);
        b.setColorFilter(TEXT);
        b.setBackground(ContextCompat.getDrawable(this, R.drawable.health_ripple));
        b.setPadding(px(12), px(12), px(12), px(12));
        b.setOnClickListener(l);
        b.setLayoutParams(new LinearLayout.LayoutParams(px(48), px(48)));
        return b;
    }

    protected MaterialCardView card() {
        MaterialCardView c = new MaterialCardView(this);
        c.setCardBackgroundColor(CARD);
        c.setRadius(px(22));
        c.setCardElevation(0);
        c.setStrokeWidth(px(1));
        c.setStrokeColor(0x14FFFFFF);
        return c;
    }

    protected LinearLayout body(MaterialCardView c) {
        LinearLayout b = new LinearLayout(this);
        b.setOrientation(LinearLayout.VERTICAL);
        b.setPadding(px(18), px(16), px(18), px(16));
        c.addView(b, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        return b;
    }

    protected <T extends View> T spaced(T v, int topDp) {
        v.setPadding(v.getPaddingLeft(), v.getPaddingTop() + px(topDp), v.getPaddingRight(), v.getPaddingBottom());
        return v;
    }

    protected LinearLayout.LayoutParams padBottom(int px) {
        LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        p.bottomMargin = px;
        return p;
    }

    protected LinearLayout.LayoutParams weight() {
        return new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1);
    }

    protected LinearLayout.LayoutParams cardParams() {
        return new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
    }

    protected LinearLayout.LayoutParams marginBottom(LinearLayout.LayoutParams p) {
        p.bottomMargin = px(12);
        return p;
    }

    protected LinearLayout.LayoutParams chartParams(int heightDp) {
        LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, px(heightDp));
        p.topMargin = px(10);
        return p;
    }

    static String clock(long epoch) {
        return DateTimeFormatter.ofPattern("HH:mm").format(Instant.ofEpochSecond(epoch).atZone(ZoneId.systemDefault()));
    }

    static String hours(double h) {
        if (h >= 48) return Math.round(h / 24) + " days";
        int m = (int) Math.round(h * 60);
        return m / 60 + "h " + String.format(Locale.US, "%02d", m % 60) + "m";
    }

    static String duration(int s) {
        return s >= 3600 ? s / 3600 + ":" + String.format(Locale.US, "%02d:%02d", s % 3600 / 60, s % 60)
                : s / 60 + ":" + String.format(Locale.US, "%02d", s % 60);
    }
}
