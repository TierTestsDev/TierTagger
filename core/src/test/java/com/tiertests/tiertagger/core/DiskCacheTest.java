package com.tiertests.tiertagger.core;

import com.tiertests.tiertagger.core.model.Badge;
import com.tiertests.tiertagger.core.model.GameMode;
import com.tiertests.tiertagger.core.model.PlayerProfile;
import com.tiertests.tiertagger.core.model.Ranking;
import com.tiertests.tiertagger.core.model.Region;
import com.tiertests.tiertagger.core.model.Tier;
import com.tiertests.tiertagger.core.net.Http;
import com.tiertests.tiertagger.core.source.TierList;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.charset.Charset;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class DiskCacheTest {
    private static final Charset UTF_8 = Charset.forName("UTF-8");

    @TempDir
    Path tempDir;

    @Test
    void roundTripsModesProfilesAndMojang() {
        DiskCache writer = new DiskCache(tempDir, 60_000L);
        try {
            long now = System.currentTimeMillis();
            StubList list = new StubList("testlist");
            list.seedModes(Arrays.asList(
                    new GameMode("sword", "Sword", 0xFF5555),
                    new GameMode("uhc", "UHC", 0x55FF55)), now);
            writer.saveModes(Collections.<TierList>singletonList(list));

            UUID uuid = UUID.randomUUID();
            PlayerProfile profile = PlayerProfile.builder(uuid)
                    .name("TestPlayer")
                    .region(Region.parse("EU"))
                    .rank(42)
                    .points(185.5)
                    .accountId("99887766")
                    .badge(new Badge("★", 0xFFAA00))
                    .ranking(new GameMode("sword", "Sword", 0xFF5555), new Ranking(Tier.HT2, Tier.HT1, false))
                    .ranking(new GameMode("uhc", "UHC", 0x55FF55), new Ranking(Tier.LT3, null, true))
                    .build();

            UUID missingUuid = UUID.randomUUID();
            writer.saveProfiles(Arrays.asList(
                    new DiskCache.CachedProfile("testlist", uuid, now, now, false, profile),
                    new DiskCache.CachedProfile("testlist", missingUuid, now, now, true, null)
            ));

            UUID mojangUuid = UUID.randomUUID();
            writer.saveMojang(Arrays.asList(
                    new MojangApi.Account(mojangUuid, "Notch", now + 60_000L),
                    new MojangApi.Account(UUID.randomUUID(), "ExpiredUser", now - 1000L)
            ));
        } finally {
            writer.close();
        }

        DiskCache reader = new DiskCache(tempDir, 60_000L);
        try {
            Map<String, DiskCache.CachedModes> modes = reader.loadModes();
            assertEquals(1, modes.size());
            DiskCache.CachedModes cachedModes = modes.get("testlist");
            assertNotNull(cachedModes);
            assertEquals(2, cachedModes.modes.size());
            assertEquals("sword", cachedModes.modes.get(0).id());
            assertEquals(0xFF5555, cachedModes.modes.get(0).color());

            List<DiskCache.CachedProfile> profiles = reader.loadProfiles();
            assertEquals(2, profiles.size());
            DiskCache.CachedProfile found = profiles.get(0);
            assertFalse(found.missing);
            assertEquals("TestPlayer", found.profile.name());
            assertEquals("EU", found.profile.region().code());
            assertEquals(42, found.profile.rank());
            assertEquals(185.5, found.profile.points(), 0.001);
            assertEquals("99887766", found.profile.accountId());
            assertNotNull(found.profile.badge());
            assertEquals("★", found.profile.badge().symbol());
            assertEquals(0xFFAA00, found.profile.badge().color());
            assertEquals(Tier.HT1, found.profile.ranking(new GameMode("sword", null)).peak());
            assertTrue(found.profile.ranking(new GameMode("uhc", null)).retired());

            DiskCache.CachedProfile missing = profiles.get(1);
            assertTrue(missing.missing);
            assertNull(missing.profile);

            List<MojangApi.Account> accounts = reader.loadMojang();
            assertEquals(1, accounts.size());
            assertEquals("Notch", accounts.get(0).name);
        } finally {
            reader.close();
        }
    }

    @Test
    void enforcesTtlExpirationAndLruCap() {
        DiskCache cache = new DiskCache(tempDir, 60_000L);
        try {
            long now = System.currentTimeMillis();
            List<DiskCache.CachedProfile> records = new ArrayList<DiskCache.CachedProfile>();
            // 1 expired profile (> 24h) and 1 expired missing (> 15m)
            PlayerProfile sample = PlayerProfile.builder(UUID.randomUUID()).name("Old")
                    .ranking(new GameMode("sword", "Sword"), new Ranking(Tier.LT4, null, false)).build();
            records.add(new DiskCache.CachedProfile("list", sample.uuid(),
                    now - DiskCache.STALE_MAX_MS - 10_000L, now, false, sample));
            records.add(new DiskCache.CachedProfile("list", UUID.randomUUID(),
                    now - ProfileStore.MISSING_RETRY_MS - 10_000L, now, true, null));

            // 550 valid profiles with increasing lastAccess so the newest 500 should survive
            UUID oldestValid = null;
            UUID newestValid = null;
            for (int i = 0; i < 550; i++) {
                UUID u = UUID.randomUUID();
                if (i == 0) oldestValid = u;
                if (i == 549) newestValid = u;
                PlayerProfile p = PlayerProfile.builder(u).name("P" + i)
                        .ranking(new GameMode("sword", "Sword"), new Ranking(Tier.HT3, null, false)).build();
                records.add(new DiskCache.CachedProfile("list", u, now - 60_000L, now - 1000L * (550 - i), false, p));
            }
            cache.saveProfiles(records);

            List<DiskCache.CachedProfile> loaded = cache.loadProfiles();
            assertEquals(DiskCache.MAX_PROFILES, loaded.size());

            boolean hasOldest = false;
            boolean hasNewest = false;
            for (DiskCache.CachedProfile rec : loaded) {
                if (rec.uuid.equals(oldestValid)) hasOldest = true;
                if (rec.uuid.equals(newestValid)) hasNewest = true;
            }
            assertFalse(hasOldest, "Oldest entry beyond 500 cap should be evicted");
            assertTrue(hasNewest, "Most recently accessed entry must be retained");
        } finally {
            cache.close();
        }
    }

    @Test
    void handlesCorruptAndTruncatedFilesGracefully() throws Exception {
        Files.write(tempDir.resolve(DiskCache.MODES_FILE), "{not valid json".getBytes(UTF_8));
        Files.write(tempDir.resolve(DiskCache.PROFILES_FILE), "[]".getBytes(UTF_8));
        Files.write(tempDir.resolve(DiskCache.MOJANG_FILE), "{\"v\":999,\"entries\":[]}".getBytes(UTF_8));

        DiskCache cache = new DiskCache(tempDir, 60_000L);
        try {
            assertTrue(cache.loadModes().isEmpty());
            assertTrue(cache.loadProfiles().isEmpty());
            assertTrue(cache.loadMojang().isEmpty());
        } finally {
            cache.close();
        }
    }

    @Test
    void staleWhileRevalidateServesImmediatelyAndRefreshesInBackground() throws Exception {
        final UUID freshId = UUID.randomUUID();
        final UUID staleId = UUID.randomUUID();
        long now = System.currentTimeMillis();

        PlayerProfile freshProfile = PlayerProfile.builder(freshId).name("FreshOne")
                .ranking(new GameMode("sword", "Sword"), new Ranking(Tier.HT1, null, false)).build();
        PlayerProfile staleProfile = PlayerProfile.builder(staleId).name("StaleOne")
                .ranking(new GameMode("sword", "Sword"), new Ranking(Tier.LT4, null, false)).build();
        final PlayerProfile refreshedProfile = PlayerProfile.builder(staleId).name("StaleOne")
                .ranking(new GameMode("sword", "Sword"), new Ranking(Tier.HT2, null, false)).build();

        DiskCache seed = new DiskCache(tempDir, 60_000L);
        seed.saveProfiles(Arrays.asList(
                new DiskCache.CachedProfile("stub", freshId, now - 60_000L, now, false, freshProfile),
                new DiskCache.CachedProfile("stub", staleId, now - ProfileStore.FRESH_MS - 60_000L, now, false, staleProfile)
        ));
        seed.close();

        final AtomicInteger fetches = new AtomicInteger();
        final CountDownLatch allowRefresh = new CountDownLatch(1);
        final CountDownLatch refreshDone = new CountDownLatch(1);
        StubList list = new StubList("stub") {
            @Override
            public PlayerProfile fetchProfile(UUID uuid, String name) {
                fetches.incrementAndGet();
                if (uuid.equals(staleId)) {
                    try {
                        allowRefresh.await(5, TimeUnit.SECONDS);
                    } catch (InterruptedException ignored) {
                    }
                    refreshDone.countDown();
                    return refreshedProfile;
                }
                return null;
            }
        };

        Executor async = new Executor() {
            @Override
            public void execute(Runnable command) {
                Thread t = new Thread(command, "test-bg");
                t.setDaemon(true);
                t.start();
            }
        };

        DiskCache disk = new DiskCache(tempDir, 50L);
        try {
            ProfileStore store = new ProfileStore(async, async, disk);

            // Fresh entry: instant hit, 0 network fetches!
            ProfileStore.Entry freshEntry = store.entry(list, freshId, "FreshOne");
            assertNotNull(freshEntry.profile());
            assertEquals(Tier.HT1, freshEntry.profile().best().getValue().tier());
            assertFalse(freshEntry.isLoading());
            assertEquals(0, fetches.get());

            // Stale entry: returns stale profile immediately while refreshing asynchronously!
            ProfileStore.Entry staleEntry = store.entry(list, staleId, "StaleOne");
            assertNotNull(staleEntry.profile());
            assertEquals(Tier.LT4, staleEntry.profile().best().getValue().tier());
            assertTrue(staleEntry.isLoading());

            allowRefresh.countDown();
            assertTrue(refreshDone.await(5, TimeUnit.SECONDS));
            // Wait briefly for entry completion
            long deadline = System.currentTimeMillis() + 2000L;
            while (staleEntry.isLoading() && System.currentTimeMillis() < deadline) {
                Thread.sleep(10);
            }
            assertEquals(Tier.HT2, staleEntry.profile().best().getValue().tier());
            assertEquals(1, fetches.get());
        } finally {
            disk.close();
        }
    }

    private static class StubList extends TierList {
        StubList(String id) {
            super(id, id, (char) 0, new Http("test"));
        }

        @Override
        protected List<GameMode> fetchModes() {
            return Collections.singletonList(new GameMode("sword", "Sword"));
        }

        @Override
        public PlayerProfile fetchProfile(UUID uuid, String name) {
            return null;
        }
    }
}
