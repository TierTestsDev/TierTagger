package com.tiertests.tiertagger.core.source;

import com.tiertests.tiertagger.core.Log;
import com.tiertests.tiertagger.core.model.GameMode;
import com.tiertests.tiertagger.core.model.PlayerProfile;
import com.tiertests.tiertagger.core.model.Ranking;
import com.tiertests.tiertagger.core.model.Tier;
import com.tiertests.tiertagger.core.net.Http;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.SynchronousQueue;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * One tier list website. Implementations do blocking I/O and are only called from worker threads;
 * {@link #modes()} is the exception and never blocks.
 */
public abstract class TierList {
    private static final long MODES_RETRY_MS = 60_000L;
    /**
     * How long a profile that already arrived waits for a gamemode list that is still loading. Past this it is
     * parsed with ids only (see {@link #mode}); {@link #withKnownModes} fixes titles and colors once modes load.
     */
    private static final long MODES_WAIT_MS = 1_000L;
    private static final CompletableFuture<Boolean> DONE = CompletableFuture.completedFuture(Boolean.TRUE);
    private static final CompletableFuture<Boolean> FAILED = CompletableFuture.completedFuture(Boolean.FALSE);

    /** Runs background gamemode loads; at most one per list is ever in flight, so this stays tiny. */
    private static final ExecutorService MODES_EXECUTOR = new ThreadPoolExecutor(0, 8, 30L, TimeUnit.SECONDS,
            new SynchronousQueue<Runnable>(), new ThreadFactory() {
                private final AtomicInteger count = new AtomicInteger();

                @Override
                public Thread newThread(Runnable task) {
                    Thread thread = new Thread(task, "TierTagger-Modes-" + count.incrementAndGet());
                    thread.setDaemon(true);
                    return thread;
                }
            });

    private final String id;
    private final String displayName;
    private final char logo;
    protected final Http http;

    private volatile List<GameMode> modes = Collections.emptyList();
    private volatile boolean modesLoaded;
    private volatile long modesLoadedAt;
    private final Object modesLock = new Object();
    private long modesRetryAt;
    private CompletableFuture<Boolean> modesFlight;
    private volatile Runnable modesListener;

    protected TierList(String id, String displayName, char logo, Http http) {
        this.id = id;
        this.displayName = displayName;
        this.logo = logo;
        this.http = http;
    }

    /** Stable id used in the config file. */
    public final String id() {
        return id;
    }

    public final String displayName() {
        return displayName;
    }

    /** Logo character in the mod's icon font, or 0 when there is none. */
    public final char logo() {
        return logo;
    }

    /** Gamemodes known so far, sorted by title. Empty until {@link #loadModes()} has succeeded. */
    public final List<GameMode> modes() {
        return modes;
    }

    public final boolean modesLoaded() {
        return modesLoaded;
    }

    /** True while a gamemode list request is running. */
    public final boolean modesLoading() {
        synchronized (modesLock) {
            return modesFlight != null;
        }
    }

    /** Epoch millis when gamemodes were last loaded (from network or disk cache), or 0 if never loaded. */
    public final long modesLoadedAt() {
        return modesLoadedAt;
    }

    /**
     * Hydrates the gamemode list from a persistent cache without blocking on network I/O.
     * Ignored if modes were already loaded with a newer timestamp or if {@code cached} is empty.
     */
    public final void seedModes(List<GameMode> cached, long loadedAt) {
        if (cached == null || cached.isEmpty()) return;
        synchronized (modesLock) {
            if (modesLoaded && modesLoadedAt >= loadedAt) return;
            applyModes(cached, loadedAt);
        }
    }

    /**
     * Loads the gamemode list once; failures are retried at most once a minute. Blocking.
     * Joins a fetch that is already running instead of starting a second one.
     */
    public final List<GameMode> loadModes() {
        if (modesLoaded) return modes;
        beginModesFetch(false, false).join();
        return modes;
    }

    /**
     * Starts loading the gamemode list in the background unless it is loaded already (or a fetch is running,
     * which is joined). Never blocks; the future completes with true once modes are available.
     */
    public final CompletableFuture<Boolean> loadModesAsync() {
        if (modesLoaded) return DONE;
        return beginModesFetch(false, true);
    }

    /**
     * Fetches the latest gamemode list from the API even if modes were previously loaded/seeded.
     * Returns true when a non-empty list was fetched and applied. Blocking; joins a fetch already running.
     */
    public final boolean refreshModes() {
        return beginModesFetch(true, false).join();
    }

    /**
     * Waits (bounded) for a gamemode load started with {@link #loadModesAsync()}. Profile fetches start their own
     * request first and call this afterwards, so a cold start costs max(profile, modes) instead of the sum.
     * Unknown ids still parse through {@link #mode(String)} when the wait times out or the load failed.
     */
    protected static void awaitModes(CompletableFuture<Boolean> pending) {
        if (pending == null || pending.isDone()) return;
        try {
            pending.get(MODES_WAIT_MS, TimeUnit.MILLISECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        } catch (ExecutionException | TimeoutException ignored) {
        }
    }

    private CompletableFuture<Boolean> beginModesFetch(boolean force, boolean async) {
        final CompletableFuture<Boolean> flight;
        synchronized (modesLock) {
            if (modesFlight != null) return modesFlight;
            if (!force && modesLoaded) return DONE;
            if (System.currentTimeMillis() < modesRetryAt) return FAILED;
            flight = new CompletableFuture<Boolean>();
            modesFlight = flight;
        }
        Runnable task = new Runnable() {
            @Override
            public void run() {
                runModesFetch(flight);
            }
        };
        if (!async) {
            task.run();
        } else {
            try {
                MODES_EXECUTOR.execute(task);
            } catch (RuntimeException rejected) {
                task.run();
            }
        }
        return flight;
    }

    private void runModesFetch(CompletableFuture<Boolean> flight) {
        boolean applied = false;
        try {
            List<GameMode> loaded = fetchModes();
            if (loaded != null && !loaded.isEmpty()) {
                synchronized (modesLock) {
                    applyModes(loaded, System.currentTimeMillis());
                }
                applied = true;
                Runnable listener = modesListener;
                if (listener != null) listener.run();
            }
        } catch (IOException | RuntimeException e) {
            Log.warn("Could not load gamemodes for " + displayName + ": " + e.getMessage());
        } finally {
            synchronized (modesLock) {
                if (!applied) modesRetryAt = System.currentTimeMillis() + MODES_RETRY_MS;
                modesFlight = null;
            }
            flight.complete(applied);
        }
    }

    /** Runs on the loading thread each time a gamemode list was fetched and applied (not for disk seeds). */
    public final void onModesLoaded(Runnable listener) {
        this.modesListener = listener;
    }

    /**
     * The profile with its gamemodes replaced by the loaded ones (titles, colors), for profiles parsed before the
     * gamemode list had loaded. Returns the same instance when nothing changes.
     */
    public final PlayerProfile withKnownModes(PlayerProfile profile) {
        if (profile == null || profile.isEmpty() || !modesLoaded) return profile;
        boolean stale = false;
        for (GameMode mode : profile.rankings().keySet()) {
            GameMode known = findMode(mode.id());
            if (known != null && known != mode && (!known.title().equals(mode.title()) || known.color() != mode.color())) {
                stale = true;
                break;
            }
        }
        if (!stale) return profile;
        PlayerProfile.Builder builder = PlayerProfile.builder(profile.uuid()).name(profile.name())
                .region(profile.region()).badge(profile.badge()).rank(profile.rank()).points(profile.points())
                .accountId(profile.accountId());
        for (Map.Entry<GameMode, Ranking> entry : profile.rankings().entrySet()) {
            GameMode known = findMode(entry.getKey().id());
            builder.ranking(known != null ? known : entry.getKey(), entry.getValue());
        }
        return builder.build();
    }

    private void applyModes(List<GameMode> loaded, long loadedAt) {
        List<GameMode> sorted = new ArrayList<GameMode>(loaded);
        Collections.sort(sorted, MODE_ORDER);
        modes = Collections.unmodifiableList(sorted);
        modesLoaded = true;
        modesLoadedAt = loadedAt;
    }

    private static final Comparator<GameMode> MODE_ORDER = new Comparator<GameMode>() {
        @Override
        public int compare(GameMode a, GameMode b) {
            return a.title().compareToIgnoreCase(b.title());
        }
    };

    /** The loaded gamemode with this id, or null. */
    public final GameMode findMode(String modeId) {
        if (modeId == null) return null;
        for (GameMode mode : modes) {
            if (mode.id().equalsIgnoreCase(modeId)) return mode;
        }
        return null;
    }

    /** Like {@link #findMode} but invents a gamemode for ids the list added after the mode list was loaded. */
    protected final GameMode mode(String modeId) {
        GameMode known = findMode(modeId);
        return known != null ? known : new GameMode(modeId, null);
    }

    protected abstract List<GameMode> fetchModes() throws IOException;

    /** The player's profile, or null when the list has never ranked them. Blocking. */
    public abstract PlayerProfile fetchProfile(UUID uuid, String name) throws IOException;

    /**
     * For lists that look players up by name ({@link #requiresName()}): every player the search for {@code name}
     * returned, each with the UUID the list reports. Lets a lookup start before the name is resolved to a UUID;
     * {@link #matchByName} then picks the player. Null when the list cannot search by name. Blocking.
     */
    public List<PlayerProfile> searchByName(String name) throws IOException {
        return null;
    }

    /**
     * The player {@link #fetchProfile} would have returned, picked from {@link #searchByName} results:
     * the entry with this UUID, or with no UUID given, the first exact (case-insensitive) name match.
     */
    public static PlayerProfile matchByName(List<PlayerProfile> results, UUID uuid, String name) {
        if (results == null) return null;
        PlayerProfile byName = null;
        for (PlayerProfile profile : results) {
            if (uuid != null && uuid.equals(profile.uuid())) return profile;
            if (byName == null && name != null && name.equalsIgnoreCase(profile.name())) byName = profile;
        }
        return uuid == null ? byName : null;
    }

    /**
     * Opens (or keeps alive) a pooled connection to this list's API with one cheap request. Lists with a remote
     * gamemode list refresh it instead when it is older than {@code refreshModesAfterMs}, so the request is useful.
     * Returns true when the gamemodes were refreshed. Blocking; skipped while the host is rate limited.
     */
    public final boolean warmUp(long refreshModesAfterMs) throws IOException {
        String url = warmUpUrl();
        if (url == null) return false;
        if (hasRemoteModes()) {
            if (modesLoading()) return false;
            if (!modesLoaded || System.currentTimeMillis() - modesLoadedAt >= refreshModesAfterMs) {
                return refreshModes();
            }
        }
        if (http.isPaused(new java.net.URL(url).getHost())) return false;
        http.head(url);
        return false;
    }

    /** A cheap URL on this list's API host for {@link #warmUp}, or null. */
    protected String warmUpUrl() {
        return null;
    }

    /** True when {@link #fetchModes()} asks the API (rather than returning a fixed list). */
    protected boolean hasRemoteModes() {
        return false;
    }

    /** Whether {@link #fetchProfile} needs the player's name rather than only the UUID. */
    public boolean requiresName() {
        return false;
    }

    /** Whether peaks are missing from profiles and have to be fetched per gamemode with {@link #fetchPeak}. */
    public boolean hasSeparatePeaks() {
        return false;
    }

    /** Best tier the player ever held in one gamemode, or null. Only used when {@link #hasSeparatePeaks()}. */
    public Tier fetchPeak(PlayerProfile profile, GameMode mode) throws IOException {
        return null;
    }

    /** Periodic maintenance hook to evict expired internal caches (e.g. peak history). */
    public void prune() {
    }

    @Override
    public String toString() {
        return id;
    }
}
