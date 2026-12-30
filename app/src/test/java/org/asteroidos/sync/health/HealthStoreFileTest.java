package org.asteroidos.sync.health;

import static org.junit.Assert.*;

import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.Map;
import java.util.NavigableMap;

/** The one-row-per-line file: valid JSON, same rows back, older one-line files still load, broken files are set aside. */
public class HealthStoreFileTest {
    @Rule
    public TemporaryFolder dir = new TemporaryFolder();

    private static final long NOW = System.currentTimeMillis() / 1000, T = NOW - 1000;

    private static String blob() {
        return "{\"now\":" + (T + 100) + ",\"since\":0,\"hr\":[[" + T + ",61],[" + (T + 60) + ",62.5]],"
                + "\"battery\":[[" + T + ",80,\"Charging\",-98,354,7]],\"hrv\":[[" + T + ",50,61.2,null,33.25]],"
                + "\"rr\":[[" + T + ",900,1],[" + T + ",910,1],[" + (T + 1) + ",905.5,0]],"
                + "\"workouts\":[{\"start\":" + T + "123,\"duration\":60,\"sport\":\"R\\n\\\"[x\"}]}";
    }

    private static void same(HealthStore a, HealthStore b) {
        for (String s : HealthStore.SERIES) {
            NavigableMap<Long, double[]> x = s.equals("rr") ? a.rr(0, T * 2) : a.range(s, 0, T * 2);
            NavigableMap<Long, double[]> y = s.equals("rr") ? b.rr(0, T * 2) : b.range(s, 0, T * 2);
            assertEquals(s, x.keySet(), y.keySet());
            for (Map.Entry<Long, double[]> e : x.entrySet())
                assertArrayEquals(s, e.getValue(), y.get(e.getKey()), 0);
        }
        assertEquals(a.workouts().toString(), b.workouts().toString());
    }

    @Test
    public void roundTripAndOldFormat() throws Exception {
        File f = new File(dir.getRoot(), "health.json");
        HealthStore a = new HealthStore(f);
        a.merge(blob());
        assertEquals(3, a.rr(0, T * 2).size());
        same(a, new HealthStore(f));
        JSONObject o = new JSONObject(new String(Files.readAllBytes(f.toPath()), StandardCharsets.UTF_8));
        assertEquals(2, o.getJSONObject("series").getJSONArray("hr").length());
        assertTrue(o.getJSONObject("series").getJSONArray("hrv").getJSONArray(0).isNull(3));
        Files.write(f.toPath(), o.toString().getBytes(StandardCharsets.UTF_8));   // as the previous version wrote it
        same(a, new HealthStore(f));
    }

    @Test
    public void truncatedFileIsSetAside() throws Exception {
        File f = new File(dir.getRoot(), "health.json");
        new HealthStore(f).merge(blob());
        byte[] all = Files.readAllBytes(f.toPath());
        for (int cut = 1; cut < all.length; cut += 3) {
            Files.write(f.toPath(), java.util.Arrays.copyOf(all, cut));
            HealthStore s = new HealthStore(f);
            assertEquals("cut " + cut, 0, s.range("hr", 0, T * 2).size());
            assertFalse(f.exists());
        }
    }

    @Test
    public void yearOfRows() throws Exception {
        String[] series = {"hr", "activity", "battery", "hrstat"};
        File f = new File(dir.getRoot(), "health.json");
        HealthStore s = new HealthStore(f);
        long t = NOW - 365 * 86400L;
        for (int d = 0; d < 365; d += 5) {
            JSONObject o = new JSONObject().put("now", NOW);
            for (String n : series) {
                JSONArray a = new JSONArray();
                for (int i = 0; i < 5 * 480; i++)
                    a.put(new JSONArray().put(t + d * 86400L + i * 180L).put(i % 100).put(1.5).put(2));
                o.put(n, a);
            }
            if (d < 360) s.mergeOnly(o); else s.merge(o.toString());
        }
        long t0 = System.currentTimeMillis();
        HealthStore b = new HealthStore(f);
        System.out.println("file " + f.length() / 1000000 + " MB, load " + (System.currentTimeMillis() - t0) + " ms, heap max "
                + Runtime.getRuntime().maxMemory() / 1000000 + " MB");
        assertEquals(365 / 5 * 5 * 480, b.range("hr", 0, T * 2).size());
    }
}
