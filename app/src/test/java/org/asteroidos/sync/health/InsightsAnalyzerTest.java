package org.asteroidos.sync.health;

import static org.junit.Assert.*;

import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.File;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Random;
import java.util.TreeMap;

public class InsightsAnalyzerTest {
    @Rule
    public TemporaryFolder dir = new TemporaryFolder();

    private static final ZoneId UTC = ZoneId.of("UTC");

    /** rr rows as HealthStore.rr keys them (t * 1000 + k) for beats of {@code rr} ms starting at t0. */
    private static TreeMap<Long, double[]> rrRows(long t0, double[] rr) {
        TreeMap<Long, double[]> m = new TreeMap<>();
        double cum = 0;
        long prev = -1;
        int k = 0;
        for (double x : rr) {
            cum += x / 1000;
            long t = t0 + (long) cum;
            k = t == prev ? k + 1 : 0;
            prev = t;
            m.put(t * 1000 + k, new double[]{x, 1});
        }
        return m;
    }

    private static double[] rsaBeats(int n, double hrBpm, double breathHz, double ampMs, double noiseMs, long seed) {
        Random r = new Random(seed);
        double[] rr = new double[n];
        double t = 0;
        for (int i = 0; i < n; i++) {
            rr[i] = 60000 / hrBpm + ampMs * Math.sin(2 * Math.PI * breathHz * t) + noiseMs * r.nextGaussian();
            t += rr[i] / 1000;
        }
        return rr;
    }

    @Test
    public void rsaFindsBreathingRate() {
        for (double hz : new double[]{0.2, 0.25, 0.33}) {
            List<double[][]> w = InsightsAnalyzer.rrWindows(rrRows(1_700_000_000L, rsaBeats(80, 62, hz, 40, 8, 1)));
            assertEquals(1, w.size());
            double brpm = InsightsAnalyzer.respRateRsa(w.get(0)[0], w.get(0)[1]);
            assertEquals(hz * 60, brpm, 1.0);
        }
    }

    @Test
    public void rsaRejectsShortOrNoise() {
        List<double[][]> w = InsightsAnalyzer.rrWindows(rrRows(1_700_000_000L, rsaBeats(30, 62, 0.25, 40, 5, 2)));
        assertTrue(Double.isNaN(InsightsAnalyzer.respRateRsa(w.get(0)[0], w.get(0)[1])));
        int accepted = 0;
        for (int s = 0; s < 20; s++) {
            w = InsightsAnalyzer.rrWindows(rrRows(1_700_000_000L, rsaBeats(80, 62, 0.25, 0, 30, 100 + s)));
            if (!Double.isNaN(InsightsAnalyzer.respRateRsa(w.get(0)[0], w.get(0)[1]))) accepted++;
        }
        assertTrue("white noise accepted " + accepted + "/20", accepted <= 6);
    }

    @Test
    public void rrWindowsSplitAndRmssd() {
        TreeMap<Long, double[]> m = rrRows(1_700_000_000L, rsaBeats(60, 60, 0.25, 0, 0, 3));
        m.putAll(rrRows(1_700_003_600L, rsaBeats(50, 60, 0.25, 0, 0, 3)));
        List<double[][]> w = InsightsAnalyzer.rrWindows(m);
        assertEquals(2, w.size());
        assertEquals(60, w.get(0)[1].length);
        // alternating +-20 ms around 1000: successive differences of 40 ms
        double[] rr = new double[50], c = new double[50];
        for (int i = 0; i < 50; i++) { rr[i] = 1000 + (i % 2 == 0 ? 20 : -20); c[i] = 1; }
        assertEquals(40, InsightsAnalyzer.rmssd(rr, c), 1e-9);
        assertTrue(Double.isNaN(InsightsAnalyzer.rmssd(Arrays.copyOf(rr, 30), c)));
    }

    @Test
    public void readinessReasonsWorstFirst() {
        InsightsAnalyzer.Readiness r = new InsightsAnalyzer.Readiness();
        assertEquals("below your usual", InsightsAnalyzer.reasons(r));
        String[] unit = {"ms", "bpm", "h", "min SD"};
        int[] sign = {1, -1, 1, -1};
        double[] v = {59, 66.8, 5.7, 50}, mean = {65, 56.6, 6.9, 50}, z = {-0.4, 2.0, -0.8, 0.1};   // 12-16
        for (int k = 0; k < 4; k++) {
            InsightsAnalyzer.Contributor c = new InsightsAnalyzer.Contributor("", unit[k], sign[k], "");
            c.value = v[k];
            c.mean60 = mean[k];
            c.z = z[k];
            if (k == 2) c.target = InsightsAnalyzer.SLEEP_TARGET;
            r.parts.add(c);
        }
        assertEquals("resting heart rate 67 bpm (usually 57), slept 5.7 h (target 7.5)", InsightsAnalyzer.reasons(r));
    }

    @Test
    public void readinessZScores() {
        List<Double> base = new ArrayList<>(Arrays.asList(50.0, 52.0, 48.0, 50.0));
        assertTrue(Double.isNaN(InsightsAnalyzer.zScore(55, base)));   // < 5 nights: calibrating
        base.add(50.0);
        double sd = InsightsAnalyzer.sd(base);
        assertEquals((54 - 50) / sd, InsightsAnalyzer.zScore(54, base), 1e-9);
        // sleep: own spread, but around the target, so a usual short night still counts as short
        List<Double> hours = Arrays.asList(5.0, 6.0, 7.0, 6.0, 6.0);
        assertEquals(0, InsightsAnalyzer.zScore(6, hours), 1e-9);
        assertEquals(-1.5 / InsightsAnalyzer.sd(hours), InsightsAnalyzer.zScore(6, hours, InsightsAnalyzer.SLEEP_TARGET), 1e-9);
        assertEquals(0, InsightsAnalyzer.zScore(7.5, hours, InsightsAnalyzer.SLEEP_TARGET), 1e-9);
        int[] sign = {1, -1, 1, -1};
        assertEquals(70, InsightsAnalyzer.readinessScore(new double[]{0, 0, 0, 0}, InsightsAnalyzer.READY_W, sign));
        // HRV up 1 SD, resting HR down 1 SD: better than usual
        assertEquals(Math.round(70 + 15 * 0.65 / 0.65), InsightsAnalyzer.readinessScore(new double[]{1, -1, Double.NaN, Double.NaN}, InsightsAnalyzer.READY_W, sign));
        assertEquals(70 - 15 * 2.5, InsightsAnalyzer.readinessScore(new double[]{-9, 9, -9, 9}, InsightsAnalyzer.READY_W, sign), 0.6);   // clipped at 2.5 SD
        assertEquals(-1, InsightsAnalyzer.readinessScore(new double[]{Double.NaN, Double.NaN, Double.NaN, Double.NaN}, InsightsAnalyzer.READY_W, sign));
    }

    @Test
    public void strainNeedsHrAndSecondSign() {
        int n = 12;
        double[] h = new double[n], r = new double[n], t = new double[n], b = new double[n];
        for (int i = 0; i < n; i++) { h[i] = 52 + (i % 2); r[i] = 60 + (i % 3); t[i] = 34 + 0.1 * (i % 2); b[i] = Double.NaN; }
        h[10] = 57; r[10] = 61;            // HR up but HRV normal: no flag
        assertNull(InsightsAnalyzer.strainFlag(h, r, t, b, 10));
        h[11] = 57; t[11] = 34.8;          // HR up and skin warmer
        assertNotNull(InsightsAnalyzer.strainFlag(h, r, t, b, 11));
        r[10] = 40;
        assertNotNull(InsightsAnalyzer.strainFlag(h, r, t, b, 10));
    }

    @Test
    public void floorsFromBaro() {
        TreeMap<Long, double[]> b = new TreeMap<>();
        long t0 = LocalDate.of(2026, 12, 1).atTime(10, 0).atZone(UTC).toEpochSecond();
        double p = 1000;
        b.put(t0, new double[]{p, -1});
        // climb 3 floors (9 m) with steps, then 4 m in an elevator (no steps) and a 2 m weather-like drift
        double perM = 0.118;   // hPa per metre near 1000 hPa
        b.put(t0 + 300, new double[]{p - 9 * perM, 40});
        b.put(t0 + 600, new double[]{p - 13 * perM, 0});
        b.put(t0 + 900, new double[]{p - 15 * perM, -1});
        b.put(t0 + 1200, new double[]{p - 19 * perM, -1});   // unknown steps, rise 4 m >= 3 m: counts
        b.put(t0 + 5000, new double[]{p - 40 * perM, 100});  // after a gap: ignored
        TreeMap<LocalDate, Double> f = InsightsAnalyzer.floors(b, UTC);
        assertEquals((9 + 4) / 3.0, f.get(LocalDate.of(2026, 12, 1)), 0.15);
        assertEquals(0, InsightsAnalyzer.altitude(1013.25, 1013.25), 1e-9);
        assertEquals(500, InsightsAnalyzer.altitude(InsightsAnalyzer.seaLevel(955, 500) * 0 + 955, InsightsAnalyzer.seaLevel(955, 500)), 1e-6);
        TreeMap<Long, double[]> s = new TreeMap<>();
        s.put(t0, new double[]{1012, 0});
        s.put(t0 + 3 * 3600, new double[]{1008.5, 0});
        assertEquals(-3.5, InsightsAnalyzer.pressureChange(s, t0 + 3 * 3600 + 60, 3 * 3600), 1e-9);
    }

    @Test
    public void spo2Odi() {
        long from = 1_700_000_000L, to = from + 4 * 3600;
        long[] t = new long[48];
        double[] v = new double[48];
        for (int i = 0; i < 48; i++) { t[i] = from + i * 300; v[i] = 96; }
        v[10] = 92; v[11] = 91;   // one drop event (two readings)
        v[30] = 88;               // second drop, < 90
        TreeMap<Long, double[]> hr = new TreeMap<>();
        for (long s = from; s < to; s += 60) hr.put(s, new double[]{55});
        hr.put(t[30] + 60, new double[]{64});   // surge after the second drop
        InsightsAnalyzer.Spo2Night r = InsightsAnalyzer.spo2Night(t, v, hr, from, to);
        assertEquals(48, r.n);
        assertEquals(2, r.drops);
        assertEquals(0.5, r.odi, 1e-9);
        assertEquals(88, r.min, 0);
        assertEquals(100.0 / 48, r.pctBelow90, 1e-9);
        assertEquals(1, r.surges);
        assertEquals((Long) t[11], r.dropTimes.get(0));   // lowest reading of the run
    }

    /** Minutes [from, to) after midnight of {@code day}: quiet on the wrist (activity 100) or up (5000). */
    private static void wrist(JSONArray act, long day, int from, int to, int mg) {
        for (int m = from; m < to; m++) act.put(new JSONArray().put(day + m * 60L).put(mg));
    }

    /** One night as the watch logs it: still 01:00-08:00, one HR reading per 10 min (46-61, mostly 50-55), up until 09:30. */
    private static void sleepNight(JSONArray act, JSONArray hr, long day, int shift) {
        int[] bpm = {56, 53, 50, 55, 46, 52, 54, 61, 51, 55, 53, 49, 57, 54};
        wrist(act, day, -120, 60, 5000);
        wrist(act, day, 60, 480, 100);
        wrist(act, day, 480, 570, 5000);
        for (int m = -120; m < 570; m += 10)
            hr.put(new JSONArray().put(day + m * 60L).put(m < 60 || m >= 480 ? 80 : bpm[(m / 10) % bpm.length] + shift));
    }

    private HealthStore store(JSONArray act, JSONArray hr) throws Exception {
        HealthStore s = new HealthStore(new File(dir.getRoot(), "health.json"));
        s.mergeOnly(new JSONObject().put("activity", act).put("hr", hr));
        return s;
    }

    /** 12-28: "resting heart rate 69 bpm (usually 58)" after a night at 50-55. Only a restless spell had 5 readings in 10 min. */
    @Test
    public void restingHrIgnoresDenseReadingsOfRestlessSpells() throws Exception {
        LocalDate today = LocalDate.of(2026, 12, 28);
        JSONArray act = new JSONArray(), hr = new JSONArray();
        for (int i = 8; i >= 0; i--) {
            long day = today.minusDays(i).atStartOfDay(UTC).toEpochSecond();
            sleepNight(act, hr, day, i % 2);
            for (int m = 450; m < 460; m += 2) hr.put(new JSONArray().put(day + m * 60L).put(i == 0 ? 69 : 58));   // extra readings after movement
        }
        HealthStore s = store(act, hr);
        InsightsAnalyzer.Readiness r = InsightsAnalyzer.readiness(s, today, UTC);
        InsightsAnalyzer.Contributor rest = r.parts.get(1);
        assertEquals("bpm", rest.unit);
        assertEquals(50, rest.value, 1);
        assertEquals(50, rest.mean60, 1.5);   // the usual, from every night, by the same rule
        assertEquals(8, r.baselineNights);
        assertTrue(r.score >= InsightsAnalyzer.READY_LOW);
        assertFalse(InsightsAnalyzer.reasons(r).contains("resting"));
    }

    /** Last sync in the evening: an hour on the sofa must not become "last night". */
    @Test
    public void quietEveningIsNotLastNight() throws Exception {
        LocalDate today = LocalDate.of(2026, 6, 28);   // not the dates above: the night cache is static
        JSONArray act = new JSONArray(), hr = new JSONArray();
        for (int i = 8; i >= 1; i--) sleepNight(act, hr, today.minusDays(i).atStartOfDay(UTC).toEpochSecond(), 0);
        long day = today.atStartOfDay(UTC).toEpochSecond();
        wrist(act, day, -360, -300, 5000);
        wrist(act, day, -300, -210, 100);   // 19:00-20:30
        wrist(act, day, -210, -120, 5000);  // synced to 22:00
        for (int m = -360; m < -120; m += 10) hr.put(new JSONArray().put(day + m * 60L).put(69));
        HealthStore s = store(act, hr);
        assertNull(SleepAnalyzer.analyze(s, today, UTC));   // what the sleep card shows
        InsightsAnalyzer.Readiness r = InsightsAnalyzer.readiness(s, today, UTC);
        assertEquals(-1, r.score);
        assertTrue(r.parts.isEmpty());
        assertTrue(InsightsAnalyzer.readiness(s, today.minusDays(1), UTC).score >= 0);
    }

    @Test
    public void permutationCompare() {
        double[] a = {40, 42, 41, 39, 43}, b = {55, 57, 54, 56, 58, 55};
        double[] c = InsightsAnalyzer.compare(a, b);
        assertEquals(41 - 55.833, c[0], 0.01);
        assertTrue(c[3] < 0.05);
        assertNull(InsightsAnalyzer.compare(new double[]{1, 2}, b));
        double[] d = InsightsAnalyzer.compare(new double[]{50, 52, 51}, new double[]{51, 50, 52});
        assertTrue(d[3] > 0.5);
    }

    @Test
    public void spo2FlagNeedsEnoughReadings() {
        InsightsAnalyzer.Spo2Night s = new InsightsAnalyzer.Spo2Night();
        s.n = 40;
        s.hours = 7;
        s.odi = 5.2;
        assertTrue(InsightsAnalyzer.spo2Flag(s));
        s.odi = 1;
        assertFalse(InsightsAnalyzer.spo2Flag(s));
        s.pctBelow90 = 12;
        assertTrue(InsightsAnalyzer.spo2Flag(s));
        s.n = 10;   // too few readings
        assertFalse(InsightsAnalyzer.spo2Flag(s));
    }

    @Test
    public void stormNeedsRecentFastFall() {
        TreeMap<Long, double[]> b = new TreeMap<>();
        long t0 = 1_700_000_000L;
        for (int i = 0; i <= 36; i++) b.put(t0 + i * 300L, new double[]{1012 - i * 0.1, 0});   // -3.6 hPa in 3 h
        long last = b.lastKey();
        assertEquals(3.6, InsightsAnalyzer.storm(b, last + 600), 1e-6);
        assertTrue(Double.isNaN(InsightsAnalyzer.storm(b, last + 4 * 3600)));   // stale data
        TreeMap<Long, double[]> slow = new TreeMap<>();
        for (int i = 0; i <= 36; i++) slow.put(t0 + i * 300L, new double[]{1012 - i * 0.05, 0});
        assertTrue(Double.isNaN(InsightsAnalyzer.storm(slow, last)));
    }

    @Test
    public void spo2FlagAfterThreeLowReadings() {   // hourly readings: too few for the rates
        InsightsAnalyzer.Spo2Night s = new InsightsAnalyzer.Spo2Night();
        s.n = 8;
        s.hours = 8;
        s.pctBelow90 = 25;
        s.below90 = 2;
        assertFalse(InsightsAnalyzer.spo2Flag(s));
        s.below90 = 3;
        assertTrue(InsightsAnalyzer.spo2Flag(s));
    }
}
