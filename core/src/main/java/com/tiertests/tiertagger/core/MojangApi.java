package com.tiertests.tiertagger.core;

import com.google.gson.JsonObject;
import com.tiertests.tiertagger.core.model.Strings;
import com.tiertests.tiertagger.core.net.Http;
import com.tiertests.tiertagger.core.net.Json;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutionException;
import java.util.function.Supplier;

/**
 * Username to UUID lookups with 1h positive cache (persisted to disk when configured),
 * 2-minute negative cache for non-existent usernames, and single-flight deduplication.
 */
final class MojangApi {
    static final long TTL_MS = 60 * 60_000L;
    static final long NEGATIVE_TTL_MS = 2 * 60_000L;
    private static final int MAX_CACHE_ENTRIES = 1000;

    static final class Account {
        final UUID uuid;
        final String name;
        final long expiresAt;

        Account(UUID uuid, String name) {
            this(uuid, name, System.currentTimeMillis() + TTL_MS);
        }

        Account(UUID uuid, String name, long expiresAt) {
            this.uuid = uuid;
            this.name = name;
            this.expiresAt = expiresAt;
        }
    }

    /** Outcome of a remote username lookup so we only negative-cache confirmed 404/204 misses. */
    static final class FetchResult {
        final Account account;
        final boolean definitelyMissing;

        private FetchResult(Account account, boolean definitelyMissing) {
            this.account = account;
            this.definitelyMissing = definitelyMissing;
        }

        static FetchResult found(Account account) {
            return new FetchResult(account, false);
        }

        static FetchResult missing() {
            return new FetchResult(null, true);
        }

        static FetchResult unknown() {
            return new FetchResult(null, false);
        }
    }

    interface Fetcher {
        FetchResult fetch(String username) throws IOException;
    }

    private static final class CacheEntry {
        final Account account; // null for negative cache entry
        final long expiresAt;

        CacheEntry(Account account, long expiresAt) {
            this.account = account;
            this.expiresAt = expiresAt;
        }

        boolean expired(long now) {
            return now >= expiresAt;
        }
    }

    private final Fetcher fetcher;
    private final DiskCache diskCache;
    private final ConcurrentHashMap<String, CacheEntry> cache = new ConcurrentHashMap<String, CacheEntry>();
    private final ConcurrentHashMap<String, CompletableFuture<Account>> inflight =
            new ConcurrentHashMap<String, CompletableFuture<Account>>();

    MojangApi(Http http) {
        this(http, null);
    }

    MojangApi(final Http http, DiskCache diskCache) {
        this(new Fetcher() {
            @Override
            public FetchResult fetch(String username) throws IOException {
                return fetchRemote(http, username);
            }
        }, diskCache);
    }

    MojangApi(Fetcher fetcher, DiskCache diskCache) {
        this.fetcher = fetcher;
        this.diskCache = diskCache;
        if (diskCache != null) {
            for (Account account : diskCache.loadMojang()) {
                String key = account.name.toLowerCase(Locale.ROOT);
                cache.put(key, new CacheEntry(account, account.expiresAt));
            }
            diskCache.bindMojangSupplier(new Supplier<List<Account>>() {
                @Override
                public List<Account> get() {
                    return snapshotForDisk();
                }
            });
        }
    }

    /** Returns an unexpired cached account without doing I/O, or null on miss or negative cache. */
    Account peekCached(String username) {
        if (username == null) return null;
        CacheEntry entry = cache.get(username.toLowerCase(Locale.ROOT));
        if (entry == null || entry.expired(System.currentTimeMillis())) return null;
        return entry.account;
    }

    /** True when the username was recently confirmed non-existent (404/204). */
    boolean isNegativelyCached(String username) {
        if (username == null) return false;
        CacheEntry entry = cache.get(username.toLowerCase(Locale.ROOT));
        return entry != null && entry.account == null && !entry.expired(System.currentTimeMillis());
    }

    /** Seeds a known online account mapping into the cache (e.g. from a verified profile). */
    void seed(UUID uuid, String name) {
        if (uuid == null || name == null || name.isEmpty()) return;
        String key = name.toLowerCase(Locale.ROOT);
        long now = System.currentTimeMillis();
        CacheEntry existing = cache.get(key);
        if (existing != null && existing.account != null && !existing.expired(now)
                && existing.account.uuid.equals(uuid)) {
            return;
        }
        Account account = new Account(uuid, name, now + TTL_MS);
        cache.put(key, new CacheEntry(account, account.expiresAt));
        if (diskCache != null) diskCache.markMojangDirty();
    }

    /**
     * The account for a username, or null if it does not exist. Blocking.
     * Concurrent calls for the same username coalesce onto one in-flight request.
     */
    Account resolve(String username) throws IOException {
        if (username == null || username.isEmpty()) return null;
        String key = username.toLowerCase(Locale.ROOT);
        long now = System.currentTimeMillis();
        CacheEntry cached = cache.get(key);
        if (cached != null && !cached.expired(now)) {
            return cached.account;
        }

        CompletableFuture<Account> created = new CompletableFuture<Account>();
        CompletableFuture<Account> existing = inflight.putIfAbsent(key, created);
        if (existing != null) {
            return awaitInflight(existing);
        }

        try {
            FetchResult result = fetcher.fetch(username);
            if (result != null && result.account != null) {
                Account account = result.account;
                cache.put(key, new CacheEntry(account, account.expiresAt));
                String canonicalKey = account.name.toLowerCase(Locale.ROOT);
                if (!canonicalKey.equals(key)) {
                    cache.put(canonicalKey, new CacheEntry(account, account.expiresAt));
                }
                if (diskCache != null) diskCache.markMojangDirty();
                created.complete(account);
                return account;
            }
            if (result != null && result.definitelyMissing) {
                cache.put(key, new CacheEntry(null, System.currentTimeMillis() + NEGATIVE_TTL_MS));
            }
            created.complete(null);
            return null;
        } catch (IOException e) {
            created.completeExceptionally(e);
            throw e;
        } catch (RuntimeException e) {
            created.completeExceptionally(e);
            throw e;
        } finally {
            inflight.remove(key, created);
        }
    }

    private static Account awaitInflight(CompletableFuture<Account> future) throws IOException {
        try {
            return future.get();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IOException("Interrupted waiting for username resolution", e);
        } catch (ExecutionException e) {
            Throwable cause = e.getCause();
            if (cause instanceof IOException) throw (IOException) cause;
            if (cause instanceof RuntimeException) throw (RuntimeException) cause;
            throw new IOException("Username resolution failed", cause);
        }
    }

    private static FetchResult fetchRemote(Http http, String username) throws IOException {
        Http.Response response;
        try {
            response = http.get("https://api.minecraftservices.com/minecraft/profile/lookup/name/" + username);
        } catch (Http.RateLimitedException e) {
            // A 429 (or a pause from an earlier one) on one Mojang host must not fail lookups: try the other.
            response = null;
        }
        if (response == null || !response.ok() && !response.notFound() && response.code() != 204) {
            response = http.get("https://api.mojang.com/users/profiles/minecraft/" + username);
        }
        if (response.notFound() || response.code() == 204) {
            return FetchResult.missing();
        }
        if (!response.ok() || response.body().isEmpty()) {
            return FetchResult.unknown();
        }
        JsonObject body = Json.parseObject(response.body());
        UUID uuid = Strings.parseUuid(Json.string(body, "id"));
        if (uuid == null) return FetchResult.unknown();
        String canonical = Json.string(body, "name");
        return FetchResult.found(new Account(uuid, canonical != null ? canonical : username));
    }

    List<Account> snapshotForDisk() {
        long now = System.currentTimeMillis();
        List<Account> list = new ArrayList<Account>();
        for (CacheEntry entry : cache.values()) {
            if (entry.account != null && !entry.expired(now)) {
                list.add(entry.account);
            }
        }
        return list;
    }

    void prune() {
        long now = System.currentTimeMillis();
        Iterator<Map.Entry<String, CacheEntry>> it = cache.entrySet().iterator();
        while (it.hasNext()) {
            if (it.next().getValue().expired(now)) it.remove();
        }
        if (cache.size() > MAX_CACHE_ENTRIES) {
            int toDrop = cache.size() - MAX_CACHE_ENTRIES;
            Iterator<String> keys = cache.keySet().iterator();
            while (keys.hasNext() && toDrop > 0) {
                keys.next();
                keys.remove();
                toDrop--;
            }
        }
    }

    void clear() {
        cache.clear();
    }

    int cacheSize() {
        return cache.size();
    }
}
