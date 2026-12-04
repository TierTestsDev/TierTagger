package com.tiertests.tiertagger.core;

import com.tiertests.tiertagger.core.model.GameMode;
import com.tiertests.tiertagger.core.model.PlayerProfile;
import com.tiertests.tiertagger.core.model.Ranking;
import com.tiertests.tiertagger.core.model.Tier;
import com.tiertests.tiertagger.core.net.Http;
import com.tiertests.tiertagger.core.source.TierList;
import org.junit.jupiter.api.Test;

import java.nio.file.Path;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Consumer;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ProgressiveLookupTest {
    private static final GameMode SWORD = new GameMode("sword", "Sword");

    private static Platform testPlatform() {
        return new Platform() {
            @Override public String modVersion() { return "1.0.0"; }
            @Override public String minecraftVersion() { return "1.21.4"; }
            @Override public String loader() { return "fabric"; }
            @Override public Path configDir() { return null; }
            @Override public boolean legacyCombat() { return false; }
            @Override public boolean supportsIconFont() { return true; }
        };
    }

    @Test
    void lookupProgressiveEmitsBaseProfileBeforeSlowPeaksFinish() throws Exception {
        final UUID player = UUID.randomUUID();
        final CountDownLatch peakGate = new CountDownLatch(1);
        final CountDownLatch initialEmitted = new CountDownLatch(1);
        final CopyOnWriteArrayList<LookupResult> emissions = new CopyOnWriteArrayList<LookupResult>();

        TierList primary = new TierList("primary", "Primary", (char) 0, new Http("test")) {
            @Override
            protected List<GameMode> fetchModes() {
                return Collections.singletonList(SWORD);
            }

            @Override
            public PlayerProfile fetchProfile(UUID uuid, String name) {
                return PlayerProfile.builder(uuid).name("Speedy").accountId("acc1")
                        .ranking(SWORD, new Ranking(Tier.HT3, null, false)).build();
            }

            @Override
            public boolean hasSeparatePeaks() {
                return true;
            }

            @Override
            public Tier fetchPeak(PlayerProfile profile, GameMode mode) {
                try {
                    peakGate.await(5, TimeUnit.SECONDS);
                } catch (InterruptedException ignored) {
                }
                return Tier.HT1;
            }
        };

        ExecutorService bg = Executors.newFixedThreadPool(2);
        ExecutorService interactive = Executors.newFixedThreadPool(4);
        MojangApi mojang = new MojangApi(u -> MojangApi.FetchResult.missing(), null);
        TierTagger tagger = new TierTagger(testPlatform(), Collections.singletonList(primary), null, mojang, bg, interactive, null);
        try {
            CompletableFuture<LookupResult> future = tagger.lookupProgressive(player, "Speedy", new Consumer<LookupResult>() {
                @Override
                public void accept(LookupResult res) {
                    emissions.add(res);
                    initialEmitted.countDown();
                }
            });

            // Base profile MUST arrive before peakGate is released!
            assertTrue(initialEmitted.await(2, TimeUnit.SECONDS), "Initial base profile should emit without waiting for peaks");
            assertFalse(future.isDone(), "Final future waits for peaks");
            assertEquals(1, emissions.size());
            assertFalse(emissions.get(0).isComplete());
            assertEquals(Tier.HT3, emissions.get(0).first().getValue().ranking(SWORD).tier());
            assertNull(emissions.get(0).first().getValue().ranking(SWORD).peak());

            // Now let peak finish
            peakGate.countDown();
            LookupResult finalResult = future.get(3, TimeUnit.SECONDS);
            assertTrue(finalResult.isComplete());
            assertEquals(Tier.HT1, finalResult.first().getValue().ranking(SWORD).peak());
            assertEquals(2, emissions.size());
            assertTrue(emissions.get(1).isComplete());
            assertEquals(Tier.HT1, emissions.get(1).first().getValue().ranking(SWORD).peak());
        } finally {
            tagger.shutdown();
        }
    }

    @Test
    void lookupSkipsCachedMissingPrimaryAndOnlyHydratesWinningFallbackPeaks() throws Exception {
        final UUID player = UUID.randomUUID();
        final AtomicInteger primaryCalls = new AtomicInteger();
        final AtomicInteger loserPeakCalls = new AtomicInteger();

        TierList primary = new TierList("primary", "Primary", (char) 0, new Http("test")) {
            @Override protected List<GameMode> fetchModes() { return Collections.singletonList(SWORD); }
            @Override public PlayerProfile fetchProfile(UUID uuid, String name) {
                primaryCalls.incrementAndGet();
                return null;
            }
        };

        TierList loserWithPeaks = new TierList("loser", "Loser", (char) 0, new Http("test")) {
            @Override protected List<GameMode> fetchModes() { return Collections.singletonList(SWORD); }
            @Override public PlayerProfile fetchProfile(UUID uuid, String name) {
                return PlayerProfile.builder(uuid).name("PlayerX").accountId("loserAcc")
                        .ranking(SWORD, new Ranking(Tier.LT4, null, false)).build();
            }
            @Override public boolean hasSeparatePeaks() { return true; }
            @Override public Tier fetchPeak(PlayerProfile profile, GameMode mode) {
                loserPeakCalls.incrementAndGet();
                return Tier.HT3;
            }
        };

        TierList winner = new TierList("winner", "Winner", (char) 0, new Http("test")) {
            @Override protected List<GameMode> fetchModes() { return Collections.singletonList(SWORD); }
            @Override public PlayerProfile fetchProfile(UUID uuid, String name) {
                return PlayerProfile.builder(uuid).name("PlayerX")
                        .ranking(SWORD, new Ranking(Tier.HT1, Tier.HT1, false)).build();
            }
        };

        ExecutorService bg = Executors.newFixedThreadPool(2);
        ExecutorService interactive = Executors.newFixedThreadPool(4);
        MojangApi mojang = new MojangApi(u -> MojangApi.FetchResult.missing(), null);
        TierTagger tagger = new TierTagger(testPlatform(), Arrays.asList(primary, loserWithPeaks, winner), null, mojang, bg, interactive, null);
        try {
            // Prime primary as MISSING
            assertNull(tagger.store().request(primary, player, "PlayerX").get(2, TimeUnit.SECONDS));
            assertEquals(1, primaryCalls.get());

            LookupResult result = tagger.lookup(player, "PlayerX").get(3, TimeUnit.SECONDS);
            assertEquals(1, primaryCalls.get(), "Cached MISSING primary should not be re-fetched");
            assertEquals(winner, result.first().getKey());
            assertEquals(Tier.HT1, result.first().getValue().best().getValue().tier());
            assertEquals(0, loserPeakCalls.get(), "Non-winning fallback list must not incur wasted peak HTTP calls");
        } finally {
            tagger.shutdown();
        }
    }

    @Test
    void searchProgressiveStreamsFastListsFirstAndUsesLocalUsernameIndex() throws Exception {
        final UUID player = UUID.randomUUID();
        final CountDownLatch slowListGate = new CountDownLatch(1);
        final CountDownLatch fastEmitted = new CountDownLatch(1);
        final AtomicInteger mojangCalls = new AtomicInteger();
        final CopyOnWriteArrayList<LookupResult> emissions = new CopyOnWriteArrayList<LookupResult>();

        TierList fastList = new TierList("fast", "FastList", (char) 0, new Http("test")) {
            @Override protected List<GameMode> fetchModes() { return Collections.singletonList(SWORD); }
            @Override public PlayerProfile fetchProfile(UUID uuid, String name) {
                return PlayerProfile.builder(uuid).name("KnownPlayer")
                        .ranking(SWORD, new Ranking(Tier.HT2, null, false)).build();
            }
        };

        TierList slowList = new TierList("slow", "SlowList", (char) 0, new Http("test")) {
            @Override protected List<GameMode> fetchModes() { return Collections.singletonList(SWORD); }
            @Override public PlayerProfile fetchProfile(UUID uuid, String name) {
                try {
                    slowListGate.await(5, TimeUnit.SECONDS);
                } catch (InterruptedException ignored) {
                }
                return PlayerProfile.builder(uuid).name("KnownPlayer")
                        .ranking(SWORD, new Ranking(Tier.LT1, null, false)).build();
            }
        };

        ExecutorService bg = Executors.newFixedThreadPool(2);
        ExecutorService interactive = Executors.newFixedThreadPool(4);
        MojangApi mojang = new MojangApi(u -> {
            mojangCalls.incrementAndGet();
            return MojangApi.FetchResult.missing();
        }, null);
        TierTagger tagger = new TierTagger(testPlatform(), Arrays.asList(fastList, slowList), null, mojang, bg, interactive, null);
        try {
            // Seed ProfileStore's online-UUID username index via an entry() call
            tagger.store().entry(fastList, player, "KnownPlayer");

            CompletableFuture<LookupResult> future = tagger.searchProgressive("knownplayer", new Consumer<LookupResult>() {
                @Override
                public void accept(LookupResult partial) {
                    emissions.add(partial);
                    if (partial.profiles().containsKey(fastList)) {
                        fastEmitted.countDown();
                    }
                }
            });

            assertTrue(fastEmitted.await(2, TimeUnit.SECONDS), "Fast list should stream before slow list finishes");
            assertEquals(0, mojangCalls.get(), "Username already in ProfileStore index must bypass Mojang API");
            assertFalse(future.isDone(), "Search should still be waiting for slowList");

            slowListGate.countDown();
            LookupResult finalResult = future.get(3, TimeUnit.SECONDS);
            assertNotNull(finalResult);
            assertTrue(finalResult.isComplete());
            assertEquals(2, finalResult.profiles().size());
            assertEquals(fastList, finalResult.first().getKey(), "Canonical list order must be preserved");
        } finally {
            tagger.shutdown();
        }
    }

    @Test
    void interactivePoolIsNotStarvedByBlockedBackgroundPool() throws Exception {
        final UUID player = UUID.randomUUID();
        final CountDownLatch unblockBg = new CountDownLatch(1);

        TierList list = new TierList("fast", "Fast", (char) 0, new Http("test")) {
            @Override protected List<GameMode> fetchModes() { return Collections.singletonList(SWORD); }
            @Override public PlayerProfile fetchProfile(UUID uuid, String name) {
                return PlayerProfile.builder(uuid).name("InteractiveUser")
                        .ranking(SWORD, new Ranking(Tier.HT1, null, false)).build();
            }
        };

        ExecutorService bg = Executors.newFixedThreadPool(1);
        ExecutorService interactive = Executors.newFixedThreadPool(2);
        MojangApi mojang = new MojangApi(u -> MojangApi.FetchResult.missing(), null);
        TierTagger tagger = new TierTagger(testPlatform(), Collections.singletonList(list), null, mojang, bg, interactive, null);
        try {
            // Completely clog the background executor
            bg.execute(() -> {
                try {
                    unblockBg.await(10, TimeUnit.SECONDS);
                } catch (InterruptedException ignored) {
                }
            });

            // Interactive lookup must still finish immediately without waiting on bg!
            LookupResult res = tagger.lookup(player, "InteractiveUser").get(2, TimeUnit.SECONDS);
            assertNotNull(res);
            assertEquals(Tier.HT1, res.first().getValue().best().getValue().tier());
        } finally {
            unblockBg.countDown();
            tagger.shutdown();
        }
    }

    @Test
    void recentLookupsDeduplicatesAndCapsAtEight() {
        TierList list = new TierList("l", "L", (char) 0, new Http("test")) {
            @Override protected List<GameMode> fetchModes() { return Collections.singletonList(SWORD); }
            @Override public PlayerProfile fetchProfile(UUID uuid, String name) { return null; }
        };
        ExecutorService bg = Executors.newSingleThreadExecutor();
        ExecutorService interactive = Executors.newSingleThreadExecutor();
        TierTagger tagger = new TierTagger(testPlatform(), Collections.singletonList(list), null,
                new MojangApi(u -> MojangApi.FetchResult.missing(), null), bg, interactive, null);
        try {
            UUID firstId = UUID.randomUUID();
            tagger.recordRecent(firstId, "Alpha");
            for (int i = 1; i <= 10; i++) {
                tagger.recordRecent(UUID.randomUUID(), "Player" + i);
            }
            List<TierTagger.RecentLookup> recents = tagger.recentLookups();
            assertEquals(TierTagger.MAX_RECENT_LOOKUPS, recents.size());
            assertEquals("Player10", recents.get(0).name());

            // Re-recording an existing entry (case-insensitive) moves it to front without growing size
            tagger.recordRecent(recents.get(3).uuid(), "player7");
            List<TierTagger.RecentLookup> updated = tagger.recentLookups();
            assertEquals(TierTagger.MAX_RECENT_LOOKUPS, updated.size());
            assertEquals("player7", updated.get(0).name());
        } finally {
            tagger.shutdown();
        }
    }
}
