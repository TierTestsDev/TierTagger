package com.tiertests.tiertagger.gui;

import com.mojang.blaze3d.platform.InputConstants;
import com.tiertests.tiertagger.core.LookupResult;
import com.tiertests.tiertagger.core.ProfileStore;
import com.tiertests.tiertagger.core.TierTagger;
import com.tiertests.tiertagger.core.config.IconStyle;
import com.tiertests.tiertagger.core.model.GameMode;
import com.tiertests.tiertagger.core.model.PlayerProfile;
import com.tiertests.tiertagger.core.model.Ranking;
import com.tiertests.tiertagger.core.model.Strings;
import com.tiertests.tiertagger.core.model.Tier;
import com.tiertests.tiertagger.core.model.TierFormat;
import com.tiertests.tiertagger.core.source.TierList;
import com.tiertests.tiertagger.core.ui.Palette;
import com.tiertests.tiertagger.core.ui.SearchReveal;
import com.tiertests.tiertagger.core.ui.TypingPrefetch;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * Looks a username up on every tier list at once: the player and a list selector on the left, the selected
 * list's gamemodes on the right. The lists are loaded while the name is typed, and the results show all at
 * once, in list order, when every list has answered (see {@link SearchReveal}).
 * Vanilla+ look: vanilla edit box and buttons, server-list style selection, flat black squares, shadowed
 * text, and color only for data (tier tag colors, rank, errors).
 */
public final class SearchScreen extends BaseScreen {
    private static final int HEADER = 30;
    /** Footer band height; the vanilla separator fills its first two rows. */
    private static final int FOOTER = 32;
    private static final int BUTTON_H = 20;
    private static final int DONE_W = 150;
    private static final int TOP = 38;
    /** Space between the content and the footer separator. */
    private static final int MARGIN = 6;
    private static final int ITEM_H = 26;
    private static final int ITEM_PITCH = 28;
    private static final int TILE_H = 15;
    private static final int TILE_PITCH = 17;
    /** Space between the columns of gamemodes; the rows have no boxes, so whitespace separates them. */
    private static final int TILE_GAP = 12;
    /** Height of a recent player button (the vanilla button height). */
    private static final int RECENT_H = 20;
    private static final int RECENT_GAP = 4;
    private static final int PROBLEM_W = 240;
    private static final int PROBLEM_H = 48;
    /** Gap between the plain text bits of a meta line (region, tier, rank, points). */
    private static final int META_GAP = 6;

    private enum Problem {
        NONE, INVALID, NOT_FOUND, NETWORK
    }

    /** A clickable area drawn by hand, rebuilt every frame. */
    private static final class Hit {
        final int x;
        final int y;
        final int w;
        final int h;
        final Runnable action;

        Hit(int x, int y, int w, int h, Runnable action) {
            this.x = x;
            this.y = y;
            this.w = w;
            this.h = h;
            this.action = action;
        }
    }

    private final TierTagger tagger = TierTagger.get();
    private final List<Hit> hits = new ArrayList<Hit>();
    private final SearchReveal reveal = new SearchReveal(tagger);
    private final TypingPrefetch prefetch = new TypingPrefetch(tagger);
    private TierSearchField field;
    private TierButton retry;
    private String query = "";
    private String searched = "";
    /** What is shown: the search's result once {@link #reveal} lets it through, else null. */
    private LookupResult result;
    private Problem problem = Problem.NONE;
    private boolean searching;
    private boolean searchOnOpen;
    private int requestId;
    private TierList selected;
    private boolean userPicked;
    private float scroll;
    private float scrollTarget;
    private int maxScroll;
    private int railScroll;
    private int maxRailScroll;
    private boolean revealSelected;
    /** The recent player under the mouse this frame, for {@link TypingPrefetch#hover}. */
    private String hoveredRecent;

    public SearchScreen(Screen parent) {
        this(parent, null);
    }

    /** Opens with {@code player} already searched. */
    public SearchScreen(Screen parent, String player) {
        super(Component.literal("Player Search"), parent);
        if (player != null) query = player;
        searchOnOpen = player != null;
    }

    @Override
    protected void init() {
        // Vanilla header: the field and its button centered in the band above the separator.
        int barY = (HEADER - Gfx.SEPARATOR_H - BUTTON_H) / 2;
        int fieldW = Theme.clamp(width - 100, 100, 300);
        int groupW = fieldW + 62;
        int groupX = (width - groupW) / 2;
        field = new TierSearchField(this, groupX, barY, fieldW, query, value -> {
            query = value;
            prefetch.typed(value);
        }, this::search);
        addWidget(field.box());
        add(field);
        add(new TierButton(groupX + fieldW + 4, barY, 58, BUTTON_H, "Search", TierButton.Style.PRIMARY,
                this::search));
        // Vanilla footer: a wide Done button below the separator.
        int doneY = height - FOOTER + Gfx.SEPARATOR_H + (FOOTER - Gfx.SEPARATOR_H - BUTTON_H) / 2;
        add(new TierButton((width - DONE_W) / 2, doneY, DONE_W, BUTTON_H, "Done", TierButton.Style.PRIMARY,
                this::onClose));
        retry = add(new TierButton(0, 0, 48, 20, "Retry", TierButton.Style.SECONDARY, this::search));
        retry.visible = false;
        setInitialFocus(field.box());
        tagger.warmUp();
        if (searchOnOpen) {
            searchOnOpen = false;
            search();
        }
    }

    @Override
    public void removed() {
        prefetch.close();
        super.removed();
    }

    // ---- Searching ----

    private void search() {
        String name = field.value().trim();
        if (name.isEmpty()) return;
        final int request = ++requestId;
        prefetch.searched();
        searched = name;
        result = null;
        reveal.reset();
        selected = null;
        userPicked = false;
        resetScroll();
        railScroll = 0;
        if (!Strings.isValidUsername(name)) {
            searching = false;
            problem = Problem.INVALID;
            return;
        }
        problem = Problem.NONE;
        searching = true;
        reveal.start();
        // Cached lists answer inside this call: running their callbacks right here (not on the next frame)
        // shows a cached player without a single frame of placeholders.
        tagger.searchProgressive(name, snapshot -> onMain(() -> accept(request, snapshot)))
                .whenComplete((found, error) -> onMain(() -> finish(request, found, error)));
    }

    private static void onMain(Runnable task) {
        Minecraft minecraft = Minecraft.getInstance();
        if (minecraft.isSameThread()) task.run();
        else minecraft.execute(task);
    }

    private void accept(int request, LookupResult snapshot) {
        if (request != requestId || snapshot == null) return;
        reveal.offer(snapshot);
        if (reveal.latest() != null) Skins.skin(reveal.latest().uuid());
        sync();
    }

    private void finish(int request, LookupResult found, Throwable error) {
        if (request != requestId) return;
        searching = false;
        if (error != null) {
            reveal.finish(null);
            if (reveal.latest() == null) problem = Problem.NETWORK;
        } else if (found == null) {
            reveal.reset();
            problem = Problem.NOT_FOUND;
        } else if (found.isEmpty() && !anyListAnswered(found.uuid())) {
            reveal.reset();
            problem = Problem.NETWORK;
        } else {
            reveal.finish(found);
        }
        sync();
    }

    /** Takes over what {@link #reveal} lets through; the selection follows it until the player picks a list. */
    private void sync() {
        LookupResult shown = reveal.shown();
        if (shown == result) return;
        result = shown;
        autoSelect();
    }

    private boolean anyListAnswered(UUID uuid) {
        for (TierList list : tagger.lists()) {
            ProfileStore.Entry entry = tagger.store().peek(list, uuid);
            if (entry != null && entry.isResolved()) return true;
        }
        return false;
    }

    /**
     * Selects the first list, in list order, that ranks the player (Tier Tests when it does), until the player
     * picks one.
     */
    private void autoSelect() {
        if (result == null) return;
        if (userPicked && result.profiles().containsKey(selected)) return;
        Map.Entry<TierList, PlayerProfile> first = result.first();
        TierList next = first == null ? null : first.getKey();
        if (next != selected) {
            selected = next;
            resetScroll();
        }
    }

    private static Map.Entry<TierList, PlayerProfile> bestList(LookupResult from) {
        Map.Entry<TierList, PlayerProfile> best = null;
        for (Map.Entry<TierList, PlayerProfile> entry : from.profiles().entrySet()) {
            if (best == null || entry.getValue().best().getValue().compareTo(best.getValue().best().getValue()) < 0) {
                best = entry;
            }
        }
        return best;
    }

    private void select(TierList list) {
        userPicked = true;
        if (selected != list) {
            selected = list;
            resetScroll();
        }
    }

    private void resetScroll() {
        scroll = 0;
        scrollTarget = 0;
    }

    // ---- Input ----

    @Override
    protected boolean onKey(int keyCode) {
        if (!(getFocused() instanceof TierButton) && field.submitOnEnter(keyCode)) return true;
        if (keyCode != InputConstants.KEY_UP && keyCode != InputConstants.KEY_DOWN) return false;
        if (result == null || result.isEmpty()) return false;
        List<TierList> ranked = new ArrayList<TierList>(result.profiles().keySet());
        int index = ranked.indexOf(selected) + (keyCode == InputConstants.KEY_UP ? -1 : 1);
        select(ranked.get(Theme.clamp(index, 0, ranked.size() - 1)));
        revealSelected = true;
        return true;
    }

    @Override
    protected boolean onClick(double x, double y, int button) {
        if (button != 0) return false;
        for (Hit hit : hits) {
            if (x >= hit.x && y >= hit.y && x < hit.x + hit.w && y < hit.y + hit.h) {
                playClick();
                hit.action.run();
                return true;
            }
        }
        return false;
    }

    @Override
    protected boolean onScroll(double x, double y, double vertical) {
        if (y < TOP || y >= contentBottom()) return false;
        if (x >= panelX()) {
            scrollTarget = Math.max(0, Math.min(maxScroll, scrollTarget - (float) vertical * TILE_PITCH * 2));
        } else {
            railScroll = Theme.clamp(railScroll - (int) Math.round(vertical * ITEM_PITCH), 0, maxRailScroll);
        }
        return true;
    }

    // ---- Layout ----

    private int contentW() {
        return Math.min(width - 16, 620);
    }

    private int contentX() {
        return (width - contentW()) / 2;
    }

    private int railW() {
        return Theme.clamp((int) (contentW() * 0.34f), 140, 176);
    }

    private int panelX() {
        return contentX() + railW() + 6;
    }

    private int panelW() {
        return contentW() - railW() - 6;
    }

    /** Bottom edge of the content, just above the footer. */
    private int contentBottom() {
        return height - FOOTER - MARGIN;
    }

    // ---- Drawing ----

    @Override
    protected void drawBackground(Gfx gfx) {
        int w = Math.min(PROBLEM_W, width - 16);
        int x = (width - w) / 2;
        int y = TOP + Math.max(0, (contentBottom() - TOP - PROBLEM_H) / 2);
        retry.visible = problem == Problem.NETWORK;
        retry.setX(x + w - retry.getWidth() - 10);
        retry.setY(y + (PROBLEM_H - retry.getHeight()) / 2);
        if (problem != Problem.NONE) drawProblem(gfx, x, y, w);
    }

    private void drawProblem(Gfx gfx, int x, int y, int w) {
        String title;
        String detail;
        if (problem == Problem.INVALID) {
            title = "Not a valid username";
            detail = "Use 3 to 16 letters, numbers or _.";
        } else if (problem == Problem.NOT_FOUND) {
            title = "Account not found";
            detail = "No Minecraft account is called " + searched + ".";
        } else {
            title = "Could not reach the tier lists";
            detail = "Check your connection.";
        }
        int room = w - 20 - (problem == Problem.NETWORK ? retry.getWidth() + 6 : 0);
        Theme.hudCard(gfx, x, y, w, PROBLEM_H, 0, 0);
        gfx.text(gfx.trim(title, room), x + 10, y + 12, Palette.RED);
        gfx.text(gfx.trim(detail, room), x + 10, y + 28, Palette.TEXT_GRAY);
    }

    @Override
    protected void draw(Gfx gfx, int mouseX, int mouseY, float delta) {
        hits.clear();
        prefetch.tick();
        sync();
        if (problem != Problem.NONE) return;
        if (searching) {
            drawDossier(gfx, mouseX, mouseY);
        } else if (result == null) {
            drawIdle(gfx, mouseX, mouseY);
        } else if (result.isEmpty()) {
            drawUnranked(gfx);
        } else {
            drawDossier(gfx, mouseX, mouseY);
        }
    }

    /** Nothing searched yet: a white title, a gray hint and recent players as small vanilla buttons. */
    private void drawIdle(Gfx gfx, int mouseX, int mouseY) {
        List<TierTagger.RecentLookup> recent = tagger.recentLookups();
        int maxRowW = Math.min(360, width - 24);
        List<List<TierTagger.RecentLookup>> rows = new ArrayList<List<TierTagger.RecentLookup>>();
        int rowW = 0;
        for (TierTagger.RecentLookup lookup : recent) {
            int w = recentWidth(gfx, lookup);
            if (rows.isEmpty() || rowW + RECENT_GAP + w > maxRowW) {
                rows.add(new ArrayList<TierTagger.RecentLookup>());
                rowW = w;
            } else {
                rowW += RECENT_GAP + w;
            }
            rows.get(rows.size() - 1).add(lookup);
        }
        int maxRows = Math.max(0, (height - HEADER - FOOTER - 70) / (RECENT_H + RECENT_GAP));
        while (rows.size() > maxRows) rows.remove(rows.size() - 1);

        int blockH = 22 + (rows.isEmpty() ? 0 : 27 + rows.size() * (RECENT_H + RECENT_GAP) - RECENT_GAP);
        int y = HEADER + Math.max(8, (height - HEADER - FOOTER - blockH) / 2);
        gfx.centered(getTitle(), width / 2, y, Palette.TEXT);
        gfx.centered("Search any player across every tier list", width / 2, y + 13, Palette.TEXT_GRAY);
        if (rows.isEmpty()) return;

        y += 36;
        gfx.centered("Recent", width / 2, y, Palette.TEXT_GRAY);
        y += 13;
        hoveredRecent = null;
        for (List<TierTagger.RecentLookup> row : rows) {
            int total = -RECENT_GAP;
            for (TierTagger.RecentLookup lookup : row) total += recentWidth(gfx, lookup) + RECENT_GAP;
            int x = (width - total) / 2;
            for (TierTagger.RecentLookup lookup : row) {
                x += drawRecent(gfx, lookup, x, y, mouseX, mouseY) + RECENT_GAP;
            }
            y += RECENT_H + RECENT_GAP;
        }
        // Loading starts while the pointer rests on a player, so the click usually finds them cached.
        prefetch.hover(hoveredRecent);
    }

    private static boolean hasFace(TierTagger.RecentLookup lookup) {
        return lookup.uuid() != null && Skins.has(lookup.uuid());
    }

    private int recentWidth(Gfx gfx, TierTagger.RecentLookup lookup) {
        return gfx.width(lookup.name()) + 11 + (hasFace(lookup) ? 14 : 0);
    }

    /** A recent player as a small vanilla button with their framed face. Returns its width. */
    private int drawRecent(Gfx gfx, final TierTagger.RecentLookup lookup, int x, int y, int mouseX, int mouseY) {
        int w = recentWidth(gfx, lookup);
        boolean hot = inside(mouseX, mouseY, x, y, w, RECENT_H);
        if (hot) hoveredRecent = lookup.name();
        gfx.vanillaButton(x, y, w, RECENT_H, Gfx.State.of(true, hot));
        int textX = x + 6;
        if (hasFace(lookup)) {
            Theme.avatar(gfx, lookup.uuid(), lookup.name(), x + 6, y + (RECENT_H - 10) / 2, 10);
            textX = x + 20;
        }
        gfx.text(lookup.name(), textX, y + (RECENT_H - 7) / 2, Palette.TEXT);
        hits.add(new Hit(x, y, w, RECENT_H, () -> {
            field.setValue(lookup.name());
            setFocused(field.box());
            search();
        }));
        return w;
    }

    private void drawUnranked(Gfx gfx) {
        int w = Math.min(200, width - 16);
        int x = (width - w) / 2;
        int y = TOP + Math.max(0, (contentBottom() - TOP - 64) / 2);
        Theme.card(gfx, x, y, w, 44, 0);
        Theme.avatar(gfx, result.uuid(), result.name(), x + 5, y + 5, 34);
        gfx.text(gfx.trim(result.name(), w - 50), x + 45, y + 18, Palette.TEXT);
        gfx.centered("Not ranked on any tier list", width / 2, y + 52, Palette.TEXT_GRAY);
    }

    private void drawDossier(Gfx gfx, int mouseX, int mouseY) {
        int x = contentX();
        int railW = railW();
        int heroH = railW < 160 ? 36 : 44;
        int bottom = contentBottom();
        drawHero(gfx, x, TOP, railW, heroH, mouseX, mouseY);
        drawRail(gfx, x, TOP + heroH + 4, railW, bottom, mouseX, mouseY);

        // The panel is as tall as its content (or the rail beside it), so neither column ends in empty space;
        // it only fills the screen, and scrolls, when the content is taller than that.
        int railRows = 0;
        for (TierList list : tagger.lists()) {
            if ((result != null && result.profiles().containsKey(list)) || pending(list)) railRows++;
        }
        int railEnd = TOP + heroH + 4 + Math.max(0, railRows * ITEM_PITCH - (ITEM_PITCH - ITEM_H));
        PlayerProfile profile = result == null ? null : result.profiles().get(selected);
        int columns = columns(panelW());
        int gridRows = profile == null ? 4 : (profile.rankings().size() + columns - 1) / columns;
        int gridEnd = TOP + 30 + gridRows * TILE_PITCH - (TILE_PITCH - TILE_H) + 6;
        int panelH = Theme.clamp(Math.max(gridEnd, railEnd) - TOP, 60, bottom - TOP);
        drawPanel(gfx, panelX(), TOP, panelW(), panelH, mouseX, mouseY);
    }

    private static int columns(int panelW) {
        return Theme.clamp((panelW - 6) / 156, 2, 3);
    }

    /** The player: framed face, name, then a plain meta line "[EU]  LT1  4 lists". */
    private void drawHero(Gfx gfx, int x, int y, int w, int h, int mouseX, int mouseY) {
        Theme.card(gfx, x, y, w, h, 0);
        int frame = h < 44 ? 26 : 34;
        String name = result != null ? result.name() : searched;
        Theme.avatar(gfx, result != null ? result.uuid() : null, name, x + 5, y + (h - frame) / 2, frame);
        int textX = x + frame + 11;
        int right = x + w - 5;
        gfx.text(gfx.trim(name, right - textX), textX, y + (h < 44 ? 7 : 10), Palette.TEXT);
        int rowY = y + (h < 44 ? 20 : 24);

        Map.Entry<TierList, PlayerProfile> best = result == null ? null : bestList(result);
        if (best == null) {
            gfx.shimmer(textX, rowY, Math.min(56, right - textX), 7, 0, System.currentTimeMillis());
            return;
        }
        int metaX = textX;
        String region = region();
        if (region != null && metaX + gfx.regionWidth(region) <= right) {
            metaX += gfx.region(region, metaX, rowY) + META_GAP;
        }
        TierFormat format = tagger.config().tierFormat;
        Map.Entry<GameMode, Ranking> top = best.getValue().best();
        int tierW = gfx.tierTextWidth(top.getValue(), format);
        if (metaX + tierW <= right) {
            gfx.tierTextRight(metaX + tierW, rowY, top.getValue(), format);
            if (inside(mouseX, mouseY, metaX, rowY - 2, tierW, 11)) {
                setTooltip("Best: " + describe(top.getKey(), top.getValue(), format) + " on "
                        + best.getKey().displayName());
            }
            metaX += tierW + META_GAP;
        }
        int count = result.profiles().size();
        String lists = count + (count == 1 ? " list" : " lists");
        if (metaX + gfx.width(lists) <= right) gfx.text(lists, metaX, rowY, Palette.TEXT_GRAY);
    }

    private String region() {
        PlayerProfile shown = result.profiles().get(selected);
        if (shown != null && shown.region() != null) return shown.region().code();
        for (PlayerProfile profile : result.profiles().values()) {
            if (profile.region() != null) return profile.region().code();
        }
        return null;
    }

    /**
     * Whether a list still shows a placeholder: all of them until the results are shown, then only the lists
     * that have not answered yet, each in its own place.
     */
    private boolean pending(TierList list) {
        if (!searching) return false;
        return result == null || !reveal.answered(list);
    }

    /** The tier lists as server-list style entries: flat cards, white outline on the selected one. */
    private void drawRail(Gfx gfx, int x, int top, int w, int bottom, int mouseX, int mouseY) {
        List<TierList> rows = new ArrayList<TierList>();
        TierFormat format = tagger.config().tierFormat;
        int tierW = gfx.width("LT1");
        for (TierList list : tagger.lists()) {
            PlayerProfile profile = result == null ? null : result.profiles().get(list);
            if (profile != null) tierW = Math.max(tierW, gfx.tierTextWidth(profile.best().getValue(), format));
            if (profile != null || pending(list)) rows.add(list);
        }
        int viewH = bottom - top;
        int contentH = rows.size() * ITEM_PITCH - (ITEM_PITCH - ITEM_H);
        maxRailScroll = Math.max(0, contentH - viewH);
        if (revealSelected) {
            int index = rows.indexOf(selected);
            if (index >= 0) {
                railScroll = Math.min(railScroll, index * ITEM_PITCH);
                railScroll = Math.max(railScroll, index * ITEM_PITCH + ITEM_H - viewH);
            }
            revealSelected = false;
        }
        railScroll = Theme.clamp(railScroll, 0, maxRailScroll);
        boolean scrolls = maxRailScroll > 0;
        int itemW = scrolls ? w - Gfx.SCROLLER_W - 2 : w;

        if (scrolls) gfx.scissor(x, top, x + w, bottom);
        int y = top - railScroll;
        for (TierList list : rows) {
            if (y + ITEM_H > top && y < bottom) {
                PlayerProfile profile = result == null ? null : result.profiles().get(list);
                if (profile == null) drawPendingItem(gfx, list, x, y, itemW, tierW);
                else drawItem(gfx, list, profile, x, y, itemW, tierW, top, bottom, mouseX, mouseY);
            }
            y += ITEM_PITCH;
        }
        if (scrolls) {
            gfx.endScissor();
            gfx.vanillaScroller(x + w - Gfx.SCROLLER_W, top, viewH, railScroll, contentH);
        }
    }

    private void drawItem(Gfx gfx, final TierList list, PlayerProfile profile, int x, int y, int w, int tierW,
                          int top, int bottom, int mouseX, int mouseY) {
        boolean current = list == selected;
        boolean hot = mouseY >= top && mouseY < bottom && inside(mouseX, mouseY, x, y, w, ITEM_H);
        Theme.card(gfx, x, y, w, ITEM_H, 0);
        gfx.selection(x, y, w, ITEM_H, current, hot);
        Theme.listLogo(gfx, list, x + 5, y + 5, 16);
        int tierRight = x + w - 6;
        int textX = x + 26;
        int room = tierRight - tierW - 4 - textX;
        gfx.text(gfx.trim(list.displayName(), room), textX, y + 4, Palette.TEXT);
        gfx.text(gfx.trim(summary(profile), room), textX, y + 15, Palette.TEXT_GRAY);
        gfx.tierTextRight(tierRight, y + 9, profile.best().getValue(), tagger.config().tierFormat);

        int hitTop = Math.max(y, top);
        int hitBottom = Math.min(y + ITEM_H, bottom);
        hits.add(new Hit(x, hitTop, w, hitBottom - hitTop, () -> select(list)));
    }

    private void drawPendingItem(Gfx gfx, TierList list, int x, int y, int w, int tierW) {
        long now = System.currentTimeMillis();
        Theme.card(gfx, x, y, w, ITEM_H, 0);
        gfx.shimmer(x + 5, y + 5, 16, 16, 0, now);
        gfx.text(gfx.trim(list.displayName(), w - tierW - 36), x + 26, y + 4, Palette.TEXT_DARK_GRAY);
        gfx.shimmer(x + 26, y + 15, 44, 7, 0, now);
        gfx.shimmer(x + w - 6 - tierW, y + 9, tierW, 7, 0, now);
    }

    private static String summary(PlayerProfile profile) {
        String rank = profile.rank() > 0 ? "#" + profile.rank() : null;
        String points = profile.points() > 0 ? formatPoints(profile.points()) + " pts" : null;
        if (rank != null && points != null) return rank + " · " + points;
        if (rank != null) return rank;
        if (points != null) return points;
        int modes = profile.rankings().size();
        return modes + (modes == 1 ? " mode" : " modes");
    }

    private static int tileWidth(int innerW, int columns) {
        return (innerW - TILE_GAP * (columns - 1)) / columns;
    }

    private void drawPanel(Gfx gfx, int x, int y, int w, int h, int mouseX, int mouseY) {
        Theme.card(gfx, x, y, w, h, 0);
        int gridX = x + 6;
        int gridTop = y + 30;
        int gridBottom = y + h - 6;
        int viewH = gridBottom - gridTop;
        int columns = columns(w);

        PlayerProfile profile = result == null ? null : result.profiles().get(selected);
        if (profile == null) {
            maxScroll = 0;
            int tileW = tileWidth(w - 12, columns);
            long now = System.currentTimeMillis();
            gfx.shimmer(x + 6, y + 7, 16, 16, 0, now);
            gfx.shimmer(x + 27, y + 11, 70, 7, 0, now);
            for (int i = 0; i < columns * 4 && gridTop + i / columns * TILE_PITCH + TILE_H <= gridBottom; i++) {
                gfx.shimmer(gridX + i % columns * (tileW + TILE_GAP), gridTop + i / columns * TILE_PITCH, tileW,
                        TILE_H, 0, now);
            }
            return;
        }
        drawPanelHeader(gfx, selected, profile, x, y, w);

        TierFormat format = tagger.config().tierFormat;
        int tierW = gfx.width("LT1");
        for (Ranking ranking : profile.rankings().values()) {
            tierW = Math.max(tierW, gfx.tierTextWidth(ranking, format));
        }
        int rows = (profile.rankings().size() + columns - 1) / columns;
        int contentH = rows * TILE_PITCH - (TILE_PITCH - TILE_H);
        maxScroll = Math.max(0, contentH - viewH);
        scrollTarget = Math.max(0, Math.min(maxScroll, scrollTarget));
        scroll += (scrollTarget - scroll) * Theme.damp(18f, frameSeconds());
        if (Math.abs(scrollTarget - scroll) < 0.5f) scroll = scrollTarget;
        int offset = Math.round(scroll);
        int innerW = w - 12 - (maxScroll > 0 ? Gfx.SCROLLER_W + 2 : 0);
        int tileW = tileWidth(innerW, columns);

        gfx.scissor(x, gridTop, x + w, gridBottom);
        int index = 0;
        for (Map.Entry<GameMode, Ranking> entry : profile.rankings().entrySet()) {
            int tileX = gridX + index % columns * (tileW + TILE_GAP);
            int tileY = gridTop + index / columns * TILE_PITCH - offset;
            index++;
            if (tileY + TILE_H <= gridTop || tileY >= gridBottom) continue;
            boolean hot = mouseY >= gridTop && mouseY < gridBottom
                    && inside(mouseX, mouseY, tileX, tileY, tileW, TILE_H);
            boolean trimmed = drawTile(gfx, entry.getKey(), entry.getValue(), tileX, tileY, tileW, tierW, hot, format);
            // Only when it adds something the tile does not already show.
            Ranking ranking = entry.getValue();
            if (hot && (trimmed || ranking.hasHigherPeak() || ranking.retired())) {
                setTooltip(describe(entry.getKey(), ranking, format));
            }
        }
        gfx.endScissor();
        if (maxScroll > 0) gfx.vanillaScroller(x + w - 6 - Gfx.SCROLLER_W, gridTop, viewH, scroll, contentH);
    }

    /** Logo, white name, then plain right-aligned meta: "[EU]  #2  255 pts". */
    private void drawPanelHeader(Gfx gfx, TierList list, PlayerProfile profile, int x, int y, int w) {
        Theme.listLogo(gfx, list, x + 6, y + 7, 16);
        int titleX = x + 27;
        String name = list.displayName();
        Component title = Component.literal(name);
        String region = profile.region() != null ? profile.region().code() : null;
        String rank = profile.rank() > 0 ? "#" + profile.rank() : null;
        String points = profile.points() > 0 ? formatPoints(profile.points()) + " pts" : null;

        // The meta gives way to the list's name, points first, then region.
        int room = x + w - 8 - titleX - gfx.width(title) - 8;
        if (metaWidth(gfx, region, rank, points) > room) points = null;
        if (metaWidth(gfx, region, rank, points) > room) region = null;

        int meta = metaWidth(gfx, region, rank, points);
        int metaX = x + w - 8 - meta;
        int nameRoom = metaX - 8 - titleX + (meta == 0 ? 8 : 0);
        int textY = y + 11;
        if (gfx.width(title) <= nameRoom) gfx.text(title, titleX, textY, Palette.TEXT);
        else gfx.text(gfx.trim(name, nameRoom), titleX, textY, Palette.TEXT);

        if (region != null) metaX += gfx.region(region, metaX, textY) + META_GAP;
        if (rank != null) {
            gfx.text(rank, metaX, textY, Palette.rankColor(profile.rank()));
            metaX += gfx.width(rank) + META_GAP;
        }
        if (points != null) gfx.text(points, metaX, textY, Palette.TEXT_GRAY);
    }

    private static int metaWidth(Gfx gfx, String region, String rank, String points) {
        int width = 0;
        if (region != null) width += gfx.regionWidth(region) + META_GAP;
        if (rank != null) width += gfx.width(rank) + META_GAP;
        if (points != null) width += gfx.width(points) + META_GAP;
        return Math.max(0, width - META_GAP);
    }

    /**
     * A gamemode as a plain row on the panel (no box of its own): icon, white name, quiet peak, tier in its tag
     * color on the right. Hovering tints the row like a vanilla list entry. Returns whether the name was cut.
     */
    private boolean drawTile(Gfx gfx, GameMode mode, Ranking ranking, int x, int y, int w, int tierW, boolean hot,
                             TierFormat format) {
        if (hot) gfx.rect(x, y, w, TILE_H, Palette.ROW_HOVER);
        IconStyle icons = tagger.config().icons;
        Component icon = Theme.modeIcon(mode, icons);
        if (icon != null) gfx.text(icon, x + 4, y + 4, Palette.TEXT);
        int titleX = x + (icons == IconStyle.NONE ? 5 : 15);
        int tierRight = x + w - 4;
        int tierLeft = tierRight - tierW;
        int titleRight = tierLeft - 4;
        if (ranking.hasHigherPeak()) {
            Tier peak = ranking.peak();
            if (w < 150) {
                gfx.caretUpShadowed(tierLeft - 8, y + 6, Palette.TEXT_DARK_GRAY);
                titleRight = tierLeft - 11;
            } else {
                // Quieter than the current tier and kept clear of it, so the tier reads first.
                String code = peak.format(format);
                int codeX = tierLeft - 8 - gfx.width(code);
                gfx.caretUpShadowed(codeX - 7, y + 6, Palette.TEXT_DARK_GRAY);
                gfx.text(code, codeX, y + 4, Palette.TEXT_DARK_GRAY);
                titleRight = codeX - 10;
            }
        }
        String title = gfx.trim(mode.title(), titleRight - titleX);
        gfx.text(title, titleX, y + 4, Palette.TEXT);
        gfx.tierTextRight(tierRight, y + 4, ranking, format);
        return !title.equals(mode.title());
    }

    private static String describe(GameMode mode, Ranking ranking, TierFormat format) {
        StringBuilder text = new StringBuilder(mode.title()).append(" · ").append(ranking.tier().format(format));
        if (ranking.hasHigherPeak()) text.append(" · Peak ").append(ranking.peak().format(format));
        if (ranking.retired()) text.append(" · Retired");
        return text.toString();
    }

    private static boolean inside(int mouseX, int mouseY, int x, int y, int w, int h) {
        return mouseX >= x && mouseY >= y && mouseX < x + w && mouseY < y + h;
    }

    private static String formatPoints(double points) {
        return points == Math.rint(points) ? String.valueOf((long) points) : String.valueOf(points);
    }
}
