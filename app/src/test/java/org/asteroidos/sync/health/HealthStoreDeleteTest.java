package org.asteroidos.sync.health;

import static org.junit.Assert.*;

import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.File;
import java.util.Arrays;
import java.util.Collections;

public class HealthStoreDeleteTest {
    @Rule
    public TemporaryFolder dir = new TemporaryFolder();

    private static final String W = "{\"start\":1700000000123,\"duration\":60,\"sport\":\"Run\"}";
    private static final String W2 = "{\"start\":1700009000456,\"duration\":60,\"sport\":\"Run\"}";
    private static final String F = "{\"start\":1700005000000,\"duration\":60,\"sport\":\"Flight\"}";

    private static String blob(String workouts, String flights, String deleted) {
        return "{\"now\":1700010000,\"workouts\":[" + workouts + "],\"flights\":[" + flights + "]"
                + (deleted == null ? "" : ",\"deleted\":[" + deleted + "]") + "}";
    }

    @Test
    public void phoneDeleteSurvivesResyncAndReload() throws Exception {
        File f = new File(dir.getRoot(), "health.json");
        HealthStore s = new HealthStore(f);
        s.merge(blob(W + "," + W2, F, ""));
        assertEquals(2, s.workouts().size());
        assertEquals(1, s.flights().size());
        s.delete(1700000000123L);
        s.delete(1700005000000L);
        assertEquals(1, s.workouts().size());
        assertEquals(0, s.flights().size());
        s = new HealthStore(f);
        s.merge(blob(W + "," + W2, F, ""));   // the watch has not heard of it yet and sends all again
        assertEquals(1, s.workouts().size());
        assertEquals(1700009000456L, s.workouts().get(0).getLong("start"));
        assertEquals(0, s.flights().size());
        assertEquals(Arrays.asList(1700000000L, 1700005000L), s.deletesForWatch());
        s.merge(blob(W2, "", "1700000000,1700005000"));
        assertTrue(s.deletesForWatch().isEmpty());
    }

    @Test
    public void watchDeleteReachesPhone() throws Exception {
        HealthStore s = new HealthStore(new File(dir.getRoot(), "health.json"));
        s.merge(blob(W + "," + W2, F, ""));
        s.merge(blob("", "", "1700009000"));
        assertEquals(1, s.workouts().size());
        assertEquals(1700000000123L, s.workouts().get(0).getLong("start"));
        assertEquals(1, s.flights().size());
        assertTrue(s.deletesForWatch().isEmpty());
    }

    @Test
    public void oldWatchIsNotSentDeletes() throws Exception {
        HealthStore s = new HealthStore(new File(dir.getRoot(), "health.json"));
        s.merge(blob(W, "", null));
        s.delete(1700000000123L);
        s.merge(blob(W, "", null));
        assertTrue(s.workouts().isEmpty());
        assertEquals(Collections.emptyList(), s.deletesForWatch());
    }
}
