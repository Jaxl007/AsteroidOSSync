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

import org.json.JSONArray;
import org.json.JSONObject;

import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.NavigableMap;
import java.util.TreeMap;

/**
 * Run metrics from a workout's per-second HR and GNSS track.
 *
 * VO2max (the Firstbeat idea): in steady 2-minute windows of running (after a 5-minute warm-up, flat-ish, steady pace
 * and HR), oxygen cost comes from speed (ACSM running equation, VO2 = 3.5 + 0.2 v + 0.9 v grade, v in m/min) and the
 * fraction of capacity in use from heart-rate reserve (%VO2R ~ %HRR, Swain 1997):
 * VO2max = 3.5 + (VO2 - 3.5) / %HRR. The run's estimate is the median over its windows.
 * Training load = Banister TRIMP (mean of the male/female weightings: the watch profile has no sex).
 */
final class RunAnalyzer {
    static final int WIN_S = 120, STEP_S = 30, WARMUP_S = 300, MIN_WINDOWS = 6;

    /** Metrics of one workout; NaN / 0 = not available. */
    static final class Run {
        double distanceM, gainM, vo2max = Double.NaN, vo2Spread = Double.NaN, decouplingPct = Double.NaN;
        double cadenceSpm = Double.NaN, strideM = Double.NaN, trimp;
        int windows;
        /** Why there is no VO2max (null when there is one, or for non-runs). */
        String noVo2;
        /** Per-km splits: {seconds, avg bpm (NaN = none), elevation change m}; the last one may be partial (then {..., metres}). */
        final List<double[]> splits = new ArrayList<>();
        /** Smoothed speed, km/h, keyed by epoch seconds. */
        final TreeMap<Long, double[]> speedKmh = new TreeMap<>();
    }

    static boolean isRun(JSONObject w) {
        return "run".equalsIgnoreCase(w.optString("sport"));
    }

    static Run analyze(JSONObject w, double hrRest, double hrMax) {
        Run r = new Run();
        long start = w.optLong("start") / 1000;
        int dur = w.optInt("duration");
        TreeMap<Long, double[]> hr = HealthStore.workoutHr(w);
        r.trimp = trimp(hr, hrRest, hrMax);

        // GNSS: t (s since start), cumulative distance, altitude, speed (m/s)
        JSONArray gps = w.optJSONArray("gps");
        int n = gps == null ? 0 : gps.length();
        double[] t = new double[n], dist = new double[n], alt = new double[n], spd = new double[n];
        int m = 0;
        double pla = 0, plo = 0;   // last accepted point
        for (int i = 0; i < n; i++) {
            JSONArray p = gps.optJSONArray(i);
            if (p == null || p.length() < 4) continue;
            double pt = p.optDouble(0), la = p.optDouble(1), lo = p.optDouble(2);
            double d = 0, sp;
            if (m > 0) {
                d = haversine(pla, plo, la, lo);
                if (d / Math.max(1, pt - t[m - 1]) > 12) continue;   // GNSS jump (> 43 km/h)
            }
            pla = la; plo = lo;
            sp = p.length() >= 6 ? p.optDouble(5, -1) : -1;
            t[m] = pt;
            dist[m] = (m > 0 ? dist[m - 1] : 0) + d;
            alt[m] = p.optDouble(3);
            spd[m] = sp >= 0 ? sp : (m > 0 ? d / Math.max(1, pt - t[m - 1]) : 0);
            m++;
        }
        r.distanceM = w.optInt("distance") > 0 ? w.optInt("distance") : (m > 0 ? dist[m - 1] : 0);
        int steps = w.optInt("steps");
        if (steps > 0 && dur > 0) r.cadenceSpm = steps * 60.0 / dur;
        if (steps > 0 && r.distanceM > 100) r.strideM = r.distanceM / steps;
        if (isRun(w)) r.noVo2 = m < 10 ? "No GPS data" : hr.isEmpty() ? "No heart rate data"
                : t[m - 1] < WARMUP_S + WIN_S + (MIN_WINDOWS - 1) * STEP_S ? "Not long enough (needs 10+ min of running after a 5 min warm-up)" : null;
        if (m < 10) return r;

        // smoothed altitude (15-point moving average) -> gain with 2 m hysteresis
        double[] sa = smooth(alt, m, 7);
        double ref = sa[0];
        for (int i = 1; i < m; i++) {
            if (sa[i] - ref >= 2) { r.gainM += sa[i] - ref; ref = sa[i]; }
            else if (sa[i] < ref) ref = sa[i];
        }
        double[] ss = smooth(spd, m, 5);
        for (int i = 0; i < m; i++) r.speedKmh.put(start + (long) t[i], new double[]{ss[i] * 3.6});

        // per-km splits
        double kmT0 = 0, kmA0 = sa[0];
        int km = 1;
        for (int i = 1; i < m; i++) {
            if (dist[i] >= km * 1000.0) {
                double f = (km * 1000.0 - dist[i - 1]) / Math.max(1e-6, dist[i] - dist[i - 1]);
                double tk = t[i - 1] + f * (t[i] - t[i - 1]);
                r.splits.add(new double[]{tk - kmT0, meanHr(hr, start + kmT0, start + tk), sa[i] - kmA0});
                kmT0 = tk; kmA0 = sa[i]; km++;
            }
        }
        double rest = dist[m - 1] - (km - 1) * 1000.0;
        if (rest >= 100)
            r.splits.add(new double[]{t[m - 1] - kmT0, meanHr(hr, start + kmT0, start + t[m - 1]), sa[m - 1] - kmA0, rest});

        // aerobic decoupling: speed per beat, first half vs second half (runs >= 20 min)
        if (dur >= 1200 && !hr.isEmpty()) {
            double half = dur / 2.0;
            double e1 = efficiency(t, dist, m, hr, start, 0, half), e2 = efficiency(t, dist, m, hr, start, half, dur);
            if (!Double.isNaN(e1) && !Double.isNaN(e2) && e1 > 0) r.decouplingPct = (e1 - e2) / e1 * 100;
        }

        // VO2max from steady windows
        if (r.noVo2 == null && isRun(w) && hrMax - hrRest >= 40) {
            List<Double> est = new ArrayList<>();
            for (double a = WARMUP_S; a + WIN_S <= t[m - 1]; a += STEP_S) {
                int i0 = lowerIndex(t, m, a), i1 = lowerIndex(t, m, a + WIN_S) - 1;
                if (i1 - i0 < 20) continue;                       // track gaps
                double[] sw = stats(ss, i0, i1);                  // mean, sd
                if (sw[0] * 60 < 134 || sw[1] / sw[0] > 0.12) continue;   // < 8 km/h (walking) or unsteady pace
                double d = dist[i1] - dist[i0];
                if (d < 200) continue;
                double grade = (sa[i1] - sa[i0]) / d;
                if (Math.abs(grade) > 0.05) continue;
                double[] hw = hrStats(hr, start + (long) a, start + (long) (a + WIN_S));
                if (hw[2] < 60 || hw[1] > 5) continue;            // too few samples or HR not steady
                double frac = (hw[0] - hrRest) / (hrMax - hrRest);
                if (frac < 0.45 || frac > 0.95) continue;
                double v = d / (t[i1] - t[i0]) * 60;               // m/min
                double vo2 = 3.5 + 0.2 * v + 0.9 * v * Math.max(0, grade);
                est.add(3.5 + (vo2 - 3.5) / frac);
            }
            r.windows = est.size();
            if (est.size() < MIN_WINDOWS) r.noVo2 = "Not enough steady running (steady pace above 8 km/h on flat ground)";
            if (est.size() >= MIN_WINDOWS) {
                double[] e = new double[est.size()];
                for (int i = 0; i < e.length; i++) e[i] = est.get(i);
                Arrays.sort(e);
                r.vo2max = e[e.length / 2];
                r.vo2Spread = e[e.length * 3 / 4] - e[e.length / 4];
            }
        }
        return r;
    }

    // ---------------------------------------------------------------- whole-history metrics

    /** Resting HR: median over the last 14 days of each day's 5th-percentile background HR (days with >= 20 rows); 60 if none. */
    static double restingHr(HealthStore store, long now) {
        NavigableMap<Long, double[]> rows = store.range("hr", now - 14 * 86400L, now + 1);
        Map<LocalDate, List<Double>> byDay = new HashMap<>();
        for (Map.Entry<Long, double[]> e : rows.entrySet())
            if (e.getValue()[0] >= 30)
                byDay.computeIfAbsent(Instant.ofEpochSecond(e.getKey()).atZone(ZoneId.systemDefault()).toLocalDate(),
                        k -> new ArrayList<>()).add(e.getValue()[0]);
        List<Double> lows = new ArrayList<>();
        for (List<Double> v : byDay.values()) {
            if (v.size() < 20) continue;
            v.sort(null);
            lows.add(v.get(v.size() / 20));
        }
        if (lows.isEmpty()) return 60;
        lows.sort(null);
        return lows.get(lows.size() / 2);
    }

    /** Max HR: Tanaka (208 - 0.7 age), or the second-highest workout max if higher (one PPG glitch doesn't count). */
    static double maxHr(HealthStore store) {
        int age = store.profile("age", 0);
        double f = 208 - 0.7 * (age > 0 && age < 100 ? age : 30);
        List<Integer> mx = new ArrayList<>();
        for (JSONObject w : store.workouts()) if (w.optInt("maxHr") > 0) mx.add(w.optInt("maxHr"));
        mx.sort(null);
        if (mx.size() >= 2) f = Math.max(f, Math.min(220, mx.get(mx.size() - 2)));
        return f;
    }

    /** Current VO2max: median of the latest 5 run estimates in the last 120 days (NaN if none). */
    static double currentVo2max(TreeMap<Long, double[]> estimates, long now) {
        List<Double> v = new ArrayList<>();
        for (double[] e : estimates.subMap(now - 120 * 86400L, true, now + 1, false).descendingMap().values()) {
            v.add(e[0]);
            if (v.size() == 5) break;
        }
        if (v.isEmpty()) return Double.NaN;
        v.sort(null);
        return v.get(v.size() / 2);
    }

    /** Banister TRIMP of a per-second HR series (gaps > 5 s count 5 s). */
    static double trimp(TreeMap<Long, double[]> hr, double rest, double max) {
        double sum = 0;
        Long prev = null;
        double pv = 0;
        for (Map.Entry<Long, double[]> e : hr.entrySet()) {
            if (prev != null) {
                double x = Math.max(0, Math.min(1, (pv - rest) / (max - rest)));
                sum += Math.min(5, e.getKey() - prev) / 60.0 * x * (0.64 * Math.exp(1.92 * x) + 0.86 * Math.exp(1.67 * x)) / 2;
            }
            prev = e.getKey();
            pv = e.getValue()[0];
        }
        return sum;
    }

    /** Daniels/Gilbert race time (s) for a distance at a VDOT (~VO2max), by bisection on time. */
    static double raceTime(double vdot, double meters) {
        double lo = 60, hi = 60 * 60 * 10;
        for (int i = 0; i < 60; i++) {
            double tm = (lo + hi) / 2 / 60, v = meters / tm;
            double need = -4.60 + 0.182258 * v + 0.000104 * v * v;
            double frac = 0.8 + 0.1894393 * Math.exp(-0.012778 * tm) + 0.2989558 * Math.exp(-0.1932605 * tm);
            if (need > vdot * frac) lo = (lo + hi) / 2; else hi = (lo + hi) / 2;
        }
        return (lo + hi) / 2;
    }

    /** Coarse fitness band from VO2max (ml/kg/min), by age (ACSM-style norms, sex-averaged). */
    static String category(double vo2, int age) {
        double shift = age >= 60 ? -10 : age >= 50 ? -7 : age >= 40 ? -4.5 : age >= 30 ? -2 : 0;
        double v = vo2 - shift;
        return v >= 52 ? "Superior" : v >= 46 ? "Excellent" : v >= 41 ? "Good" : v >= 36 ? "Fair" : "Poor";
    }

    // ---------------------------------------------------------------- helpers

    static double haversine(double la1, double lo1, double la2, double lo2) {
        double p1 = Math.toRadians(la1), p2 = Math.toRadians(la2);
        double dp = p2 - p1, dl = Math.toRadians(lo2 - lo1);
        double a = Math.sin(dp / 2) * Math.sin(dp / 2) + Math.cos(p1) * Math.cos(p2) * Math.sin(dl / 2) * Math.sin(dl / 2);
        return 6371000 * 2 * Math.atan2(Math.sqrt(a), Math.sqrt(1 - a));
    }

    private static double[] smooth(double[] v, int n, int half) {
        double[] o = new double[n];
        for (int i = 0; i < n; i++) {
            double s = 0;
            int c = 0;
            for (int k = Math.max(0, i - half); k <= Math.min(n - 1, i + half); k++) { s += v[k]; c++; }
            o[i] = s / c;
        }
        return o;
    }

    private static int lowerIndex(double[] t, int n, double x) {
        int i = Arrays.binarySearch(t, 0, n, x);
        return i >= 0 ? i : -i - 1;
    }

    private static double[] stats(double[] v, int i0, int i1) {
        double s = 0, s2 = 0;
        int c = i1 - i0 + 1;
        for (int i = i0; i <= i1; i++) { s += v[i]; s2 += v[i] * v[i]; }
        double mean = s / c;
        return new double[]{mean, Math.sqrt(Math.max(0, s2 / c - mean * mean))};
    }

    /** {mean, sd, count} of HR samples in [from, to). */
    private static double[] hrStats(TreeMap<Long, double[]> hr, long from, long to) {
        double s = 0, s2 = 0;
        int c = 0;
        for (double[] v : hr.subMap(from, true, to, false).values()) { s += v[0]; s2 += v[0] * v[0]; c++; }
        if (c == 0) return new double[]{Double.NaN, Double.NaN, 0};
        double mean = s / c;
        return new double[]{mean, Math.sqrt(Math.max(0, s2 / c - mean * mean)), c};
    }

    private static double meanHr(TreeMap<Long, double[]> hr, double from, double to) {
        return hrStats(hr, (long) from, (long) Math.ceil(to))[0];
    }

    /** Metres per heartbeat over [a, b) seconds since start. */
    private static double efficiency(double[] t, double[] dist, int n, TreeMap<Long, double[]> hr, long start, double a, double b) {
        int i0 = lowerIndex(t, n, a), i1 = Math.min(n - 1, lowerIndex(t, n, b) - 1);
        double h = meanHr(hr, start + a, start + b);
        if (i1 <= i0 || Double.isNaN(h) || h <= 0) return Double.NaN;
        return (dist[i1] - dist[i0]) / (t[i1] - t[i0]) * 60 / h;
    }
}
