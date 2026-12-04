package com.tiertests.tiertagger.forge.gui;

import com.tiertests.tiertagger.core.LookupResult;
import com.tiertests.tiertagger.core.TierTagger;
import com.tiertests.tiertagger.core.model.GameMode;
import com.tiertests.tiertagger.core.model.PlayerProfile;
import com.tiertests.tiertagger.core.model.Ranking;
import com.tiertests.tiertagger.core.model.TierFormat;
import com.tiertests.tiertagger.core.source.TierList;
import com.tiertests.tiertagger.core.ui.Palette;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.ScaledResolution;
import net.minecraft.client.renderer.GlStateManager;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.BiConsumer;
import java.util.function.Consumer;

/** Vanilla styled HUD popup (flat black, like the tab list) in the top-left corner showing one player's tiers after pressing a lookup key. */
public final class LegacyLookupHud {
    private static final long SHOW_MS = 6000L;
    private static final long NOT_FOUND_MS = 4000L;
    private static final long COOLDOWN_MS = 500L;
    private static final long SLIDE_IN_MS = 140L;
    private static final long SLIDE_OUT_MS = 180L;

    private static final int MARGIN = 6;
    private static final int ROW_PITCH = 13;
    private static final int BOTTOM_CLEARANCE = 48;
    private static final int MIN_CARD_W = 172;
    private static final int MAX_CARD_W = 256;
    /** Space between a peak and the current tier. */
    private static final int PEAK_GAP = 10;
    private static final String SEP = " \u00b7 ";

    private static UUID uuid;
    private static String name;
    private static LookupResult result;
    private static boolean loading;
    private static long openedAt;
    private static long shownAt;
    private static long requestedAt;
    private static int generation;

    private LegacyLookupHud() {
    }

    public static void lookup(UUID target, String targetName) {
        long now = System.currentTimeMillis();
        TierTagger tagger = TierTagger.get();
        if (tagger == null || now - requestedAt < COOLDOWN_MS) return;
        requestedAt = now;
        final int request = ++generation;
        uuid = target;
        name = targetName;
        result = null;
        loading = true;
        openedAt = now;
        shownAt = now;
        Draw.hasSkin(target, targetName);

        Consumer<LookupResult> onUpdate = new Consumer<LookupResult>() {
            @Override
            public void accept(final LookupResult partial) {
                Minecraft.getMinecraft().addScheduledTask(new Runnable() {
                    @Override
                    public void run() {
                        if (request != generation || partial == null) return;
                        boolean firstData = result == null;
                        result = partial;
                        loading = false;
                        if (firstData) shownAt = System.currentTimeMillis();
                    }
                });
            }
        };

        tagger.lookupProgressive(target, targetName, onUpdate).whenComplete(new BiConsumer<LookupResult, Throwable>() {
            @Override
            public void accept(final LookupResult found, final Throwable error) {
                Minecraft.getMinecraft().addScheduledTask(new Runnable() {
                    @Override
                    public void run() {
                        if (request != generation) return;
                        if (found != null) result = found;
                        if (loading) {
                            loading = false;
                            shownAt = System.currentTimeMillis();
                        }
                    }
                });
            }
        });
    }

    public static void render() {
        if (uuid == null) return;
        long now = System.currentTimeMillis();
        // Not drawn under the mod's own screens; the countdown keeps running meanwhile.
        Object open = Minecraft.getMinecraft().currentScreen;
        boolean hidden = open instanceof LegacySearchScreen || open instanceof LegacyConfigScreen;
        float tIn = Math.min(1f, Math.max(0f, (now - openedAt) / (float) SLIDE_IN_MS));
        float easeIn = 1f - (1f - tIn) * (1f - tIn) * (1f - tIn);

        if (loading) {
            if (hidden) return;
            renderLoading(now, easeIn);
            restoreGl();
            return;
        }

        Map.Entry<TierList, PlayerProfile> entry = result == null ? null : result.first();
        long duration = entry != null ? SHOW_MS : NOT_FOUND_MS;
        long elapsed = now - shownAt;
        if (elapsed >= duration + SLIDE_OUT_MS) {
            uuid = null;
            result = null;
            return;
        }

        if (hidden) return;
        float tOut = elapsed > duration ? Math.min(1f, (elapsed - duration) / (float) SLIDE_OUT_MS) : 0f;
        float easeOut = tOut * tOut * tOut;

        if (entry == null) {
            renderNotFound(now, easeIn, easeOut);
        } else {
            renderDetails(entry.getKey(), entry.getValue(), now, easeIn, easeOut);
        }
        restoreGl();
    }

    private static void renderLoading(long now, float easeIn) {
        String displayName = name != null ? name : "Player";
        String prefix = "Looking up ";
        int w = Math.max(146, Math.min(MAX_CARD_W, 28 + Draw.width(prefix) + Draw.width(displayName) + 8));
        int h = 22;
        int x = slideX(w, easeIn, 0f);
        int y = MARGIN;

        Draw.rect(x, y, w, h, Palette.HUD_BG);
        Draw.avatarTile(uuid, displayName, x + 4, y + 2, 18, now);

        int textX = x + 28;
        int avail = w - 36;
        int prefixW = Draw.width(prefix);
        Draw.text(prefix, textX, y + 7, Palette.TEXT_GRAY);
        Draw.text(Draw.trim(displayName, Math.max(0, avail - prefixW)), textX + prefixW, y + 7, Palette.TEXT);
    }

    private static void renderNotFound(long now, float easeIn, float easeOut) {
        String displayName = name != null ? name : "Player";
        String badge = "Not ranked";
        int badgeW = Draw.width(badge);
        int maxNameW = MAX_CARD_W - 28 - 6 - badgeW - 8;
        String shownName = Draw.trim(displayName, Math.max(24, maxNameW));
        int nameW = Draw.width(shownName);
        int w = Math.max(154, 28 + nameW + 6 + badgeW + 8);
        int h = 22;
        int x = slideX(w, easeIn, easeOut);
        int y = MARGIN;

        Draw.rect(x, y, w, h, Palette.HUD_BG);
        Draw.avatarTile(uuid, displayName, x + 4, y + 2, 18, now);

        Draw.text(shownName, x + 28, y + 7, Palette.TEXT);
        Draw.text(badge, x + 28 + nameW + 6, y + 7, Palette.RED);
    }

    private static void renderDetails(TierList list, PlayerProfile profile, long now,
                                      float easeIn, float easeOut) {
        TierTagger tagger = TierTagger.get();
        if (tagger == null) return;
        TierFormat format = tagger.config().tierFormat;
        String displayName = result != null && result.name() != null ? result.name() : (name != null ? name : "Player");

        List<Map.Entry<GameMode, Ranking>> sorted = new ArrayList<Map.Entry<GameMode, Ranking>>(profile.rankings().entrySet());
        Collections.sort(sorted, new Comparator<Map.Entry<GameMode, Ranking>>() {
            @Override
            public int compare(Map.Entry<GameMode, Ranking> a, Map.Entry<GameMode, Ranking> b) {
                int cmp = a.getValue().compareTo(b.getValue());
                return cmp != 0 ? cmp : a.getKey().title().compareToIgnoreCase(b.getKey().title());
            }
        });

        int screenHeight = new ScaledResolution(Minecraft.getMinecraft()).getScaledHeight();
        int maxRows = Math.max(1, (screenHeight - BOTTOM_CLEARANCE - MARGIN - 49) / ROW_PITCH);
        int total = sorted.size();
        boolean overflow = total > maxRows;
        int visibleCount = overflow ? Math.max(1, maxRows - 1) : total;
        int drawnRows = visibleCount + (overflow ? 1 : 0);

        String regionCode = tagger.config().showRegion && profile.region() != null ? profile.region().code() : null;
        String listName = list.displayName();
        String rankLabel = profile.rank() > 0 ? "#" + profile.rank() : null;
        int sepW = Draw.width(SEP);

        int metaW = 0;
        if (regionCode != null) metaW += Draw.regionTagWidth(regionCode) + sepW;
        metaW += Draw.width(listName);
        if (rankLabel != null) metaW += sepW + Draw.width(rankLabel);

        int tierColW = Draw.width("LT1");
        int maxRowW = 0;
        for (int i = 0; i < visibleCount; i++) {
            Ranking r = sorted.get(i).getValue();
            tierColW = Math.max(tierColW, Draw.tierTextWidth(r, format));
        }
        for (int i = 0; i < visibleCount; i++) {
            Map.Entry<GameMode, Ranking> row = sorted.get(i);
            Ranking r = row.getValue();
            int modeW = Draw.modeLabelWidth(tagger, row.getKey());
            int peakW = r.hasHigherPeak() ? 5 + 2 + Draw.width(r.peak().format(format)) + PEAK_GAP : 0;
            maxRowW = Math.max(maxRowW, 8 + modeW + 10 + peakW + tierColW + 8);
        }

        int headerW = 38 + Math.max(Draw.width(displayName), metaW) + 8;
        int w = Math.max(MIN_CARD_W, Math.min(MAX_CARD_W, Math.max(headerW, maxRowW)));
        int h = 41 + drawnRows * ROW_PITCH + 4;
        int x = slideX(w, easeIn, easeOut);
        int y = MARGIN;

        Draw.rect(x, y, w, h, Palette.HUD_BG);
        Draw.avatarTile(uuid, displayName, x + 6, y + 6, 26, now);

        Draw.text(Draw.trim(displayName, w - 46), x + 38, y + 8, Palette.TEXT);

        // Meta line, like the nametag: [EU] · List · #2
        int mx = x + 38;
        int metaY = y + 21;
        int metaLimit = x + w - 6;
        boolean any = false;
        if (regionCode != null && mx + Draw.regionTagWidth(regionCode) <= metaLimit) {
            mx += Draw.regionTag(mx, metaY, regionCode);
            any = true;
        }
        int listW = Draw.width(listName) + (any ? sepW : 0);
        if (mx + listW <= metaLimit) {
            if (any) {
                Draw.text(SEP, mx, metaY, Palette.TEXT_DARK_GRAY);
                mx += sepW;
            }
            Draw.text(listName, mx, metaY, Palette.TEXT_GRAY);
            mx += Draw.width(listName);
            any = true;
        }
        if (rankLabel != null && mx + sepW + Draw.width(rankLabel) <= metaLimit) {
            if (any) {
                Draw.text(SEP, mx, metaY, Palette.TEXT_DARK_GRAY);
                mx += sepW;
            }
            Draw.text(rankLabel, mx, metaY, Palette.rankColor(profile.rank()));
        }

        Draw.hDivider(x + 6, x + w - 6, y + 37);

        int tierRight = x + w - 8;
        int tierLeft = tierRight - tierColW;
        int rowY = y + 41;
        for (int i = 0; i < visibleCount; i++) {
            Map.Entry<GameMode, Ranking> row = sorted.get(i);
            Ranking ranking = row.getValue();

            int rightEdge = tierLeft - 6;
            if (ranking.hasHigherPeak()) {
                // Quieter than the current tier and kept clear of it, so the tier reads first.
                String peakCode = ranking.peak().format(format);
                int peakTextW = Draw.width(peakCode);
                int peakTotalW = 5 + 2 + peakTextW;
                int peakX = tierLeft - PEAK_GAP - peakTotalW;
                Draw.caretUp(peakX, rowY + 4, Palette.TEXT_DARK_GRAY);
                Draw.text(peakCode, peakX + 7, rowY + 2, Palette.TEXT_DARK_GRAY);
                rightEdge = peakX - 6;
            }

            int modeMaxW = Math.max(16, rightEdge - (x + 8));
            Draw.modeLabel(tagger, row.getKey(), x + 8, rowY + 2, modeMaxW);
            Draw.tierTextRight(tierRight, rowY + 2, ranking, format);
            rowY += ROW_PITCH;
        }

        if (overflow) {
            Draw.text("+" + (total - visibleCount) + " more", x + 8, rowY + 2, Palette.TEXT_GRAY);
        }
    }

    private static int slideX(int width, float easeIn, float easeOut) {
        int travel = width + MARGIN + 6;
        return MARGIN - Math.round(travel * ((1f - easeIn) + easeOut));
    }

    private static void restoreGl() {
        GlStateManager.color(1f, 1f, 1f, 1f);
        GlStateManager.enableBlend();
    }
}
