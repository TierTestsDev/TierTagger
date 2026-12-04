package com.tiertests.tiertagger.core;

import com.google.gson.Gson;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.tiertests.tiertagger.core.model.Badge;
import com.tiertests.tiertagger.core.model.GameMode;
import com.tiertests.tiertagger.core.model.PlayerProfile;
import com.tiertests.tiertagger.core.model.Ranking;
import com.tiertests.tiertagger.core.model.Region;
import com.tiertests.tiertagger.core.model.Strings;
import com.tiertests.tiertagger.core.model.Tier;
import com.tiertests.tiertagger.core.net.Json;
import com.tiertests.tiertagger.core.source.TierList;

import java.io.IOException;
import java.nio.charset.Charset;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Supplier;

/**
 * Fault-tolerant, bounded JSON disk cache with debounced background flushing.
 *
 * Persists three lightweight files under {@code <configDir>/tiertagger-cache/}:
 * gamemode lists ({@code modes.json}), player profiles ({@code profiles.json}, capped at 500 LRU entries
 * for stale-while-revalidate startup), and Mojang username->UUID resolutions ({@code mojang.json}).
 * Missing or corrupt files are ignored cleanly without ever throwing.
 */
public final class DiskCache {
    static final int SCHEMA_VERSION = 1;
    static final int MAX_PROFILES = 500;
    static final int MAX_MOJANG = 500;
    static final long STALE_MAX_MS = 24 * 60 * 60_000L;
    static final long FLUSH_DEBOUNCE_MS = 5000L;

    static final String MODES_FILE = "modes.json";
    static final String PROFILES_FILE = "profiles.json";
    static final String MOJANG_FILE = "mojang.json";

    private static final Charset UTF_8 = Charset.forName("UTF-8");
    private static final Gson GSON = new Gson();

    private final Path dir;
    private final long debounceMs;
    private final ScheduledExecutorService ioExecutor;
    private final Object ioLock = new Object();

    private final AtomicBoolean modesDirty = new AtomicBoolean();
    private final AtomicBoolean profilesDirty = new AtomicBoolean();
    private final AtomicBoolean mojangDirty = new AtomicBoolean();
    private final AtomicBoolean flushScheduled = new AtomicBoolean();
    private final AtomicBoolean closed = new AtomicBoolean();

    private volatile Supplier<List<TierList>> modesSupplier;
    private volatile Supplier<List<CachedProfile>> profilesSupplier;
    private volatile Supplier<List<MojangApi.Account>> mojangSupplier;

    public DiskCache(Path dir) {
        this(dir, FLUSH_DEBOUNCE_MS);
    }

    DiskCache(Path dir, long debounceMs) {
        this.dir = dir;
        this.debounceMs = Math.max(0L, debounceMs);
        this.ioExecutor = Executors.newSingleThreadScheduledExecutor(new ThreadFactory() {
            @Override
            public Thread newThread(Runnable r) {
                Thread thread = new Thread(r, "TierTagger-CacheIO");
                thread.setDaemon(true);
                thread.setPriority(Thread.MIN_PRIORITY + 1);
                return thread;
            }
        });
    }

    public Path directory() {
        return dir;
    }

    void bindModesSupplier(Supplier<List<TierList>> supplier) {
        this.modesSupplier = supplier;
    }

    void bindProfilesSupplier(Supplier<List<CachedProfile>> supplier) {
        this.profilesSupplier = supplier;
    }

    void bindMojangSupplier(Supplier<List<MojangApi.Account>> supplier) {
        this.mojangSupplier = supplier;
    }

    public void markModesDirty() {
        modesDirty.set(true);
        scheduleFlush();
    }

    public void markProfilesDirty() {
        profilesDirty.set(true);
        scheduleFlush();
    }

    public void markMojangDirty() {
        mojangDirty.set(true);
        scheduleFlush();
    }

    private void scheduleFlush() {
        if (closed.get()) return;
        if (!flushScheduled.compareAndSet(false, true)) return;
        try {
            ioExecutor.schedule(new Runnable() {
                @Override
                public void run() {
                    flushScheduled.set(false);
                    if (!closed.get()) flushNow();
                }
            }, debounceMs, TimeUnit.MILLISECONDS);
        } catch (RuntimeException rejected) {
            flushScheduled.set(false);
        }
    }

    /** Synchronously writes any dirty cache files to disk. Safe to call from any thread. */
    public void flushNow() {
        synchronized (ioLock) {
            if (modesDirty.getAndSet(false)) {
                Supplier<List<TierList>> supplier = modesSupplier;
                if (supplier != null) saveModes(supplier.get());
            }
            if (profilesDirty.getAndSet(false)) {
                Supplier<List<CachedProfile>> supplier = profilesSupplier;
                if (supplier != null) saveProfiles(supplier.get());
            }
            if (mojangDirty.getAndSet(false)) {
                Supplier<List<MojangApi.Account>> supplier = mojangSupplier;
                if (supplier != null) saveMojang(supplier.get());
            }
        }
    }

    /** Removes cached profile and Mojang files (e.g. on manual refreshAll). */
    public void clearProfilesAndMojang() {
        profilesDirty.set(false);
        mojangDirty.set(false);
        synchronized (ioLock) {
            deleteQuietly(dir.resolve(PROFILES_FILE));
            deleteQuietly(dir.resolve(MOJANG_FILE));
        }
    }

    /** Flushes pending dirty data synchronously and stops the background I/O thread. */
    public void close() {
        if (!closed.compareAndSet(false, true)) return;
        try {
            flushNow();
        } catch (Throwable t) {
            Log.debug("Disk cache flush on shutdown failed: " + t.getMessage());
        }
        ioExecutor.shutdownNow();
        try {
            ioExecutor.awaitTermination(1, TimeUnit.SECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    // ---- Modes ----

    public Map<String, CachedModes> loadModes() {
        Map<String, CachedModes> result = new LinkedHashMap<String, CachedModes>();
        JsonObject root = readJsonObject(dir.resolve(MODES_FILE));
        if (root == null || Json.integer(root, "v", 0) != SCHEMA_VERSION) return result;
        JsonObject listsObj = Json.object(root, "lists");
        if (listsObj == null) return result;

        for (Map.Entry<String, JsonElement> entry : listsObj.entrySet()) {
            if (!entry.getValue().isJsonObject()) continue;
            JsonObject obj = entry.getValue().getAsJsonObject();
            long loadedAt = Json.longValue(obj, "loadedAt", 0L);
            JsonArray arr = Json.array(obj, "modes");
            if (arr == null || arr.size() == 0) continue;
            List<GameMode> modes = new ArrayList<GameMode>(arr.size());
            for (JsonElement el : arr) {
                if (!el.isJsonObject()) continue;
                JsonObject m = el.getAsJsonObject();
                String id = Json.string(m, "id");
                if (id == null) continue;
                modes.add(new GameMode(id, Json.string(m, "title"), Json.integer(m, "color", -1)));
            }
            if (!modes.isEmpty()) {
                result.put(entry.getKey(), new CachedModes(loadedAt, modes));
            }
        }
        return result;
    }

    public void saveModes(List<TierList> lists) {
        if (lists == null) return;
        JsonObject root = new JsonObject();
        root.addProperty("v", SCHEMA_VERSION);
        JsonObject listsObj = new JsonObject();
        for (TierList list : lists) {
            if (!list.modesLoaded() || list.modes().isEmpty()) continue;
            JsonObject obj = new JsonObject();
            obj.addProperty("loadedAt", list.modesLoadedAt());
            JsonArray arr = new JsonArray();
            for (GameMode mode : list.modes()) {
                JsonObject m = new JsonObject();
                m.addProperty("id", mode.id());
                m.addProperty("title", mode.title());
                m.addProperty("color", mode.color());
                arr.add(m);
            }
            obj.add("modes", arr);
            listsObj.add(list.id(), obj);
        }
        root.add("lists", listsObj);
        writeAtomic(dir.resolve(MODES_FILE), GSON.toJson(root));
    }

    // ---- Profiles ----

    public List<CachedProfile> loadProfiles() {
        List<CachedProfile> result = new ArrayList<CachedProfile>();
        JsonObject root = readJsonObject(dir.resolve(PROFILES_FILE));
        if (root == null || Json.integer(root, "v", 0) != SCHEMA_VERSION) return result;
        JsonArray entries = Json.array(root, "entries");
        if (entries == null) return result;

        long now = System.currentTimeMillis();
        long oldestAllowed = now - STALE_MAX_MS;
        long oldestMissing = now - ProfileStore.MISSING_RETRY_MS;

        for (JsonElement el : entries) {
            if (!el.isJsonObject()) continue;
            try {
                JsonObject obj = el.getAsJsonObject();
                String listId = Json.string(obj, "list");
                UUID uuid = Strings.parseUuid(Json.string(obj, "uuid"));
                long fetchedAt = Json.longValue(obj, "fetchedAt", 0L);
                long lastAccess = Json.longValue(obj, "lastAccess", fetchedAt);
                boolean missing = Json.bool(obj, "missing", false);
                if (listId == null || uuid == null || fetchedAt <= 0L) continue;

                if (missing) {
                    if (fetchedAt < oldestMissing) continue;
                    result.add(new CachedProfile(listId, uuid, fetchedAt, lastAccess, true, null));
                    continue;
                }
                if (fetchedAt < oldestAllowed) continue;

                PlayerProfile profile = deserializeProfile(uuid, obj);
                if (profile != null) {
                    result.add(new CachedProfile(listId, uuid, fetchedAt, lastAccess, false, profile));
                }
            } catch (Exception ignored) {
                // Skip individual malformed entries cleanly
            }
        }
        return result;
    }

    public void saveProfiles(List<CachedProfile> records) {
        if (records == null) return;
        long now = System.currentTimeMillis();
        long oldestAllowed = now - STALE_MAX_MS;
        long oldestMissing = now - ProfileStore.MISSING_RETRY_MS;

        List<CachedProfile> filtered = new ArrayList<CachedProfile>(Math.min(records.size(), MAX_PROFILES));
        for (CachedProfile rec : records) {
            if (rec == null || rec.listId == null || rec.uuid == null) continue;
            if (rec.missing) {
                if (rec.fetchedAt >= oldestMissing) filtered.add(rec);
            } else if (rec.profile != null && rec.fetchedAt >= oldestAllowed) {
                filtered.add(rec);
            }
        }

        if (filtered.size() > MAX_PROFILES) {
            Collections.sort(filtered, new Comparator<CachedProfile>() {
                @Override
                public int compare(CachedProfile a, CachedProfile b) {
                    long recencyA = a.lastAccess > 0L ? a.lastAccess : a.fetchedAt;
                    long recencyB = b.lastAccess > 0L ? b.lastAccess : b.fetchedAt;
                    return Long.compare(recencyB, recencyA);
                }
            });
            filtered = filtered.subList(0, MAX_PROFILES);
        }

        JsonObject root = new JsonObject();
        root.addProperty("v", SCHEMA_VERSION);
        JsonArray arr = new JsonArray();
        for (CachedProfile rec : filtered) {
            JsonObject obj = new JsonObject();
            obj.addProperty("list", rec.listId);
            obj.addProperty("uuid", Strings.undashed(rec.uuid));
            obj.addProperty("fetchedAt", rec.fetchedAt);
            obj.addProperty("lastAccess", rec.lastAccess);
            if (rec.missing) {
                obj.addProperty("missing", true);
            } else {
                serializeProfile(obj, rec.profile);
            }
            arr.add(obj);
        }
        root.add("entries", arr);
        writeAtomic(dir.resolve(PROFILES_FILE), GSON.toJson(root));
    }

    private static void serializeProfile(JsonObject obj, PlayerProfile profile) {
        if (profile.name() != null) obj.addProperty("name", profile.name());
        if (profile.region() != null) obj.addProperty("region", profile.region().code());
        if (profile.rank() > 0) obj.addProperty("rank", profile.rank());
        if (profile.points() != 0.0) obj.addProperty("points", profile.points());
        if (profile.accountId() != null) obj.addProperty("accountId", profile.accountId());
        if (profile.badge() != null) {
            JsonObject badge = new JsonObject();
            badge.addProperty("s", profile.badge().symbol());
            badge.addProperty("c", profile.badge().color());
            obj.add("badge", badge);
        }
        JsonArray rankings = new JsonArray();
        for (Map.Entry<GameMode, Ranking> entry : profile.rankings().entrySet()) {
            GameMode mode = entry.getKey();
            Ranking r = entry.getValue();
            JsonObject ro = new JsonObject();
            ro.addProperty("id", mode.id());
            ro.addProperty("t", mode.title());
            ro.addProperty("c", mode.color());
            ro.addProperty("tier", r.tier().code());
            if (r.peak() != null) ro.addProperty("peak", r.peak().code());
            if (r.retired()) ro.addProperty("ret", true);
            rankings.add(ro);
        }
        obj.add("rankings", rankings);
    }

    private static PlayerProfile deserializeProfile(UUID uuid, JsonObject obj) {
        PlayerProfile.Builder builder = PlayerProfile.builder(uuid)
                .name(Json.string(obj, "name"))
                .region(Region.parse(Json.string(obj, "region")))
                .rank(Json.integer(obj, "rank", 0))
                .points(Json.number(obj, "points", 0.0))
                .accountId(Json.string(obj, "accountId"));

        JsonObject badgeObj = Json.object(obj, "badge");
        if (badgeObj != null) {
            String sym = Json.string(badgeObj, "s");
            if (sym != null) {
                builder.badge(new Badge(sym, Json.integer(badgeObj, "c", 0xFFFFFF)));
            }
        }

        JsonArray rankings = Json.array(obj, "rankings");
        if (rankings != null) {
            for (JsonElement el : rankings) {
                if (!el.isJsonObject()) continue;
                JsonObject ro = el.getAsJsonObject();
                String modeId = Json.string(ro, "id");
                Tier tier = Tier.parse(Json.string(ro, "tier"));
                if (modeId == null || tier == null) continue;
                Tier peak = Tier.parse(Json.string(ro, "peak"));
                boolean retired = Json.bool(ro, "ret", false);
                GameMode mode = new GameMode(modeId, Json.string(ro, "t"), Json.integer(ro, "c", -1));
                builder.ranking(mode, new Ranking(tier, peak, retired));
            }
        }
        return builder.build();
    }

    // ---- Mojang ----

    public List<MojangApi.Account> loadMojang() {
        List<MojangApi.Account> result = new ArrayList<MojangApi.Account>();
        JsonObject root = readJsonObject(dir.resolve(MOJANG_FILE));
        if (root == null || Json.integer(root, "v", 0) != SCHEMA_VERSION) return result;
        JsonArray entries = Json.array(root, "entries");
        if (entries == null) return result;

        long now = System.currentTimeMillis();
        for (JsonElement el : entries) {
            if (!el.isJsonObject()) continue;
            JsonObject obj = el.getAsJsonObject();
            UUID uuid = Strings.parseUuid(Json.string(obj, "uuid"));
            String name = Json.string(obj, "name");
            long expiresAt = Json.longValue(obj, "expiresAt", 0L);
            if (uuid != null && name != null && expiresAt > now) {
                result.add(new MojangApi.Account(uuid, name, expiresAt));
            }
        }
        return result;
    }

    public void saveMojang(List<MojangApi.Account> accounts) {
        if (accounts == null) return;
        long now = System.currentTimeMillis();
        List<MojangApi.Account> valid = new ArrayList<MojangApi.Account>(Math.min(accounts.size(), MAX_MOJANG));
        for (MojangApi.Account acc : accounts) {
            if (acc != null && acc.uuid != null && acc.name != null && acc.expiresAt > now) {
                valid.add(acc);
            }
        }
        if (valid.size() > MAX_MOJANG) {
            Collections.sort(valid, new Comparator<MojangApi.Account>() {
                @Override
                public int compare(MojangApi.Account a, MojangApi.Account b) {
                    return Long.compare(b.expiresAt, a.expiresAt);
                }
            });
            valid = valid.subList(0, MAX_MOJANG);
        }

        JsonObject root = new JsonObject();
        root.addProperty("v", SCHEMA_VERSION);
        JsonArray arr = new JsonArray();
        for (MojangApi.Account acc : valid) {
            JsonObject obj = new JsonObject();
            obj.addProperty("uuid", Strings.undashed(acc.uuid));
            obj.addProperty("name", acc.name);
            obj.addProperty("expiresAt", acc.expiresAt);
            arr.add(obj);
        }
        root.add("entries", arr);
        writeAtomic(dir.resolve(MOJANG_FILE), GSON.toJson(root));
    }

    // ---- File helpers ----

    private static JsonObject readJsonObject(Path file) {
        if (file == null || !Files.isRegularFile(file)) return null;
        try {
            byte[] bytes = Files.readAllBytes(file);
            if (bytes.length == 0) return null;
            return Json.parseObject(new String(bytes, UTF_8));
        } catch (Exception e) {
            Log.debug("Ignoring unreadable cache file " + file + ": " + e.getMessage());
            return null;
        }
    }

    private void writeAtomic(Path file, String json) {
        try {
            Files.createDirectories(dir);
            Path temp = dir.resolve(file.getFileName().toString() + ".tmp");
            Files.write(temp, json.getBytes(UTF_8));
            try {
                Files.move(temp, file, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
            } catch (IOException atomicUnsupported) {
                Files.move(temp, file, StandardCopyOption.REPLACE_EXISTING);
            }
        } catch (IOException e) {
            Log.debug("Could not write cache file " + file + ": " + e.getMessage());
        }
    }

    private static void deleteQuietly(Path file) {
        try {
            Files.deleteIfExists(file);
        } catch (IOException ignored) {
        }
    }

    public static final class CachedModes {
        public final long loadedAt;
        public final List<GameMode> modes;

        public CachedModes(long loadedAt, List<GameMode> modes) {
            this.loadedAt = loadedAt;
            this.modes = Collections.unmodifiableList(modes);
        }
    }

    public static final class CachedProfile {
        public final String listId;
        public final UUID uuid;
        public final long fetchedAt;
        public final long lastAccess;
        public final boolean missing;
        public final PlayerProfile profile;

        public CachedProfile(String listId, UUID uuid, long fetchedAt, long lastAccess, boolean missing, PlayerProfile profile) {
            this.listId = listId;
            this.uuid = uuid;
            this.fetchedAt = fetchedAt;
            this.lastAccess = lastAccess;
            this.missing = missing;
            this.profile = profile;
        }
    }
}
