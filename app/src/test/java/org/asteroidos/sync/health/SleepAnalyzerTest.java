package org.asteroidos.sync.health;

import static org.junit.Assert.*;

import org.junit.Test;

import java.util.Arrays;
import java.util.TreeMap;

/** Off-wrist handling of the sleep detector; arrays are minutes from 18:00 (sleep 23:00-07:00 = 300..780). */
public class SleepAnalyzerTest {
    private static final int N = 1200;
    private static final long FROM = 28_000_000L;   // epoch minutes

    private final double[] act = new double[N];
    private final boolean[] charging = new boolean[N], offbody = new boolean[N], hr = new boolean[N];

    public SleepAnalyzerTest() {
        for (int i = 0; i < N; i++) act[i] = i >= 300 && i < 780 ? 200 : 3000;
        Arrays.fill(hr, true);
    }

    private SleepAnalyzer.Night run() {
        SleepAnalyzer.Night n = SleepAnalyzer.detect(FROM, act, charging, offbody, hr, 30, null, 0);
        if (n != null && !n.offWristNight) SleepAnalyzer.count(n);
        return n;
    }

    private static void fill(boolean[] b, int from, int to, boolean v) { Arrays.fill(b, from, to, v); }

    @Test
    public void normalNight() {
        SleepAnalyzer.Night n = run();
        assertNotNull(n);
        assertFalse(n.offWristNight);
        assertEquals(0, n.offWristMin);
        assertEquals((FROM + 300) * 60, n.start, 6 * 60);
        assertEquals((FROM + 780) * 60, n.end, 6 * 60);
        assertEquals(480, n.asleepMin, 10);
    }

    @Test
    public void quietEveningIsNotTheNight() {
        Arrays.fill(act, 60, 240, 200);      // 19:00-22:00 on the sofa
        Arrays.fill(act, 300, 780, 3000);
        assertNull(run());
        assertNotNull(manual(60, 240));      // the user may say otherwise
        Arrays.fill(act, 420, 540, 200);     // a shorter sleep 01:00-03:00 is the night
        assertEquals((FROM + 420) * 60, run().start, 6 * 60);
        Arrays.fill(act, 420, 540, 3000);
        fill(offbody, 290, 790, true);       // watch taken off for the night
        fill(hr, 290, 790, false);
        assertTrue(run().offWristNight);
    }

    @Test
    public void fullNightOffWrist() {
        // on the table: slate off-body state, no HR, activity exactly 0
        fill(offbody, 290, 790, true);
        fill(hr, 290, 790, false);
        Arrays.fill(act, 290, 790, 0);
        SleepAnalyzer.Night n = run();
        assertNotNull(n);
        assertTrue(n.offWristNight);
    }

    @Test
    public void hrGapAloneMarksOffWrist() {
        fill(hr, 290, 790, false);   // still but not exactly 0 (e.g. on a soft surface), no HR while logging
        assertTrue(run().offWristNight);
        SleepAnalyzer.Night n = SleepAnalyzer.detect(FROM, act, charging, offbody, hr, 0, null, 0);   // HR logging off: rule unused
        assertFalse(n.offWristNight);
    }

    @Test
    public void chargerNight() {
        fill(charging, 280, 800, true);
        SleepAnalyzer.Night n = run();
        assertNotNull(n);
        assertTrue(n.offWristNight);
    }

    @Test
    public void fortyMinuteOffWristGapCutOut() {
        fill(offbody, 480, 520, true);
        fill(hr, 480, 520, false);
        SleepAnalyzer.Night n = run();
        assertFalse(n.offWristNight);
        assertEquals((FROM + 300) * 60, n.start, 6 * 60);
        assertEquals((FROM + 780) * 60, n.end, 6 * 60);
        assertEquals(40, n.offWristMin);
        for (int m = 480; m < 520; m++) {
            int i = (int) (m - (n.start / 60 - FROM));
            assertTrue(n.offWrist[i]);
            assertFalse(n.asleep[i]);
        }
        assertEquals(440, n.asleepMin, 10);
        assertTrue(n.awakeMin < 10);
        assertEquals(0, n.wakeups);
    }

    @Test
    public void shortOffBodyBlipIgnored() {
        fill(offbody, 600, 610, true);
        fill(hr, 600, 610, false);
        SleepAnalyzer.Night n = run();
        assertEquals(0, n.offWristMin);
        assertEquals(480, n.asleepMin, 10);
    }

    @Test
    public void offBodyWithHrIsWorn() {
        fill(offbody, 400, 500, true);   // stale/false off-body state, but HR kept coming
        assertEquals(0, run().offWristMin);
    }

    @Test
    public void offbodyStatesFromSlateRows() {
        TreeMap<Long, double[]> rows = new TreeMap<>();
        long t0 = FROM * 60;
        rows.put(t0 + 100 * 60, new double[]{6, 0, 0, 3});            // off-body from minute 100
        rows.put(t0 + 160 * 60, new double[]{7, 20 * 60, 0, 3});     // awake since minute 140
        boolean[] off = SleepAnalyzer.offbody(rows, FROM, 200);
        assertFalse(off[99]);
        assertTrue(off[100]);
        assertTrue(off[139]);
        assertFalse(off[140]);
    }

    private SleepAnalyzer.Night manual(int s, int e) {
        SleepAnalyzer.Night n = SleepAnalyzer.detect(FROM, act, charging, offbody, hr, 30, new int[]{s, e, 20}, 0);
        SleepAnalyzer.count(n);
        return n;
    }

    @Test
    public void manualOverOffWristNightIsFullDuration() {
        fill(offbody, 260, 820, true);   // watch on the table all night
        fill(hr, 260, 820, false);
        Arrays.fill(act, 260, 820, 0);
        SleepAnalyzer.Night n = manual(290, 800);   // 8.5 h typed in
        assertFalse(n.offWristNight);
        assertEquals((FROM + 290) * 60, n.start);
        assertEquals((FROM + 800) * 60, n.end);
        assertEquals(510, n.asleepMin);
        assertEquals(0, n.awakeMin);
        assertEquals(0, n.wakeups);
    }

    @Test
    public void manualPartlyOffWristKeepsOffAsSleep() {
        fill(offbody, 480, 520, true);
        fill(hr, 480, 520, false);
        SleepAnalyzer.Night n = manual(300, 780);
        assertEquals(40, n.offWristMin);
        assertEquals(480, n.asleepMin, 5);
        assertEquals(0, n.wakeups);
    }

    @Test
    public void manualSnapsToNearbyDetection() {
        for (int i = 300; i < 312; i++) act[i] = 3000;   // actually fell asleep 12 min after the typed bed time
        SleepAnalyzer.Night n = manual(300, 780);
        assertEquals(313, n.start / 60 - FROM, 2);
        assertEquals(780, n.end / 60 - FROM, 2);
    }

    @Test
    public void manualKeptWhenDetectionFarOff() {
        for (int i = 300; i < 340; i++) act[i] = 3000;   // 40 min later: outside the 20 min tolerance
        SleepAnalyzer.Night n = manual(300, 780);
        assertEquals((FROM + 300) * 60, n.start);
    }

    @Test
    public void addedTimeIsAsleep() {
        // 23:00-07:00 detected with a real awakening of 15 min; 07:00-08:00 is all movement, but the user says asleep until 08:00
        for (int i = 500; i < 515; i++) act[i] = 3000;
        SleepAnalyzer.Night was = run(), n = manual(300, 840);
        assertEquals((FROM + 840) * 60, n.end);
        assertTrue(was.awakeMin >= 10);
        assertEquals(was.awakeMin, n.awakeMin, 2);
        assertEquals(was.wakeups, n.wakeups);
        assertEquals(was.asleepMin + 60, n.asleepMin, 7);
    }

    @Test
    public void addedTimeBeforeKeepsFallingAsleep() {
        // in bed from 22:00: awake for 30 min, asleep for 10, restless until the detected 23:00
        for (int i = 270; i < 280; i++) act[i] = 200;
        SleepAnalyzer.Night n = manual(240, 780);
        assertEquals((FROM + 240) * 60, n.start);
        assertEquals(30, n.latencyMin, 3);
        assertEquals(n.latencyMin, n.awakeMin);
    }

    @Test
    public void manualNightNeverDetected() {
        Arrays.fill(act, 3000);
        assertNull(run());
        SleepAnalyzer.Night n = manual(300, 780);
        assertEquals(480, n.asleepMin);
        assertEquals(0, n.awakeMin);
    }

    @Test
    public void oldTwoElementEditLoads() {
        assertArrayEquals(new long[]{100, 200, HealthStore.EDIT_TOL_S}, HealthStore.editOf(100, 200));
        assertArrayEquals(new long[]{100, 200, 600}, HealthStore.editOf(100, 200, 600));
    }

    private static SleepAnalyzer.Night staged(double[]... events) {   // 8 h asleep; events = {minute, code, secs}
        SleepAnalyzer.Night n = new SleepAnalyzer.Night();
        n.start = FROM * 60;
        n.asleep = new boolean[480];
        n.offWrist = new boolean[480];
        Arrays.fill(n.asleep, true);
        fill(n.asleep, 100, 110, false);
        fill(n.offWrist, 200, 220, true);
        java.util.TreeMap<Long, double[]> rows = new java.util.TreeMap<>();
        for (double[] e : events) rows.put(n.start + (long) e[0] * 60, new double[]{e[1], e[2], 3});
        SleepAnalyzer.stage(n, rows);
        return n;
    }

    @Test
    public void stagesFromSlateStates() {
        SleepAnalyzer.Night n = staged(new double[]{10, 9, 600}, new double[]{80, 10, 0}, new double[]{120, 8, 0},
                new double[]{180, 9, 0}, new double[]{300, 99, 0});
        assertEquals(SleepAnalyzer.LIGHT, n.stage[0]);        // "light for 600 s" at minute 10 = since minute 0
        assertEquals(SleepAnalyzer.DEEP, n.stage[80]);
        assertEquals(SleepAnalyzer.AWAKE, n.stage[105]);      // movement/HR awake wins over the slate
        assertEquals(SleepAnalyzer.UNSTAGED, n.stage[210]);   // off the wrist
        assertEquals(SleepAnalyzer.UNSTAGED, n.stage[400]);   // slate undefined
        assertEquals(30, n.deepMin);
        assertEquals(60, n.remMin);
        assertEquals(180, n.lightMin);
        assertTrue(n.hasStages());
    }

    @Test
    public void lostSlateEventIsNotStaged() {
        SleepAnalyzer.Night n = staged(new double[]{0, 10, 0}, new double[]{215, 9, 0},
                new double[]{400, 99, 0});   // 12-06: "deep" for 215 min
        assertEquals(0, n.deepMin);
        assertEquals(180, n.lightMin);   // minutes 220-400 (215-220 is off the wrist)
    }

    @Test
    public void noSlateStatesNoStages() {
        assertFalse(staged().hasStages());
    }
}
