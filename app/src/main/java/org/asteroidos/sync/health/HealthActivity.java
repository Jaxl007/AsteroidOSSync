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

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.res.ColorStateList;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.text.format.DateUtils;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.ImageButton;
import android.widget.LinearLayout;
import android.widget.TextView;

import androidx.appcompat.app.AppCompatActivity;
import androidx.core.content.ContextCompat;
import androidx.core.widget.NestedScrollView;
import androidx.swiperefreshlayout.widget.SwipeRefreshLayout;

import com.google.android.material.button.MaterialButton;
import com.google.android.material.button.MaterialButtonToggleGroup;
import com.google.android.material.card.MaterialCardView;
import com.google.android.material.dialog.MaterialAlertDialogBuilder;
import com.google.android.material.materialswitch.MaterialSwitch;
import com.google.android.material.progressindicator.LinearProgressIndicator;
import com.google.android.material.slider.Slider;
import com.google.android.material.snackbar.Snackbar;

import org.asteroidos.sync.R;
import org.asteroidos.sync.connectivity.HealthService;
import org.json.JSONObject;

import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.time.format.TextStyle;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.NavigableMap;

/** Health dashboard: battery, steps, heart rate, sleep, SpO2, workouts and the watch's power settings. */
public class HealthActivity extends HealthBase {
    private static final int[] ESS_LEVELS = {0, 5, 10, 15, 20};
    private static final int[] HR_LEVELS = {1, 300, 600, 1800, 0};
    private static final String[] HR_LABELS = {"Always", "5 min", "10 min", "30 min", "Off"};
    private static final int[] SPO2N_LEVELS = {0, 600, 900, 1800};
    private static final String[] SPO2N_LABELS = {"Off", "10 min", "15 min", "30 min"};
    private int gen;   // drops stale background insight results

    private LinearLayout content;
    private SwipeRefreshLayout refresh;
    private LinearProgressIndicator progress;
    private TextView subtitle;
    private final Handler handler = new Handler(Looper.getMainLooper());
    private final Runnable syncTimeout = () -> {
        stopProgress();
        snack(store.hasData() ? "Watch not connected, showing saved data" : "Connect the watch to sync");
    };
    private boolean building;   // suppress setting writes while the UI is (re)built

    private final BroadcastReceiver stateReceiver = new BroadcastReceiver() {
        @Override
        public void onReceive(Context context, Intent intent) {
            int p = intent.getIntExtra(HealthService.EXTRA_PROGRESS, -1);
            handler.removeCallbacks(syncTimeout);
            if (p == 101) {
                stopProgress();
                rebuild();
            } else if (p < 0) {
                stopProgress();
                snack("Sync failed");
            } else {
                progress.setVisibility(View.VISIBLE);
                progress.setIndeterminate(false);
                progress.setProgressCompat(p, true);
                handler.postDelayed(syncTimeout, 30000);
            }
        }
    };

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);

        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(BG);

        // header
        LinearLayout header = new LinearLayout(this);
        header.setGravity(Gravity.CENTER_VERTICAL);
        header.setPadding(px(8), px(14), px(12), px(6));
        ImageButton back = iconButton(R.drawable.ic_health_back, v -> finish());
        LinearLayout titles = new LinearLayout(this);
        titles.setOrientation(LinearLayout.VERTICAL);
        titles.addView(text("Health", 28, TEXT, Typeface.create("sans-serif-medium", Typeface.NORMAL)));
        subtitle = text("", 13, MUTED, null);
        titles.addView(subtitle);
        header.addView(back);
        header.addView(titles, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        header.addView(iconButton(R.drawable.ic_health_sync, v -> requestSync()));
        root.addView(header);

        progress = new LinearProgressIndicator(this);
        progress.setIndicatorColor(C_BATTERY);
        progress.setTrackColor(0x00000000);
        progress.setVisibility(View.INVISIBLE);
        root.addView(progress, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, px(3)));

        refresh = new SwipeRefreshLayout(this);
        refresh.setColorSchemeColors(C_BATTERY);
        refresh.setProgressBackgroundColorSchemeColor(CARD_HI);
        refresh.setOnRefreshListener(this::requestSync);
        NestedScrollView scroll = new NestedScrollView(this);
        content = new LinearLayout(this);
        content.setOrientation(LinearLayout.VERTICAL);
        content.setPadding(px(14), px(6), px(14), px(28));
        scroll.addView(content);
        refresh.addView(scroll);
        root.addView(refresh, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1));
        setContentView(root);

        ContextCompat.registerReceiver(this, stateReceiver, new IntentFilter(HealthService.ACTION_STATE), ContextCompat.RECEIVER_NOT_EXPORTED);
        rebuild();
        requestSync();
    }

    private boolean resumedOnce;

    @Override
    protected void onResume() {   // pick up sleep corrections made on the detail screen
        super.onResume();
        if (resumedOnce) rebuild();
        resumedOnce = true;
    }

    @Override
    protected void onDestroy() {
        unregisterReceiver(stateReceiver);
        handler.removeCallbacksAndMessages(null);
        super.onDestroy();
    }

    private void requestSync() {
        progress.setVisibility(View.VISIBLE);
        progress.setIndeterminate(true);
        sendBroadcast(new Intent(HealthService.ACTION_SYNC).setPackage(getPackageName()));
        handler.removeCallbacks(syncTimeout);
        handler.postDelayed(syncTimeout, 15000);
    }

    private void stopProgress() {
        progress.setVisibility(View.INVISIBLE);
        refresh.setRefreshing(false);
    }

    private void snack(String msg) {
        Snackbar.make(content, msg, Snackbar.LENGTH_SHORT).show();
    }

    // ---------------------------------------------------------------- dashboard

    private void rebuild() {
        building = true;
        content.removeAllViews();
        long synced = store.syncedAtMs();
        subtitle.setText(synced > 0
                ? "Synced " + DateUtils.getRelativeTimeSpanString(synced, System.currentTimeMillis(), DateUtils.MINUTE_IN_MILLIS)
                : "Not synced yet");
        if (!store.hasData()) {
            MaterialCardView c = card();
            LinearLayout b = body(c);
            b.addView(text("No health data yet", 18, TEXT, null));
            b.addView(spaced(text("Keep the watch connected; data syncs automatically when it connects, or pull down to sync now.", 14, MUTED, null), 6));
            content.addView(c);
            building = false;
            return;
        }
        long now = System.currentTimeMillis() / 1000;
        LinearLayout alerts = new LinearLayout(this);
        alerts.setOrientation(LinearLayout.VERTICAL);
        content.addView(alerts);
        TextView[] ready = readinessCard();
        batteryCard(now);
        LinearLayout row = new LinearLayout(this);
        row.addView(stepsTile(), new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        View gap = new View(this);
        row.addView(gap, new LinearLayout.LayoutParams(px(12), 1));
        row.addView(hrTile(now), new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        content.addView(row, marginBottom(new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)));
        TextView summary = insightsRow();
        loadInsights(alerts, summary, ready);
        stepsCard();
        heartCard(now);
        sleepCard();
        spo2Card(now);
        stressCard(now);
        workoutsCard();
        flightsCard();
        settingsCard();
        building = false;
    }

    /** Important findings (InsightsAnalyzer.important, ~2 months of nights) worked out off the UI thread. */
    private void loadInsights(LinearLayout alerts, TextView summary, TextView[] ready) {
        final int g = ++gen;
        new Thread(() -> {
            List<InsightsAnalyzer.Alert> al = InsightsAnalyzer.important(store, today(), ZoneId.systemDefault(), System.currentTimeMillis() / 1000);
            InsightsAnalyzer.Readiness r = InsightsAnalyzer.readiness(store, today(), ZoneId.systemDefault());
            boolean over = InsightsAnalyzer.nightOver(store, InsightsAnalyzer.night(store, today(), ZoneId.systemDefault()));
            runOnUiThread(() -> {
                if (g != gen || isFinishing()) return;
                ready[0].setText(r.score >= 0 ? String.valueOf(r.score) : "—");
                if (r.score >= 0) ready[0].setTextColor(InsightsActivity.readyColor(r.score));
                ready[1].setText(r.parts.isEmpty() ? "No sleep detected last night"
                        : r.score < 0 ? "Calibrating: " + r.baselineNights + " of " + InsightsAnalyzer.MIN_BASELINE + " nights"
                        : !over ? "So far. Final once you're up and synced"
                        : r.score < InsightsAnalyzer.READY_LOW ? "Low: take it easy today" : r.score < 80 ? "About your usual" : "Better than your usual");
                for (InsightsAnalyzer.Alert a : al) alerts.addView(InsightsActivity.alertCard(this, a), marginBottom(cardParams()));
                summary.setText(al.isEmpty() ? "All normal" : al.size() == 1 ? al.get(0).title : al.size() + " need a look");
                summary.setTextColor(al.isEmpty() ? MUTED : 0xFFFF9E57);
            });
        }, "insights").start();
    }

    /** Score of the morning, filled in by loadInsights: {score, one-line verdict}. */
    private TextView[] readinessCard() {
        MaterialCardView c = card();
        LinearLayout r = new LinearLayout(this);
        r.setGravity(Gravity.CENTER_VERTICAL);
        r.setPadding(px(18), px(12), px(18), px(12));
        LinearLayout l = new LinearLayout(this);
        l.setOrientation(LinearLayout.VERTICAL);
        l.addView(label("Readiness", InsightsActivity.C_READY));
        TextView verdict = text("…", 14, MUTED, null), score = text("", 40, TEXT, Typeface.create("sans-serif-light", Typeface.NORMAL));
        l.addView(verdict);
        r.addView(l, weight());
        r.addView(score);
        c.addView(r);
        c.setRippleColor(ColorStateList.valueOf(0x22FFFFFF));
        c.setOnClickListener(v -> startActivity(new Intent(this, InsightsActivity.class).putExtra(InsightsActivity.EXTRA_SCREEN, InsightsActivity.READINESS)));
        content.addView(c, marginBottom(cardParams()));
        return new TextView[]{score, verdict};
    }

    /** One compact row; everything else is on the Insights screen. Returns the summary text view. */
    private TextView insightsRow() {
        MaterialCardView c = card();
        LinearLayout r = new LinearLayout(this);
        r.setGravity(Gravity.CENTER_VERTICAL);
        r.setPadding(px(18), px(12), px(18), px(12));
        r.addView(text("Insights", 15, InsightsActivity.C_READY, Typeface.create("sans-serif-medium", Typeface.NORMAL)), weight());
        TextView summary = text("…", 13, MUTED, null);
        r.addView(summary);
        r.addView(text("  ›", 15, MUTED, null));
        c.addView(r);
        c.setRippleColor(ColorStateList.valueOf(0x22FFFFFF));
        c.setOnClickListener(v -> startActivity(new Intent(this, InsightsActivity.class)));
        content.addView(c, marginBottom(cardParams()));
        return summary;
    }

    private void batteryCard(long now) {
        MaterialCardView c = card();
        LinearLayout b = body(c);
        b.addView(labelRow("Watch battery", C_BATTERY));
        opens(c, MetricActivity.BATTERY);
        Map.Entry<Long, double[]> last = store.last("battery");
        NavigableMap<Long, double[]> day = store.range("battery", now - 86400, now + 60);
        LinearLayout hero = new LinearLayout(this);
        hero.setGravity(Gravity.BOTTOM);
        int cap = last != null ? (int) last.getValue()[0] : 0;
        int status = last != null && last.getValue().length > 1 ? (int) last.getValue()[1] : HealthStore.ST_OTHER;
        hero.addView(text(cap + "", 48, TEXT, Typeface.create("sans-serif-light", Typeface.NORMAL)));
        hero.addView(text("%", 20, MUTED, null), padBottom(px(9)));
        View sp = new View(this);
        hero.addView(sp, new LinearLayout.LayoutParams(0, 1, 1));
        hero.addView(chip(status == HealthStore.ST_CHARGING ? "Charging" : status == HealthStore.ST_FULL ? "Full"
                : status == HealthStore.ST_DISCHARGING ? "On battery" : "Unknown",
                status == HealthStore.ST_DISCHARGING ? C_BATTERY : C_STEPS), padBottom(px(12)));
        b.addView(hero);

        // drain over the most recent discharge stretch (up to 6 h)
        double[] drain = drain(store.range("battery", now - 6 * 3600, now + 60));
        LinearLayout stats = new LinearLayout(this);
        boolean onBattery = status == HealthStore.ST_DISCHARGING;
        stats.addView(stat(drain != null ? String.format(Locale.US, "%.1f %%/h", drain[0]) : "—", onBattery ? "drain" : "last drain"), weight());
        stats.addView(onBattery
                ? stat(drain != null && drain[0] > 0.05 ? hours(cap / drain[0]) : "—", "left at this rate")
                : stat(drain != null && drain[0] > 0.05 ? hours(100 / drain[0]) : "—", "full charge lasts"), weight());
        stats.addView(stat(drain != null ? Math.round(drain[1]) + " mA" : "—", "average draw"), weight());
        b.addView(spaced(stats, 6));

        List<long[]> charging = new ArrayList<>();
        long cs = -1, prevT = -1;
        for (Map.Entry<Long, double[]> e : day.entrySet()) {
            boolean ch = e.getValue().length > 1 && (e.getValue()[1] == HealthStore.ST_CHARGING || e.getValue()[1] == HealthStore.ST_FULL);
            if (ch && cs < 0) cs = e.getKey();
            if (!ch && cs >= 0) { charging.add(new long[]{cs, e.getKey()}); cs = -1; }
            prevT = e.getKey();
        }
        if (cs >= 0) charging.add(new long[]{cs, prevT});
        ChartView chart = new ChartView(this)
                .line(day, 0, now - 86400, now, 1800, 0, 100, "%", C_BATTERY)
                .bands(charging, 0x223DD6C3);
        b.addView(chart, chartParams(140));
        LinearLayout legend = new LinearLayout(this);
        legend.addView(dotLabel("Battery level", C_BATTERY));
        legend.addView(dotLabel("Charging", 0xFF2A7F75));
        b.addView(spaced(legend, 6));
        content.addView(c, marginBottom(cardParams()));
    }

    /** {%/h, mean mA} over the latest contiguous discharge run, or null. */
    static double[] drain(NavigableMap<Long, double[]> rows) {
        Map.Entry<Long, double[]> end = null, start = null;
        double ma = 0;
        int n = 0;
        for (Map.Entry<Long, double[]> e : rows.descendingMap().entrySet()) {
            double[] v = e.getValue();
            if (v.length < 3 || v[1] != HealthStore.ST_DISCHARGING) {
                if (end != null) break;
                continue;
            }
            if (end == null) end = e;
            start = e;
            ma += Math.abs(v[2]);
            n++;
        }
        if (end == null || end.getKey() - start.getKey() < 1800)
            return null;
        double h = (end.getKey() - start.getKey()) / 3600.0;
        return new double[]{(start.getValue()[0] - end.getValue()[0]) / h, ma / n};
    }

    private LocalDate today() {
        return LocalDate.now();
    }

    private long dayStart(LocalDate d) {
        return d.atStartOfDay(ZoneId.systemDefault()).toEpochSecond();
    }

    private int stepsOn(LocalDate d) {
        double max = 0;
        for (double[] v : store.range("steps", dayStart(d), dayStart(d.plusDays(1))).values())
            max = Math.max(max, v[0]);
        return (int) max;
    }

    private View stepsTile() {
        MaterialCardView c = card();
        LinearLayout b = body(c);
        b.addView(label("Steps", C_STEPS));
        opens(c, MetricActivity.STEPS);
        b.addView(text(String.format(Locale.getDefault(), "%,d", stepsOn(today())), 30, TEXT, Typeface.create("sans-serif-light", Typeface.NORMAL)));
        b.addView(text("today", 13, MUTED, null));
        return c;
    }

    private View hrTile(long now) {
        MaterialCardView c = card();
        LinearLayout b = body(c);
        b.addView(label("Heart rate", C_HR));
        opens(c, MetricActivity.HR);
        Map.Entry<Long, double[]> last = store.last("hr");
        boolean fresh = last != null && now - last.getKey() < 6 * 3600;
        LinearLayout v = new LinearLayout(this);
        v.setGravity(Gravity.BOTTOM);
        v.addView(text(fresh ? String.valueOf((int) last.getValue()[0]) : "—", 30, TEXT, Typeface.create("sans-serif-light", Typeface.NORMAL)));
        v.addView(text(" bpm", 14, MUTED, null), padBottom(px(5)));
        b.addView(v);
        b.addView(text(fresh ? "at " + clock(last.getKey()) : "no recent reading", 13, MUTED, null));
        return c;
    }

    private void stepsCard() {
        MaterialCardView c = card();
        LinearLayout b = body(c);
        b.addView(labelRow("Steps · last 7 days", C_STEPS));
        opens(c, MetricActivity.STEPS);
        float[] v = new float[7];
        String[] l = new String[7];
        int total = 0;
        for (int i = 0; i < 7; i++) {
            LocalDate d = today().minusDays(6 - i);
            v[i] = stepsOn(d);
            total += (int) v[i];
            l[i] = d.getDayOfWeek().getDisplayName(TextStyle.NARROW, Locale.getDefault());
        }
        b.addView(text(String.format(Locale.getDefault(), "%,d average", total / 7), 15, MUTED, null));
        b.addView(new ChartView(this).bars(v, l, 6, C_STEPS), chartParams(120));
        content.addView(c, marginBottom(cardParams()));
    }

    private void heartCard(long now) {
        MaterialCardView c = card();
        LinearLayout b = body(c);
        b.addView(labelRow("Heart rate · 24 h", C_HR));
        opens(c, MetricActivity.HR);
        NavigableMap<Long, double[]> day = store.hrDetailed(now - 86400, now + 60);
        int min = Integer.MAX_VALUE, max = 0;
        double sum = 0;
        int n = 0;
        for (double[] v : day.values()) {
            if (v[0] <= 0) continue;
            min = Math.min(min, (int) v[0]);
            max = Math.max(max, (int) v[0]);
            sum += v[0];
            n++;
        }
        LinearLayout stats = new LinearLayout(this);
        stats.addView(stat(n > 0 ? min + "" : "—", "lowest"), weight());
        stats.addView(stat(n > 0 ? Math.round(sum / n) + "" : "—", "average"), weight());
        stats.addView(stat(n > 0 ? max + "" : "—", "highest"), weight());
        b.addView(stats);
        b.addView(new ChartView(this).line(day, 0, now - 86400, now, 3 * 3600, Float.NaN, Float.NaN, "bpm", C_HR), chartParams(130));
        content.addView(c, marginBottom(cardParams()));
    }

    private void sleepCard() {
        MaterialCardView c = card();
        LinearLayout b = body(c);
        b.addView(labelRow("Sleep", C_SLEEP));
        opens(c, MetricActivity.SLEEP);
        ZoneId zone = ZoneId.systemDefault();
        SleepAnalyzer.Night night = SleepAnalyzer.analyze(store, today(), zone);
        boolean offWrist = night != null && night.offWristNight;
        if (offWrist) night = null;
        if (night == null) {
            b.addView(text(offWrist ? "Watch off wrist — no sleep data" : "No sleep detected last night", 16, TEXT, null));
            b.addView(spaced(text("Wear the watch overnight; sleep is worked out from wrist movement.", 13, MUTED, null), 4));
        } else {
            LinearLayout hero = new LinearLayout(this);
            hero.setGravity(Gravity.BOTTOM);
            hero.addView(text(night.asleepMin / 60 + "", 40, TEXT, Typeface.create("sans-serif-light", Typeface.NORMAL)));
            hero.addView(text("h ", 18, MUTED, null), padBottom(px(7)));
            hero.addView(text(String.format(Locale.US, "%02d", night.asleepMin % 60), 40, TEXT, Typeface.create("sans-serif-light", Typeface.NORMAL)));
            hero.addView(text("m asleep", 18, MUTED, null), padBottom(px(7)));
            b.addView(hero);
            b.addView(text(clock(night.start) + " – " + clock(night.end) + (night.edited ? " · adjusted" : ""), 14, MUTED, null));
            LinearLayout stats = new LinearLayout(this);
            stats.addView(stat(hours((night.end - night.start) / 3600.0 - (night.edited ? 0 : night.offWristMin / 60.0)), "in bed"), weight());
            stats.addView(stat(night.awakeMin + " min", "awake"), weight());
            stats.addView(stat(night.avgHr > 0 ? night.avgHr + " bpm" : "—", "average HR"), weight());
            b.addView(spaced(stats, 10));
            if (night.hasStages()) {
                b.addView(new ChartView(this).stages(night), chartParams(110));
                b.addView(spaced(text("REM " + night.remMin + " · light " + night.lightMin + " · deep " + night.deepMin + " min (estimate)", 13, MUTED, null), 6));
            } else {
                b.addView(new ChartView(this).sleep(night.asleep, night.start, C_SLEEP, 0xFFFFC46B), chartParams(70));
                LinearLayout legend = new LinearLayout(this);
                legend.addView(dotLabel("Asleep", C_SLEEP));
                legend.addView(dotLabel("Awake", 0xFFFFC46B));
                b.addView(spaced(legend, 6));
            }
            if (store.sleepLabel(today()) == null)
                b.addView(spaced(text("How was last night? Tap to label it", 13, C_SLEEP, null), 8));
        }
        // a week of nights
        float[] v = new float[7];
        String[] l = new String[7];
        boolean any = false;
        for (int i = 0; i < 7; i++) {
            LocalDate d = today().minusDays(6 - i);
            SleepAnalyzer.Night n = i == 6 ? night : SleepAnalyzer.forDate(store, d, zone);
            v[i] = n != null ? n.asleepMin / 60f : 0;
            any |= n != null;
            l[i] = d.getDayOfWeek().getDisplayName(TextStyle.NARROW, Locale.getDefault());
        }
        if (any) {
            b.addView(spaced(text("Hours asleep · last 7 nights", 13, MUTED, null), 14));
            b.addView(new ChartView(this).bars(v, l, 6, C_SLEEP), chartParams(100));
        }
        content.addView(c, marginBottom(cardParams()));
    }

    private void spo2Card(long now) {
        MaterialCardView c = card();
        LinearLayout b = body(c);
        b.addView(labelRow("Blood oxygen · 7 days", C_SPO2));
        opens(c, MetricActivity.SPO2);
        NavigableMap<Long, double[]> week = store.range("spo2", now - 7 * 86400, now + 60);
        Map.Entry<Long, double[]> last = week.isEmpty() ? null : week.lastEntry();
        LinearLayout hero = new LinearLayout(this);
        hero.setGravity(Gravity.BOTTOM);
        hero.addView(text(last != null ? String.valueOf((int) last.getValue()[0]) : "—", 34, TEXT, Typeface.create("sans-serif-light", Typeface.NORMAL)));
        hero.addView(text(" %", 16, MUTED, null), padBottom(px(5)));
        View sp = new View(this);
        hero.addView(sp, new LinearLayout.LayoutParams(0, 1, 1));
        if (last != null)
            hero.addView(text(DateUtils.getRelativeTimeSpanString(last.getKey() * 1000, System.currentTimeMillis(), DateUtils.MINUTE_IN_MILLIS).toString(), 13, MUTED, null), padBottom(px(6)));
        b.addView(hero);
        b.addView(new ChartView(this).line(week, 0, now - 7 * 86400, now, 6 * 3600, 85, 100, "%", C_SPO2), chartParams(110));
        content.addView(c, marginBottom(cardParams()));
    }

    private void stressCard(long now) {
        NavigableMap<Long, double[]> week = column(store.range("hrv", now - 7 * 86400, now + 60), HealthStore.HRV_STRESS);
        MaterialCardView c = card();
        LinearLayout b = body(c);
        b.addView(labelRow("Stress · 7 days", C_STRESS));
        opens(c, MetricActivity.STRESS);
        Map.Entry<Long, double[]> last = week.isEmpty() ? null : week.lastEntry();
        LinearLayout hero = new LinearLayout(this);
        hero.setGravity(Gravity.BOTTOM);
        hero.addView(text(last != null ? String.valueOf(Math.round(last.getValue()[0])) : "—", 34, TEXT, Typeface.create("sans-serif-light", Typeface.NORMAL)));
        hero.addView(text(last != null ? "  " + stressName(last.getValue()[0]) : "  no readings yet", 16, last != null ? stressColor(last.getValue()[0]) : MUTED, null), padBottom(px(5)));
        View sp = new View(this);
        hero.addView(sp, new LinearLayout.LayoutParams(0, 1, 1));
        if (last != null)
            hero.addView(text(DateUtils.getRelativeTimeSpanString(last.getKey() * 1000, System.currentTimeMillis(), DateUtils.MINUTE_IN_MILLIS).toString(), 13, MUTED, null), padBottom(px(6)));
        b.addView(hero);
        if (week.size() >= 2)
            b.addView(new ChartView(this).line(week, 0, now - 7 * 86400, now, 6 * 3600, 0, 100, "", C_STRESS), chartParams(110));
        content.addView(c, marginBottom(cardParams()));
    }

    private void workoutsCard() {
        List<JSONObject> ws = new ArrayList<>();
        for (JSONObject w : store.workouts())
            if (w.optInt("duration") >= 60) ws.add(w);   // skip aborted starts
        MaterialCardView c = card();
        LinearLayout b = body(c);
        b.addView(labelRow("Workouts", C_WORKOUT));
        c.setRippleColor(ColorStateList.valueOf(0x22FFFFFF));
        c.setOnClickListener(v -> startActivity(new Intent(this, WorkoutActivity.class)));
        for (int i = 0; i < Math.min(ws.size(), 3); i++)
            b.addView(workoutRow(ws.get(i)));
        if (ws.isEmpty())
            b.addView(text("No workouts yet. Start one from the Workout app on the watch.", 14, MUTED, null));
        content.addView(c, marginBottom(cardParams()));
    }

    private void flightsCard() {
        List<JSONObject> fs = store.flights();
        if (fs.isEmpty()) return;
        MaterialCardView c = card();
        LinearLayout b = body(c);
        b.addView(labelRow("Flights", C_FLIGHT));
        c.setRippleColor(ColorStateList.valueOf(0x22FFFFFF));
        c.setOnClickListener(v -> startActivity(new Intent(this, FlightActivity.class)));
        for (int i = 0; i < Math.min(fs.size(), 3); i++)
            b.addView(flightRow(fs.get(i)));
        content.addView(c, marginBottom(cardParams()));
    }

    // ---------------------------------------------------------------- settings

    private void setWatch(String key, int value) {
        if (building) return;
        store.setSetting(key, value);
        if (!HealthService.setWatch(this, key, value))
            snack("Watch not connected: applied when it is back");
    }

    private static String hhmm(int m) { return String.format(java.util.Locale.US, "%02d:%02d", m / 60, m % 60); }

    private MaterialButton timeButton(String label, String key, int def) {
        MaterialButton bt = new MaterialButton(this);
        bt.setText(label + " " + hhmm(store.setting(key, def)));
        bt.setTextColor(Color.BLACK);
        bt.setBackgroundTintList(ColorStateList.valueOf(C_BATTERY));
        bt.setCornerRadius(px(14));
        bt.setOnClickListener(v -> {
            int cur = store.setting(key, def);
            new android.app.TimePickerDialog(this, (tp, h, mi) -> {
                int val = h * 60 + mi;
                setWatch(key, val);
                bt.setText(label + " " + hhmm(val));
            }, cur / 60, cur % 60, true).show();
        });
        return bt;
    }

    private void settingsCard() {
        MaterialCardView c = card();
        LinearLayout b = body(c);
        b.addView(label("Watch power", C_BATTERY));

        // power saving
        LinearLayout ps = new LinearLayout(this);
        ps.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout pst = new LinearLayout(this);
        pst.setOrientation(LinearLayout.VERTICAL);
        pst.addView(text("Power saving", 16, TEXT, null));
        pst.addView(text("Fewer background sensor readings", 13, MUTED, null));
        ps.addView(pst, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        MaterialSwitch sw = new MaterialSwitch(this);
        sw.setChecked(store.setting("powersave", 0) == 1);
        sw.setThumbTintList(ColorStateList.valueOf(Color.WHITE));
        sw.setTrackTintList(new ColorStateList(new int[][]{{android.R.attr.state_checked}, {}}, new int[]{C_BATTERY, CARD_HI}));
        sw.setOnCheckedChangeListener((v, on) -> setWatch("powersave", on ? 1 : 0));
        ps.addView(sw);
        b.addView(spaced(ps, 6));

        // charge limit
        int limit = store.setting("charge_limit", 100);
        TextView limitLabel = text("", 16, TEXT, null);
        b.addView(spaced(limitLabel, 18));
        b.addView(text("Stops charging here to reduce battery wear", 13, MUTED, null));
        Slider slider = new Slider(this);
        slider.setValueFrom(50);
        slider.setValueTo(100);
        slider.setStepSize(5);
        slider.setValue(Math.max(50, Math.min(100, Math.round(limit / 5f) * 5)));
        tintSlider(slider);
        limitLabel.setText("Charge limit · " + (int) slider.getValue() + " %");
        slider.addOnChangeListener((s, value, fromUser) -> limitLabel.setText("Charge limit · " + (int) value + " %"));
        slider.addOnSliderTouchListener(new Slider.OnSliderTouchListener() {
            @Override public void onStartTrackingTouch(Slider s) {}
            @Override public void onStopTrackingTouch(Slider s) { setWatch("charge_limit", (int) s.getValue()); }
        });
        b.addView(slider);

        // heart-rate logging
        b.addView(spaced(text("Heart-rate logging", 16, TEXT, null), 10));
        b.addView(text("Continuous measures all day (paused while off the wrist). Longer intervals save a little battery.", 13, MUTED, null));
        b.addView(choices("hr_interval", HR_LEVELS, HR_LABELS, store.setting("hr_interval", 1), C_HR),
                topMargin(new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT), 10));

        // night SpO2 screening (watch: spot checks this often in the night window instead of spo2_interval)
        b.addView(spaced(text("Night SpO2 screening", 16, TEXT, null), 10));
        b.addView(text("Extra blood-oxygen spot checks during the night window, for the breathing-dip screen. Costs some battery.", 13, MUTED, null));
        b.addView(choices("spo2_night_interval", SPO2N_LEVELS, SPO2N_LABELS, store.setting("spo2_night_interval", 0), C_SPO2),
                topMargin(new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT), 10));

        // storm alert (watch: notification on a >= 3 hPa fall in 3 h)
        LinearLayout sa = new LinearLayout(this);
        sa.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout sat = new LinearLayout(this);
        sat.setOrientation(LinearLayout.VERTICAL);
        sat.addView(text("Storm alert", 16, TEXT, null));
        sat.addView(text("Watch notifies when pressure falls ≥ 3 hPa in 3 hours", 13, MUTED, null));
        sa.addView(sat, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        MaterialSwitch ssw = new MaterialSwitch(this);
        ssw.setChecked(store.setting("storm_alert", 0) == 1);
        ssw.setThumbTintList(ColorStateList.valueOf(Color.WHITE));
        ssw.setTrackTintList(new ColorStateList(new int[][]{{android.R.attr.state_checked}, {}}, new int[]{C_BATTERY, CARD_HI}));
        ssw.setOnCheckedChangeListener((v, on) -> setWatch("storm_alert", on ? 1 : 0));
        sa.addView(ssw);
        b.addView(spaced(sa, 14));

        // insight notifications (phone only)
        LinearLayout in = new LinearLayout(this);
        in.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout inText = new LinearLayout(this);
        inText.setOrientation(LinearLayout.VERTICAL);
        inText.addView(text("Insight notifications", 16, TEXT, null));
        inText.addView(text("Phone alert for strain, night oxygen dips, low readiness or a fast pressure fall, once a day each", 13, MUTED, null));
        in.addView(inText, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        MaterialSwitch isw = new MaterialSwitch(this);
        isw.setChecked(InsightsActivity.notifyEnabled(this));
        isw.setThumbTintList(ColorStateList.valueOf(Color.WHITE));
        isw.setTrackTintList(new ColorStateList(new int[][]{{android.R.attr.state_checked}, {}}, new int[]{C_BATTERY, CARD_HI}));
        isw.setOnCheckedChangeListener((v, on) -> getSharedPreferences(InsightsActivity.PREFS, MODE_PRIVATE).edit().putBoolean(InsightsActivity.PREF_NOTIFY, on).apply());
        in.addView(isw);
        b.addView(spaced(in, 14));

        // night mode (watch: dace-ssc-bridge night_check)
        b.addView(spaced(text("Night mode", 16, TEXT, null), 10));
        b.addView(text("While active: no notification buzz and no raise-to-wake (OLED and TN backlight). Alarms still vibrate.", 13, MUTED, null));
        LinearLayout nm = new LinearLayout(this);
        nm.setGravity(Gravity.CENTER_VERTICAL);
        nm.addView(text("Automatic schedule", 15, TEXT, null), new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        MaterialSwitch nsw = new MaterialSwitch(this);
        nsw.setChecked(store.setting("night_mode", 1) == 1);
        nsw.setThumbTintList(ColorStateList.valueOf(Color.WHITE));
        nsw.setTrackTintList(new ColorStateList(new int[][]{{android.R.attr.state_checked}, {}}, new int[]{C_BATTERY, CARD_HI}));
        nsw.setOnCheckedChangeListener((v, on) -> setWatch("night_mode", on ? 1 : 0));
        nm.addView(nsw);
        b.addView(spaced(nm, 8));
        LinearLayout nt = new LinearLayout(this);
        LinearLayout.LayoutParams half = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1);
        half.setMarginEnd(px(8));
        nt.addView(timeButton("From", "night_start", 1380), half);
        nt.addView(timeButton("Until", "night_end", 540), new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        b.addView(spaced(nt, 8));

        // essentials
        b.addView(spaced(text("Essentials mode", 16, TEXT, null), 10));
        b.addView(text("Only the always-on screen keeps running (time, steps, heart rate) for days. Hold the watch's power button ~3 s to return.", 13, MUTED, null));
        b.addView(spaced(text("Switch on automatically at", 13, MUTED, null), 12));
        String[] essLabels = new String[ESS_LEVELS.length];
        for (int i = 0; i < ESS_LEVELS.length; i++) essLabels[i] = ESS_LEVELS[i] == 0 ? "Off" : ESS_LEVELS[i] + "%";
        b.addView(choices("essentials_level", ESS_LEVELS, essLabels, store.setting("essentials_level", 5), C_BATTERY),
                new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        MaterialButton now = new MaterialButton(this);
        now.setText("Enter essentials mode now");
        now.setTextColor(Color.BLACK);
        now.setBackgroundTintList(ColorStateList.valueOf(C_BATTERY));
        now.setCornerRadius(px(14));
        now.setOnClickListener(v -> new MaterialAlertDialogBuilder(this)
                .setTitle("Enter essentials mode?")
                .setMessage("The watch restarts into a low-power mode with only the always-on screen. It disconnects from the phone until you hold its power button for about 3 seconds.")
                .setNegativeButton(android.R.string.cancel, null)
                .setPositiveButton("Enter", (d, w) -> {
                    if (!HealthService.isSynced()) {
                        snack("Watch not connected");
                        return;
                    }
                    sendBroadcast(new Intent(HealthService.ACTION_SETTING).setPackage(getPackageName()).putExtra(HealthService.EXTRA_KV, "essentials=1"));
                    snack("Watch is entering essentials mode");
                })
                .show());
        LinearLayout.LayoutParams np = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, px(56));
        np.topMargin = px(14);
        b.addView(now, np);
        content.addView(c, marginBottom(cardParams()));
    }

    /** Single-choice button row that writes {@code key} to the watch. */
    private View choices(String key, int[] values, String[] labels, int cur, int accent) {
        MaterialButtonToggleGroup group = new MaterialButtonToggleGroup(this);
        group.setSingleSelection(true);
        group.setSelectionRequired(true);
        for (int i = 0; i < values.length; i++) {
            MaterialButton mb = new MaterialButton(this, null, com.google.android.material.R.attr.materialButtonOutlinedStyle);
            mb.setId(View.generateViewId());
            mb.setText(labels[i]);
            mb.setTag(values[i]);
            mb.setTextColor(new ColorStateList(new int[][]{{android.R.attr.state_checked}, {}}, new int[]{Color.BLACK, TEXT}));
            mb.setBackgroundTintList(new ColorStateList(new int[][]{{android.R.attr.state_checked}, {}}, new int[]{accent, 0x00000000}));
            mb.setStrokeColor(ColorStateList.valueOf(0x33FFFFFF));
            mb.setMinWidth(0);
            mb.setMinimumWidth(0);
            mb.setPadding(0, 0, 0, 0);
            mb.setTextSize(13);
            group.addView(mb, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
            if (values[i] == cur) group.check(mb.getId());
        }
        group.addOnButtonCheckedListener((g, id, checked) -> {
            if (checked) setWatch(key, (int) g.findViewById(id).getTag());
        });
        return group;
    }

    private LinearLayout.LayoutParams topMargin(LinearLayout.LayoutParams p, int dp) {
        p.topMargin = px(dp);
        return p;
    }

    private void tintSlider(Slider s) {
        s.setThumbTintList(ColorStateList.valueOf(C_BATTERY));
        s.setTrackActiveTintList(ColorStateList.valueOf(C_BATTERY));
        s.setTrackInactiveTintList(ColorStateList.valueOf(CARD_HI));
        s.setTickActiveTintList(ColorStateList.valueOf(0x66000000));
        s.setTickInactiveTintList(ColorStateList.valueOf(0x33FFFFFF));
        s.setHaloTintList(ColorStateList.valueOf(0x33F5A524));
        s.setLabelBehavior(com.google.android.material.slider.LabelFormatter.LABEL_GONE);
    }
}
