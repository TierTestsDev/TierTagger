package com.tiertests.tiertagger.core;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.tiertests.tiertagger.core.config.ConfigStore;
import com.tiertests.tiertagger.core.config.DisplayMode;
import com.tiertests.tiertagger.core.config.TaggerConfig;
import com.tiertests.tiertagger.core.model.Badge;
import com.tiertests.tiertagger.core.model.GameMode;
import com.tiertests.tiertagger.core.model.PlayerProfile;
import com.tiertests.tiertagger.core.model.Ranking;
import com.tiertests.tiertagger.core.model.Strings;
import com.tiertests.tiertagger.core.net.Http;
import com.tiertests.tiertagger.core.net.Json;
import com.tiertests.tiertagger.core.source.McpvpList;
import com.tiertests.tiertagger.core.source.TierList;
import com.tiertests.tiertagger.core.source.TierTestsList;
import com.tiertests.tiertagger.core.source.V2TierList;
import com.tiertests.tiertagger.core.text.Tag;
import com.tiertests.tiertagger.core.text.TagBuilder;
import com.tiertests.tiertagger.core.text.Text;

import java.net.URI;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledThreadPoolExecutor;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Consumer;
import java.util.function.Supplier;

/**
 * Entry point for platforms. Owns the tier lists, the profile cache, the config and the tag cache.
 * Everything here is thread-safe; {@link #tag} is meant to be called from render code every frame.
 */
public final class TierTagger {
    public static final String MODRINTH_SLUG = "tiertests";
    public static final String MODRINTH_URL = "https://modrinth.com/mod/tiertests";
    public static final String SOURCE_URL = "https://github.com/TierTestsDev/TierTagger";
    /** Where the Discord button goes. Fixed: it is no longer overridden by the remote config. */
    public static final String DISCORD_URL = "https://tiertests.com/discord";
    private static final long PRUNE_INTERVAL_MS = 60_000L;
    private static final long TAG_IDLE_MS = 5 * 60_000L;
    private static final long TAG_TOUCH_THROTTLE_MS = 5_000L;
    static final long MODES_REFRESH_MS = 6 * 60 * 60_000L;
    static final int MAX_RECENT_LOOKUPS = 8;
    /** {@link #warmUp()} runs at most this often. */
    static final long WARM_UP_INTERVAL_MS = 20_000L;
    /** Warm-up refreshes a gamemode list (instead of a bare HEAD) once it is older than this. */
    static final long WARM_UP_MODES_REFRESH_MS = 30 * 60_000L;
    /** Typing pause before {@link #prefetchSearch} starts any request. */
    static final long PREFETCH_DEBOUNCE_MS = 150L;
    /** A repeated {@link #prefetchSearch} for the same name within this window is a no-op. */
    static final long PREFETCH_REPEAT_MS = 10_000L;
    private static final String MOJANG_WARM_UP_URL = "https://api.minecraftservices.com/";

    private static volatile TierTagger instance;

    private final Platform platform;
    private final ExecutorService backgroundExecutor;
    private final ExecutorService interactiveExecutor;
    private final ScheduledExecutorService scheduler;
    /** Mojang's API host for {@link #warmUp()}; null in unit tests so they never touch the network. */
    private final String mojangWarmUpUrl;
    private final Http http;
    private final DiskCache diskCache;
    private final List<TierList> lists;
    private final TierTestsList badgeList;
    private final ProfileStore store;
    private final ConfigStore configStore;
    private final TaggerConfig config;
    private final TagBuilder tagBuilder;
    private final Settings settings;
    private final MojangApi mojang;
    private final AtomicInteger revision = new AtomicInteger();
    private final ConcurrentHashMap<UUID, CachedTag> tagCache = new ConcurrentHashMap<UUID, CachedTag>();
    private final Object recentLock = new Object();
    private final List<RecentLookup> recentLookups = new ArrayList<RecentLookup>(MAX_RECENT_LOOKUPS);

    private volatile String latestVersion;
    private volatile long lastPrune = System.currentTimeMillis();
    private final AtomicLong lastWarmUp = new AtomicLong();
    private final AtomicInteger prefetchGeneration = new AtomicInteger();
    private final Object prefetchLock = new Object();
    private String prefetchName;
    private long prefetchAt;

    private TierTagger(Platform platform) {
        this.platform = platform;
        this.interactiveExecutor = newPool("TierTagger-Interactive-", 6, Math.min(Thread.MAX_PRIORITY, Thread.NORM_PRIORITY + 1));
        this.backgroundExecutor = newPool("TierTagger-Background-", 6, Math.max(Thread.MIN_PRIORITY, Thread.NORM_PRIORITY - 1));
        this.scheduler = newScheduler();
        this.mojangWarmUpUrl = MOJANG_WARM_UP_URL;
        this.http = new Http("TierTagger/" + platform.modVersion() + " (" + platform.loader() + " "
                + platform.minecraftVersion() + "; +" + SOURCE_URL + ")");
        http.limit(TierTestsList.HOST, 20, 6.0);
        http.limit("mctiers.net", 15, 5.0);
        http.limit("subtiers.net", 15, 5.0);
        http.limit("pvptiers.com", 12, 4.0);
        http.limit("www.mcpvp.com", 8, 2.5);
        http.limit("api.minecraftservices.com", 6, 2.0);
        http.limit("api.mojang.com", 6, 2.0);

        TierTestsList modern = new TierTestsList(TierTestsList.Edition.MODERN, http);
        TierTestsList legacy = new TierTestsList(TierTestsList.Edition.LEGACY, http);
        this.lists = Collections.unmodifiableList(orderLists(platform.legacyCombat(), modern, legacy,
                Arrays.<TierList>asList(V2TierList.mcTiers(http), V2TierList.pvpTiers(http),
                        V2TierList.subTiers(http), new McpvpList(http))));
        this.badgeList = platform.legacyCombat() ? legacy : modern;

        Path cacheDir = platform.configDir() != null ? platform.configDir().resolve("tiertagger-cache") : null;
        this.diskCache = cacheDir != null ? new DiskCache(cacheDir) : null;
        hydrateModesFromDisk();

        this.store = new ProfileStore(backgroundExecutor, interactiveExecutor, diskCache);
        this.configStore = new ConfigStore(platform.configDir(), badgeList.id());
        this.config = configStore.load();
        this.tagBuilder = new TagBuilder(platform.supportsIconFont());
        this.settings = new Settings(this);
        this.mojang = new MojangApi(http, diskCache);

        resolveAllSlotsFromLoadedModes();
        listenForModes();
    }

    /** Package-private constructor for unit testing with custom lists, executors, and caches. */
    TierTagger(Platform platform, List<TierList> lists, TierTestsList badgeList, MojangApi mojang,
               ExecutorService backgroundExecutor, ExecutorService interactiveExecutor, DiskCache diskCache) {
        this.platform = platform;
        this.backgroundExecutor = backgroundExecutor;
        this.interactiveExecutor = interactiveExecutor;
        this.scheduler = newScheduler();
        this.mojangWarmUpUrl = null;
        this.http = new Http("TierTagger/test");
        this.diskCache = diskCache;
        this.lists = Collections.unmodifiableList(new ArrayList<TierList>(lists));
        this.badgeList = badgeList;
        hydrateModesFromDisk();
        this.store = new ProfileStore(backgroundExecutor, interactiveExecutor, diskCache);
        this.configStore = platform.configDir() != null
                ? new ConfigStore(platform.configDir(), this.lists.get(0).id()) : null;
        this.config = configStore != null ? configStore.load() : defaultConfig(this.lists.get(0).id());
        this.tagBuilder = new TagBuilder(platform.supportsIconFont());
        this.settings = new Settings(this);
        this.mojang = mojang;
        listenForModes();
    }

    /** Whenever a list's gamemodes load (startup, warm-up or a lookup), fix up cached profiles, slots and tags. */
    private void listenForModes() {
        for (int i = 0, n = lists.size(); i < n; i++) {
            final TierList list = lists.get(i);
            list.onModesLoaded(() -> {
                store.remapModes(list);
                onModesUpdated(list);
            });
        }
    }

    /**
     * Display order of the tier lists, used everywhere lists are shown or cycled: both Tier Tests editions first
     * (the one matching the platform's combat first), then {@code others} in the given order.
     */
    static List<TierList> orderLists(boolean legacyCombat, TierList modern, TierList legacy, List<TierList> others) {
        List<TierList> ordered = new ArrayList<TierList>(others.size() + 2);
        ordered.add(legacyCombat ? legacy : modern);
        ordered.add(legacyCombat ? modern : legacy);
        ordered.addAll(others);
        return ordered;
    }

    private static ScheduledExecutorService newScheduler() {
        ScheduledThreadPoolExecutor executor = new ScheduledThreadPoolExecutor(1, new ThreadFactory() {
            @Override
            public Thread newThread(Runnable task) {
                Thread thread = new Thread(task, "TierTagger-Scheduler");
                thread.setDaemon(true);
                return thread;
            }
        });
        executor.setRemoveOnCancelPolicy(true);
        return executor;
    }

    private static TaggerConfig defaultConfig(String primaryListId) {
        TaggerConfig cfg = new TaggerConfig();
        cfg.primary.list = primaryListId;
        return cfg;
    }

    private static ExecutorService newPool(final String prefix, int threads, final int priority) {
        return Executors.newFixedThreadPool(threads, new ThreadFactory() {
            private final AtomicInteger count = new AtomicInteger();

            @Override
            public Thread newThread(Runnable task) {
                Thread thread = new Thread(task, prefix + count.incrementAndGet());
                thread.setDaemon(true);
                thread.setPriority(priority);
                return thread;
            }
        });
    }

    private void hydrateModesFromDisk() {
        if (diskCache == null) return;
        Map<String, DiskCache.CachedModes> cached = diskCache.loadModes();
        for (int i = 0, n = lists.size(); i < n; i++) {
            TierList list = lists.get(i);
            DiskCache.CachedModes entry = cached.get(list.id());
            if (entry != null && !entry.modes.isEmpty()) {
                list.seedModes(entry.modes, entry.loadedAt);
            }
        }
        diskCache.bindModesSupplier(new Supplier<List<TierList>>() {
            @Override
            public List<TierList> get() {
                return lists;
            }
        });
    }

    private void resolveAllSlotsFromLoadedModes() {
        boolean changed = false;
        for (int i = 0, n = lists.size(); i < n; i++) {
            TierList list = lists.get(i);
            if (list.modesLoaded()) {
                changed |= resolveSlot(config.primary, list) | resolveSlot(config.secondary, list);
            }
        }
        if (changed) configChanged();
    }

    public static TierTagger start(Platform platform) {
        TierTagger tagger = new TierTagger(platform);
        instance = tagger;
        tagger.preloadAllModes();
        tagger.warmUp();
        tagger.backgroundExecutor.execute(tagger::checkForUpdate);
        Log.info("Tier Tagger " + platform.modVersion() + " started");
        return tagger;
    }

    /** Preloads or refreshes gamemodes for every tier list in parallel without blocking startup. */
    private void preloadAllModes() {
        long now = System.currentTimeMillis();
        for (int i = 0, n = lists.size(); i < n; i++) {
            final TierList list = lists.get(i);
            boolean stale = !list.modesLoaded() || now - list.modesLoadedAt() >= MODES_REFRESH_MS;
            if (!stale) continue;
            backgroundExecutor.execute(list::refreshModes);
        }
    }

    private void onModesUpdated(TierList list) {
        if (diskCache != null) diskCache.markModesDirty();
        boolean changed = resolveSlot(config.primary, list) | resolveSlot(config.secondary, list);
        if (changed) configChanged();
        else revision.incrementAndGet();
    }

    /** The running instance. Only valid after {@link #start}. */
    public static TierTagger get() {
        return instance;
    }

    public void shutdown() {
        if (diskCache != null) diskCache.close();
        scheduler.shutdownNow();
        interactiveExecutor.shutdownNow();
        backgroundExecutor.shutdownNow();
        try {
            interactiveExecutor.awaitTermination(1, TimeUnit.SECONDS);
            backgroundExecutor.awaitTermination(1, TimeUnit.SECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    public Platform platform() {
        return platform;
    }

    public TaggerConfig config() {
        return config;
    }

    public Settings settings() {
        return settings;
    }

    public ProfileStore store() {
        return store;
    }

    public TagBuilder tagBuilder() {
        return tagBuilder;
    }

    /** Lightweight cache occupancy and hit/miss metrics. */
    public ProfileStore.CacheStats cacheStats() {
        return store.stats();
    }

    /** Incremented on every settings change. */
    public int revision() {
        return revision.get();
    }

    public void configChanged() {
        revision.incrementAndGet();
        if (configStore == null) return;
        final TaggerConfig snapshot = config;
        backgroundExecutor.execute(() -> configStore.save(snapshot));
    }

    public List<TierList> lists() {
        return lists;
    }

    public TierList list(String id) {
        for (int i = 0, n = lists.size(); i < n; i++) {
            TierList list = lists.get(i);
            if (list.id().equals(id)) return list;
        }
        return lists.get(0);
    }

    public TierList primaryList() {
        return list(config.primary.list);
    }

    public TierList secondaryList() {
        return list(config.secondary.list);
    }

    /** The slot's gamemode, falling back to the first gamemode once the list has loaded. */
    public GameMode selectedMode(TaggerConfig.Slot slot) {
        TierList list = list(slot.list);
        GameMode mode = list.findMode(slot.mode);
        if (mode != null) return mode;
        List<GameMode> modes = list.modes();
        return modes.isEmpty() ? null : modes.get(0);
    }

    /** Loads a list's gamemodes in the background and fixes up slots saved by older versions. */
    void loadModes(final TierList list) {
        if (list.modesLoaded()) return;
        backgroundExecutor.execute(list::refreshModes);
    }

    private static boolean resolveSlot(TaggerConfig.Slot slot, TierList list) {
        if (!list.id().equals(slot.list) || slot.mode == null || list.findMode(slot.mode) != null) return false;
        for (GameMode mode : list.modes()) {
            if (mode.title().equalsIgnoreCase(slot.mode)) {
                slot.mode = mode.id();
                return true;
            }
        }
        if (slot.mode.startsWith("#")) {
            List<String> ids = new ArrayList<String>();
            for (GameMode mode : list.modes()) ids.add(mode.id());
            Collections.sort(ids);
            try {
                int index = Integer.parseInt(slot.mode.substring(1));
                slot.mode = index >= 0 && index < ids.size() ? ids.get(index) : null;
            } catch (NumberFormatException e) {
                slot.mode = null;
            }
            return true;
        }
        return false;
    }

    /**
     * The tag for a player, or null when there is nothing to show yet. Never blocks and performs zero
     * heap allocations on cache hits: missing data is fetched in the background and shows up on a later call.
     * @param compact icon and tier only, for the tab list
     */
    public Tag tag(UUID uuid, String name, boolean compact) {
        TaggerConfig cfg = config;
        TierList primaryList = list(cfg.primary.list);
        ProfileStore.Entry primary = store.entry(primaryList, uuid, name);
        TierList secondaryList = cfg.secondary.enabled ? list(cfg.secondary.list) : null;
        ProfileStore.Entry secondary = secondaryList != null ? store.entry(secondaryList, uuid, name) : null;
        ProfileStore.Entry badge = cfg.showBadge && badgeList != null && !isTierTests(primaryList) && !isTierTests(secondaryList)
                ? store.entry(badgeList, uuid, name) : null;

        int otherStamps = 0;
        boolean usesOthers = cfg.displayMode.usesOtherLists();
        if (usesOthers) {
            for (int i = 0, n = lists.size(); i < n; i++) {
                TierList list = lists.get(i);
                if (list == primaryList || isTierTests(list) && list != badgeList) continue;
                ProfileStore.Entry entry = store.entry(list, uuid, name);
                otherStamps = otherStamps * 31 + (entry.stamp() + 1);
            }
        }

        // Stamps are read before the profiles so a fetch finishing mid-build only causes one extra rebuild.
        int rev = revision.get();
        int primaryStamp = primary.stamp();
        int secondaryStamp = secondary != null ? secondary.stamp() : -1;
        int badgeStamp = badge != null ? badge.stamp() : -1;
        CachedTag cached = tagCache.get(uuid);
        long now = System.currentTimeMillis();
        if (cached != null && cached.matches(rev, primaryStamp, secondaryStamp, badgeStamp, otherStamps)) {
            if (now - cached.lastUse >= TAG_TOUCH_THROTTLE_MS) {
                cached.lastUse = now;
            }
            return compact ? cached.compact : cached.full;
        }

        List<PlayerProfile> otherProfiles = null;
        if (usesOthers) {
            otherProfiles = new ArrayList<PlayerProfile>(lists.size());
            for (int i = 0, n = lists.size(); i < n; i++) {
                TierList list = lists.get(i);
                if (list == primaryList || isTierTests(list) && list != badgeList) continue;
                ProfileStore.Entry entry = store.peek(list, uuid);
                PlayerProfile p = entry != null ? entry.profile() : null;
                if (p != null) otherProfiles.add(p);
            }
        }
        PlayerProfile primaryProfile = primary.profile();
        PlayerProfile secondaryProfile = secondary != null ? secondary.profile() : null;
        Badge badgeValue = badgeOf(primaryList, primaryProfile, secondaryList, secondaryProfile,
                badge != null ? badge.profile() : null);

        Tag full = buildTag(cfg, primaryProfile, secondaryProfile, otherProfiles, badgeValue, false);
        Tag compactTag = buildTag(cfg, primaryProfile, secondaryProfile, otherProfiles, null, true);
        CachedTag fresh = new CachedTag(rev, primaryStamp, secondaryStamp, badgeStamp, otherStamps, full, compactTag);
        fresh.lastUse = now;
        tagCache.put(uuid, fresh);
        return compact ? compactTag : full;
    }

    private Tag buildTag(TaggerConfig cfg, PlayerProfile primaryProfile, PlayerProfile secondaryProfile,
                         List<PlayerProfile> others, Badge badge, boolean compact) {
        TagBuilder.Pick primaryPick = tagBuilder.pick(primaryProfile, selectedMode(cfg.primary),
                displayMode(cfg.primary, cfg.displayMode), others);
        Text primaryText = tagBuilder.slot(primaryPick, cfg);

        Text secondaryText = Text.EMPTY;
        if (cfg.secondary.enabled) {
            DisplayMode secondaryMode = displayMode(cfg.secondary, DisplayMode.SELECTED_OR_BEST);
            secondaryText = tagBuilder.slot(
                    tagBuilder.pick(secondaryProfile, selectedMode(cfg.secondary), secondaryMode, null), cfg);
        }

        if (!compact) {
            boolean onPrimary = !primaryText.isEmpty();
            if (onPrimary || !secondaryText.isEmpty()) {
                Text.Builder withDetails = Text.builder().append(onPrimary ? primaryText : secondaryText);
                tagBuilder.appendDetails(withDetails, onPrimary ? primaryProfile : secondaryProfile, badge, cfg);
                if (onPrimary) primaryText = withDetails.build();
                else secondaryText = withDetails.build();
            } else if (badge != null && cfg.showBadge) {
                primaryText = Text.builder().append(badge.symbol(), badge.color()).build();
            }
        }
        return tagBuilder.compose(primaryText, secondaryText, cfg);
    }

    private static DisplayMode displayMode(TaggerConfig.Slot slot, DisplayMode gamemodeMode) {
        if (TaggerConfig.Slot.BEST.equals(slot.mode)) return DisplayMode.BEST;
        if (TaggerConfig.Slot.RANK.equals(slot.mode)) return DisplayMode.RANK;
        return gamemodeMode;
    }

    private static boolean isTierTests(TierList list) {
        return list instanceof TierTestsList;
    }

    private static Badge badgeOf(TierList primaryList, PlayerProfile primary, TierList secondaryList,
                                 PlayerProfile secondary, PlayerProfile badgeProfile) {
        if (isTierTests(primaryList) && primary != null && primary.badge() != null) return primary.badge();
        if (isTierTests(secondaryList) && secondary != null && secondary.badge() != null) return secondary.badge();
        return badgeProfile != null ? badgeProfile.badge() : null;
    }

    /** Housekeeping; call from the client tick. Cheap when there is nothing to do. */
    public void tick() {
        long now = System.currentTimeMillis();
        if (now - lastPrune < PRUNE_INTERVAL_MS) return;
        lastPrune = now;
        store.prune();
        mojang.prune();
        for (int i = 0, n = lists.size(); i < n; i++) {
            lists.get(i).prune();
        }
        Iterator<CachedTag> it = tagCache.values().iterator();
        while (it.hasNext()) {
            if (now - it.next().lastUse > TAG_IDLE_MS) it.remove();
        }
    }

    /** Forgets every cached profile so everything is fetched again. */
    public void refreshAll() {
        store.clear();
        mojang.clear();
        tagCache.clear();
        if (diskCache != null) diskCache.clearProfilesAndMojang();
        revision.incrementAndGet();
    }

    // ---- Connection warm-up & speculative prefetch ----

    /**
     * Opens (or keeps alive) a connection to every tier list's API and to Mojang in the background, so the next
     * lookup skips the TLS handshakes. Cheap and safe to call often (screen opened, search field focused, first
     * keystroke): it runs at most once every {@link #WARM_UP_INTERVAL_MS} ms, sends one small request per host
     * (a gamemode list refresh where that is due, else a HEAD), skips rate-limited hosts and ignores failures.
     */
    public void warmUp() {
        long now = System.currentTimeMillis();
        long last = lastWarmUp.get();
        if (last != 0L && now - last < WARM_UP_INTERVAL_MS || !lastWarmUp.compareAndSet(last, now)) return;
        for (int i = 0, n = lists.size(); i < n; i++) {
            final TierList list = lists.get(i);
            runQuietly(backgroundExecutor, () -> {
                try {
                    list.warmUp(WARM_UP_MODES_REFRESH_MS);
                } catch (Exception e) {
                    Log.debug("Warm-up failed for " + list.displayName() + ": " + e.getMessage());
                }
            });
        }
        if (mojangWarmUpUrl == null) return;
        runQuietly(backgroundExecutor, () -> {
            try {
                if (!http.isPaused("api.minecraftservices.com")) http.head(mojangWarmUpUrl);
            } catch (Exception e) {
                Log.debug("Warm-up failed for Mojang: " + e.getMessage());
            }
        });
    }

    /**
     * Speculative search while the player types: call with the search field's text on every change.
     *
     * For a valid-looking username (3 to 16 of {@code A-Z a-z 0-9 _}), after a short typing pause
     * ({@link #PREFETCH_DEBOUNCE_MS} ms) it resolves the account and loads every list's profile and peaks into
     * the cache, respecting caches, single-flight and rate limits. Each call supersedes the previous one: a newer
     * name (or an invalid one, or {@link #cancelPrefetch()}) stops the older prefetch before it sends more
     * requests. Repeating the current name within {@link #PREFETCH_REPEAT_MS} ms is a no-op. A {@link #searchProgressive} for the same name then hits the
     * cache or joins the requests still in flight instead of sending them again. Never blocks; does not add the
     * name to the recent lookups.
     */
    public void prefetchSearch(String partialName) {
        prefetchSearch(partialName, PREFETCH_DEBOUNCE_MS);
    }

    /** Stops a pending {@link #prefetchSearch} from starting further requests. */
    public void cancelPrefetch() {
        synchronized (prefetchLock) {
            prefetchName = null;
            prefetchGeneration.incrementAndGet();
        }
    }

    /**
     * {@link #prefetchSearch(String)} with an explicit debounce. The future completes when the prefetch finished,
     * was superseded or was skipped (never exceptionally).
     */
    CompletableFuture<Void> prefetchSearch(String partialName, long debounceMs) {
        final String name = partialName == null ? "" : partialName.trim();
        if (!Strings.isValidUsername(name)) {
            cancelPrefetch();
            return CompletableFuture.completedFuture(null);
        }
        final int generation;
        synchronized (prefetchLock) {
            long now = System.currentTimeMillis();
            if (name.equalsIgnoreCase(prefetchName) && now - prefetchAt < PREFETCH_REPEAT_MS) {
                return CompletableFuture.completedFuture(null);
            }
            prefetchName = name;
            prefetchAt = now;
            generation = prefetchGeneration.incrementAndGet();
        }
        final CompletableFuture<Void> done = new CompletableFuture<Void>();
        Runnable start = () -> {
            if (prefetchGeneration.get() != generation) {
                done.complete(null);
                return;
            }
            warmUp();
            resolveAccountAsync(name).handle((account, error) -> {
                if (error != null || account == null || prefetchGeneration.get() != generation) {
                    done.complete(null);
                    return null;
                }
                prefetchProfiles(account, generation).whenComplete((ignored, failure) -> done.complete(null));
                return null;
            });
        };
        try {
            if (debounceMs <= 0) start.run();
            else scheduler.schedule(start, debounceMs, TimeUnit.MILLISECONDS);
        } catch (RuntimeException rejected) {
            done.complete(null);
        }
        return done;
    }

    private CompletableFuture<Void> prefetchProfiles(final MojangApi.Account account, final int generation) {
        final CompletableFuture<?>[] tasks = new CompletableFuture<?>[lists.size()];
        for (int i = 0, n = lists.size(); i < n; i++) {
            final TierList list = lists.get(i);
            // Speculative: never retry a list that just failed for this player (typing must not hammer it).
            if (store.inErrorBackoff(list, account.uuid)) {
                tasks[i] = CompletableFuture.completedFuture(null);
                continue;
            }
            tasks[i] = store.request(list, account.uuid, account.name).thenCompose(profile -> {
                if (!needsPeakHydration(list, profile) || prefetchGeneration.get() != generation) {
                    return CompletableFuture.completedFuture(profile);
                }
                return store.hydratePeaks(list, account.uuid, profile);
            });
        }
        return CompletableFuture.allOf(tasks).handle((ignored, error) -> null);
    }

    private static void runQuietly(ExecutorService executor, Runnable task) {
        try {
            executor.execute(task);
        } catch (RuntimeException ignored) {
        }
    }

    // ---- Recent lookups ----

    /** Records a player in the in-memory recent lookups list (max 8, deduplicated, most recent first). */
    public void recordRecent(UUID uuid, String name) {
        if (Strings.isBlank(name)) return;
        String trimmed = name.trim();
        synchronized (recentLock) {
            Iterator<RecentLookup> it = recentLookups.iterator();
            while (it.hasNext()) {
                RecentLookup existing = it.next();
                boolean sameUuid = uuid != null && uuid.equals(existing.uuid);
                boolean sameName = trimmed.equalsIgnoreCase(existing.name);
                if (sameUuid || sameName) it.remove();
            }
            recentLookups.add(0, new RecentLookup(uuid, trimmed, System.currentTimeMillis()));
            while (recentLookups.size() > MAX_RECENT_LOOKUPS) {
                recentLookups.remove(recentLookups.size() - 1);
            }
        }
    }

    /** Up to 8 most recently looked-up or searched players, most recent first. */
    public List<RecentLookup> recentLookups() {
        synchronized (recentLock) {
            return Collections.unmodifiableList(new ArrayList<RecentLookup>(recentLookups));
        }
    }

    // ---- Interactive lookup & search ----

    /**
     * Profile shown by the lookup popup: the primary list with peaks, or if the player is not on it,
     * whichever other list ranks them highest.
     */
    public CompletableFuture<LookupResult> lookup(final UUID uuid, final String name) {
        return lookupProgressive(uuid, name, null);
    }

    /**
     * Progressive version of {@link #lookup(UUID, String)}.
     *
     * Emits the base profile to {@code onUpdate} as soon as it is available (0ms if cached in memory or on disk,
     * and never blocked on separate peak history HTTP calls), then hydrates peaks in parallel and fires
     * {@code onUpdate} again with the completed result. When the primary list is already cached as missing,
     * fans out to fallback lists in parallel immediately and only fetches peaks for the winning list.
     */
    public CompletableFuture<LookupResult> lookupProgressive(final UUID uuid, final String name,
                                                             final Consumer<LookupResult> onUpdate) {
        if (name != null) recordRecent(uuid, name);
        final TierList primaryList = primaryList();
        final ProfileStore.Entry cachedPrimary = store.peek(primaryList, uuid);

        // Fast path A: primary is already in memory or disk cache with rankings.
        if (cachedPrimary != null) {
            final PlayerProfile cachedProfile = cachedPrimary.profile();
            if (cachedProfile != null && !cachedProfile.isEmpty()) {
                final boolean fresh = cachedPrimary.isFresh();
                final boolean needsPeaks = needsPeakHydration(primaryList, cachedProfile);
                if (cachedProfile.name() != null) recordRecent(uuid, cachedProfile.name());

                if (fresh) {
                    LookupResult initial = single(uuid, name, primaryList, cachedProfile, !needsPeaks);
                    emit(onUpdate, initial);
                    if (!needsPeaks) {
                        return CompletableFuture.completedFuture(initial);
                    }
                    return hydrateAndEmit(primaryList, uuid, name, cachedProfile, onUpdate);
                }

                // Stale-while-revalidate: emit cached profile immediately, then refresh + hydrate peaks.
                emit(onUpdate, single(uuid, name, primaryList, cachedProfile, false));
                return store.request(primaryList, uuid, name).thenCompose(refreshed -> {
                    PlayerProfile chosen = refreshed != null && !refreshed.isEmpty() ? refreshed : cachedProfile;
                    if (chosen.name() != null) recordRecent(uuid, chosen.name());
                    return hydrateAndEmit(primaryList, uuid, name, chosen, onUpdate);
                });
            }

            // Fast path B: primary is known missing within retry TTL -> skip straight to parallel fallback!
            if (cachedPrimary.isCachedMissing()) {
                return lookupFallbackLists(primaryList, uuid, name, onUpdate);
            }
        }

        // Cold path: fetch primary base profile first (do NOT block on separate peaks).
        return store.request(primaryList, uuid, name).thenCompose(profile -> {
            if (profile != null && !profile.isEmpty()) {
                if (profile.name() != null) recordRecent(uuid, profile.name());
                boolean needsPeaks = needsPeakHydration(primaryList, profile);
                LookupResult initial = single(uuid, name, primaryList, profile, !needsPeaks);
                emit(onUpdate, initial);
                if (!needsPeaks) {
                    return CompletableFuture.completedFuture(initial);
                }
                return hydrateAndEmit(primaryList, uuid, name, profile, onUpdate);
            }
            return lookupFallbackLists(primaryList, uuid, name, onUpdate);
        });
    }

    private CompletableFuture<LookupResult> hydrateAndEmit(final TierList list, final UUID uuid, final String name,
                                                           final PlayerProfile base, final Consumer<LookupResult> onUpdate) {
        return store.hydratePeaks(list, uuid, base).thenApply(detailed -> {
            LookupResult finalResult = single(uuid, name, list, detailed != null ? detailed : base, true);
            emit(onUpdate, finalResult);
            return finalResult;
        });
    }

    private CompletableFuture<LookupResult> lookupFallbackLists(final TierList primaryList, final UUID uuid,
                                                                final String name, final Consumer<LookupResult> onUpdate) {
        final List<TierList> candidates = new ArrayList<TierList>(lists.size());
        final List<CompletableFuture<PlayerProfile>> futures = new ArrayList<CompletableFuture<PlayerProfile>>(lists.size());
        for (int i = 0, n = lists.size(); i < n; i++) {
            TierList list = lists.get(i);
            if (list == primaryList) continue;
            candidates.add(list);
            futures.add(store.request(list, uuid, name));
        }
        return CompletableFuture.allOf(futures.toArray(new CompletableFuture[0])).thenCompose(ignored -> {
            TierList bestList = null;
            PlayerProfile best = null;
            for (int i = 0; i < candidates.size(); i++) {
                PlayerProfile candidate = futures.get(i).join();
                if (candidate == null || candidate.isEmpty()) continue;
                if (best == null || candidate.best().getValue().compareTo(best.best().getValue()) < 0) {
                    best = candidate;
                    bestList = candidates.get(i);
                }
            }
            if (best == null) {
                LookupResult empty = new LookupResult(uuid, name, Collections.<TierList, PlayerProfile>emptyMap(), true);
                emit(onUpdate, empty);
                return CompletableFuture.completedFuture(empty);
            }
            if (best.name() != null) recordRecent(uuid, best.name());
            boolean needsPeaks = needsPeakHydration(bestList, best);
            LookupResult initial = single(uuid, name, bestList, best, !needsPeaks);
            emit(onUpdate, initial);
            if (!needsPeaks) {
                return CompletableFuture.completedFuture(initial);
            }
            return hydrateAndEmit(bestList, uuid, name, best, onUpdate);
        });
    }

    /** Every list's profile for a username. Completes with null when the account does not exist. */
    public CompletableFuture<LookupResult> search(final String username) {
        return searchProgressive(username, null);
    }

    /**
     * Progressive version of {@link #search(String)}.
     *
     * Resolves the username using local caches first (Mojang cache, then ProfileStore's online-UUID username index,
     * then single-flight Mojang API lookup), then fans out to all tier lists in parallel and streams updates to
     * {@code onUpdate} as each list responds and as separate peaks hydrate. Completes with null when the account
     * does not exist, or the final complete {@link LookupResult} once all lists finish.
     */
    public CompletableFuture<LookupResult> searchProgressive(final String username, final Consumer<LookupResult> onUpdate) {
        return resolveAccountAsync(username).thenCompose(account -> {
            if (account == null) return CompletableFuture.completedFuture(null);
            recordRecent(account.uuid, account.name);

            final int count = lists.size();
            final PlayerProfile[] slots = new PlayerProfile[count];
            final Object snapshotLock = new Object();

            // Emit any already-cached profiles immediately so repeat searches feel instant.
            boolean hadCached = false;
            for (int i = 0; i < count; i++) {
                ProfileStore.Entry entry = store.peek(lists.get(i), account.uuid);
                PlayerProfile cached = entry != null ? entry.profile() : null;
                if (cached != null && !cached.isEmpty()) {
                    slots[i] = cached;
                    hadCached = true;
                }
            }
            if (hadCached && onUpdate != null) {
                emit(onUpdate, buildOrderedResult(account.uuid, account.name, slots, false));
            }
            final boolean emittedCached = hadCached;

            final CompletableFuture<?>[] tasks = new CompletableFuture<?>[count];
            for (int i = 0; i < count; i++) {
                final int index = i;
                final TierList list = lists.get(i);
                tasks[i] = store.request(list, account.uuid, account.name).thenCompose(profile -> {
                    PlayerProfile normalized = profile != null && !profile.isEmpty() ? profile : null;
                    boolean changed;
                    synchronized (snapshotLock) {
                        changed = slots[index] != normalized;
                        slots[index] = normalized;
                    }
                    if (changed && onUpdate != null && (normalized != null || emittedCached)) {
                        LookupResult partial;
                        synchronized (snapshotLock) {
                            partial = buildOrderedResult(account.uuid, account.name, slots, false);
                        }
                        emit(onUpdate, partial);
                    }
                    if (normalized == null || !needsPeakHydration(list, normalized)) {
                        return CompletableFuture.completedFuture(null);
                    }
                    return store.hydratePeaks(list, account.uuid, normalized).thenAccept(detailed -> {
                        if (detailed == null || detailed == normalized) return;
                        LookupResult updated;
                        synchronized (snapshotLock) {
                            slots[index] = detailed;
                            updated = onUpdate != null ? buildOrderedResult(account.uuid, account.name, slots, false) : null;
                        }
                        if (updated != null) emit(onUpdate, updated);
                    });
                });
            }

            return CompletableFuture.allOf(tasks).thenApply(ignored -> {
                LookupResult finalResult;
                synchronized (snapshotLock) {
                    finalResult = buildOrderedResult(account.uuid, account.name, slots, true);
                }
                emit(onUpdate, finalResult);
                return finalResult;
            });
        });
    }

    private CompletableFuture<MojangApi.Account> resolveAccountAsync(final String username) {
        if (Strings.isBlank(username)) return CompletableFuture.completedFuture(null);
        MojangApi.Account cached = mojang.peekCached(username);
        if (cached != null) return CompletableFuture.completedFuture(cached);
        if (mojang.isNegativelyCached(username)) return CompletableFuture.completedFuture(null);

        ProfileStore.NameHint hint = store.findByUsername(username);
        if (hint != null) {
            return CompletableFuture.completedFuture(new MojangApi.Account(hint.uuid(), hint.name()));
        }

        // Lists that search by name do not need the UUID to start: run them alongside the Mojang lookup.
        // ProfileStore.request adopts these searches once the UUID is known.
        for (int i = 0, n = lists.size(); i < n; i++) {
            TierList list = lists.get(i);
            if (list.requiresName()) store.searchByName(list, username.trim());
        }

        return CompletableFuture.supplyAsync(() -> {
            try {
                return mojang.resolve(username);
            } catch (Exception e) {
                throw new RuntimeException(e);
            }
        }, interactiveExecutor);
    }

    private LookupResult buildOrderedResult(UUID uuid, String name, PlayerProfile[] slots, boolean complete) {
        Map<TierList, PlayerProfile> profiles = new LinkedHashMap<TierList, PlayerProfile>();
        for (int i = 0; i < slots.length; i++) {
            if (slots[i] != null && !slots[i].isEmpty()) {
                // A profile parsed before its list's gamemodes loaded gets their titles and colors once they have.
                profiles.put(lists.get(i), lists.get(i).withKnownModes(slots[i]));
            }
        }
        return new LookupResult(uuid, name, profiles, complete);
    }

    private static boolean needsPeakHydration(TierList list, PlayerProfile profile) {
        if (profile == null || profile.isEmpty() || !list.hasSeparatePeaks()) return false;
        for (Ranking ranking : profile.rankings().values()) {
            if (ranking.peak() == null) return true;
        }
        return false;
    }

    private static void emit(Consumer<LookupResult> onUpdate, LookupResult result) {
        if (onUpdate == null || result == null) return;
        try {
            onUpdate.accept(result);
        } catch (Throwable t) {
            Log.debug("Progressive lookup callback failed: " + t.getMessage());
        }
    }

    private static LookupResult single(UUID uuid, String name, TierList list, PlayerProfile profile, boolean complete) {
        Map<TierList, PlayerProfile> map = new LinkedHashMap<TierList, PlayerProfile>();
        map.put(list, list.withKnownModes(profile));
        return new LookupResult(uuid, profile.name() != null ? profile.name() : name, map, complete);
    }

    /** Newer release on Modrinth for this loader and Minecraft version, or null. */
    public String availableUpdate() {
        String latest = latestVersion;
        return latest != null && Versions.compare(latest, platform.modVersion()) > 0 ? latest : null;
    }

    /** The Tier Tests Discord link the Discord button opens: always {@link #DISCORD_URL}. */
    public String discordInvite() {
        return DISCORD_URL;
    }

    private void checkForUpdate() {
        try {
            String url = "https://api.modrinth.com/v2/project/" + MODRINTH_SLUG + "/version?loaders="
                    + encode("[\"" + platform.loader() + "\"]") + "&game_versions="
                    + encode("[\"" + platform.minecraftVersion() + "\"]");
            Http.Response response = http.get(url);
            if (!response.ok()) return;
            String latest = null;
            JsonElement root = Json.parse(response.body());
            if (!root.isJsonArray()) return;
            JsonArray versions = root.getAsJsonArray();
            for (JsonElement element : versions) {
                if (!element.isJsonObject()) continue;
                JsonObject version = element.getAsJsonObject();
                String number = Json.string(version, "version_number");
                if (number != null && "release".equals(Json.string(version, "version_type"))
                        && (latest == null || Versions.compare(number, latest) > 0)) {
                    latest = number;
                }
            }
            latestVersion = latest;
            if (availableUpdate() != null) Log.info("Tier Tagger " + latest + " is available");
        } catch (Exception e) {
            Log.debug("Update check failed: " + e.getMessage());
        }
    }

    /** Only https links to Discord's own domains or tiertests.com are ever opened. */
    public static boolean isTrustedInvite(String url) {
        if (url == null) return false;
        try {
            URI uri = new URI(url);
            String host = uri.getHost() == null ? "" : uri.getHost().toLowerCase(Locale.ROOT);
            return "https".equalsIgnoreCase(uri.getScheme()) && uri.getUserInfo() == null
                    && (host.equals("discord.gg") || host.equals("discord.com") || host.equals("www.discord.com")
                    || host.equals("tiertests.com") || host.equals("www.tiertests.com"));
        } catch (Exception e) {
            return false;
        }
    }

    private static String encode(String value) {
        try {
            return java.net.URLEncoder.encode(value, "UTF-8");
        } catch (java.io.UnsupportedEncodingException e) {
            throw new IllegalStateException(e);
        }
    }

    /** One recently looked-up or searched player entry, for quick-access UI chips. */
    public static final class RecentLookup {
        private final UUID uuid;
        private final String name;
        private final long timestamp;

        RecentLookup(UUID uuid, String name, long timestamp) {
            this.uuid = uuid;
            this.name = name;
            this.timestamp = timestamp;
        }

        public UUID uuid() {
            return uuid;
        }

        public String name() {
            return name;
        }

        public long timestamp() {
            return timestamp;
        }
    }

    private static final class CachedTag {
        final int revision;
        final int primary;
        final int secondary;
        final int badge;
        final int others;
        final Tag full;
        final Tag compact;
        volatile long lastUse;

        CachedTag(int revision, int primary, int secondary, int badge, int others, Tag full, Tag compact) {
            this.revision = revision;
            this.primary = primary;
            this.secondary = secondary;
            this.badge = badge;
            this.others = others;
            this.full = full;
            this.compact = compact;
        }

        boolean matches(int revision, int primary, int secondary, int badge, int others) {
            return this.revision == revision && this.primary == primary && this.secondary == secondary
                    && this.badge == badge && this.others == others;
        }
    }
}
