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

import android.content.Context;
import android.util.Log;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.NavigableMap;
import java.util.TreeMap;

/**
 * Health history synced from the watch, kept on the phone (one JSON file).
 * Series rows are keyed by epoch seconds; each row holds the watch's values
 * (battery rows: capacity %, status code, mA, temperature 0.1 C, suspends).
 */
public final class HealthStore {
    private static final String TAG = "HealthStore";
    private static final String FILE = "health.json";
    // Retention per series (health.json is rewritten on every sync): per-minute series 400 days, rr (bulky, derived per
    // night on demand) 14 days, low-rate series 3 years. Workouts, tags, labels and edits are kept.
    private static final long KEEP_LOW_S = 3 * 366L * 86400, KEEP_MINUTE_S = 400L * 86400, KEEP_RR_S = 14L * 86400;
    private static final java.util.Set<String> MINUTE_SERIES = new java.util.HashSet<>(
            java.util.Arrays.asList("hr", "hrstat", "activity", "battery", "steps", "pressure"));

    static long keepS(String series) {
        return series.equals(RR) ? KEEP_RR_S : MINUTE_SERIES.contains(series) ? KEEP_MINUTE_S : KEEP_LOW_S;
    }
    public static final String[] SERIES = {"hr", "steps", "spo2", "activity", "pressure", "battery", "hrv",
            "hrstat", "rr", "skintemp", "resp", "sleepst", "baro"};
    /** hrv row columns: clean beats, bpm, SDNN, RMSSD, pNN50, then stock libhrv: stress, ANS balance, psych stress, physical stress, anti-stress, class6 (unknown), rhythm class (NaN when libhrv failed). */
    public static final int HRV_BPM = 1, HRV_SDNN = 2, HRV_RMSSD = 3, HRV_STRESS = 5, HRV_ANS = 6, HRV_PSY = 7, HRV_PHY = 8, HRV_ARR = 11;
    public static final int ST_DISCHARGING = 0, ST_CHARGING = 1, ST_FULL = 2, ST_OTHER = 3;

    private static HealthStore sInstance;

    private final File mFile;
    private final Map<String, TreeMap<Long, double[]>> mSeries = new HashMap<>();
    private final TreeMap<Long, JSONObject> mWorkouts = new TreeMap<>();
    private final TreeMap<Long, JSONObject> mFlights = new TreeMap<>();   // start ms -> flight (own "flights" array, not a workout)
    private JSONObject mSettings = new JSONObject();
    private JSONObject mProfile = new JSONObject();
    private JSONObject mSleepEdits = new JSONObject();   // night date (yyyy-mm-dd) -> [start, end(, tol)] epoch s, set by the user
    private JSONObject mSleepLabels = new JSONObject();  // night date -> {ok, wakes, quality, at}: training labels for a sleep model
    private JSONObject mTags = new JSONObject();         // day (yyyy-mm-dd) -> ["Alcohol", ...]: user's day tags (experiments)
    // start epochs (s) of deleted workouts/flights: ours, and what the watch listed at the last sync (null: watch too old)
    private final java.util.TreeSet<Long> mDeleted = new java.util.TreeSet<>();
    private java.util.Set<Long> mWatchDeleted;
    private int mRevision;     // bumped on every change: in-memory insight caches key on it
    private long mWatchNow;    // watch clock at the last sync (next sync asks for rows after this)
    private long mSyncedAt;    // phone clock (ms) of the last sync
    private int mVersion;      // < VERSION: next sync re-fetches everything (newer watch fields, e.g. workout HR)
    private static final int VERSION = 5;   // 3: GNSS rows carry speed; 4: hrstat, rr, skintemp, resp, sleepst, baro; 5: rows imported late

    public static synchronized HealthStore get(Context ctx) {
        if (sInstance == null)
            sInstance = new HealthStore(new File(ctx.getApplicationContext().getFilesDir(), FILE));
        return sInstance;
    }

    HealthStore(File file) {
        mFile = file;
        for (String s : SERIES)
            mSeries.put(s, new TreeMap<>());
        File bak = new File(file.getPath() + ".bak");
        if (!file.exists() && !bak.exists() || tryLoad(file))
            return;
        // Never overwrite a file we could not read: keep it aside, use yesterday's copy, re-fetch from the watch.
        if (file.exists() && !file.renameTo(new File(file.getPath() + ".corrupt-" + System.currentTimeMillis())))
            Log.e(TAG, "could not set the unreadable file aside");
        clear();
        if (!tryLoad(bak))
            clear();
        mVersion = 0;
    }

    private boolean tryLoad(File f) {
        try {
            // One series row per line (see save) goes straight into the maps; a JSON tree of a year of rows would not fit in
            // memory. The rest, and files of older versions (all on one line), is parsed as usual.
            StringBuilder head = new StringBuilder();
            TreeMap<Long, double[]> into = null;
            boolean rr = false;
            try (java.io.BufferedReader in = Files.newBufferedReader(f.toPath(), StandardCharsets.UTF_8)) {
                for (String l; (l = in.readLine()) != null; ) {
                    if (into != null && l.startsWith("[")) {
                        readLine(l, into, rr);
                        continue;
                    }
                    into = null;
                    if (l.startsWith("\"") && l.endsWith("\":[")) {
                        String s = l.substring(1, l.length() - 3);
                        into = mSeries.get(s);
                        rr = s.equals(RR);
                    }
                    head.append(l).append('\n');
                }
            }
            load(new JSONObject(head.toString()));
            return true;
        } catch (IOException | JSONException | NumberFormatException e) {
            Log.e(TAG, "load failed: " + f, e);
            return false;
        }
    }

    private void clear() {
        for (TreeMap<Long, double[]> m : mSeries.values()) m.clear();
        mWorkouts.clear();
        mFlights.clear();
        mDeleted.clear();
        mSettings = new JSONObject();
        mProfile = new JSONObject();
        mSleepEdits = new JSONObject();
        mSleepLabels = new JSONObject();
        mTags = new JSONObject();
        mWatchNow = mSyncedAt = 0;
    }

    private static int statusCode(String s) {
        switch (s) {
            case "Discharging": return ST_DISCHARGING;
            case "Charging": return ST_CHARGING;
            case "Full": return ST_FULL;
            default: return ST_OTHER;
        }
    }

    /** rr is keyed t * 1000 + k (k-th row of that second, in the order sent): several beats share one epoch second. */
    private static final String RR = "rr";

    // [[t, v...], ...] -> series; strings (battery status) become status codes
    private static void readRows(JSONArray rows, TreeMap<Long, double[]> into) throws JSONException {
        readRows(rows, into, false);
    }

    private static void readRows(JSONArray rows, TreeMap<Long, double[]> into, boolean subSecond) throws JSONException {
        long prevT = Long.MIN_VALUE;
        int k = 0;
        for (int i = 0; i < rows.length(); i++) {
            JSONArray r = rows.getJSONArray(i);
            if (r.length() < 2)
                continue;
            double[] v = new double[r.length() - 1];
            for (int j = 1; j < r.length(); j++) {
                Object o = r.get(j);
                v[j - 1] = o instanceof String ? statusCode((String) o) : o instanceof Number ? ((Number) o).doubleValue() : Double.NaN;
            }
            long t = r.getLong(0);
            if (subSecond) {
                k = t == prevT ? Math.min(k + 1, 999) : 0;
                prevT = t;
                into.put(t * 1000 + k, v);
            } else into.put(t, v);
        }
    }

    /** "[t,v,...]" or "[t,v,...]," as written by {@link #save}. */
    private static void readLine(String l, TreeMap<Long, double[]> into, boolean subSecond) {
        String[] p = l.substring(1, l.lastIndexOf(']') < 0 ? 1 : l.lastIndexOf(']')).split(",");
        double[] v = new double[p.length - 1];
        for (int i = 0; i < v.length; i++)
            v[i] = p[i + 1].equals("null") ? Double.NaN : Double.parseDouble(p[i + 1]);
        long t = Long.parseLong(p[0]);
        if (subSecond) {   // rows of one second follow each other
            t *= 1000;
            Long last = into.floorKey(t + 999);
            if (last != null && last >= t) t = Math.min(last + 1, t + 999);
        }
        into.put(t, v);
    }

    private void load(JSONObject o) throws JSONException {
        mWatchNow = o.optLong("watchNow");
        mSyncedAt = o.optLong("syncedAt");
        mVersion = o.optInt("version");
        mSettings = o.optJSONObject("settings") != null ? o.getJSONObject("settings") : new JSONObject();
        mProfile = o.optJSONObject("profile") != null ? o.getJSONObject("profile") : new JSONObject();
        mSleepEdits = o.optJSONObject("sleepEdits") != null ? o.getJSONObject("sleepEdits") : new JSONObject();
        mSleepLabels = o.optJSONObject("sleepLabels") != null ? o.getJSONObject("sleepLabels") : new JSONObject();
        mTags = o.optJSONObject("tags") != null ? o.getJSONObject("tags") : new JSONObject();
        mDeleted.addAll(longs(o.optJSONArray("deleted")));
        JSONObject series = o.optJSONObject("series");
        if (series != null)
            for (String s : SERIES)
                if (series.has(s))
                    readRows(series.getJSONArray(s), mSeries.get(s), s.equals(RR));
        putRecords(o.optJSONArray("workouts"), false);
        putRecords(o.optJSONArray("flights"), true);
    }

    private void save() {
        mRevision++;
        try {
            JSONObject o = new JSONObject();
            o.put("watchNow", mWatchNow);
            o.put("syncedAt", mSyncedAt);
            o.put("version", mVersion);
            o.put("settings", mSettings);
            o.put("profile", mProfile);
            o.put("sleepEdits", mSleepEdits);
            o.put("sleepLabels", mSleepLabels);
            o.put("tags", mTags);
            o.put("workouts", new JSONArray(mWorkouts.values()));
            o.put("flights", new JSONArray(mFlights.values()));
            o.put("deleted", new JSONArray(mDeleted));
            File tmp = new File(mFile.getPath() + ".tmp");
            try (FileOutputStream out = new FileOutputStream(tmp)) {
                java.io.Writer w = new java.io.BufferedWriter(new java.io.OutputStreamWriter(out, StandardCharsets.UTF_8), 1 << 16);
                String head = o.toString();
                w.write(head, 0, head.length() - 1);
                w.write(",\"series\":{");
                String sep = "\n";
                for (String s : SERIES) {   // one row per line: tryLoad relies on it
                    w.write(sep + "\"" + s + "\":[");
                    sep = "\n],\n";
                    String c = "\n";
                    for (Map.Entry<Long, double[]> e : mSeries.get(s).entrySet()) {
                        StringBuilder r = new StringBuilder(c).append('[').append(s.equals(RR) ? e.getKey() / 1000 : e.getKey());
                        for (double d : e.getValue()) {
                            r.append(',');
                            if (Double.isNaN(d) || Double.isInfinite(d)) r.append("null");
                            else if (d == Math.rint(d)) r.append((long) d);
                            else r.append(d);
                        }
                        w.write(r.append(']').toString());
                        c = ",\n";
                    }
                }
                w.write("\n]}}");
                w.flush();
                out.getFD().sync();
            }
            File bak = new File(mFile.getPath() + ".bak");
            if (mFile.exists() && System.currentTimeMillis() - bak.lastModified() > 86400000L)
                Files.copy(mFile.toPath(), bak.toPath(), java.nio.file.StandardCopyOption.REPLACE_EXISTING);
            if (!tmp.renameTo(mFile))
                Log.e(TAG, "rename failed");
        } catch (IOException | JSONException e) {
            Log.e(TAG, "save failed", e);
        }
    }

    static boolean isFlight(JSONObject r) {
        return "Flight".equalsIgnoreCase(r.optString("sport"));
    }

    /** Workouts / flights keyed by start ms; a "Flight" sent among the workouts (older watch builds) is filed as a flight. */
    private void putRecords(JSONArray a, boolean flights) {
        for (int i = 0; a != null && i < a.length(); i++) {
            JSONObject r = a.optJSONObject(i);
            if (r == null) continue;
            long k = r.optLong("start");
            if (flights || isFlight(r)) { mWorkouts.remove(k); mFlights.put(k, r); }
            else mWorkouts.put(k, r);
        }
    }

    private static List<Long> longs(JSONArray a) {
        List<Long> out = new ArrayList<>();
        for (int i = 0; a != null && i < a.length(); i++)
            if (a.optLong(i) > 0) out.add(a.optLong(i));
        return out;
    }

    private void dropDeleted() {
        mWorkouts.keySet().removeIf(k -> mDeleted.contains(k / 1000));
        mFlights.keySet().removeIf(k -> mDeleted.contains(k / 1000));
    }

    /** Delete a workout or flight here; {@link #deletesForWatch} passes it on. */
    public synchronized void delete(long startMs) {
        mDeleted.add(startMs / 1000);
        dropDeleted();
        save();
    }

    /** Deleted here but not yet on the watch (as of the last sync). */
    public synchronized List<Long> deletesForWatch() {
        List<Long> out = new ArrayList<>();
        if (mWatchDeleted != null)
            for (long s : mDeleted) if (!mWatchDeleted.contains(s)) out.add(s);
        return out;
    }

    /** The series rows of a blob, without saving. */
    synchronized void mergeOnly(JSONObject o) throws JSONException {
        for (String s : SERIES)
            if (o.has(s))
                readRows(o.getJSONArray(s), mSeries.get(s), s.equals(RR));
    }

    /** Merge one blob from the watch (dace-health-sync output). */
    public synchronized void merge(String json) throws JSONException {
        JSONObject o = new JSONObject(json);
        mergeOnly(o);
        putRecords(o.optJSONArray("workouts"), false);
        putRecords(o.optJSONArray("flights"), true);
        mWatchDeleted = o.has("deleted") ? new java.util.HashSet<>(longs(o.optJSONArray("deleted"))) : null;
        if (mWatchDeleted != null) mDeleted.addAll(mWatchDeleted);
        dropDeleted();
        if (o.has("settings"))
            mSettings = o.getJSONObject("settings");
        if (o.has("profile"))
            mProfile = o.getJSONObject("profile");
        mSyncedAt = System.currentTimeMillis();
        // a wrong watch clock must not trim real history below or skip rows in the next sync
        long now = o.optLong("now", mWatchNow), phone = mSyncedAt / 1000;
        mWatchNow = Math.abs(now - phone) > 86400 ? phone : now;
        if (o.optLong("since", -1) == 0)
            mVersion = VERSION;
        for (Map.Entry<String, TreeMap<Long, double[]>> m : mSeries.entrySet())
            m.getValue().headMap((mWatchNow - keepS(m.getKey())) * (m.getKey().equals(RR) ? 1000 : 1)).clear();
        save();
    }

    /** Ask the watch for rows from here (overlap: rows of the current minute/sample may still change). */
    public synchronized long syncSince() {
        return mWatchNow > 0 && mVersion >= VERSION ? mWatchNow - 900 : 0;
    }

    public synchronized long syncedAtMs() {
        return mSyncedAt;
    }

    /** Beat-to-beat rows in [from, to) (epoch s), keyed t * 1000 + k (k orders the beats within a second). */
    public synchronized NavigableMap<Long, double[]> rr(long from, long to) {
        return Collections.unmodifiableNavigableMap(new TreeMap<>(mSeries.get(RR).subMap(from * 1000, true, to * 1000, false)));
    }

    /** Rows of a series with from <= t < to (epoch seconds), as an unmodifiable snapshot (rr: use {@link #rr}). */
    public synchronized NavigableMap<Long, double[]> range(String series, long from, long to) {
        return Collections.unmodifiableNavigableMap(new TreeMap<>(mSeries.get(series).subMap(from, true, to, false)));
    }

    public synchronized Map.Entry<Long, double[]> last(String series) {
        return mSeries.get(series).lastEntry();
    }

    public synchronized int setting(String key, int def) {
        return mSettings.optInt(key, def);
    }

    /** Optimistic local update after the phone wrote a setting to the watch. */
    public synchronized void setSetting(String key, int value) {
        try {
            mSettings.put(key, value);
            save();
        } catch (JSONException ignored) {
        }
    }

    public synchronized int profile(String key, int def) {
        return mProfile.optInt(key, def);
    }

    /** Hidden uncertainty of a manual bed / wake time (s): the sensor transition within it wins. */
    public static final long EDIT_TOL_S = 1200;

    /** {start, end, tol} from a stored edit: [start, end] (old) or [start, end, tol]. */
    static long[] editOf(long... raw) {
        return raw.length >= 3 ? new long[]{raw[0], raw[1], raw[2]} : new long[]{raw[0], raw[1], EDIT_TOL_S};
    }

    /** User-corrected bed / wake time of the night ending on {@code date} as {start, end, tol s}, or null. */
    public synchronized long[] sleepEdit(java.time.LocalDate date) {
        JSONArray a = mSleepEdits.optJSONArray(date.toString());
        if (a == null || a.length() < 2) return null;
        return a.length() >= 3 ? editOf(a.optLong(0), a.optLong(1), a.optLong(2)) : editOf(a.optLong(0), a.optLong(1));
    }

    /** Store a corrected night (null clears it). */
    public synchronized void setSleepEdit(java.time.LocalDate date, long[] startEnd) {
        try {
            if (startEnd == null) mSleepEdits.remove(date.toString());
            else mSleepEdits.put(date.toString(), new JSONArray().put(startEnd[0]).put(startEnd[1])
                    .put(startEnd.length > 2 ? startEnd[2] : EDIT_TOL_S));
            save();
        } catch (JSONException ignored) {
        }
    }

    /** The user's label of the night ending on {@code date} ({ok, wakes, quality, at}), or null. */
    public synchronized JSONObject sleepLabel(java.time.LocalDate date) {
        return mSleepLabels.optJSONObject(date.toString());
    }

    /** Merge one field ("ok" 0/1, "wakes" 0-3 (3 = 3+), "quality" 1-5) into the night's label. */
    public synchronized void setSleepLabel(java.time.LocalDate date, String key, int value) {
        try {
            JSONObject l = mSleepLabels.optJSONObject(date.toString());
            if (l == null) mSleepLabels.put(date.toString(), l = new JSONObject());
            l.put(key, value);
            l.put("at", System.currentTimeMillis() / 1000);
            save();
        } catch (JSONException ignored) {
        }
    }

    /** Labels + corrected bed/wake times as JSON (for training on the desktop with the watch's CSV export). */
    public synchronized String sleepLabelsJson() {
        try {
            JSONObject o = new JSONObject(), edits = new JSONObject();
            for (java.util.Iterator<String> it = mSleepEdits.keys(); it.hasNext(); ) {   // [start, end, tol s]: boundary minutes within tol are uncertain
                String k = it.next();
                long[] e = sleepEdit(java.time.LocalDate.parse(k));
                if (e != null) edits.put(k, new JSONArray().put(e[0]).put(e[1]).put(e[2]));
            }
            o.put("sleepEdits", edits);
            o.put("sleepEditFormat", "[start epoch s, end epoch s, tol s]");
            o.put("sleepLabels", mSleepLabels);
            return o.toString(2);
        } catch (JSONException e) {
            return "{}";
        }
    }

    /** Changes with every stored change (sync, edit, tag). */
    public synchronized int revision() {
        return mRevision;
    }

    /** Tags of the day {@code date} (its evening affects the night ending on date + 1). */
    public synchronized List<String> tags(java.time.LocalDate date) {
        List<String> out = new ArrayList<>();
        JSONArray a = mTags.optJSONArray(date.toString());
        for (int i = 0; a != null && i < a.length(); i++) out.add(a.optString(i));
        return out;
    }

    public synchronized void setTags(java.time.LocalDate date, List<String> tags) {
        try {
            if (tags.isEmpty()) mTags.remove(date.toString());
            else mTags.put(date.toString(), new JSONArray(tags));
            save();
        } catch (JSONException ignored) {
        }
    }

    /** Every tagged day -> its tags. */
    public synchronized Map<java.time.LocalDate, List<String>> allTags() {
        Map<java.time.LocalDate, List<String>> out = new TreeMap<>();
        for (java.util.Iterator<String> it = mTags.keys(); it.hasNext(); ) {
            String k = it.next();
            try { out.put(java.time.LocalDate.parse(k), tags(java.time.LocalDate.parse(k))); } catch (RuntimeException ignored) {}
        }
        return out;
    }

    /** Copy the whole store (every raw series as synced, workouts, settings, edits, labels, tags) to {@code to}. */
    public synchronized void exportRaw(File to) throws IOException {
        if (!mFile.exists()) save();
        Files.copy(mFile.toPath(), to.toPath(), java.nio.file.StandardCopyOption.REPLACE_EXISTING);
    }

    /** A workout's per-second HR as rows {epoch seconds -> {bpm}}; empty if the watch recorded none. */
    public static TreeMap<Long, double[]> workoutHr(JSONObject w) {
        TreeMap<Long, double[]> out = new TreeMap<>();
        JSONArray a = w.optJSONArray("hrs");
        long start = w.optLong("start") / 1000;
        if (a != null)
            for (int i = 0; i < a.length(); i++) {
                JSONArray r = a.optJSONArray(i);
                if (r != null && r.length() >= 2 && r.optDouble(1) > 0)
                    out.put(start + r.optLong(0), new double[]{r.optDouble(1)});
            }
        return out;
    }

    /** Flight barometric altitude (ft, ICAO standard atmosphere with the workout's QNH) from "baro" [[s since start, hPa]...]. */
    public static TreeMap<Long, double[]> workoutBaroFt(JSONObject w) {
        TreeMap<Long, double[]> out = new TreeMap<>();
        JSONArray a = w.optJSONArray("baro");
        long start = w.optLong("start") / 1000;
        double qnh = w.optDouble("qnh", 1013.25);
        if (a != null)
            for (int i = 0; i < a.length(); i++) {
                JSONArray r = a.optJSONArray(i);
                if (r != null && r.length() >= 2 && r.optDouble(1) > 300)
                    out.put(start + r.optLong(0), new double[]{145442 * (1 - Math.pow(r.optDouble(1) / qnh, 0.190263))});
            }
        return out;
    }

    /** HR rows in [from, to): the background log plus every workout's per-second samples. */
    public synchronized NavigableMap<Long, double[]> hrDetailed(long from, long to) {
        TreeMap<Long, double[]> out = new TreeMap<>(mSeries.get("hr").subMap(from, true, to, false));
        List<JSONObject> all = new ArrayList<>(mWorkouts.values());
        all.addAll(mFlights.values());
        for (JSONObject w : all) {
            long s = w.optLong("start") / 1000;
            if (s < to && s + w.optLong("duration") >= from)
                out.putAll(workoutHr(w).subMap(from, true, to, false));
        }
        return out;
    }

    /** Epoch seconds of the oldest row of a series, or -1. */
    public synchronized long first(String series) {
        return mSeries.get(series).isEmpty() ? -1 : mSeries.get(series).firstKey();
    }

    public synchronized boolean hasData() {
        return mSyncedAt > 0;
    }

    public synchronized List<JSONObject> workouts() {
        List<JSONObject> out = new ArrayList<>(mWorkouts.descendingMap().values());
        return out;
    }

    /** Flights, newest first. */
    public synchronized List<JSONObject> flights() {
        return new ArrayList<>(mFlights.descendingMap().values());
    }
}
