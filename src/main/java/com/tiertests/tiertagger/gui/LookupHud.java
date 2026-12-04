package com.tiertests.tiertagger.gui;

import com.tiertests.tiertagger.core.LookupResult;
import com.tiertests.tiertagger.core.ProfileStore;
import com.tiertests.tiertagger.core.TierTagger;
import com.tiertests.tiertagger.core.config.IconStyle;
import com.tiertests.tiertagger.core.model.GameMode;
import com.tiertests.tiertagger.core.model.PlayerProfile;
import com.tiertests.tiertagger.core.model.Ranking;
import com.tiertests.tiertagger.core.model.Tier;
import com.tiertests.tiertagger.core.model.TierFormat;
import com.tiertests.tiertagger.core.source.TierList;
import com.tiertests.tiertagger.core.ui.Palette;
import net.minecraft.client.Minecraft;
import net.minecraft.network.chat.Component;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * The popup in the top-left corner that shows one player's tiers after pressing a lookup key. Drawn like a
 * vanilla overlay (tab list / chat): one flat square black box, framed face, shadowed text and tiers in their
 * in-world tag colors. It slides out when its time runs out; there is no countdown bar.
 */
public final class LookupHud {
    private static final long SHOW_MS = 6000;
    private static final long COOLDOWN_MS = 500;
    private static final long ENTER_MS = 140;
    private static final long EXIT_MS = 180;
    private static final int ORIGIN = 6;
    private static final int BOTTOM_CLEARANCE = 44;

    /** Inner padding of the box, on the 2/4 px grid. */
    private static final int PAD = 4;
    /** Face size including its 1 px black frame (16 px face, drawn at exactly 2x). */
    private static final int FACE = 18;
    /** Left edge of the name and meta lines, relative to the box. */
    private static final int TEXT_X = PAD + FACE + 4;
    /** Name line and meta line, relative to the box top. */
    private static final int NAME_Y = PAD + 1;
    private static final int META_Y = PAD + 11;
    /** Height of the compact box (loading, not found): the face with the same padding all round. */
    private static final int COMPACT_H = PAD + FACE + PAD;
    /** The single divider between the header and the rows. */
    private static final int DIVIDER_Y = PAD + FACE + 3;
    /** Top of the first row. */
    private static final int HEAD_H = DIVIDER_Y + 3;
    private static final int ROW_H = 10;
    /** Space below the last row, so the bottom padding matches the top (a row already ends 1 px below its text). */
    private static final int FOOT_H = PAD - 1;
    /** Space between a peak and the current tier. */
    private static final int PEAK_GAP = 10;
    private static final int MIN_W = 120;
    private static final int MAX_W = 210;

    private static final String SEPARATOR = " \u00B7 ";
    private static final String[] LOADING_DOTS = {"O o o", "o O o", "o o O", "o O o"};

    private static UUID uuid;
    private static String name;
    private static LookupResult result;
    private static boolean offline;
    private static long enteredAt;
    private static long shownAt;
    private static long requestedAt;
    private static int generation;

    private LookupHud() {
    }

    public static void lookup(UUID target, String targetName) {
        long now = System.currentTimeMillis();
        if (now - requestedAt < COOLDOWN_MS) return;
        TierTagger tagger = TierTagger.get();
        if (tagger == null) return;
        requestedAt = now;
        final int request = ++generation;
        uuid = target;
        name = targetName;
        result = null;
        offline = false;
        enteredAt = now;
        shownAt = now;
        Skins.skin(target);
        // A cached player answers inside this call: handled right here, the popup skips its loading frame.
        tagger.lookupProgressive(target, targetName, updated -> onMain(() -> accept(request, updated)))
                .whenComplete((found, error) -> onMain(() -> finish(request, found, error)));
    }

    private static void onMain(Runnable task) {
        Minecraft minecraft = Minecraft.getInstance();
        if (minecraft.isSameThread()) task.run();
        else minecraft.execute(task);
    }

    /** Takes a snapshot of a running lookup; the countdown starts with the first one and is not restarted. */
    private static void accept(int request, LookupResult update) {
        if (request != generation || uuid == null || update == null) return;
        if (result != null && result.isComplete() && !update.isComplete()) return;
        if (update.isEmpty() && !update.isComplete()) return;
        if (result == null) shownAt = System.currentTimeMillis();
        if (update.isEmpty()) offline = primaryUnreachable(uuid);
        result = update;
    }

    private static void finish(int request, LookupResult found, Throwable error) {
        if (request != generation || uuid == null) return;
        if (error == null && found != null) {
            accept(request, found);
        } else if (result == null && !offline) {
            offline = true;
            shownAt = System.currentTimeMillis();
        }
    }

    private static boolean primaryUnreachable(UUID target) {
        TierTagger tagger = TierTagger.get();
        ProfileStore.Entry entry = tagger.store().peek(tagger.primaryList(), target);
        return entry != null && !entry.isResolved();
    }

    public static void render(Gfx gfx) {
        if (uuid == null) return;
        long now = System.currentTimeMillis();
        // Not drawn under the mod's own screens (it would show as a blurred ghost); the countdown keeps running.
        boolean hidden = BaseScreen.current() instanceof BaseScreen;
        if (result == null && !offline) {
            if (!hidden) loading(gfx, now);
            return;
        }
        long elapsed = now - shownAt;
        if (elapsed >= SHOW_MS) {
            uuid = null;
            result = null;
            return;
        }
        if (hidden) return;
        Map.Entry<TierList, PlayerProfile> entry = result == null ? null : result.first();
        if (entry == null) {
            notFound(gfx, now, elapsed);
        } else {
            details(gfx, entry.getKey(), entry.getValue(), now, elapsed);
        }
    }

    /** Left edge of a card {@code width} wide: slides in when it appears and out as its time runs out. */
    private static int cardX(long now, long elapsed, int width) {
        float entered = Theme.easeOut((now - enteredAt) / (float) ENTER_MS);
        int x = ORIGIN - Math.round(10 * (1f - entered));
        long leaving = elapsed - (SHOW_MS - EXIT_MS);
        if (leaving > 0) x -= Math.round(Theme.easeIn(leaving / (float) EXIT_MS) * (width + ORIGIN + 4));
        return x;
    }

    /** Name in white, then a gray "Looking up" with vanilla's pinging dots (as in the server list). */
    private static void loading(Gfx gfx, long now) {
        String label = "Looking up ";
        String dots = LOADING_DOTS[(int) ((now / 300L) % LOADING_DOTS.length)];
        int lineW = Math.max(gfx.width(name), gfx.width(label) + gfx.width(LOADING_DOTS[0]));
        int width = Math.max(MIN_W, TEXT_X + lineW + PAD + 1);
        int x = cardX(now, 0, width);
        int y = ORIGIN;
        compactCard(gfx, x, y, width, name);
        gfx.text(gfx.trim(name, width - TEXT_X - PAD), x + TEXT_X, y + NAME_Y, Palette.TEXT);
        gfx.text(label, x + TEXT_X, y + META_Y, Palette.TEXT_GRAY);
        gfx.text(dots, x + TEXT_X + gfx.width(label), y + META_Y, Palette.TEXT_DARK_GRAY);
    }

    /** Name in white, then the reason: red when the tier list could not be reached, gray when unranked. */
    private static void notFound(Gfx gfx, long now, long elapsed) {
        String status = offline ? "Offline" : "Not ranked";
        int lineW = Math.max(gfx.width(name), gfx.width(status));
        int width = Math.max(MIN_W, TEXT_X + lineW + PAD + 1);
        int x = cardX(now, elapsed, width);
        int y = ORIGIN;
        compactCard(gfx, x, y, width, name);
        gfx.text(gfx.trim(name, width - TEXT_X - PAD), x + TEXT_X, y + NAME_Y, Palette.TEXT);
        gfx.text(status, x + TEXT_X, y + META_Y, offline ? Palette.RED : Palette.TEXT_GRAY);
    }

    private static void compactCard(Gfx gfx, int x, int y, int width, String title) {
        gfx.panel(x, y, width, COMPACT_H, Palette.HUD_BG);
        Theme.avatar(gfx, uuid, title, x + PAD, y + PAD, FACE);
    }

    private static void details(Gfx gfx, TierList list, PlayerProfile profile, long now, long elapsed) {
        TierTagger tagger = TierTagger.get();
        IconStyle icons = tagger.config().icons;
        TierFormat format = tagger.config().tierFormat;
        String title = result.name() != null ? result.name() : name;
        String region = tagger.config().showRegion && profile.region() != null ? profile.region().code() : null;
        String rank = profile.rank() > 0 ? "#" + profile.rank() : null;

        int screenHeight = Minecraft.getInstance().getWindow().getGuiScaledHeight();
        int maxRows = Math.max(1, (screenHeight - ORIGIN - BOTTOM_CLEARANCE - HEAD_H - FOOT_H) / ROW_H);
        int total = profile.rankings().size();
        int shown = total > maxRows ? maxRows - 1 : total;
        List<Map.Entry<GameMode, Ranking>> rows = new ArrayList<Map.Entry<GameMode, Ranking>>(shown);
        for (Map.Entry<GameMode, Ranking> entry : profile.rankings().entrySet()) {
            if (rows.size() >= shown) break;
            rows.add(entry);
        }
        int hidden = total - rows.size();

        // Column widths: tier codes are right-aligned in one column, peaks in another just left of it.
        int tierW = 0;
        int titleW = 0;
        int peakW = 0;
        int iconW = icons == IconStyle.NONE ? 0 : 11;
        for (Map.Entry<GameMode, Ranking> row : rows) {
            Ranking ranking = row.getValue();
            tierW = Math.max(tierW, gfx.tierTextWidth(ranking, format));
            titleW = Math.max(titleW, gfx.width(row.getKey().title()));
            if (ranking.hasHigherPeak()) peakW = Math.max(peakW, 6 + gfx.width(ranking.peak().format(format)) + PEAK_GAP);
        }

        int sepW = gfx.width(SEPARATOR);
        int regionW = region == null ? 0 : gfx.regionWidth(region) + sepW;
        int rankW = rank == null ? 0 : sepW + gfx.width(rank);
        boolean logo = Theme.hasLogo(list);
        int logoW = logo ? 8 + 2 : 0;
        int metaW = regionW + logoW + gfx.width(list.displayName()) + rankW;
        int headerW = TEXT_X + Math.max(gfx.width(title), metaW) + PAD + 1;
        int rowsW = PAD + 1 + iconW + titleW + 6 + peakW + tierW + PAD + 1;
        int width = Theme.clamp(Math.max(headerW, rowsW), MIN_W, MAX_W);
        int height = HEAD_H + (rows.size() + (hidden > 0 ? 1 : 0)) * ROW_H + FOOT_H;
        int x = cardX(now, elapsed, width);
        int y = ORIGIN;
        int textRoom = width - TEXT_X - PAD;

        gfx.panel(x, y, width, height, Palette.HUD_BG);
        Theme.avatar(gfx, uuid, title, x + PAD, y + PAD, FACE);
        gfx.text(gfx.trim(title, textRoom), x + TEXT_X, y + NAME_Y, Palette.TEXT);

        // Meta line: "[EU], logo, MCPVP, #2" split by middle dots, region like the nametag, list gray, rank gold for #1.
        int metaX = x + TEXT_X;
        int metaY = y + META_Y;
        if (region != null) {
            metaX += gfx.region(region, metaX, metaY);
            gfx.text(SEPARATOR, metaX, metaY, Palette.TEXT_DARK_GRAY);
            metaX += sepW;
        }
        if (logo) Theme.listLogo(gfx, list, metaX, metaY - 1, 8);
        metaX += logoW;
        String listName = gfx.trim(list.displayName(), textRoom - regionW - logoW - rankW);
        gfx.text(listName, metaX, metaY, Palette.TEXT_GRAY);
        metaX += gfx.width(listName);
        if (rank != null) {
            gfx.text(SEPARATOR, metaX, metaY, Palette.TEXT_DARK_GRAY);
            metaX += sepW;
            gfx.text(rank, metaX, metaY, Palette.rankColor(profile.rank()));
        }

        gfx.hDivider(x + PAD, x + width - PAD, y + DIVIDER_Y);

        int tierRight = x + width - PAD - 1;
        int tierLeft = tierRight - tierW;
        int rowY = y + HEAD_H;
        for (Map.Entry<GameMode, Ranking> row : rows) {
            GameMode mode = row.getKey();
            Ranking ranking = row.getValue();
            Component icon = Theme.modeIcon(mode, icons);
            if (icon != null) gfx.text(icon, x + PAD + 1, rowY + 1, 0xFFFFFFFF);
            int titleX = x + PAD + 1 + iconW;
            int titleRight = tierLeft - 6;
            if (ranking.hasHigherPeak()) {
                // The peak is quieter than the current tier and kept clear of it, so the tier reads first.
                Tier peak = ranking.peak();
                String code = peak.format(format);
                int codeX = gfx.textRight(code, tierLeft - PEAK_GAP, rowY + 1, Palette.TEXT_DARK_GRAY);
                gfx.caretUpShadowed(codeX - 6, rowY + 3, Palette.TEXT_DARK_GRAY);
                titleRight = codeX - 10;
            }
            gfx.text(gfx.trim(mode.title(), titleRight - titleX), titleX, rowY + 1, Palette.TEXT);
            gfx.tierTextRight(tierRight, rowY + 1, ranking, format);
            rowY += ROW_H;
        }
        if (hidden > 0) gfx.text("+" + hidden + " more", x + PAD + 1, rowY + 1, Palette.TEXT_GRAY);
    }
}
