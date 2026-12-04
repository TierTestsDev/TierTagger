package com.tiertests.tiertagger.core;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class MojangApiTest {
    @TempDir
    Path tempDir;

    @Test
    void deduplicatesConcurrentLookupsSingleFlight() throws Exception {
        final UUID expectedUuid = UUID.randomUUID();
        final AtomicInteger calls = new AtomicInteger();
        final CountDownLatch entered = new CountDownLatch(1);
        final CountDownLatch release = new CountDownLatch(1);

        final MojangApi api = new MojangApi(new MojangApi.Fetcher() {
            @Override
            public MojangApi.FetchResult fetch(String username) {
                calls.incrementAndGet();
                entered.countDown();
                try {
                    release.await(5, TimeUnit.SECONDS);
                } catch (InterruptedException ignored) {
                }
                return MojangApi.FetchResult.found(new MojangApi.Account(expectedUuid, "Notch"));
            }
        }, null);

        ExecutorService pool = Executors.newFixedThreadPool(8);
        try {
            List<Future<MojangApi.Account>> futures = new ArrayList<Future<MojangApi.Account>>();
            for (int i = 0; i < 8; i++) {
                final String variant = i % 2 == 0 ? "notch" : "NoTcH";
                futures.add(pool.submit(new Callable<MojangApi.Account>() {
                    @Override
                    public MojangApi.Account call() throws Exception {
                        return api.resolve(variant);
                    }
                }));
            }
            assertTrue(entered.await(5, TimeUnit.SECONDS));
            Thread.sleep(50);
            release.countDown();

            for (Future<MojangApi.Account> future : futures) {
                MojangApi.Account acc = future.get(5, TimeUnit.SECONDS);
                assertNotNull(acc);
                assertEquals(expectedUuid, acc.uuid);
                assertEquals("Notch", acc.name);
            }
            assertEquals(1, calls.get(), "Concurrent lookups for same username must coalesce into 1 fetch");
        } finally {
            pool.shutdownNow();
        }
    }

    @Test
    void negativeCachesConfirmedMissingButNotTransientErrors() throws Exception {
        final AtomicInteger calls = new AtomicInteger();
        MojangApi api = new MojangApi(new MojangApi.Fetcher() {
            @Override
            public MojangApi.FetchResult fetch(String username) throws IOException {
                int n = calls.incrementAndGet();
                if ("GhostUser".equalsIgnoreCase(username)) {
                    return MojangApi.FetchResult.missing();
                }
                if ("FlakyUser".equalsIgnoreCase(username)) {
                    if (n == 2) throw new IOException("timeout");
                    return MojangApi.FetchResult.found(new MojangApi.Account(UUID.randomUUID(), "FlakyUser"));
                }
                return MojangApi.FetchResult.unknown();
            }
        }, null);

        assertNull(api.resolve("GhostUser"));
        assertTrue(api.isNegativelyCached("ghostuser"));
        assertNull(api.resolve("GHOSTUSER"));
        assertEquals(1, calls.get(), "Confirmed 404/204 miss should be negative-cached");

        assertThrows(IOException.class, () -> api.resolve("FlakyUser"));
        assertFalse(api.isNegativelyCached("FlakyUser"));
        MojangApi.Account recovered = api.resolve("FlakyUser");
        assertNotNull(recovered);
        assertEquals("FlakyUser", recovered.name);
        assertEquals(3, calls.get());
    }

    @Test
    void persistsPositiveResolutionsToDiskCache() throws Exception {
        final UUID id = UUID.randomUUID();
        DiskCache cache1 = new DiskCache(tempDir, 60_000L);
        try {
            MojangApi api1 = new MojangApi(new MojangApi.Fetcher() {
                @Override
                public MojangApi.FetchResult fetch(String username) {
                    return MojangApi.FetchResult.found(new MojangApi.Account(id, "CachedHero"));
                }
            }, cache1);
            assertNotNull(api1.resolve("cachedhero"));
        } finally {
            cache1.close();
        }

        final AtomicInteger secondCalls = new AtomicInteger();
        DiskCache cache2 = new DiskCache(tempDir, 60_000L);
        try {
            MojangApi api2 = new MojangApi(new MojangApi.Fetcher() {
                @Override
                public MojangApi.FetchResult fetch(String username) {
                    secondCalls.incrementAndGet();
                    return MojangApi.FetchResult.missing();
                }
            }, cache2);
            MojangApi.Account hit = api2.resolve("CACHEDHERO");
            assertNotNull(hit);
            assertEquals(id, hit.uuid);
            assertEquals(0, secondCalls.get(), "Should resolve from persisted disk cache without remote fetch");
        } finally {
            cache2.close();
        }
    }
}
