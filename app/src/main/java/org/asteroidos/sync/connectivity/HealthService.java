/*
 * AsteroidOSSync
 * Copyright (c) 2026 AsteroidOS
 *
 * This program is free software: you can redistribute it and/or modify
 * it under the terms of the GNU General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 */

package org.asteroidos.sync.connectivity;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.location.Location;
import android.location.LocationManager;
import android.util.Log;

import androidx.core.content.ContextCompat;

import org.asteroidos.sync.asteroid.IAsteroidDevice;
import org.asteroidos.sync.health.HealthStore;
import org.asteroidos.sync.utils.AsteroidUUIDS;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.file.Files;
import java.util.Locale;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;
import java.util.zip.GZIPInputStream;

/**
 * Pulls health data from the watch (dace HealthService in asteroid-btsyncd) and
 * pushes watch settings. Transfer framing = screenshot service: a 4-byte
 * little-endian size, then chunks; the payload is gzipped JSON.
 */
public class HealthService implements IConnectivityService {
    private static final String TAG = "HealthService";
    public static final String ACTION_SYNC = "org.asteroidos.sync.HEALTH_SYNC";
    public static final String ACTION_SETTING = "org.asteroidos.sync.HEALTH_SETTING";
    public static final String ACTION_STATE = "org.asteroidos.sync.HEALTH_STATE";
    public static final String EXTRA_KV = "kv";
    public static final String EXTRA_PROGRESS = "progress";   // 0..100, -1 = failed, 101 = done

    private final Context mCtx;
    private final IAsteroidDevice mDevice;
    private BroadcastReceiver mReceiver;
    private ByteArrayOutputStream mBuf;
    private int mSize = -1;
    private static final int MAX_SIZE = 32 << 20;
    private long mActiveAt;   // last request or chunk

    public HealthService(Context ctx, IAsteroidDevice device) {
        mCtx = ctx;
        mDevice = device;
        device.registerCallback(AsteroidUUIDS.HEALTH_CONTENT, this::onChunk);
    }

    private synchronized void onChunk(byte[] data) {
        if (data == null)
            return;
        mActiveAt = System.currentTimeMillis();
        if (mBuf == null) {   // header
            if (data.length != 4)
                return;
            mSize = (data[0] & 0xFF) | (data[1] & 0xFF) << 8 | (data[2] & 0xFF) << 16 | (data[3] & 0xFF) << 24;
            if (mSize <= 0 || mSize > MAX_SIZE) {
                state(-1);
                return;
            }
            mBuf = new ByteArrayOutputStream(mSize);
            state(0);
            return;
        }
        mBuf.write(data, 0, Math.min(data.length, mSize - mBuf.size()));
        state(mBuf.size() * 100 / mSize);
        if (mBuf.size() < mSize)
            return;
        byte[] blob = mBuf.toByteArray();
        mBuf = null;
        try {
            String json = new String(gunzip(blob), StandardCharsets.UTF_8);
            HealthStore.get(mCtx).merge(json);
            for (long s : HealthStore.get(mCtx).deletesForWatch())
                send(AsteroidUUIDS.HEALTH_SETTINGS, "delete_workout=" + s);
            state(101);
            org.asteroidos.sync.health.InsightsActivity.checkAfterSync(mCtx);
            // only now is it certain that this watch has the health service: no download or location for other watches
            new Thread(this::pushGnssAssist, "gnss-assist").start();
        } catch (Exception e) {
            Log.e(TAG, "health blob failed", e);
            state(-1);
        }
    }

    private static byte[] gunzip(byte[] in) throws IOException {
        try (InputStream z = new GZIPInputStream(new ByteArrayInputStream(in))) {
            ByteArrayOutputStream out = new ByteArrayOutputStream(in.length * 4);
            byte[] b = new byte[8192];
            for (int n; (n = z.read(b)) > 0; )
                out.write(b, 0, n);
            return out.toByteArray();
        }
    }

    private void state(int progress) {
        mCtx.sendBroadcast(new Intent(ACTION_STATE).setPackage(mCtx.getPackageName()).putExtra(EXTRA_PROGRESS, progress));
    }

    private static volatile boolean sSynced;

    public static boolean isSynced() {
        return sSynced;
    }

    private static SharedPreferences pending(Context ctx) {
        return ctx.getSharedPreferences("pending_watch_settings", Context.MODE_PRIVATE);
    }

    /** Delete a workout or flight on the phone and the watch (when not connected: at the next sync, see onChunk). */
    public static void deleteWorkout(Context ctx, long startMs) {
        HealthStore.get(ctx).delete(startMs);
        if (sSynced)
            ctx.sendBroadcast(new Intent(ACTION_SETTING).setPackage(ctx.getPackageName()).putExtra(EXTRA_KV, "delete_workout=" + startMs / 1000));
    }

    /** Send a watch setting, or keep it for the next connect. @return false if it had to be kept */
    public static boolean setWatch(Context ctx, String key, int value) {
        if (!sSynced) {
            pending(ctx).edit().putInt(key, value).apply();
            return false;
        }
        ctx.sendBroadcast(new Intent(ACTION_SETTING).setPackage(ctx.getPackageName()).putExtra(EXTRA_KV, key + "=" + value));
        return true;
    }

    private synchronized void request() {
        // a transfer that stalled (disconnect mid-way) must not block the next one
        if (mBuf != null && System.currentTimeMillis() - mActiveAt < 60000)
            return;
        mBuf = null;
        mActiveAt = System.currentTimeMillis();
        long since = HealthStore.get(mCtx).syncSince();
        send(AsteroidUUIDS.HEALTH_REQUEST, Long.toString(since));
    }

    private void send(UUID chr, String value) {
        try {
            mDevice.send(chr, value.getBytes(StandardCharsets.US_ASCII), this);
        } catch (RuntimeException e) {   // watch without the health service (no such characteristic)
            Log.w(TAG, "health service not available on this watch");
            state(-1);
        }
    }

    @Override
    public void sync() {
        sSynced = true;
        if (mReceiver == null) {
            mReceiver = new BroadcastReceiver() {
                @Override
                public void onReceive(Context context, Intent intent) {
                    if (ACTION_SYNC.equals(intent.getAction())) {
                        request();
                    } else if (Intent.ACTION_USER_PRESENT.equals(intent.getAction())) {
                        // connected all night = no sync since the evening, so no readiness alert; at most hourly
                        if (System.currentTimeMillis() - mActiveAt > 3600_000L
                                && org.asteroidos.sync.health.InsightsActivity.wantsMorningSync(mCtx))
                            request();
                    } else if (ACTION_SETTING.equals(intent.getAction())) {
                        String kv = intent.getStringExtra(EXTRA_KV);
                        if (kv != null)
                            send(AsteroidUUIDS.HEALTH_SETTINGS, kv);
                    }
                }
            };
            IntentFilter filter = new IntentFilter();
            filter.addAction(ACTION_SYNC);
            filter.addAction(ACTION_SETTING);
            filter.addAction(Intent.ACTION_USER_PRESENT);
            ContextCompat.registerReceiver(mCtx, mReceiver, filter, ContextCompat.RECEIVER_NOT_EXPORTED);
        }
        // settings changed while disconnected go first, so the pull below already returns them
        SharedPreferences p = pending(mCtx);
        for (Map.Entry<String, ?> e : p.getAll().entrySet())
            send(AsteroidUUIDS.HEALTH_SETTINGS, e.getKey() + "=" + e.getValue());
        p.edit().clear().apply();
        request();   // pull on every (re)connect
    }

    // --- GNSS assistance for the watch, so it never needs its own Wi-Fi for a fast first fix ---
    // XTRA (Qualcomm predicted orbits, the type the watch's modem asks for) is fetched by the phone at most daily
    // and pushed over BLE when the watch hasn't got that copy yet; the phone's last location (< 6 h) goes along as
    // a coarse position. The watch serves both to its GNSS engine at the start of a GPS workout (dace-gnss.sh).
    private static final String XTRA = "xtra3grej.bin";
    private static final long XTRA_MAX_AGE = 24 * 3600_000L, LOC_MAX_AGE = 6 * 3600_000L;

    private void pushGnssAssist() {
        SharedPreferences sp = mCtx.getSharedPreferences("gnss_assist", Context.MODE_PRIVATE);
        File f = new File(mCtx.getFilesDir(), XTRA);
        long at = sp.getLong("xtra_at", 0);
        if (!f.exists() || System.currentTimeMillis() - at > XTRA_MAX_AGE) {
            for (int i = 1; i <= 3 && !download("https://path" + i + ".xtracloud.net/" + XTRA, f); i++) ;
            if (f.exists() && f.lastModified() > at) {
                at = f.lastModified();
                sp.edit().putLong("xtra_at", at).apply();
            }
        }
        try {
            if (f.exists() && sp.getLong("xtra_pushed", 0) != at) {
                push("xtra", Files.readAllBytes(f.toPath()));
                sp.edit().putLong("xtra_pushed", at).apply();
            }
            Location l = lastLocation();
            if (l != null && l.getTime() != sp.getLong("loc_pushed", 0)) {
                push("location", String.format(Locale.US, "%.6f %.6f %.0f %d\n", l.getLatitude(), l.getLongitude(),
                        Math.max(l.getAccuracy(), 50f), l.getTime() / 1000).getBytes(StandardCharsets.US_ASCII));
                sp.edit().putLong("loc_pushed", l.getTime()).apply();
            }
        } catch (Exception e) {   // watch without the push characteristic, or file trouble: try again next connect
            Log.w(TAG, "gnss assist push failed", e);
        }
    }

    private void push(String name, byte[] data) {
        mDevice.send(AsteroidUUIDS.HEALTH_PUSH, (name + " " + data.length).getBytes(StandardCharsets.US_ASCII), this);
        mDevice.send(AsteroidUUIDS.HEALTH_PUSH, data, this);
    }

    private static boolean download(String url, File to) {
        try {
            HttpURLConnection c = (HttpURLConnection) new URL(url).openConnection();
            c.setConnectTimeout(15000);
            c.setReadTimeout(30000);
            if (c.getResponseCode() != 200)
                return false;
            File tmp = new File(to.getPath() + ".tmp");
            try (InputStream in = c.getInputStream(); FileOutputStream out = new FileOutputStream(tmp)) {
                byte[] b = new byte[8192];
                for (int n; (n = in.read(b)) > 0; )
                    out.write(b, 0, n);
            }
            return tmp.length() > 1024 && tmp.renameTo(to);
        } catch (IOException e) {
            Log.w(TAG, "XTRA download failed: " + url, e);
            return false;
        }
    }

    private Location lastLocation() {
        if (ContextCompat.checkSelfPermission(mCtx, android.Manifest.permission.ACCESS_COARSE_LOCATION)
                != PackageManager.PERMISSION_GRANTED)
            return null;
        LocationManager lm = (LocationManager) mCtx.getSystemService(Context.LOCATION_SERVICE);
        Location best = null;
        for (String p : lm.getProviders(true)) {
            try {
                Location l = lm.getLastKnownLocation(p);
                if (l != null && (best == null || l.getTime() > best.getTime()))
                    best = l;
            } catch (SecurityException ignored) {
            }
        }
        return best != null && System.currentTimeMillis() - best.getTime() < LOC_MAX_AGE ? best : null;
    }

    @Override
    public void unsync() {
        sSynced = false;
        if (mReceiver != null) {
            try {
                mCtx.unregisterReceiver(mReceiver);
            } catch (IllegalArgumentException ignored) {
            }
            mReceiver = null;
        }
        synchronized (this) {
            mBuf = null;
        }
    }

    @Override
    public HashMap<UUID, Direction> getCharacteristicUUIDs() {
        HashMap<UUID, Direction> chars = new HashMap<>();
        chars.put(AsteroidUUIDS.HEALTH_REQUEST, Direction.TO_WATCH);
        chars.put(AsteroidUUIDS.HEALTH_SETTINGS, Direction.TO_WATCH);
        chars.put(AsteroidUUIDS.HEALTH_PUSH, Direction.TO_WATCH);
        chars.put(AsteroidUUIDS.HEALTH_CONTENT, Direction.FROM_WATCH);
        return chars;
    }

    @Override
    public UUID getServiceUUID() {
        return AsteroidUUIDS.HEALTH_SERVICE_UUID;
    }
}
