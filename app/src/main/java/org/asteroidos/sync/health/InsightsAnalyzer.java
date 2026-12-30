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
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.NavigableMap;
import java.util.Random;
import java.util.TreeMap;

/**
 * Insights derived from the raw synced series, never stored: every number is recomputed from HealthStore on demand
 * (per-night results are cached in memory until the store changes), so an algorithm change re-scores all history.
 * The static helpers below the store-bound part are pure (plain Java) and unit-tested.
 */
public final class InsightsAnalyzer {
    private InsightsAnalyzer() {}

    public static final double STD_HPA = 1013.25;
    static final int MIN_BASELINE = 5;

    // ================================================================ per night (store-bound, cached)

    /** Everything one night gives the insights; NaN = no data. */
    public static final class NightStats {
        public LocalDate date;               // morning the night ends on
        public SleepAnalyzer.Night night;
        public double rmssd = Double.NaN;    // ms, median of the night's HRV windows (watch rows + our rr windows)
        public double restHr = Double.NaN;   // bpm, see restingHr
        public double sleepH = Double.NaN;   // hours asleep
        public double bedMin, wakeMin;       // minutes after noon the day before
        public double skinTemp = Double.NaN; // C, median of night readings
        public double respRsa = Double.NaN, respSlate = Double.NaN, resp = Double.NaN;   // breaths/min
        public double deepShare = Double.NaN;   // deep / (REM + light + deep) from the slate's sleep states
        public int hrvWindows, rsaWindows;
        public Spo2Night spo2;
    }

    private static final Map<LocalDate, NightStats> sCache = new HashMap<>();
    private static final NightStats NONE = new NightStats();
    private static int sCacheRev = -1;

    /** The night ending on the morning of {@code date}, or null when no sleep was detected. */
    public static NightStats night(HealthStore store, LocalDate date, ZoneId zone) {
        synchronized (sCache) {
            if (sCacheRev != store.revision()) { sCache.clear(); sCacheRev = store.revision(); }
            NightStats c = sCache.get(date);
            if (c != null) return c == NONE ? null : c;
        }
        NightStats s = compute(store, date, zone);
        synchronized (sCache) { sCache.put(date, s == null ? NONE : s); }
        return s;
    }

    private static NightStats compute(HealthStore store, LocalDate date, ZoneId zone) {
        SleepAnalyzer.Night n = SleepAnalyzer.forDate(store, date, zone);
        if (n == null) return null;
        NightStats s = new NightStats();
        s.date = date;
        s.night = n;
        s.sleepH = n.asleepMin / 60.0;
        long noon = date.minusDays(1).atTime(12, 0).atZone(zone).toEpochSecond();
        s.bedMin = (n.start - noon) / 60.0;
        s.wakeMin = (n.end - noon) / 60.0;
        // HRV: the watch's own windows (kept 3 years, so 60-night baselines stay consistent); RMSSD from raw beats
        // (rr, kept 14 days) only for a night without watch hrv rows
        List<Double> rm = new ArrayList<>(), rrRm = new ArrayList<>(), resp = new ArrayList<>(), slate = new ArrayList<>();
        for (double[] v : store.range("hrv", n.start, n.end).values())
            if (v.length > HealthStore.HRV_RMSSD && v[HealthStore.HRV_RMSSD] > 0) rm.add(v[HealthStore.HRV_RMSSD]);
        for (double[][] w : rrWindows(store.rr(n.start, n.end))) {
            double r = rmssd(w[1], w[2]);
            if (!Double.isNaN(r)) rrRm.add(r);
            double b = respRateRsa(w[0], w[1]);
            if (!Double.isNaN(b)) { resp.add(b); s.rsaWindows++; }
        }
        if (rm.isEmpty()) rm = rrRm;
        s.hrvWindows = rm.size();
        s.rmssd = median(rm);
        s.respRsa = median(resp);
        for (double[] v : store.range("resp", n.start, n.end).values()) if (v[0] >= 4 && v[0] <= 40) slate.add(v[0]);
        s.respSlate = median(slate);
        resp.addAll(slate);
        s.resp = median(resp);
        List<Double> temp = new ArrayList<>();
        for (double[] v : store.range("skintemp", n.start, n.end).values()) if (v[0] > 25 && v[0] < 42) temp.add(v[0]);
        s.skinTemp = median(temp);
        s.restHr = restingHr(minuteHr(store, n.start, n.end), n);
        s.deepShare = n.hasStages() ? (double) n.deepMin / n.stagedMin() : Double.NaN;
        NavigableMap<Long, double[]> sp = store.range("spo2", n.start, n.end);
        long[] st = new long[sp.size()];
        double[] sv = new double[sp.size()];
        int i = 0;
        for (Map.Entry<Long, double[]> e : sp.entrySet()) { st[i] = e.getKey(); sv[i++] = e.getValue()[0]; }
        s.spo2 = spo2Night(st, sv, store.range("hr", n.start - 900, n.end + 900), n.start, n.end);
        s.spo2.hours = Math.max(0, s.spo2.hours - n.offWristMin / 60.0);   // drops per hour worn
        s.spo2.odi = s.spo2.hours > 0 ? s.spo2.drops / s.spo2.hours : 0;
        return s;
    }

    /** Per-minute HR: the hr log, gaps filled from hrstat's (min + max) / 2. */
    static TreeMap<Long, double[]> minuteHr(HealthStore store, long from, long to) {
        TreeMap<Long, double[]> out = new TreeMap<>();
        for (Map.Entry<Long, double[]> e : store.range("hrstat", from, to).entrySet()) {
            double[] v = e.getValue();
            if (v.length >= 3 && v[0] > 0 && v[1] > 0) out.put(e.getKey() / 60 * 60, new double[]{(v[1] + v[2]) / 2});
        }
        for (Map.Entry<Long, double[]> e : store.range("hr", from, to).entrySet())
            if (e.getValue()[0] > 0) out.put(e.getKey() / 60 * 60, new double[]{e.getValue()[0]});
        return out;
    }

    /** Nights ending on {@code to - days + 1 .. to} (null entries = no sleep), oldest first. */
    public static List<NightStats> nights(HealthStore store, LocalDate to, int days, ZoneId zone) {
        List<NightStats> out = new ArrayList<>();
        for (int i = days - 1; i >= 0; i--) out.add(night(store, to.minusDays(i), zone));
        return out;
    }

    // ================================================================ readiness

    public static final class Contributor {
        public final String name, unit, how;
        public final int sign;   // +1: higher is better
        public double value, target = Double.NaN, mean60 = Double.NaN, delta7 = Double.NaN, z = Double.NaN;
        Contributor(String name, String unit, int sign, String how) { this.name = name; this.unit = unit; this.sign = sign; this.how = how; }
    }

    public static final class Readiness {
        public LocalDate date;
        public int score = -1;          // -1 = calibrating / no data
        public int baselineNights;
        public List<Contributor> parts = new ArrayList<>();
    }

    static final double[] READY_W = {0.35, 0.3, 0.2, 0.15};
    /** Hours asleep that count as neither good nor bad. Not the own mean, or a habit of short nights would pass as fine. */
    static final double SLEEP_TARGET = 7.5;

    /** Readiness of the morning {@code date}: last night vs the 60 nights before (z; sleep vs {@link #SLEEP_TARGET}) and the 7 before (delta). */
    public static Readiness readiness(HealthStore store, LocalDate date, ZoneId zone) {
        Readiness r = new Readiness();
        r.date = date;
        List<NightStats> all = nights(store, date, 61, zone);
        NightStats last = all.get(all.size() - 1);
        if (last == null) return r;
        Contributor[] c = {
                new Contributor("Overnight HRV (RMSSD)", "ms", 1, "median beat-to-beat variability while asleep"),
                new Contributor("Resting heart rate", "bpm", -1, "10th percentile of the readings while asleep"),
                new Contributor("Sleep duration", "h", 1, "minutes classified asleep"),
                new Contributor("Sleep regularity", "min SD", -1, "spread of bed and wake times over 7 nights")};
        c[2].target = SLEEP_TARGET;
        List<List<Double>> base = new ArrayList<>(), base7 = new ArrayList<>();
        for (int k = 0; k < 4; k++) { base.add(new ArrayList<>()); base7.add(new ArrayList<>()); }
        for (int i = 0; i < all.size() - 1; i++) {
            NightStats s = all.get(i);
            if (s == null) continue;
            r.baselineNights++;
            double[] v = values(s, all, i);
            for (int k = 0; k < 4; k++) if (!Double.isNaN(v[k])) {
                base.get(k).add(v[k]);
                if (i >= all.size() - 8) base7.get(k).add(v[k]);
            }
        }
        double[] v = values(last, all, all.size() - 1), z = new double[4];
        int[] signs = new int[4];
        for (int k = 0; k < 4; k++) {
            c[k].value = v[k];
            c[k].mean60 = mean(base.get(k));
            c[k].delta7 = base7.get(k).size() >= 3 ? v[k] - mean(base7.get(k)) : Double.NaN;
            c[k].z = z[k] = zScore(v[k], base.get(k), Double.isNaN(c[k].target) ? c[k].mean60 : c[k].target);
            signs[k] = c[k].sign;
            r.parts.add(c[k]);
        }
        if (r.baselineNights >= MIN_BASELINE) r.score = readinessScore(z, READY_W, signs);
        return r;
    }

    /** Synced data reaches far enough past the last sleep: a sync in the middle of the night would look like a short one. */
    static boolean nightOver(HealthStore store, NightStats n) {
        Map.Entry<Long, double[]> last = store.last("activity");
        return n != null && last != null && last.getKey() - n.night.end >= UP_MIN * 60;
    }

    /** The one or two contributors that pulled the score down most, worst first. */
    static String reasons(Readiness r) {
        List<Contributor> bad = new ArrayList<>();
        for (Contributor c : r.parts) if (c.sign * c.z <= -0.5) bad.add(c);
        bad.sort((a, b) -> Double.compare(a.sign * a.z, b.sign * b.z));
        List<String> out = new ArrayList<>();
        for (Contributor c : bad.subList(0, Math.min(2, bad.size())))
            out.add(c.unit.equals("min SD") ? "irregular bed and wake times"
                    : String.format(java.util.Locale.US, c.unit.equals("h") ? "%s %.1f %s (target %.1f)" : "%s %.0f %s (usually %.0f)",
                    c.unit.equals("h") ? "slept" : c.unit.equals("bpm") ? "resting heart rate" : "HRV", c.value, c.unit, Double.isNaN(c.target) ? c.mean60 : c.target));
        return out.isEmpty() ? "below your usual" : String.join(", ", out);
    }

    /** {rmssd, rest HR, sleep h, regularity} of night i in {@code all}. */
    private static double[] values(NightStats s, List<NightStats> all, int i) {
        List<Double> bed = new ArrayList<>(), wake = new ArrayList<>();
        for (int j = Math.max(0, i - 6); j <= i; j++)
            if (all.get(j) != null) { bed.add(all.get(j).bedMin); wake.add(all.get(j).wakeMin); }
        double reg = bed.size() >= 3 ? (sd(bed) + sd(wake)) / 2 : Double.NaN;
        return new double[]{s.rmssd, s.restHr, s.sleepH, reg};
    }

    /** z of v against a personal baseline (>= 5 values, SD floored at 2 % of the mean), else NaN. */
    static double zScore(double v, List<Double> base) { return zScore(v, base, mean(base)); }

    /** The same distance in personal SDs, but from {@code centre}. */
    static double zScore(double v, List<Double> base, double centre) {
        if (Double.isNaN(v) || base.size() < MIN_BASELINE) return Double.NaN;
        double m = mean(base), sd = Math.max(sd(base), Math.max(Math.abs(m) * 0.02, 1e-6));
        return (v - centre) / sd;
    }

    /** 70 = your usual with the target hours of sleep; each SD better (sign * z, clipped +-2.5, weighted mean of present parts) adds 15. -1 = none. */
    static int readinessScore(double[] z, double[] w, int[] sign) {
        double acc = 0, ws = 0;
        for (int k = 0; k < z.length; k++) {
            if (Double.isNaN(z[k])) continue;
            acc += w[k] * sign[k] * Math.max(-2.5, Math.min(2.5, z[k]));
            ws += w[k];
        }
        if (ws == 0) return -1;
        return (int) Math.round(Math.max(0, Math.min(100, 70 + 15 * acc / ws)));
    }

    // ================================================================ illness / strain

    /** Why night i is off (resting HR up and HRV down / temp up / resp up vs the 30 nights before), or null. */
    static String strainFlag(double[] rhr, double[] rmssd, double[] temp, double[] resp, int i) {
        int from = Math.max(0, i - 30);
        // breathing from heartbeats needs rr, kept 14 days: its baseline is the 13 nights before
        List<Double> h = valid(rhr, from, i), r = valid(rmssd, from, i), t = valid(temp, from, i), b = valid(resp, Math.max(0, i - 13), i);
        if (Double.isNaN(rhr[i]) || h.size() < MIN_BASELINE) return null;
        double dh = rhr[i] - mean(h);
        if (dh < Math.min(Math.max(sd(h), 1), 3)) return null;
        List<String> why = new ArrayList<>();
        if (!Double.isNaN(rmssd[i]) && r.size() >= MIN_BASELINE && rmssd[i] <= mean(r) - Math.max(sd(r), 1))
            why.add(String.format(java.util.Locale.US, "HRV %.0f ms below usual", mean(r) - rmssd[i]));
        if (!Double.isNaN(temp[i]) && t.size() >= MIN_BASELINE && temp[i] - mean(t) >= 0.5)
            why.add(String.format(java.util.Locale.US, "skin +%.1f °C", temp[i] - mean(t)));
        if (!Double.isNaN(resp[i]) && b.size() >= MIN_BASELINE && resp[i] - mean(b) >= 1.5)
            why.add(String.format(java.util.Locale.US, "breathing +%.1f /min", resp[i] - mean(b)));
        if (why.isEmpty()) return null;
        return String.format(java.util.Locale.US, "resting HR +%.0f bpm, ", dh) + String.join(", ", why);
    }

    public static final class Strain {
        public LocalDate date;
        public String why;
        public boolean warning;   // this and the night before both flagged
    }

    /** Flagged nights of the {@code days} ending on {@code to}, newest first. */
    public static List<Strain> strain(HealthStore store, LocalDate to, int days, ZoneId zone) {
        int n = days + 30;
        List<NightStats> all = nights(store, to, n, zone);
        double[] h = new double[n], r = new double[n], t = new double[n], b = new double[n];
        for (int i = 0; i < n; i++) {
            NightStats s = all.get(i);
            h[i] = s == null ? Double.NaN : s.restHr;
            r[i] = s == null ? Double.NaN : s.rmssd;
            t[i] = s == null ? Double.NaN : s.skinTemp;
            b[i] = s == null ? Double.NaN : s.resp;
        }
        List<Strain> out = new ArrayList<>();
        String prev = null;
        for (int i = 0; i < n; i++) {
            String why = strainFlag(h, r, t, b, i);
            if (why != null && i >= 30) {
                Strain s = new Strain();
                s.date = to.minusDays(n - 1 - i);
                s.why = why;
                s.warning = prev != null;
                out.add(0, s);
            }
            prev = why;
        }
        return out;
    }

    // ================================================================ experiments (tags)

    public static final String[] METRICS = {"HRV (RMSSD)", "Resting HR", "Sleep", "Deep sleep share"};
    public static final String[] UNITS = {"ms", "bpm", "h", "%"};

    /** Next-night values of [metric][tagged=0/untagged=1] for one tag over the {@code days} before {@code to}. */
    public static double[][][] experiment(HealthStore store, String tag, LocalDate to, int days, ZoneId zone) {
        Map<LocalDate, List<String>> tags = store.allTags();
        List<List<Double>> with = new ArrayList<>(), without = new ArrayList<>();
        for (int k = 0; k < 4; k++) { with.add(new ArrayList<>()); without.add(new ArrayList<>()); }
        for (NightStats s : nights(store, to, days, zone)) {
            if (s == null) continue;
            List<String> t = tags.get(s.date.minusDays(1));
            boolean tagged = t != null && t.contains(tag);
            double[] v = {s.rmssd, s.restHr, s.sleepH, s.deepShare * 100};
            for (int k = 0; k < 4; k++) if (!Double.isNaN(v[k])) (tagged ? with : without).get(k).add(v[k]);
        }
        double[][][] out = new double[4][2][];
        for (int k = 0; k < 4; k++) { out[k][0] = arr(with.get(k)); out[k][1] = arr(without.get(k)); }
        return out;
    }

    /** {mean a - mean b, Cohen's d (pooled SD), Welch t, two-sided permutation p}; null when either side has < 3. */
    static double[] compare(double[] a, double[] b) {
        if (a.length < 3 || b.length < 3) return null;
        double ma = mean(a), mb = mean(b), va = var(a), vb = var(b);
        double pooled = Math.sqrt(((a.length - 1) * va + (b.length - 1) * vb) / (a.length + b.length - 2));
        double se = Math.sqrt(va / a.length + vb / b.length);
        double diff = ma - mb;
        double[] all = new double[a.length + b.length];
        System.arraycopy(a, 0, all, 0, a.length);
        System.arraycopy(b, 0, all, a.length, b.length);
        Random rnd = new Random(42);
        int hits = 0, perms = 4000;
        for (int p = 0; p < perms; p++) {
            for (int i = all.length - 1; i > 0; i--) { int j = rnd.nextInt(i + 1); double x = all[i]; all[i] = all[j]; all[j] = x; }
            double sa = 0, sb = 0;
            for (int i = 0; i < all.length; i++) if (i < a.length) sa += all[i]; else sb += all[i];
            if (Math.abs(sa / a.length - sb / b.length) >= Math.abs(diff) - 1e-12) hits++;
        }
        return new double[]{diff, pooled > 0 ? diff / pooled : 0, se > 0 ? diff / se : 0, (hits + 1.0) / (perms + 1)};
    }

    /** Plain-language confidence of a permutation p. */
    public static String confidence(double p) {
        return p < 0.05 ? "fairly consistent difference" : p < 0.2 ? "possible effect, needs more nights" : "could easily be chance";
    }

    // ================================================================ beat-to-beat (rr)

    /**
     * rr rows {t * 1000 + k -> [rr ms, quality]} (HealthStore.rr) split into measurement windows (gap > 20 s): each {beat time s, rr ms, contiguous 0/1}.
     * Beat times are the running sum of rr, re-synced to the row clock where rejected beats left a hole (contiguous = 0).
     */
    static List<double[][]> rrWindows(NavigableMap<Long, double[]> rows) {
        List<double[][]> out = new ArrayList<>();
        List<double[]> cur = new ArrayList<>();
        long t0 = 0, prev = Long.MIN_VALUE;
        double cum = 0;
        for (Map.Entry<Long, double[]> e : rows.entrySet()) {
            double rr = e.getValue()[0];
            if (!(rr >= 250 && rr <= 2000)) continue;
            long t = e.getKey() / 1000;
            if (prev == Long.MIN_VALUE || t - prev > 20) {
                flush(cur, out);
                t0 = t;
                cum = 0;
                cur.add(new double[]{0, rr, 0});
            } else {
                cum += rr / 1000;
                boolean jump = (t - t0) - cum > 2.5;
                if (jump) cum = t - t0;
                cur.add(new double[]{cum, rr, jump ? 0 : 1});
            }
            prev = t;
        }
        flush(cur, out);
        return out;
    }

    private static void flush(List<double[]> cur, List<double[][]> out) {
        if (cur.isEmpty()) return;
        double[][] w = new double[3][cur.size()];
        for (int i = 0; i < cur.size(); i++) for (int k = 0; k < 3; k++) w[k][i] = cur.get(i)[k];
        out.add(w);
        cur.clear();
    }

    /** RMSSD (ms) over contiguous beat pairs whose change is <= 20 % (ectopic/artifact filter); NaN below 40 beats / 20 pairs. */
    static double rmssd(double[] rr, double[] contig) {
        if (rr.length < 40) return Double.NaN;
        double ss = 0;
        int n = 0;
        for (int i = 1; i < rr.length; i++) {
            double d = rr[i] - rr[i - 1];
            if (contig[i] > 0 && Math.abs(d) <= 0.2 * rr[i - 1]) { ss += d * d; n++; }
        }
        return n >= 20 ? Math.sqrt(ss / n) : Double.NaN;
    }

    static final double RSA_MIN_PEAK = 0.45;

    /**
     * Breathing rate (breaths/min) from respiratory sinus arrhythmia: the rr tachogram resampled at 4 Hz (linear),
     * detrended (least squares line), Hann-windowed; the dominant DFT frequency in 0.1-0.5 Hz. NaN when < 40 beats,
     * < 30 s, or the peak (+-0.04 Hz) holds < 45 % of the band's power (no clear rhythm).
     */
    static double respRateRsa(double[] beatT, double[] rr) {
        int n = beatT.length;
        if (n < 40 || beatT[n - 1] - beatT[0] < 30) return Double.NaN;
        int m = (int) ((beatT[n - 1] - beatT[0]) * 4) + 1;
        double[] x = new double[m];
        for (int i = 0, j = 0; i < m; i++) {
            double t = beatT[0] + i / 4.0;
            while (j < n - 2 && beatT[j + 1] < t) j++;
            double span = beatT[j + 1] - beatT[j];
            double f = span > 0 ? Math.max(0, Math.min(1, (t - beatT[j]) / span)) : 0;
            x[i] = rr[j] + f * (rr[j + 1] - rr[j]);
        }
        detrend(x);
        for (int i = 0; i < m; i++) x[i] *= 0.5 - 0.5 * Math.cos(2 * Math.PI * i / (m - 1));
        int bins = 81;   // 0.100 .. 0.500 Hz, 0.005 Hz steps
        double[] pw = new double[bins];
        double total = 0;
        int best = 0;
        for (int k = 0; k < bins; k++) {
            double f = 0.1 + k * 0.005, re = 0, im = 0;
            for (int i = 0; i < m; i++) { double a = 2 * Math.PI * f * i / 4.0; re += x[i] * Math.cos(a); im += x[i] * Math.sin(a); }
            pw[k] = re * re + im * im;
            total += pw[k];
            if (pw[k] > pw[best]) best = k;
        }
        if (total <= 0) return Double.NaN;
        double peak = 0;
        for (int k = Math.max(0, best - 8); k <= Math.min(bins - 1, best + 8); k++) peak += pw[k];
        if (peak / total < RSA_MIN_PEAK) return Double.NaN;
        return (0.1 + best * 0.005) * 60;
    }

    private static void detrend(double[] x) {
        int m = x.length;
        double sx = 0, sy = 0, sxx = 0, sxy = 0;
        for (int i = 0; i < m; i++) { sx += i; sy += x[i]; sxx += (double) i * i; sxy += i * x[i]; }
        double den = m * sxx - sx * sx, b = den != 0 ? (m * sxy - sx * sy) / den : 0, a = (sy - b * sx) / m;
        for (int i = 0; i < m; i++) x[i] -= a + b * i;
    }

    // ================================================================ heart rate / sleep stages

    private static final int REST_MIN_READINGS = 10;

    /**
     * 10th percentile of the minute readings (rows {minute t -> [bpm]}) while asleep, as "resting" on the heart-rate page; NaN below 10.
     * Not the lowest dense 10 minutes: overnight HR is one reading per 10 min plus extra ones after movement, so only restless
     * or waking spells had enough readings (to 12-21: none on 11 of 23 nights, else 51 to 67 bpm by chance).
     */
    static double restingHr(NavigableMap<Long, double[]> minuteHr, SleepAnalyzer.Night n) {
        List<Double> v = new ArrayList<>();
        for (Map.Entry<Long, double[]> e : minuteHr.subMap(n.start, true, n.end, false).entrySet()) {
            int m = (int) ((e.getKey() - n.start) / 60);
            if (m < n.asleep.length && n.asleep[m] && e.getValue()[0] > 0) v.add(e.getValue()[0]);
        }
        Collections.sort(v);
        return v.size() < REST_MIN_READINGS ? Double.NaN : v.get(v.size() / 10);
    }

    // ================================================================ SpO2 screening

    public static final class Spo2Night {
        public int n, below90, drops, surges;
        public double min = Double.NaN, median = Double.NaN, pctBelow90, odi, hours;
        public List<Long> dropTimes = new ArrayList<>();
    }

    /**
     * Readings 70-100 % in [from, to). A drop = a run of readings >= 3 points under the night's median (a new run after
     * a > 10 min gap); ODI = drops per hour of the window. A surge = HR max within +-2 min of the drop's lowest reading
     * >= 6 bpm above the median HR of the 10 to 2 min before it (night median if none).
     */
    static Spo2Night spo2Night(long[] t, double[] v, NavigableMap<Long, double[]> hr, long from, long to) {
        Spo2Night r = new Spo2Night();
        r.hours = (to - from) / 3600.0;
        List<Double> ok = new ArrayList<>();
        List<Long> ot = new ArrayList<>();
        for (int i = 0; i < t.length; i++) if (t[i] >= from && t[i] < to && v[i] >= 70 && v[i] <= 100) { ok.add(v[i]); ot.add(t[i]); }
        r.n = ok.size();
        if (r.n == 0) return r;
        r.median = median(ok);
        r.min = Collections.min(ok);
        for (double x : ok) if (x < 90) r.below90++;
        r.pctBelow90 = 100.0 * r.below90 / r.n;
        List<Double> hrAll = new ArrayList<>();
        for (double[] x : hr.values()) if (x[0] > 0) hrAll.add(x[0]);
        double hrMed = median(hrAll);
        long runT = -1, prevT = Long.MIN_VALUE;
        double runMin = 999;
        for (int i = 0; i <= r.n; i++) {
            boolean low = i < r.n && ok.get(i) <= r.median - 3;
            boolean cont = low && runT >= 0 && ot.get(i) - prevT <= 600;
            if (runT >= 0 && !cont) {   // close the open run
                r.drops++;
                r.dropTimes.add(runT);
                if (surge(hr, runT, hrMed)) r.surges++;
                runT = -1;
            }
            if (low) {
                if (runT < 0 || ok.get(i) < runMin) { runT = ot.get(i); runMin = ok.get(i); }
                prevT = ot.get(i);
            }
        }
        r.odi = r.hours > 0 ? r.drops / r.hours : 0;
        return r;
    }

    private static boolean surge(NavigableMap<Long, double[]> hr, long t, double nightMed) {
        List<Double> pre = new ArrayList<>();
        for (double[] x : hr.subMap(t - 600, true, t - 120, false).values()) if (x[0] > 0) pre.add(x[0]);
        double base = pre.isEmpty() ? nightMed : median(pre), max = Double.NaN;
        for (double[] x : hr.subMap(t - 120, true, t + 120, true).values()) if (x[0] > 0 && !(x[0] <= max)) max = x[0];
        return !Double.isNaN(base) && max - base >= 6;
    }

    // ================================================================ barometer

    /** Standard-atmosphere altitude (m) of a pressure given the sea-level reference (both hPa). */
    static double altitude(double hPa, double p0) {
        return 44330 * (1 - Math.pow(hPa / p0, 1 / 5.255));
    }

    /** Sea-level reference that puts {@code hPa} at {@code altM} metres. */
    static double seaLevel(double hPa, double altM) {
        return hPa / Math.pow(1 - altM / 44330, 5.255);
    }

    /**
     * Floors climbed per local day from baro rows {t -> [hPa, steps since previous]}: between consecutive samples
     * (<= 15 min apart) a rise of >= 2.5 m with >= 15 steps, or >= 3 m with unknown steps (-1), counts; floors = metres / 3.
     */
    static TreeMap<LocalDate, Double> floors(NavigableMap<Long, double[]> baro, ZoneId zone) {
        TreeMap<LocalDate, Double> out = new TreeMap<>();
        Map.Entry<Long, double[]> prev = null;
        for (Map.Entry<Long, double[]> e : baro.entrySet()) {
            double[] v = e.getValue();
            if (!(v[0] > 300 && v[0] < 1100)) continue;
            LocalDate d = java.time.Instant.ofEpochSecond(e.getKey()).atZone(zone).toLocalDate();
            out.putIfAbsent(d, 0.0);
            if (prev != null && e.getKey() - prev.getKey() <= 900) {
                double rise = altitude(v[0], STD_HPA) - altitude(prev.getValue()[0], STD_HPA);
                double steps = v.length > 1 ? v[1] : -1;
                if ((rise >= 2.5 && steps >= 15) || (steps < 0 && rise >= 3)) out.put(d, out.get(d) + rise / 3);
            }
            prev = e;
        }
        return out;
    }

    /** Pressure now minus ~{@code spanS} ago (hPa; NaN without a sample within 1 h of now and 45 min of then). */
    static double pressureChange(NavigableMap<Long, double[]> baro, long now, long spanS) {
        Map.Entry<Long, double[]> a = baro.floorEntry(now), b = baro.floorEntry(now - spanS);
        if (a == null || b == null || now - a.getKey() > 3600 || now - spanS - b.getKey() > 2700) return Double.NaN;
        return a.getValue()[0] - b.getValue()[0];
    }

    /** Bridge baro rows {t -> [hPa, steps]}; falls back to the sparse sensorlogd pressure (Pa) when there are none. */
    static NavigableMap<Long, double[]> baroRows(HealthStore store, long from, long to) {
        NavigableMap<Long, double[]> b = store.range("baro", from, to);
        if (!b.isEmpty()) return b;
        TreeMap<Long, double[]> out = new TreeMap<>();
        for (Map.Entry<Long, double[]> e : store.range("pressure", from, to).entrySet())
            if (e.getValue()[0] > 30000) out.put(e.getKey(), new double[]{e.getValue()[0] / 100, -1});
        return out;
    }

    static final double STORM_HPA = 3;

    /** Fall (hPa, positive) over the 3 h before the last sample when it is >= 3 and the last sample is < 3 h before now; else NaN. */
    static double storm(NavigableMap<Long, double[]> baro, long now) {
        if (baro.isEmpty() || now - baro.lastKey() > 3 * 3600) return Double.NaN;
        double ch = pressureChange(baro, baro.lastKey(), 3 * 3600);
        return ch <= -STORM_HPA ? -ch : Double.NaN;
    }

    // ================================================================ important findings (dashboard card + notification)

    static final double SPO2_ODI = 5, SPO2_BELOW90 = 10;
    static final int SPO2_MIN_READINGS = 12;
    static final int READY_LOW = 60;   // 0.67 SD below the usual (19 mornings to 12-21, no sleep edits: lowest 56, four below 60)
    private static final int UP_MIN = 45;   // minutes of data after the last sleep before the night counts as over
    static final List<String> KINDS = java.util.Arrays.asList("strain", "spo2", "readiness", "storm");

    /** Night SpO2 worth a look: >= 3 readings < 90 (the watch measures more often after one), or >= 5 drops/h or >= 10 % of readings < 90, with >= 12 readings and >= 2 per hour worn. */
    static boolean spo2Flag(Spo2Night s) {
        return s != null && (s.below90 >= 3 || s.n >= SPO2_MIN_READINGS && s.n >= 2 * s.hours && (s.odi >= SPO2_ODI || s.pctBelow90 >= SPO2_BELOW90));
    }

    public static final class Alert {
        public final String kind, title, text, screen;   // kind: one notification per kind per day
        Alert(String kind, String title, String text, String screen) { this.kind = kind; this.title = title; this.text = text; this.screen = screen; }
    }

    /** Important findings for the morning {@code date} / now: strain warning, night SpO2 flag, low readiness, storm. */
    public static List<Alert> important(HealthStore store, LocalDate date, ZoneId zone, long now) {
        List<Alert> out = new ArrayList<>();
        List<Strain> st = strain(store, date, 2, zone);
        if (!st.isEmpty() && st.get(0).warning && st.get(0).date.equals(date))
            out.add(new Alert("strain", "Strained two nights in a row", st.get(0).why
                    + ". Often an early sign of illness or overload; maybe take it easy. Not a diagnosis.", "strain"));
        NightStats n = night(store, date, zone);
        if (n != null && spo2Flag(n.spo2))
            out.add(new Alert("spo2", "Oxygen dips last night", String.format(java.util.Locale.US,
                    "%.1f drops/h, %.0f %% of readings under 90 %%, lowest %.0f %%. Screening, not a diagnosis.",
                    n.spo2.odi, n.spo2.pctBelow90, n.spo2.min), "spo2night"));
        Readiness r = readiness(store, date, zone);
        if (r.score >= 0 && r.score < READY_LOW && nightOver(store, n))
            out.add(new Alert("readiness", "Readiness " + r.score + ": take it easy today", "Last night: " + reasons(r)
                    + ". A lighter day would do you good.", "readiness"));
        double drop = storm(baroRows(store, now - 6 * 3600, now + 60), now);
        if (!Double.isNaN(drop))
            out.add(new Alert("storm", "Pressure falling fast", String.format(java.util.Locale.US,
                    "Down %.2f inHg in 3 hours: a storm may be coming.", drop / 33.8639), "baro"));
        return out;
    }

    // ================================================================ small stats

    static double median(List<Double> v) {
        if (v.isEmpty()) return Double.NaN;
        List<Double> s = new ArrayList<>(v);
        Collections.sort(s);
        int n = s.size();
        return n % 2 == 1 ? s.get(n / 2) : (s.get(n / 2 - 1) + s.get(n / 2)) / 2;
    }

    static double mean(List<Double> v) {
        double s = 0;
        for (double x : v) s += x;
        return v.isEmpty() ? Double.NaN : s / v.size();
    }

    static double sd(List<Double> v) {
        if (v.size() < 2) return 0;
        double m = mean(v), s = 0;
        for (double x : v) s += (x - m) * (x - m);
        return Math.sqrt(s / (v.size() - 1));
    }

    static double mean(double[] v) { return mean(list(v)); }

    static double var(double[] v) { double s = sd(list(v)); return s * s; }

    private static List<Double> list(double[] v) {
        List<Double> l = new ArrayList<>();
        for (double x : v) l.add(x);
        return l;
    }

    static double[] arr(List<Double> l) {
        double[] a = new double[l.size()];
        for (int i = 0; i < a.length; i++) a[i] = l.get(i);
        return a;
    }

    private static List<Double> valid(double[] v, int from, int to) {
        List<Double> l = new ArrayList<>();
        for (int i = from; i < to; i++) if (!Double.isNaN(v[i])) l.add(v[i]);
        return l;
    }
}
