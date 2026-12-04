package com.tiertests.tiertagger.core.source;

import com.tiertests.tiertagger.core.model.GameMode;
import com.tiertests.tiertagger.core.model.PlayerProfile;
import com.tiertests.tiertagger.core.net.Http;
import com.tiertests.tiertagger.core.net.HttpTransport;
import org.junit.jupiter.api.Test;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ModesLoadingTest {
    private static final UUID PLAYER = UUID.fromString("4245d301-d6e8-4268-bc4c-dc88270e0fcb");
    private static final String MODES = "{\"success\":true,\"data\":[{\"name\":\"SWORD\",\"beautifiedName\":\"Sword\",\"colorHex\":\"#ff0000\"}]}";
    private static final String PROFILE = "{\"success\":true,\"data\":["
            + "{\"user\":{\"username\":\"Speedy\",\"discordId\":\"42\",\"region\":\"EU\"},\"tier\":\"HT2\",\"retired\":false,"
            + "\"gamemode\":{\"name\":\"SWORD\",\"version\":\"MODERN\"}},"
            + "{\"user\":{\"username\":\"Speedy\",\"discordId\":\"42\"},\"tier\":\"LT3\",\"retired\":false,"
            + "\"gamemode\":{\"name\":\"BRANDNEW\",\"version\":\"MODERN\"}}]}";

    /** Serves canned bodies by URL; the gamemode list waits on a gate so tests can hold it in flight. */
    private static final class FakeTransport implements HttpTransport {
        final CountDownLatch modesGate = new CountDownLatch(1);
        final CountDownLatch profileRequested = new CountDownLatch(1);
        final AtomicInteger modeRequests = new AtomicInteger();
        final CopyOnWriteArrayList<String> order = new CopyOnWriteArrayList<String>();

        @Override
        public String name() {
            return "fake";
        }

        @Override
        public Exchange execute(Request request) throws IOException {
            String url = request.url();
            final String body;
            if (url.contains("/gamemodes/")) {
                modeRequests.incrementAndGet();
                order.add("modes-start");
                try {
                    modesGate.await(5, TimeUnit.SECONDS);
                } catch (InterruptedException e) {
                    throw new IOException(e);
                }
                order.add("modes-end");
                body = MODES;
            } else {
                order.add("profile");
                profileRequested.countDown();
                body = PROFILE;
            }
            return new Exchange() {
                @Override public int code() { return 200; }
                @Override public String header(String name) { return null; }
                @Override public long contentLength() { return -1; }
                @Override public InputStream body() { return new ByteArrayInputStream(body.getBytes(StandardCharsets.UTF_8)); }
                @Override public void close() { }
            };
        }
    }

    private static TierTestsList list(FakeTransport transport) {
        Http http = new Http("test");
        http.setTransport(transport);
        return new TierTestsList(TierTestsList.Edition.MODERN, http);
    }

    @Test
    void concurrentModeLoadsShareOneRequest() throws Exception {
        final FakeTransport transport = new FakeTransport();
        final TierTestsList list = list(transport);

        CompletableFuture<Boolean> refresh = CompletableFuture.supplyAsync(list::refreshModes);
        CompletableFuture<Integer> load = CompletableFuture.supplyAsync(() -> list.loadModes().size());
        CompletableFuture<Boolean> async = list.loadModesAsync();
        Thread.sleep(200);
        assertTrue(list.modesLoading());
        assertFalse(load.isDone(), "loadModes must wait for the running fetch, not return early");

        transport.modesGate.countDown();
        assertTrue(refresh.get(3, TimeUnit.SECONDS));
        assertEquals(1, load.get(3, TimeUnit.SECONDS).intValue());
        assertTrue(async.get(3, TimeUnit.SECONDS));
        assertEquals(1, transport.modeRequests.get(), "One gamemode request for all concurrent callers");
        assertFalse(list.modesLoading());

        // Loaded: later loads are free.
        assertEquals(1, list.loadModes().size());
        assertEquals(1, transport.modeRequests.get());
    }

    @Test
    void profileRequestIsNotQueuedBehindModeList() throws Exception {
        final FakeTransport transport = new FakeTransport();
        final TierTestsList list = list(transport);

        CompletableFuture<PlayerProfile> profile = CompletableFuture.supplyAsync(() -> {
            try {
                return list.fetchProfile(PLAYER, "Speedy");
            } catch (IOException e) {
                throw new RuntimeException(e);
            }
        });
        assertTrue(transport.profileRequested.await(2, TimeUnit.SECONDS),
                "The profile request must go out while the gamemode list is still loading");
        assertFalse(profile.isDone(), "Parsing waits for the gamemodes so titles and colors are right");
        assertFalse(transport.order.contains("modes-end"));

        transport.modesGate.countDown();
        PlayerProfile result = profile.get(3, TimeUnit.SECONDS);
        assertNotNull(result);
        GameMode sword = list.findMode("SWORD");
        assertNotNull(sword);
        assertEquals("Sword", result.best().getKey().title());
        // A gamemode the list added after its mode list was loaded still shows up.
        assertNotNull(result.ranking(new GameMode("BRANDNEW", null)));
        assertEquals(1, transport.modeRequests.get());
    }

    @Test
    void profilesParsedBeforeModesGetKnownModesLater() {
        final GameMode known = new GameMode("sword", "Sword Duels", 0x123456);
        TierList list = new TierList("l", "L", (char) 0, new Http("test")) {
            @Override
            protected java.util.List<GameMode> fetchModes() {
                return java.util.Collections.singletonList(known);
            }

            @Override
            public PlayerProfile fetchProfile(UUID uuid, String name) {
                return null;
            }
        };
        PlayerProfile early = PlayerProfile.builder(PLAYER).name("Speedy")
                .ranking(new GameMode("sword", null), new com.tiertests.tiertagger.core.model.Ranking(
                        com.tiertests.tiertagger.core.model.Tier.HT2, null, false)).build();
        assertTrue(early == list.withKnownModes(early), "Nothing to do before modes load");

        final AtomicInteger notified = new AtomicInteger();
        list.onModesLoaded(notified::incrementAndGet);
        list.loadModes();
        assertEquals(1, notified.get());

        PlayerProfile fixed = list.withKnownModes(early);
        assertEquals("Sword Duels", fixed.best().getKey().title());
        assertEquals(0x123456, fixed.best().getKey().color());
        assertEquals("Speedy", fixed.name());
        assertTrue(fixed == list.withKnownModes(fixed), "Already up to date");
    }
}
