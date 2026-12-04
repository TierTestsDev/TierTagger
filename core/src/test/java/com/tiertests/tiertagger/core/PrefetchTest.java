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
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class PrefetchTest {
    private static final GameMode SWORD = new GameMode("sword", "Sword");

    private static Platform platform() {
        return new Platform() {
            @Override public String modVersion() { return "1.0.0"; }
            @Override public String minecraftVersion() { return "1.21.4"; }
            @Override public String loader() { return "fabric"; }
            @Override public Path configDir() { return null; }
            @Override public boolean legacyCombat() { return false; }
            @Override public boolean supportsIconFont() { return true; }
        };
    }

    /** A list that counts requests; profile fetches wait on {@code gate}. Peaks are fetched separately. */
    private static final class CountingList extends TierList {
        final AtomicInteger profileCalls = new AtomicInteger();
        final AtomicInteger peakCalls = new AtomicInteger();
        final CountDownLatch started = new CountDownLatch(1);
        final CountDownLatch gate = new CountDownLatch(1);

        CountingList(String id) {
            super(id, id, (char) 0, new Http("test"));
        }

        @Override
        protected List<GameMode> fetchModes() {
            return Collections.singletonList(SWORD);
        }

        @Override
        public PlayerProfile fetchProfile(UUID uuid, String name) throws java.io.IOException {
            profileCalls.incrementAndGet();
            started.countDown();
            try {
                gate.await(5, TimeUnit.SECONDS);
            } catch (InterruptedException e) {
                throw new java.io.IOException(e);
            }
            return PlayerProfile.builder(uuid).name(name).accountId("acc")
                    .ranking(SWORD, new Ranking(Tier.HT3, null, false)).build();
        }

        @Override
        public boolean hasSeparatePeaks() {
            return true;
        }

        @Override
        public Tier fetchPeak(PlayerProfile profile, GameMode mode) {
            peakCalls.incrementAndGet();
            return Tier.HT1;
        }
    }

    /** A by-name list (like MCPVP): can search before the UUID is known. */
    private static final class NameList extends TierList {
        final AtomicInteger searches = new AtomicInteger();
        final AtomicInteger profileCalls = new AtomicInteger();
        final Map<String, UUID> players = new ConcurrentHashMap<String, UUID>();

        NameList() {
            super("byname", "ByName", (char) 0, new Http("test"));
        }

        @Override
        protected List<GameMode> fetchModes() {
            return Collections.singletonList(SWORD);
        }

        @Override
        public boolean requiresName() {
            return true;
        }

        @Override
        public List<PlayerProfile> searchByName(String name) {
            searches.incrementAndGet();
            UUID uuid = players.get(name.toLowerCase(Locale.ROOT));
            if (uuid == null) return Collections.emptyList();
            return Arrays.asList(
                    PlayerProfile.builder(UUID.randomUUID()).name(name + "_alt")
                            .ranking(SWORD, new Ranking(Tier.LT5, null, false)).build(),
                    PlayerProfile.builder(uuid).name(name).ranking(SWORD, new Ranking(Tier.MT2, null, false)).build());
        }

        @Override
        public PlayerProfile fetchProfile(UUID uuid, String name) {
            profileCalls.incrementAndGet();
            return matchByName(searchByName(name), uuid, name);
        }
    }

    private static final class Fixture implements AutoCloseable {
        final AtomicInteger mojangCalls = new AtomicInteger();
        final Map<String, UUID> accounts = new ConcurrentHashMap<String, UUID>();
        final ExecutorService bg = Executors.newFixedThreadPool(2);
        final ExecutorService interactive = Executors.newFixedThreadPool(6);
        final TierTagger tagger;

        Fixture(TierList... lists) {
            MojangApi mojang = new MojangApi(username -> {
                mojangCalls.incrementAndGet();
                UUID uuid = accounts.get(username.toLowerCase(Locale.ROOT));
                return uuid == null ? MojangApi.FetchResult.missing()
                        : MojangApi.FetchResult.found(new MojangApi.Account(uuid, username));
            }, null);
            tagger = new TierTagger(platform(), Arrays.asList(lists), null, mojang, bg, interactive, null);
        }

        @Override
        public void close() {
            tagger.shutdown();
        }
    }

    @Test
    void prefetchIsDebouncedSupersededAndDeduplicated() throws Exception {
        CountingList list = new CountingList("counting");
        list.gate.countDown();
        try (Fixture f = new Fixture(list)) {
            f.accounts.put("speedy", UUID.randomUUID());
            f.accounts.put("speedy2", UUID.randomUUID());

            // Too short to be a username: nothing happens.
            f.tagger.prefetchSearch("Sp", 0).get(2, TimeUnit.SECONDS);
            assertEquals(0, f.mojangCalls.get());

            // A newer keystroke supersedes the pending prefetch before it sends anything.
            java.util.concurrent.CompletableFuture<Void> first = f.tagger.prefetchSearch("Speedy", 100);
            java.util.concurrent.CompletableFuture<Void> second = f.tagger.prefetchSearch("Speedy2", 100);
            first.get(2, TimeUnit.SECONDS);
            second.get(2, TimeUnit.SECONDS);
            assertEquals(1, f.mojangCalls.get(), "Only the latest name is resolved");
            assertEquals(1, list.profileCalls.get());
            assertEquals(1, list.peakCalls.get());

            // Same name again: no-op.
            f.tagger.prefetchSearch("speedy2", 0).get(2, TimeUnit.SECONDS);
            assertEquals(1, f.mojangCalls.get());

            // The real search is served from the cache: no new requests, peaks included.
            LookupResult result = f.tagger.searchProgressive("Speedy2", null).get(2, TimeUnit.SECONDS);
            assertNotNull(result);
            assertEquals(Tier.HT1, result.first().getValue().ranking(SWORD).peak());
            assertEquals(1, f.mojangCalls.get());
            assertEquals(1, list.profileCalls.get());
            assertEquals(1, list.peakCalls.get());
        }
    }

    @Test
    void searchJoinsInFlightPrefetch() throws Exception {
        CountingList list = new CountingList("counting");
        try (Fixture f = new Fixture(list)) {
            f.accounts.put("slowpoke", UUID.randomUUID());
            java.util.concurrent.CompletableFuture<Void> prefetch = f.tagger.prefetchSearch("Slowpoke", 0);
            assertTrue(list.started.await(2, TimeUnit.SECONDS));

            java.util.concurrent.CompletableFuture<LookupResult> search = f.tagger.searchProgressive("Slowpoke", null);
            Thread.sleep(100);
            list.gate.countDown();
            LookupResult result = search.get(3, TimeUnit.SECONDS);
            prefetch.get(3, TimeUnit.SECONDS);

            assertNotNull(result);
            assertEquals(1, f.mojangCalls.get());
            assertEquals(1, list.profileCalls.get(), "The search joins the prefetch's request");
            assertEquals(1, list.peakCalls.get(), "Peak requests are single-flight too");
            assertEquals(Tier.HT1, result.first().getValue().ranking(SWORD).peak());
        }
    }

    @Test
    void cancelledPrefetchSendsNothing() throws Exception {
        CountingList list = new CountingList("counting");
        list.gate.countDown();
        try (Fixture f = new Fixture(list)) {
            f.accounts.put("someone", UUID.randomUUID());
            java.util.concurrent.CompletableFuture<Void> pending = f.tagger.prefetchSearch("Someone", 100);
            f.tagger.cancelPrefetch();
            pending.get(2, TimeUnit.SECONDS);
            assertEquals(0, f.mojangCalls.get());
            assertEquals(0, list.profileCalls.get());
        }
    }

    @Test
    void nameListsRunAlongsideMojangAndAreAdoptedBySearch() throws Exception {
        NameList byName = new NameList();
        try (Fixture f = new Fixture(byName)) {
            UUID uuid = UUID.randomUUID();
            f.accounts.put("namey", uuid);
            byName.players.put("namey", uuid);

            LookupResult result = f.tagger.searchProgressive("Namey", null).get(3, TimeUnit.SECONDS);
            assertNotNull(result);
            assertEquals(Tier.MT2, result.profiles().get(byName).best().getValue().tier());
            assertEquals(uuid, result.profiles().get(byName).uuid());
            assertEquals(1, byName.searches.get(), "One name search, started before the UUID was known");
            assertEquals(0, byName.profileCalls.get(), "The UUID lookup adopted the name search");
        }
    }

    @Test
    void nameSearchWithoutTheResolvedUuidIsMissing() throws Exception {
        NameList byName = new NameList();
        try (Fixture f = new Fixture(byName)) {
            UUID real = UUID.randomUUID();
            f.accounts.put("renamed", real);
            byName.players.put("renamed", UUID.randomUUID()); // the list has a different account under that name

            LookupResult result = f.tagger.searchProgressive("Renamed", null).get(3, TimeUnit.SECONDS);
            assertNotNull(result);
            assertNull(result.profiles().get(byName));
        }
    }

    @Test
    void tierTestsListsComeFirst() {
        TierList modern = new CountingList("tiertests");
        TierList legacy = new CountingList("tiertests_legacy");
        TierList mctiers = new CountingList("mctiers");
        TierList pvptiers = new CountingList("pvptiers");
        TierList subtiers = new CountingList("subtiers");
        TierList mcpvp = new CountingList("mcpvp");
        List<TierList> others = Arrays.asList(mctiers, pvptiers, subtiers, mcpvp);

        assertEquals(Arrays.asList(modern, legacy, mctiers, pvptiers, subtiers, mcpvp),
                TierTagger.orderLists(false, modern, legacy, others));
        assertEquals(Arrays.asList(legacy, modern, mctiers, pvptiers, subtiers, mcpvp),
                TierTagger.orderLists(true, modern, legacy, others));
    }
}
