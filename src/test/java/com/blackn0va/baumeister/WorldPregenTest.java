package com.blackn0va.baumeister;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CompletableFuture;

import org.junit.jupiter.api.Test;

class WorldPregenTest {

    /** Fake-Welt: merkt sich Bestellungen; „fertig“ steuert, ob die Futures sofort erfüllt werden. */
    static final class FakeChunks implements WorldPregen.Chunks {
        final Set<Long> generated = new HashSet<>();
        final List<CompletableFuture<Object>> open = new ArrayList<>();
        final List<long[]> ordered = new ArrayList<>();
        boolean async = true;
        boolean immediate = true;

        @Override
        public boolean isGenerated(int cx, int cz) {
            return generated.contains(key(cx, cz));
        }

        @Override
        public CompletableFuture<?> loadAsync(int cx, int cz) {
            if (!async) {
                return null;
            }
            ordered.add(new long[] {cx, cz});
            CompletableFuture<Object> f = new CompletableFuture<>();
            if (immediate) {
                generated.add(key(cx, cz));
                f.complete(new Object());
            } else {
                open.add(f);
            }
            return f;
        }

        static long key(int cx, int cz) {
            return ((long) cx << 32) ^ (cz & 0xffffffffL);
        }
    }

    @Test
    void spiralCoversTheSquareExactlyOnceRingByRing() {
        for (int r = 0; r <= 6; r++) {
            int n = (2 * r + 1) * (2 * r + 1);
            Set<Long> seen = new HashSet<>();
            for (int i = 0; i < n; i++) {
                int[] p = WorldPregen.spiral(i);
                assertTrue(Math.abs(p[0]) <= r && Math.abs(p[1]) <= r, "Punkt " + i + " außerhalb von Radius " + r);
                assertTrue(seen.add(FakeChunks.key(p[0], p[1])), "Punkt " + i + " doppelt");
                // Ring für Ring: der Ring eines Punkts wächst nie zurück
                if (i > 0) {
                    int[] q = WorldPregen.spiral(i - 1);
                    assertTrue(Math.max(Math.abs(p[0]), Math.abs(p[1])) >= Math.max(Math.abs(q[0]), Math.abs(q[1])));
                }
            }
            assertEquals(n, seen.size());
        }
        assertEquals(0, WorldPregen.spiral(0)[0]);
        // großer Index: bleibt im erwarteten Ring (Gleitkomma-Rand)
        int[] far = WorldPregen.spiral(999_999L * 999_999L - 1); // letzter Punkt von Ring 499 999
        assertEquals(499_999, Math.max(Math.abs(far[0]), Math.abs(far[1])));
        int[] next = WorldPregen.spiral(999_999L * 999_999L);
        assertEquals(500_000, Math.max(Math.abs(next[0]), Math.abs(next[1])));
    }

    @Test
    void generatesEverythingSkipsExistingAndFinishes() {
        FakeChunks w = new FakeChunks();
        w.generated.add(FakeChunks.key(10, 20)); // Mitte schon da
        WorldPregen.Run r = new WorldPregen.Run("world", 10, 20, 2, false, 0);
        int ticks = 0;
        while (r.running && ticks++ < 100) {
            r.tick(w, false, 10, 0.3, 1000);
        }
        assertFalse(r.running);
        assertEquals(25, r.total);
        assertEquals(25, r.done);
        assertEquals(1, r.skipped);
        assertEquals(24, r.generated);
        assertEquals(24, w.ordered.size());
        assertTrue(r.finishedMs > 0);
    }

    @Test
    void neverMoreThanMaxInFlight() {
        FakeChunks w = new FakeChunks();
        w.immediate = false;
        WorldPregen.Run r = new WorldPregen.Run("world", 0, 0, 10, false, 0);
        r.tick(w, false, 10, 0.3, 1000);
        r.tick(w, false, 10, 0.3, 1000);
        assertEquals(WorldPregen.MAX_IN_FLIGHT, w.ordered.size());
        assertEquals(WorldPregen.MAX_IN_FLIGHT, r.inFlight);
        w.open.get(0).complete(new Object());
        r.tick(w, false, 10, 0.3, 1000);
        assertEquals(WorldPregen.MAX_IN_FLIGHT + 1, w.ordered.size());
    }

    @Test
    void waitsForPlayersLagAndMemory() {
        FakeChunks w = new FakeChunks();
        WorldPregen.Run r = new WorldPregen.Run("world", 0, 0, 3, false, 0);
        r.tick(w, true, 10, 0.3, 1000);
        assertEquals("spieler", r.waiting);
        r.tick(w, false, 80, 0.3, 1000);
        assertEquals("last", r.waiting);
        r.tick(w, false, 10, 0.95, 1000);
        assertEquals("speicher", r.waiting);
        assertTrue(w.ordered.isEmpty());
        WorldPregen.Run with = new WorldPregen.Run("world", 0, 0, 3, true, 0);
        with.tick(w, true, 10, 0.3, 1000);
        assertEquals("", with.waiting);
        assertFalse(w.ordered.isEmpty());
    }

    @Test
    void stopsWithoutAsyncInsteadOfBlockingTheMainThread() {
        FakeChunks w = new FakeChunks();
        w.async = false;
        WorldPregen.Run r = new WorldPregen.Run("world", 0, 0, 3, false, 0);
        r.tick(w, false, 10, 0.3, 1000);
        assertFalse(r.running);
        assertEquals("kein_async", r.waiting);
        assertEquals(0, r.next);
    }

    @Test
    void failedChunksAreCountedAndSkipped() {
        FakeChunks w = new FakeChunks();
        w.immediate = false;
        WorldPregen.Run r = new WorldPregen.Run("world", 0, 0, 0, false, 0);
        r.tick(w, false, 10, 0.3, 1000);
        w.open.get(0).completeExceptionally(new IllegalStateException("kaputt"));
        r.tick(w, false, 10, 0.3, 1000);
        assertEquals(1, r.failed);
        assertFalse(r.running);
    }

    @Test
    void restTimeIsReadable() {
        assertEquals("42 s", WorldPregen.rest(42));
        assertEquals("12 min", WorldPregen.rest(12 * 60 + 5));
        assertEquals("5 h 07 min", WorldPregen.rest(5 * 3600 + 7 * 60));
    }
}
