package com.tiertests.tiertagger.core;

import com.tiertests.tiertagger.core.model.GameMode;
import com.tiertests.tiertagger.core.model.PlayerProfile;
import com.tiertests.tiertagger.core.model.Ranking;
import com.tiertests.tiertagger.core.model.Strings;
import com.tiertests.tiertagger.core.model.Tier;
import com.tiertests.tiertagger.core.source.TierList;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.Iterator;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executor;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Supplier;

/**
 * Per-list profile cache that fetches lazily, serves stale data while it refreshes, backs off on errors,
 * and optionally persists entries to a bounded disk cache for instant stale-while-revalidate startup.
 *
 * {@link #entry} is cheap enough to call every frame: it never blocks and only queues a background request
 * when the cached value is missing or due. Interactive lookups run on a dedicated executor so crowded lobbies
 * never starve user-initiated HUD or search calls.
 */
public final class ProfileStore {
    static final long FRESH_MS = 10 * 60_000L;
    static final long MISSING_RETRY_MS = 15 * 60_000L;
    static final long ERROR_BACKOFF_MS = 15_000L;
    static final long MAX_ERROR_BACKOFF_MS = 5 * 60_000L;
    static final long IDLE_EVICT_MS = 20 * 60_000L;
    private static final long LAST_ACCESS_THROTTLE_MS = 5_000L;
    private static final long USERNAME_INDEX_TTL_MS = 60 * 60_000L;
    private static final int MAX_MEMORY_ENTRIES_PER_LIST = 1000;
    private static final int MAX_USERNAME_INDEX = 2000;
    /** How long a finished name search (see {@link #searchByName}) may stand in for a profile fetch. */
    static final long NAME_SEARCH_REUSE_MS = 30_000L;
    private static final long PEAK_FLIGHT_REUSE_MS = 60_000L;

    private final Executor backgroundExecutor;
    private final Executor interactiveExecutor;
    private final DiskCache diskCache;
    private final ConcurrentHashMap<String, ConcurrentHashMap<UUID, Entry>> lists =
            new ConcurrentHashMap<String, ConcurrentHashMap<UUID, Entry>>();
    private final ConcurrentHashMap<String, NameHint> usernameIndex =
            new ConcurrentHashMap<String, NameHint>();
    private final ConcurrentHashMap<String, NameSearch> nameSearches = new ConcurrentHashMap<String, NameSearch>();
    private final ConcurrentHashMap<String, PeakFlight> peakFlights = new ConcurrentHashMap<String, PeakFlight>();
    private final AtomicLong cacheHits = new AtomicLong();
    private final AtomicLong cacheMisses = new AtomicLong();

    public ProfileStore(Executor executor) {
        this(executor, executor, null);
    }

    public ProfileStore(Executor backgroundExecutor, Executor interactiveExecutor, DiskCache diskCache) {
        this.backgroundExecutor = backgroundExecutor;
        this.interactiveExecutor = interactiveExecutor != null ? interactiveExecutor : backgroundExecutor;
        this.diskCache = diskCache;
        if (diskCache != null) {
            loadFromDisk(diskCache);
            diskCache.bindProfilesSupplier(new Supplier<List<DiskCache.CachedProfile>>() {
                @Override
                public List<DiskCache.CachedProfile> get() {
                    return snapshotForDisk();
                }
            });
        }
    }

    private void loadFromDisk(DiskCache cache) {
        long now = System.currentTimeMillis();
        for (DiskCache.CachedProfile rec : cache.loadProfiles()) {
            Entry entry = slotById(rec.listId, rec.uuid);
            entry.fetchedAt = rec.fetchedAt;
            entry.lastAccess = now;
            if (rec.missing) {
                entry.status = Status.MISSING;
                entry.nextFetchAt = rec.fetchedAt + MISSING_RETRY_MS;
            } else if (rec.profile != null) {
                entry.status = Status.FOUND;
                entry.profile = rec.profile;
                entry.name = rec.profile.name();
                entry.nextFetchAt = rec.fetchedAt + FRESH_MS;
                entry.stamp = 1;
                indexUsername(rec.uuid, rec.profile.name());
            }
        }
    }

    /** Cache entry for the player, queueing a background fetch when needed. Never blocks. */
    public Entry entry(TierList list, UUID uuid, String name) {
        Entry entry = slot(list, uuid);
        long now = System.currentTimeMillis();
        if (now - entry.lastAccess >= LAST_ACCESS_THROTTLE_MS) {
            entry.lastAccess = now;
        }
        if (name != null) {
            if (!name.equals(entry.name)) {
                entry.name = name;
                indexUsername(uuid, name);
            }
        }
        if (entry.inflight == null && now >= entry.nextFetchAt && (entry.name != null || !list.requiresName())) {
            cacheMisses.incrementAndGet();
            fetch(list, uuid, entry, backgroundExecutor);
        } else if (entry.status == Status.FOUND) {
            cacheHits.incrementAndGet();
        }
        return entry;
    }

    /** Read-only cache lookup. Never allocates an entry or queues a fetch. */
    public Entry peek(TierList list, UUID uuid) {
        if (list == null || uuid == null) return null;
        ConcurrentHashMap<UUID, Entry> entries = lists.get(list.id());
        return entries == null ? null : entries.get(uuid);
    }

    /** True while the player's last fetch on this list failed and its retry backoff has not passed yet. */
    public boolean inErrorBackoff(TierList list, UUID uuid) {
        Entry entry = peek(list, uuid);
        return entry != null && entry.inflight == null && entry.failures > 0
                && System.currentTimeMillis() < entry.nextFetchAt;
    }

    /** Current (possibly stale) profile, or null. Same side effects as {@link #entry}. */
    public PlayerProfile get(TierList list, UUID uuid, String name) {
        return entry(list, uuid, name).profile;
    }

    /** Fetches now on the interactive executor unless a fetch is already running or the cached value is still fresh. */
    public CompletableFuture<PlayerProfile> request(TierList list, UUID uuid, String name) {
        Entry entry = slot(list, uuid);
        long now = System.currentTimeMillis();
        entry.lastAccess = now;
        if (name != null) {
            entry.name = name;
            indexUsername(uuid, name);
        }
        CompletableFuture<PlayerProfile> running = entry.inflight;
        if (running != null) return running;
        if (entry.status == Status.FOUND && now < entry.fetchedAt + FRESH_MS
                || entry.status == Status.MISSING && now < entry.nextFetchAt) {
            cacheHits.incrementAndGet();
            return CompletableFuture.completedFuture(entry.profile);
        }
        cacheMisses.incrementAndGet();
        return fetch(list, uuid, entry, interactiveExecutor);
    }

    /**
     * Fetches missing peak tiers in parallel on the interactive executor for lists with separate peak endpoints.
     * Returns an immediately completed future if no peak calls are needed.
     */
    public CompletableFuture<PlayerProfile> hydratePeaks(final TierList list, final UUID uuid, final PlayerProfile profile) {
        if (profile == null || profile.isEmpty() || !list.hasSeparatePeaks()) {
            return CompletableFuture.completedFuture(profile);
        }
        // Single-flight: a search joining a prefetch (or a second lookup of the same base profile) shares the
        // peak requests, also for a short while after they finished.
        String key = list.id() + '/' + uuid;
        PeakFlight running = peakFlights.get(key);
        if (running != null && running.base == profile) return running.future;
        final CompletableFuture<PlayerProfile> result = new CompletableFuture<PlayerProfile>();
        PeakFlight flight = new PeakFlight(profile, result, System.currentTimeMillis());
        boolean claimed = running == null ? peakFlights.putIfAbsent(key, flight) == null
                : peakFlights.replace(key, running, flight);
        if (!claimed) {
            PeakFlight other = peakFlights.get(key);
            if (other != null && other.base == profile) return other.future;
        }
        startPeaks(list, uuid, profile).whenComplete((detailed, error) -> {
            if (error != null) result.completeExceptionally(error);
            else result.complete(detailed);
        });
        return result;
    }

    private CompletableFuture<PlayerProfile> startPeaks(final TierList list, final UUID uuid, final PlayerProfile profile) {
        final List<GameMode> modes = new ArrayList<GameMode>();
        final List<CompletableFuture<Tier>> peaks = new ArrayList<CompletableFuture<Tier>>();
        for (Map.Entry<GameMode, Ranking> ranking : profile.rankings().entrySet()) {
            if (ranking.getValue().peak() != null) continue;
            final GameMode mode = ranking.getKey();
            modes.add(mode);
            peaks.add(CompletableFuture.supplyAsync(() -> {
                try {
                    return list.fetchPeak(profile, mode);
                } catch (Exception e) {
                    Log.debug("Peak lookup failed for " + mode.id() + ": " + e.getMessage());
                    return null;
                }
            }, interactiveExecutor));
        }
        if (modes.isEmpty()) return CompletableFuture.completedFuture(profile);
        return CompletableFuture.allOf(peaks.toArray(new CompletableFuture[0])).thenApply(ignored -> {
            boolean anyAdded = false;
            PlayerProfile.Builder builder = profile.toBuilder();
            for (int i = 0; i < modes.size(); i++) {
                Tier peak = peaks.get(i).join();
                if (peak != null) {
                    builder.ranking(modes.get(i), profile.ranking(modes.get(i)).withPeak(peak));
                    anyAdded = true;
                }
            }
            if (!anyAdded) return profile;
            PlayerProfile detailed = builder.build();
            Entry entry = slot(list, uuid);
            if (entry.profile == profile) {
                entry.update(detailed);
                if (diskCache != null) diskCache.markProfilesDirty();
            }
            return detailed;
        });
    }

    /** Like {@link #request} and then fills in peak tiers for lists that report them separately. */
    public CompletableFuture<PlayerProfile> requestDetailed(final TierList list, final UUID uuid, String name) {
        return request(list, uuid, name).thenCompose(profile -> hydratePeaks(list, uuid, profile));
    }

    /**
     * Starts (or joins) a name search on a list that looks players up by name ({@link TierList#requiresName()}),
     * before the player's UUID is known. A later {@link #request} for the same list and name adopts the result
     * instead of sending its own request, as long as the search is running or finished in the last
     * {@link #NAME_SEARCH_REUSE_MS} ms. Never blocks; completes with null for lists that cannot search by name.
     */
    public CompletableFuture<List<PlayerProfile>> searchByName(final TierList list, final String name) {
        if (list == null || !list.requiresName() || !Strings.isValidUsername(name)) {
            return CompletableFuture.completedFuture(null);
        }
        final String key = nameSearchKey(list, name);
        for (int attempt = 0; attempt < 3; attempt++) {
            NameSearch existing = nameSearches.get(key);
            if (existing != null && existing.usable(System.currentTimeMillis())) return existing.future;
            final NameSearch created = new NameSearch(System.currentTimeMillis());
            boolean claimed = existing == null ? nameSearches.putIfAbsent(key, created) == null
                    : nameSearches.replace(key, existing, created);
            if (!claimed) continue;
            try {
                interactiveExecutor.execute(() -> {
                    try {
                        created.future.complete(list.searchByName(name));
                    } catch (Throwable e) {
                        Log.debug(list.displayName() + " name search failed for " + name + ": " + e.getMessage());
                        created.future.completeExceptionally(e);
                    }
                });
            } catch (RuntimeException rejected) {
                nameSearches.remove(key, created);
                created.future.completeExceptionally(rejected);
            }
            return created.future;
        }
        return CompletableFuture.completedFuture(null);
    }

    private NameSearch usableNameSearch(TierList list, String name) {
        if (!list.requiresName() || name == null) return null;
        NameSearch search = nameSearches.get(nameSearchKey(list, name));
        return search != null && search.usable(System.currentTimeMillis()) ? search : null;
    }

    private static String nameSearchKey(TierList list, String name) {
        return list.id() + '\n' + name.toLowerCase(Locale.ROOT);
    }

    /**
     * Case-insensitive lookup in the local online-UUID username index populated from cached profiles
     * and online player nametags. Never blocks; returns null on miss.
     */
    public NameHint findByUsername(String username) {
        if (username == null || username.isEmpty()) return null;
        NameHint hint = usernameIndex.get(username.toLowerCase(Locale.ROOT));
        if (hint == null) return null;
        if (System.currentTimeMillis() - hint.updatedAt > USERNAME_INDEX_TTL_MS) {
            usernameIndex.remove(username.toLowerCase(Locale.ROOT), hint);
            return null;
        }
        return hint;
    }

    /**
     * Re-keys cached profiles of a list onto its freshly loaded gamemodes, so profiles parsed before the gamemode
     * list arrived get the right titles and colors. Call after the list's gamemodes were (re)loaded.
     */
    public void remapModes(TierList list) {
        ConcurrentHashMap<UUID, Entry> entries = lists.get(list.id());
        if (entries == null) return;
        boolean changed = false;
        for (Entry entry : entries.values()) {
            PlayerProfile profile = entry.profile;
            if (profile == null) continue;
            PlayerProfile remapped = list.withKnownModes(profile);
            if (remapped != profile) {
                entry.update(remapped);
                changed = true;
            }
        }
        if (changed && diskCache != null) diskCache.markProfilesDirty();
    }

    /** Drops players nobody asked about for a while and enforces bounded memory limits. Call about once a minute. */
    public void prune() {
        long now = System.currentTimeMillis();
        long cutoff = now - IDLE_EVICT_MS;
        for (ConcurrentHashMap<UUID, Entry> entries : lists.values()) {
            Iterator<Entry> it = entries.values().iterator();
            while (it.hasNext()) {
                Entry entry = it.next();
                if (entry.inflight == null && entry.lastAccess < cutoff) it.remove();
            }
            if (entries.size() > MAX_MEMORY_ENTRIES_PER_LIST) {
                evictOldest(entries, entries.size() - MAX_MEMORY_ENTRIES_PER_LIST);
            }
        }
        Iterator<PeakFlight> flights = peakFlights.values().iterator();
        while (flights.hasNext()) {
            PeakFlight flight = flights.next();
            if (flight.future.isDone() && now - flight.startedAt > PEAK_FLIGHT_REUSE_MS) flights.remove();
        }
        Iterator<NameSearch> searches = nameSearches.values().iterator();
        while (searches.hasNext()) {
            if (!searches.next().usable(now)) searches.remove();
        }
        long nameCutoff = now - USERNAME_INDEX_TTL_MS;
        Iterator<Map.Entry<String, NameHint>> nameIt = usernameIndex.entrySet().iterator();
        while (nameIt.hasNext()) {
            if (nameIt.next().getValue().updatedAt < nameCutoff) nameIt.remove();
        }
        if (usernameIndex.size() > MAX_USERNAME_INDEX) {
            int toDrop = usernameIndex.size() - MAX_USERNAME_INDEX;
            Iterator<String> keys = usernameIndex.keySet().iterator();
            while (keys.hasNext() && toDrop > 0) {
                keys.next();
                keys.remove();
                toDrop--;
            }
        }
    }

    private static void evictOldest(ConcurrentHashMap<UUID, Entry> entries, int toRemove) {
        List<Map.Entry<UUID, Entry>> snapshot = new ArrayList<Map.Entry<UUID, Entry>>(entries.entrySet());
        Collections.sort(snapshot, new Comparator<Map.Entry<UUID, Entry>>() {
            @Override
            public int compare(Map.Entry<UUID, Entry> a, Map.Entry<UUID, Entry> b) {
                return Long.compare(a.getValue().lastAccess, b.getValue().lastAccess);
            }
        });
        int removed = 0;
        for (Map.Entry<UUID, Entry> item : snapshot) {
            if (removed >= toRemove) break;
            if (item.getValue().inflight == null && entries.remove(item.getKey(), item.getValue())) {
                removed++;
            }
        }
    }

    public void clear() {
        lists.clear();
        usernameIndex.clear();
        nameSearches.clear();
        peakFlights.clear();
    }

    /** Lightweight snapshot of cache occupancy and hit/miss counts. */
    public CacheStats stats() {
        int count = 0;
        for (ConcurrentHashMap<UUID, Entry> entries : lists.values()) {
            count += entries.size();
        }
        return new CacheStats(count, usernameIndex.size(), cacheHits.get(), cacheMisses.get());
    }

    List<DiskCache.CachedProfile> snapshotForDisk() {
        List<DiskCache.CachedProfile> out = new ArrayList<DiskCache.CachedProfile>();
        for (Map.Entry<String, ConcurrentHashMap<UUID, Entry>> listEntry : lists.entrySet()) {
            String listId = listEntry.getKey();
            for (Map.Entry<UUID, Entry> item : listEntry.getValue().entrySet()) {
                Entry entry = item.getValue();
                if (entry.status == Status.FOUND && entry.profile != null) {
                    out.add(new DiskCache.CachedProfile(listId, item.getKey(), entry.fetchedAt, entry.lastAccess, false, entry.profile));
                } else if (entry.status == Status.MISSING && entry.fetchedAt > 0L) {
                    out.add(new DiskCache.CachedProfile(listId, item.getKey(), entry.fetchedAt, entry.lastAccess, true, null));
                }
            }
        }
        return out;
    }

    private void indexUsername(UUID uuid, String name) {
        if (uuid == null || uuid.version() != 4 || !Strings.isValidUsername(name)) return;
        usernameIndex.put(name.toLowerCase(Locale.ROOT), new NameHint(uuid, name, System.currentTimeMillis()));
    }

    private Entry slot(TierList list, UUID uuid) {
        return slotById(list.id(), uuid);
    }

    private Entry slotById(String listId, UUID uuid) {
        ConcurrentHashMap<UUID, Entry> entries = lists.get(listId);
        if (entries == null) {
            entries = new ConcurrentHashMap<UUID, Entry>();
            ConcurrentHashMap<UUID, Entry> existing = lists.putIfAbsent(listId, entries);
            if (existing != null) entries = existing;
        }
        Entry entry = entries.get(uuid);
        if (entry == null) {
            entry = new Entry();
            Entry existing = entries.putIfAbsent(uuid, entry);
            if (existing != null) entry = existing;
        }
        return entry;
    }

    private CompletableFuture<PlayerProfile> fetch(final TierList list, final UUID uuid, final Entry entry, Executor targetExecutor) {
        final CompletableFuture<PlayerProfile> future;
        synchronized (entry) {
            if (entry.inflight != null) return entry.inflight;
            future = new CompletableFuture<PlayerProfile>();
            entry.inflight = future;
        }
        final String name = entry.name;
        NameSearch search = usableNameSearch(list, name);
        if (search != null) {
            // A name search started before the UUID was known (speculative prefetch or a search racing the
            // Mojang lookup) already covers this player: adopt it instead of sending the same request again.
            search.future.whenComplete((results, error) -> {
                if (error != null) finishFailed(list, uuid, entry, future, error);
                else finish(list, uuid, entry, future, TierList.matchByName(results, uuid, name));
            });
            return future;
        }
        try {
            targetExecutor.execute(() -> {
                PlayerProfile profile;
                try {
                    profile = list.fetchProfile(uuid, name);
                } catch (Throwable e) {
                    finishFailed(list, uuid, entry, future, e);
                    return;
                }
                finish(list, uuid, entry, future, profile);
            });
        } catch (RuntimeException rejected) {
            entry.inflight = null;
            future.complete(entry.profile);
        }
        return future;
    }

    private void finish(TierList list, UUID uuid, Entry entry, CompletableFuture<PlayerProfile> future, PlayerProfile profile) {
        try {
            entry.complete(profile);
            if (profile != null && profile.name() != null) {
                indexUsername(uuid, profile.name());
            }
            if (diskCache != null) diskCache.markProfilesDirty();
        } finally {
            entry.inflight = null;
            future.complete(profile);
        }
    }

    private void finishFailed(TierList list, UUID uuid, Entry entry, CompletableFuture<PlayerProfile> future, Throwable error) {
        Log.debug(list.displayName() + " lookup failed for " + uuid + ": " + error.getMessage());
        try {
            entry.fail();
        } finally {
            entry.inflight = null;
            future.complete(entry.profile);
        }
    }

    /** A name search on a by-name list; reusable while running and for a short while after it succeeded. */
    private static final class NameSearch {
        final long startedAt;
        final CompletableFuture<List<PlayerProfile>> future = new CompletableFuture<List<PlayerProfile>>();

        NameSearch(long startedAt) {
            this.startedAt = startedAt;
        }

        boolean usable(long now) {
            if (!future.isDone()) return true;
            return !future.isCompletedExceptionally() && now - startedAt < NAME_SEARCH_REUSE_MS;
        }
    }

    /** Peak requests running for one player on one list, keyed to the base profile they extend. */
    private static final class PeakFlight {
        final PlayerProfile base;
        final CompletableFuture<PlayerProfile> future;
        final long startedAt;

        PeakFlight(PlayerProfile base, CompletableFuture<PlayerProfile> future, long startedAt) {
            this.base = base;
            this.future = future;
            this.startedAt = startedAt;
        }
    }

    enum Status { NEW, FOUND, MISSING, FAILED }

    /** Known online UUID associated with a username in the local cache. */
    public static final class NameHint {
        private final UUID uuid;
        private final String name;
        final long updatedAt;

        NameHint(UUID uuid, String name, long updatedAt) {
            this.uuid = uuid;
            this.name = name;
            this.updatedAt = updatedAt;
        }

        public UUID uuid() {
            return uuid;
        }

        public String name() {
            return name;
        }
    }

    /** Diagnostic cache counters. */
    public static final class CacheStats {
        private final int cachedEntries;
        private final int indexedUsernames;
        private final long hits;
        private final long misses;

        CacheStats(int cachedEntries, int indexedUsernames, long hits, long misses) {
            this.cachedEntries = cachedEntries;
            this.indexedUsernames = indexedUsernames;
            this.hits = hits;
            this.misses = misses;
        }

        public int cachedEntries() {
            return cachedEntries;
        }

        public int indexedUsernames() {
            return indexedUsernames;
        }

        public long hits() {
            return hits;
        }

        public long misses() {
            return misses;
        }
    }

    /** Cached state for one player on one list. */
    public static final class Entry {
        volatile PlayerProfile profile;
        volatile Status status = Status.NEW;
        volatile long fetchedAt;
        volatile long nextFetchAt;
        volatile long lastAccess;
        volatile int failures;
        volatile int stamp;
        volatile String name;
        volatile CompletableFuture<PlayerProfile> inflight;

        public PlayerProfile profile() {
            return profile;
        }

        /** Changes whenever the cached profile does; lets render caches skip rebuilding. */
        public int stamp() {
            return stamp;
        }

        public boolean isLoading() {
            return inflight != null;
        }

        /** True once a lookup finished, whether or not the player was found. */
        public boolean isResolved() {
            return status == Status.FOUND || status == Status.MISSING;
        }

        /** True when this entry has a cached profile that is still within the fresh TTL. */
        public boolean isFresh() {
            return status == Status.FOUND && System.currentTimeMillis() < fetchedAt + FRESH_MS;
        }

        /** True when this entry is confirmed missing and its negative retry window has not expired. */
        public boolean isCachedMissing() {
            return status == Status.MISSING && System.currentTimeMillis() < nextFetchAt;
        }

        void complete(PlayerProfile result) {
            long now = System.currentTimeMillis();
            fetchedAt = now;
            failures = 0;
            status = result != null ? Status.FOUND : Status.MISSING;
            nextFetchAt = now + (result != null ? FRESH_MS : MISSING_RETRY_MS);
            update(result);
        }

        void fail() {
            int attempt = Math.min(failures, 5);
            failures = attempt + 1;
            if (status == Status.NEW) status = Status.FAILED;
            nextFetchAt = System.currentTimeMillis() + Math.min(MAX_ERROR_BACKOFF_MS, ERROR_BACKOFF_MS << attempt);
        }

        void update(PlayerProfile result) {
            profile = result;
            stamp++;
        }
    }
}
