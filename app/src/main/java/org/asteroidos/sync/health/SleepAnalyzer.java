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

import java.time.LocalDate;
import java.time.ZoneId;
import java.util.Map;
import java.util.NavigableMap;

/**
 * Same detector as the watch's Sleep app (dace-health-apps healthdata.cpp):
 * per-minute activity (mg of |accel| change above a 20 mg deadband), a minute
 * is asleep when >= 60 % of its 11-minute window is quiet (< 1000). Phone only: brief
 * HR-confirmed awakenings (markHrWakes) and off-wrist detection (detect).
 */
public final class SleepAnalyzer {
    private static final double QUIET_MAX = 1000;
    private static final double QUIET_FRAC = 0.6;
    private static final int MAX_GAP_MIN = 20;
    private static final int MIN_SLEEP_MIN = 60;
    private static final int MIN_WINDOW_DATA = 6;   // of the 11 minutes around one
    private static final double OFF_WRIST_ZERO_FRAC = 0.95;
    private static final double WAKE_HR_RISE = 12;  // bpm above the night's sleeping median
    private static final int WAKE_LOOKBACK = 3;     // minutes from the movement to the HR reading

    private static final int OFF_MIN_RUN = 15;       // shorter off-wrist blips are ignored
    private static final int MAX_OFF_BRIDGE = 90;    // off-wrist minutes a sleep run may span (watch off mid-night)
    private static final int HR_GAP_MIN = 30;        // no HR this long while logging = off the wrist
    private static final double OFF_NIGHT_FRAC = 0.5;
    // Slate sleep states (sleepst codes)
    public static final byte UNSTAGED = 0, AWAKE = 7, REM = 8, LIGHT = 9, DEEP = 10;
    // A longer state means the slate's next event was lost (28 nights: REM/deep <= 60 min, light <= 195): not staged.
    private static final int MAX_REM_DEEP_MIN = 90, MAX_LIGHT_MIN = 240;
    private static final int MIN_STAGED_MIN = 30;

    private static final int MIDNIGHT = 360;                   // in minutes after 18:00
    private static final int CORE_FROM = 300, CORE_TO = 780;   // 23:00-07:00 in minutes after 18:00

    public static final class Night {
        public long start, end;       // epoch seconds
        public int asleepMin, awakeMin, avgHr, minHr;
        public int latencyMin;        // start -> first asleep minute
        public int wakeups;           // awake spells of >= 3 min between asleep minutes
        public int longestMin;        // longest unbroken asleep run
        public int offWristMin;       // cut out of the window: neither asleep nor awake
        public boolean edited;        // start/end set by the user
        public boolean offWristNight; // watch off the wrist for the night: no sleep data (forDate returns null)
        public boolean[] asleep;      // per minute, start..end
        public boolean[] offWrist;    // per minute, start..end
        public double[] activity;     // per minute, start..end (-1 = no data)
        public byte[] stage;          // per minute, start..end: AWAKE, REM, LIGHT, DEEP; UNSTAGED = asleep without a stage, or off the wrist
        public int remMin, lightMin, deepMin;

        public int stagedMin() { return remMin + lightMin + deepMin; }
        public boolean hasStages() { return stagedMin() >= MIN_STAGED_MIN; }
    }

    private SleepAnalyzer() {}

    /** The main sleep of the night ending on the morning of {@code date}, or null (none, or the watch was off the wrist). */
    public static Night forDate(HealthStore store, LocalDate date, ZoneId zone) {
        Night n = analyze(store, date, zone);
        return n == null || n.offWristNight ? null : n;
    }

    /**
     * Like {@link #forDate} (18:00 the day before to 14:00), but an off-wrist night comes back with offWristNight set.
     * A user correction (HealthStore.sleepEdit) is always reported: its start/end (snapped to a sensor transition within
     * its +-tolerance) replace the detected ones. On-wrist minutes of the detected night keep their classification; what the
     * user added counts asleep from the first sleep on (before it: falling asleep), like off-wrist minutes. Only brief
     * awakenings with an HR jump (markHrWakes) still show there.
     */
    public static Night analyze(HealthStore store, LocalDate date, ZoneId zone) {
        long[] edit = store.sleepEdit(date);
        final long six = date.minusDays(1).atTime(18, 0).atZone(zone).toEpochSecond() / 60;
        long from = six;
        long to = date.atTime(14, 0).atZone(zone).toEpochSecond() / 60;
        if (edit != null) { from = Math.min(from, (edit[0] - edit[2]) / 60 - 16); to = Math.max(to, (edit[1] + edit[2]) / 60 + 16); }
        final int n = (int) (to - from);
        double[] a = new double[n];
        java.util.Arrays.fill(a, -1);
        for (Map.Entry<Long, double[]> e : store.range("activity", from * 60, to * 60).entrySet()) {
            int m = (int) (e.getKey() / 60 - from);
            if (m >= 0 && m < n)
                a[m] = e.getValue()[0];
        }
        // On the charger (any status but Discharging, held until the next battery row) = not worn: never asleep.
        // 12-03: the evening on the charger (desk-quiet, not all-zero) was picked as the night.
        boolean[] charging = new boolean[n];
        Map.Entry<Long, double[]> prevB = store.range("battery", from * 60 - 3600, from * 60).lastEntry();
        int bStatus = prevB != null && prevB.getValue().length > 1 ? (int) prevB.getValue()[1] : HealthStore.ST_DISCHARGING;
        long bAt = from * 60;
        for (Map.Entry<Long, double[]> e : store.range("battery", from * 60, to * 60).entrySet()) {
            if (bStatus != HealthStore.ST_DISCHARGING)
                for (long m = bAt / 60 - from; m < e.getKey() / 60 - from && m < n; m++) if (m >= 0) charging[(int) m] = true;
            bAt = e.getKey();
            bStatus = e.getValue().length > 1 ? (int) e.getValue()[1] : HealthStore.ST_DISCHARGING;
        }
        if (bStatus != HealthStore.ST_DISCHARGING && bAt / 60 - from < n && bAt < System.currentTimeMillis() / 1000)
            for (long m = Math.max(0, bAt / 60 - from); m < Math.min(n, System.currentTimeMillis() / 60000 - from); m++) charging[(int) m] = true;
        // the slate's own off-body state (sleepst code 6; a state lasts until the next one starts)
        NavigableMap<Long, double[]> states = store.range("sleepst", from * 60 - 12 * 3600, to * 60);
        boolean[] offbody = offbody(states, from, n);
        // valid HR minutes; the HR-gap rule only when HR logging is on and produced data around this night
        boolean[] hrSeen = new boolean[n];
        boolean hrNear = false;
        for (Map.Entry<Long, double[]> e : store.range("hr", from * 60 - 6 * 3600, to * 60 + 6 * 3600).entrySet()) {
            if (!(e.getValue()[0] > 0)) continue;
            hrNear = true;
            int m = (int) (e.getKey() / 60 - from);
            if (m >= 0 && m < n) hrSeen[m] = true;
        }
        for (Map.Entry<Long, double[]> e : store.range("hrstat", from * 60, to * 60).entrySet()) {
            int m = (int) (e.getKey() / 60 - from);
            if (m >= 0 && m < n && e.getValue()[0] > 0) hrSeen[m] = true;
        }
        int interval = store.setting("hr_interval", 1);
        // interval HR (e.g. 600 s) can miss a reading or two in sleep: need ~6 missed readings, min 30 min
        int hrGap = hrNear && interval > 0 ? Math.max(HR_GAP_MIN, 6 * interval / 60) : 0;
        int[] ed = edit == null ? null : new int[]{(int) (edit[0] / 60 - from), (int) (edit[1] / 60 - from), (int) (edit[2] / 60)};
        Night night = detect(from, a, charging, offbody, hrSeen, hrGap, ed, (int) (six - from));
        if (night == null || night.offWristNight) return night;
        markHrWakes(night, store, night.start);
        count(night);
        if (night.offWristNight) return night;
        stage(night, states);
        NavigableMap<Long, double[]> hr = store.hrDetailed(night.start, night.end);
        double sum = 0;
        int cnt = 0, min = Integer.MAX_VALUE;
        for (double[] v : hr.values()) {
            if (v[0] > 0) { sum += v[0]; cnt++; min = Math.min(min, (int) v[0]); }
        }
        night.avgHr = cnt > 0 ? (int) Math.round(sum / cnt) : 0;
        night.minHr = cnt > 0 ? min : 0;
        return night;
    }

    /**
     * Slate states {start epoch s, code} by start, from rows {t -> [code, secs, ...]}: a state starts at t - secs
     * (7-10, 0, 99) or t (others) and lasts until the next one starts.
     */
    private static java.util.List<double[]> states(NavigableMap<Long, double[]> rows) {
        java.util.List<double[]> ev = new java.util.ArrayList<>();
        for (Map.Entry<Long, double[]> e : rows.entrySet()) {
            double[] v = e.getValue();
            int code = (int) v[0];
            boolean since = code == 0 || code == 99 || (code >= 7 && code <= 10);
            ev.add(new double[]{e.getKey() - (since && v.length > 1 && v[1] > 0 ? v[1] : 0), code});
        }
        ev.sort((p, q) -> Double.compare(p[0], q[0]));
        return ev;
    }

    /**
     * Fills the night's per-minute stages and totals from the slate's own staging. Movement/HR decide awake or asleep,
     * the slate only which kind of sleep: minutes it calls awake or undefined inside sleep stay UNSTAGED, so
     * REM + light + deep never exceeds the time asleep.
     */
    static void stage(Night night, NavigableMap<Long, double[]> rows) {
        int n = night.asleep.length;
        night.stage = new byte[n];
        java.util.List<double[]> ev = states(rows);
        for (int i = 0; i < ev.size(); i++) {
            int code = (int) ev.get(i)[1];
            if (code < REM || code > DEEP) continue;
            long s = Math.round((ev.get(i)[0] - night.start) / 60);
            long e = i + 1 < ev.size() ? Math.round((ev.get(i + 1)[0] - night.start) / 60) : n;
            if (e - s > (code == LIGHT ? MAX_LIGHT_MIN : MAX_REM_DEEP_MIN)) continue;
            for (long m = Math.max(0, s); m < Math.min(n, e); m++) night.stage[(int) m] = (byte) code;
        }
        night.remMin = night.lightMin = night.deepMin = 0;
        for (int i = 0; i < n; i++) {
            if (night.offWrist[i]) night.stage[i] = UNSTAGED;
            else if (!night.asleep[i]) night.stage[i] = AWAKE;
            else if (night.stage[i] == REM) night.remMin++;
            else if (night.stage[i] == LIGHT) night.lightMin++;
            else if (night.stage[i] == DEEP) night.deepMin++;
        }
    }

    /** Minutes [0, n) after {@code fromMin} inside a slate off-body state (rows {t -> [code, secs, ...]}). */
    static boolean[] offbody(NavigableMap<Long, double[]> rows, long fromMin, int n) {
        java.util.List<double[]> ev = states(rows);
        boolean[] off = new boolean[n];
        for (int i = 0; i < ev.size(); i++) {
            if ((int) ev.get(i)[1] != 6) continue;
            long s = (long) Math.ceil(ev.get(i)[0] / 60) - fromMin;
            long e = i + 1 < ev.size() ? (long) Math.ceil(ev.get(i + 1)[0] / 60) - fromMin : n;
            for (long m = Math.max(0, s); m < Math.min(n, e); m++) off[(int) m] = true;
        }
        return off;
    }

    /**
     * Pure part of {@link #analyze}: per-minute inputs from {@code fromMin} (epoch minutes). Off the wrist = on the
     * charger, a slate off-body state without HR readings within 2 min, or (hrGapMin > 0) a stretch of >= hrGapMin
     * minutes without HR inside the data; off runs < 15 min are ignored (except charging, which is never asleep).
     * Off minutes are never asleep, and a sleep run may bridge up to 90 of them (cut out, not awake). The night is
     * off-wrist when off covers >= 50 % of the chosen window or it has < 60 on-wrist minutes, or, with no window,
     * when >= 50 % of 23:00-07:00 ({@code core} = index of 18:00) is off. Counts are left to {@link #count}.
     */
    static Night detect(long fromMin, double[] a, boolean[] charging, boolean[] offbody, boolean[] hrSeen, int hrGapMin, int[] edit, int core) {
        final int n = a.length;
        boolean[] off = new boolean[n];
        for (int i = 0; i < n; i++) {
            boolean hrNear = false;
            for (int j = Math.max(0, i - 2); j <= Math.min(n - 1, i + 2) && !hrNear; j++) hrNear = hrSeen[j];
            off[i] = charging[i] || (offbody[i] && !hrNear);
        }
        if (hrGapMin > 0) {
            int first = -1, last = -1;
            for (int i = 0; i < n; i++) if (a[i] >= 0 || hrSeen[i]) { if (first < 0) first = i; last = i; }
            for (int i = first, s = -1; first >= 0 && i <= last + 1; i++) {
                boolean gap = i <= last && !hrSeen[i];
                if (gap && s < 0) s = i;
                if (!gap && s >= 0) { if (i - s >= hrGapMin) for (int j = s; j < i; j++) off[j] = true; s = -1; }
            }
        }
        for (int i = 0, s = -1; i <= n; i++) {   // drop short blips
            boolean o = i < n && off[i];
            if (o && s < 0) s = i;
            if (!o && s >= 0) { if (i - s < OFF_MIN_RUN) for (int j = s; j < i; j++) off[j] = charging[j]; s = -1; }
        }
        // Missing minutes are skipped, not fatal: night batching leaves scattered empty minutes (batch clock steps),
        // and one used to void all 11 windows around it (12-04: 13 fake wake-ups). A window needs MIN_WINDOW_DATA minutes.
        boolean[] asleep = new boolean[n];
        for (int i = 0; i < n; i++) {
            int quiet = 0, cnt = 0;
            for (int j = Math.max(0, i - 5); j <= Math.min(n - 1, i + 5); j++) {
                if (a[j] < 0) continue;
                if (a[j] < QUIET_MAX) quiet++;
                cnt++;
            }
            asleep[i] = !off[i] && cnt >= MIN_WINDOW_DATA && quiet >= QUIET_FRAC * cnt;
        }
        // a quiet evening, with nothing synced (or worn) since, is not the night, unless the user says so
        final int[] found = longest(asleep, off, edit == null ? core + MIDNIGHT : 0);
        int bestS = found[0], bestE = found[1];
        if (edit != null) {
            // manual night: runs of >= 15 min with no data at all count as off the wrist too (filled as sleep below)
            int tol = edit.length > 2 ? edit[2] : (int) (HealthStore.EDIT_TOL_S / 60);
            for (int i = Math.max(0, edit[0] - tol), s = -1, end = Math.min(n, edit[1] + tol); i <= end; i++) {
                boolean miss = i < end && a[i] < 0 && !hrSeen[i];
                if (miss && s < 0) s = i;
                if (!miss && s >= 0) { if (i - s >= OFF_MIN_RUN) for (int j = s; j < i; j++) { off[j] = true; asleep[j] = false; } s = -1; }
            }
            bestS = Math.max(0, snap(asleep, off, edit[0], tol, true));
            bestE = Math.min(n, snap(asleep, off, edit[1], tol, false));
            if (bestE <= bestS) return null;
            for (int i = bestS; i < bestE; i++) if (off[i]) asleep[i] = true;   // the user says asleep: no wake-ups from missing data
            // Restless sleep is what cut the detected night short: in the parts added on 5 nights the "awake" stretches of 20 min
            // and more had an HR of 51-63, as in sleep. So the user's word counts there, not the movement.
            int first = bestS;
            while (first < bestE && !asleep[first]) first++;
            for (int i = first == bestE ? bestS : first; i < bestE; i++) if (found[2] < MIN_SLEEP_MIN || i < found[0] || i >= found[1]) asleep[i] = true;
        } else if (found[2] < MIN_SLEEP_MIN) {
            int cs = Math.max(0, core + CORE_FROM), ce = Math.min(n, core + CORE_TO);
            if (ce - cs <= 0 || countTrue(off, cs, ce) < OFF_NIGHT_FRAC * (ce - cs)) return null;
            Night r = new Night();
            r.offWristNight = true;
            return r;
        }
        Night night = new Night();
        night.edited = edit != null;
        night.start = (fromMin + bestS) * 60;
        night.end = (fromMin + bestE) * 60;
        night.asleep = java.util.Arrays.copyOfRange(asleep, bestS, bestE);
        night.offWrist = java.util.Arrays.copyOfRange(off, bestS, bestE);
        night.activity = java.util.Arrays.copyOfRange(a, bestS, bestE);
        night.offWristMin = countTrue(off, bestS, bestE);
        int on = bestE - bestS - night.offWristMin;
        night.offWristNight = edit == null && (night.offWristMin >= OFF_NIGHT_FRAC * (bestE - bestS) || on < MIN_SLEEP_MIN);
        return night;
    }

    /** The longest sleep {from, to, on-wrist minutes} that ends after index {@code after}; it may bridge short awake gaps and off-wrist ones. {-1, -1, 0} if none. */
    static int[] longest(boolean[] asleep, boolean[] off, int after) {
        final int n = asleep.length;
        int bestS = -1, bestE = -1;
        int curS = -1, last = -1, gap = 0, offGap = 0, bestLen = 0;
        for (int i = 0; i <= n; i++) {
            if (i < n && !asleep[i]) {
                if (curS >= 0) { if (off[i]) offGap++; else gap++; }
                continue;
            }
            if (curS >= 0 && (i == n || gap > MAX_GAP_MIN || offGap > MAX_OFF_BRIDGE)) {
                int len = last + 1 - curS - countTrue(off, curS, last + 1);
                if (len > bestLen && last + 1 > after) { bestS = curS; bestE = last + 1; bestLen = len; }
                curS = -1;
            }
            if (i == n) break;
            if (curS < 0) curS = i;
            last = i;
            gap = offGap = 0;
        }
        return new int[]{bestS, bestE, bestLen};
    }

    /**
     * A manual bed (onset) or wake time {@code b} moved to the sensor's sleep onset / wake transition nearest to it
     * within +-tol minutes (followed by >= 80 % of 10 minutes in the new state), when the watch was mostly on the
     * wrist around it; else {@code b}.
     */
    static int snap(boolean[] asleep, boolean[] off, int b, int tol, boolean onset) {
        int n = asleep.length, lo = Math.max(1, b - tol), hi = Math.min(n - 1, b + tol), best = -1;
        if (lo > hi || 2 * countTrue(off, lo, hi + 1) >= hi + 1 - lo) return b;
        for (int i = lo; i <= hi; i++) {
            if (asleep[i] != onset || asleep[i - 1] == onset || off[i] || off[i - 1]) continue;
            int k = 0, c = 0;
            for (int j = i; j < Math.min(n, i + 10); j++, c++) if (asleep[j] == onset) k++;
            if (k >= 0.8 * c && (best < 0 || Math.abs(i - b) < Math.abs(best - b))) best = i;
        }
        return best < 0 ? b : best;
    }

    /** Asleep / awake / wake-up counts of a detected night; flags it off-wrist when it is almost all exact zeros. */
    static void count(Night night) {
        int zeros = 0, run = 0, awakeRun = 0, firstAsleep = -1;
        for (int i = 0; i < night.asleep.length; i++) {
            if (night.offWrist[i]) {   // manual night: counted asleep; otherwise cut out
                if (night.edited) { night.asleepMin++; if (firstAsleep < 0) firstAsleep = i; }
                run = 0;
                continue;
            }
            if (night.asleep[i]) {
                night.asleepMin++;
                if (firstAsleep < 0) firstAsleep = i;
                else if (awakeRun >= 3) night.wakeups++;
                awakeRun = 0;
                night.longestMin = Math.max(night.longestMin, ++run);
            } else { run = 0; awakeRun++; }
            if (night.activity[i] == 0) zeros++;
        }
        int on = night.asleep.length - night.offWristMin, onAsleep = night.asleepMin - (night.edited ? night.offWristMin : 0);
        if (!night.edited && zeros >= OFF_WRIST_ZERO_FRAC * on) night.offWristNight = true;
        night.latencyMin = Math.max(0, firstAsleep);
        night.awakeMin = on - onAsleep;
    }

    private static int countTrue(boolean[] b, int from, int to) {
        int c = 0;
        for (int i = from; i < to; i++) if (b[i]) c++;
        return c;
    }

    /**
     * Brief awakenings move the wrist for a minute or two (too short for the 11-minute window) but HR jumps, while rolling
     * over in sleep barely moves it (11-28: woke ~07:00, 1 active minute, HR 57 -> 88). A minute whose HR is
     * >= WAKE_HR_RISE above the night's sleeping median, with movement in it or the WAKE_LOOKBACK minutes before, is awake
     * from that movement on, for at least 3 minutes (so it counts as a wake-up). The watch bridge takes an extra HR reading
     * after night movement bursts to feed this.
     */
    private static void markHrWakes(Night night, HealthStore store, long start) {
        int n = night.asleep.length;
        NavigableMap<Long, double[]> hr = store.hrDetailed(start, start + n * 60L);
        java.util.List<Double> sleeping = new java.util.ArrayList<>();
        for (Map.Entry<Long, double[]> e : hr.entrySet()) {
            int m = (int) ((e.getKey() - start) / 60);
            if (m >= 0 && m < n && night.asleep[m] && e.getValue()[0] > 0) sleeping.add(e.getValue()[0]);
        }
        if (sleeping.size() < 5) return;
        java.util.Collections.sort(sleeping);
        double limit = sleeping.get(sleeping.size() / 2) + WAKE_HR_RISE;
        for (Map.Entry<Long, double[]> e : hr.entrySet()) {
            int m = (int) ((e.getKey() - start) / 60);
            if (m < 0 || m >= n || e.getValue()[0] < limit) continue;
            int s = -1;
            for (int j = Math.max(0, m - WAKE_LOOKBACK); j <= m && s < 0; j++)
                if (night.activity[j] >= QUIET_MAX) s = j;
            if (s < 0) continue;
            for (int j = s; j < n && (j <= m || j < s + 3); j++) night.asleep[j] = false;
        }
    }
}
