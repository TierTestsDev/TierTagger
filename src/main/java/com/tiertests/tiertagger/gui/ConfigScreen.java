package com.tiertests.tiertagger.gui;

import com.tiertests.tiertagger.TierTaggerClient;
import com.tiertests.tiertagger.core.ProfileStore;
import com.tiertests.tiertagger.core.Settings;
import com.tiertests.tiertagger.core.TierTagger;
import com.tiertests.tiertagger.core.config.DisplayMode;
import com.tiertests.tiertagger.core.config.TaggerConfig;
import com.tiertests.tiertagger.core.model.Badge;
import com.tiertests.tiertagger.core.model.GameMode;
import com.tiertests.tiertagger.core.model.PlayerProfile;
import com.tiertests.tiertagger.core.model.Ranking;
import com.tiertests.tiertagger.core.model.Region;
import com.tiertests.tiertagger.core.model.Tier;
import com.tiertests.tiertagger.core.source.TierList;
import com.tiertests.tiertagger.core.text.Tag;
import com.tiertests.tiertagger.core.text.TagBuilder;
import com.tiertests.tiertagger.core.text.Text;
import com.tiertests.tiertagger.core.ui.Palette;
import com.tiertests.tiertagger.render.Components;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.MutableComponent;
import net.minecraft.resources.Identifier;

import java.util.List;
import java.util.UUID;

/** Settings beside a live preview of your own nametag. */
public final class ConfigScreen extends BaseScreen {
    /** The Discord logo as a white glyph, like vanilla's sprite-icon buttons (language, accessibility). */
    private static final Identifier DISCORD_ICON = TierTaggerClient.id("textures/gui/discord_white.png");

    /** Header band height; the vanilla separator fills its last two rows. */
    private static final int HEADER = 30;
    /** Footer band height; the vanilla separator fills its first two rows. */
    private static final int FOOTER = 32;
    /** Vanilla button height, used for every button on the screen. */
    private static final int BUTTON_H = 20;
    /** Vanilla spacing between rows of buttons (20 high, 4 apart). */
    private static final int ROW_PITCH = BUTTON_H + 4;
    /** Gap between the two columns of a card. */
    private static final int COLUMN_GAP = 4;
    private static final int DONE_W = 150;
    /** Footer button width on narrow screens, where Refresh Cache sits beside Done. */
    private static final int NARROW_BUTTON_W = 110;
    private static final int NARROW_WIDTH = 400;
    /** Inner padding of the flat cards. */
    private static final int PAD = 6;
    /** Top of the first row of a card, below its centered heading. */
    private static final int FIRST_ROW = 18;
    /** The preview stage: one step darker than the card it sits in, flat and square. */
    private static final int STAGE = 0x40000000;
    /** Vanilla's nametag background (25% black). */
    private static final int NAMETAG_BG = 0x40000000;
    private static final long REFRESHED_MS = 1200;

    private static final String LIST_TIP = "Which tier list the tag shows.";
    private static final String SECOND_TIP = "Show a second tier list next to the first one.";
    private static final String MODE_TIP = "Best tier shows a player's highest tier. A gamemode shows their tier in it, "
            + "or their best tier if they are not ranked in it. Rank shows their overall position.";
    private static final String SECOND_MODE_OFF_TIP = "Pick a Secondary list first.";
    private static final String POSITION_TIP = "Where tiers go: before the name, after it, or one tag on each side. "
            + "Both Sides needs a Secondary list.";
    private static final String FORMAT_TIP = "How tiers are written: HT1 / LT5 codes or S / F letter grades (for example HT3 as B-).";

    private final TierTagger tagger = TierTagger.get();
    private final Settings settings = tagger.settings();

    private TierCycle secondMode;
    private boolean narrow;
    private int grow;
    private int left;
    private int contentW;
    private int top;
    private int leftW;
    private int cardAH;
    private int cardBH;
    private int previewX;
    private int previewW;
    private int blockH;
    /** The list whose preview stopped loading, so that background retries do not flash the shimmer again. */
    private TierList settledList;

    public ConfigScreen(Screen parent) {
        super(Component.literal("Tier Tagger"), parent);
    }

    @Override
    protected void init() {
        computeLayout();
        // Every control sits on one two-column grid: same left edge, same middle gutter.
        int rowX = left + PAD;
        int rowW = leftW - PAD * 2;
        int colW = (rowW - COLUMN_GAP + 1) / 2;
        int col2X = rowX + colW + COLUMN_GAP;
        int col2W = rowW - COLUMN_GAP - colW;

        int y = top + FIRST_ROW;
        add(new TierCycle(rowX, y, colW, "Primary", settings::primaryListLabel, null, settings::cyclePrimaryList)
                .tooltip(LIST_TIP));
        add(new TierCycle(col2X, y, col2W, "Mode", settings::primaryModeLabel, settings::primaryMode,
                settings::cyclePrimaryMode).tooltip(MODE_TIP));
        y += ROW_PITCH + grow;
        add(new TierCycle(rowX, y, colW, "Secondary", settings::secondaryListLabel, null,
                settings::cycleSecondaryList).tooltip(SECOND_TIP));
        secondMode = add(new TierCycle(col2X, y, col2W, "Mode", settings::secondaryModeLabel, settings::secondaryMode,
                settings::cycleSecondaryMode).tooltip(MODE_TIP));

        y = top + cardAH + 6 + FIRST_ROW;
        add(new TierCycle(rowX, y, colW, "Position", settings::layoutLabel, null, settings::cycleLayout)
                .tooltip(POSITION_TIP));
        add(new TierCycle(col2X, y, col2W, "Tier Format", settings::tierFormatLabel, null, settings::cycleTierFormat)
                .tooltip(FORMAT_TIP));
        y += ROW_PITCH + grow;
        add(new TierToggle(rowX, y, colW, "Icons", settings::iconsOn, settings::toggleIcons)
                .tooltip("Gamemode icons next to tiers."));
        add(new TierToggle(col2X, y, col2W, "Region", settings::regionOn, settings::toggleRegion)
                .tooltip("The player's region, like NA or EU."));
        y += ROW_PITCH + grow;
        add(new TierToggle(rowX, y, colW, "Badge", settings::badgeOn, settings::toggleBadge)
                .tooltip("The Tier Tests badge next to tiers."));
        add(new TierToggle(col2X, y, col2W, "Tab List", settings::tabOn, settings::toggleTab)
                .tooltip("Show tiers in the player list too."));

        initHeader();
        initFooter();
        updateStates();
    }

    private void computeLayout() {
        narrow = width < NARROW_WIDTH;
        grow = height >= 300 ? 4 : 0;
        contentW = Math.min(width - 16, 600);
        left = (width - contentW) / 2;
        if (narrow) {
            leftW = contentW;
            previewW = 0;
        } else {
            previewW = Theme.clamp((int) (contentW * 0.32f), 150, 200);
            int gap = contentW <= 420 ? 6 : 8;
            leftW = contentW - previewW - gap;
            previewX = left + leftW + gap;
        }
        // Heading, two rows of 20 px buttons 4 apart, bottom padding; the Display card has three rows.
        cardAH = FIRST_ROW + ROW_PITCH + BUTTON_H + PAD + grow * 2;
        cardBH = FIRST_ROW + ROW_PITCH * 2 + BUTTON_H + PAD + grow * 3 + (narrow ? 22 : 0);
        blockH = cardAH + 6 + cardBH;
        top = HEADER + Math.max(2, (height - HEADER - FOOTER - blockH) / 2);
    }

    /** Top of the header buttons, centered in the band above the separator. */
    private static int headerButtonY() {
        return (HEADER - Gfx.SEPARATOR_H - BUTTON_H) / 2;
    }

    /** Top of the footer buttons, centered in the band below the separator. */
    private int footerButtonY() {
        return height - FOOTER + Gfx.SEPARATOR_H + (FOOTER - Gfx.SEPARATOR_H - BUTTON_H) / 2;
    }

    /** Left edge of the Search Player button, the leftmost of the header buttons on the right. */
    private int searchButtonX() {
        return left + contentW - BUTTON_H - 4 - (font.width("Search Player") + 16);
    }

    /** The title is centered like vanilla's, unless that would run into the header buttons. */
    private int titleX() {
        int titleW = font.width(getTitle());
        int centered = (width - titleW) / 2;
        return centered + titleW + 6 <= searchButtonX() ? centered : left;
    }

    private void initHeader() {
        int right = left + contentW;
        int y = headerButtonY();
        int discordX = right - BUTTON_H;
        int searchX = searchButtonX();
        int searchW = discordX - 4 - searchX;
        add(new TierButton(searchX, y, searchW, BUTTON_H, "Search Player", TierButton.Style.SECONDARY,
                () -> open(new SearchScreen(this))));
        add(new TierButton(discordX, y, BUTTON_H, BUTTON_H, "", TierButton.Style.GHOST, this::openDiscord)
                .icon(DISCORD_ICON, 14, 128).narration("Tier Tests Discord").tooltip("Tier Tests Discord"));

        String update = tagger.availableUpdate();
        if (update != null) {
            // Left of a centered title, or after a title that had to move left.
            int titleX = titleX();
            int x = titleX == left ? left + font.width(getTitle()) + 8 : left;
            int limit = titleX == left ? searchX - 4 : titleX - 6;
            int w = Math.min(font.width("Update " + update) + 16, limit - x);
            if (w > 30) {
                add(new TierButton(x, y, w, BUTTON_H, "Update " + update, TierButton.Style.GOLD,
                        () -> openLink(TierTagger.MODRINTH_URL)).tooltip("Open Tier Tagger on Modrinth"));
            }
        }
    }

    private void initFooter() {
        int y = footerButtonY();

        final TierButton[] refresh = new TierButton[1];
        Runnable action = () -> {
            tagger.refreshAll();
            settledList = null;
            refresh[0].success("Refreshed!", REFRESHED_MS);
        };
        if (narrow) {
            // Vanilla footer row: the two buttons side by side, centered.
            int buttonW = Math.min(NARROW_BUTTON_W, (width - 16 - 4) / 2);
            int rowX = (width - buttonW * 2 - 4) / 2;
            refresh[0] = new TierButton(rowX, y, buttonW, BUTTON_H, "Refresh Cache", TierButton.Style.SECONDARY,
                    action);
            add(new TierButton(rowX + buttonW + 4, y, buttonW, BUTTON_H, "Done", TierButton.Style.PRIMARY,
                    this::onClose));
        } else {
            refresh[0] = new TierButton(previewX + PAD, top + blockH - PAD - BUTTON_H, previewW - PAD * 2,
                    BUTTON_H, "Refresh Cache", TierButton.Style.SECONDARY, action);
            add(new TierButton((width - DONE_W) / 2, y, DONE_W, BUTTON_H, "Done", TierButton.Style.PRIMARY,
                    this::onClose));
        }
        add(refresh[0].tooltip("Fetch every player's tiers again."));
    }

    /** Left edge of the footer buttons, so the version text can stay clear of them. */
    private int footerButtonsLeft() {
        if (!narrow) return (width - DONE_W) / 2;
        int buttonW = Math.min(NARROW_BUTTON_W, (width - 16 - 4) / 2);
        return (width - buttonW * 2 - 4) / 2;
    }

    private void openDiscord() {
        String url = tagger.discordInvite();
        if (TierTagger.isTrustedInvite(url)) openLink(url);
    }

    private void updateStates() {
        if (secondMode == null) return;
        secondMode.active = settings.secondaryEnabled();
        secondMode.tooltip(secondMode.active ? MODE_TIP : SECOND_MODE_OFF_TIP);
    }

    @Override
    protected void drawBackground(Gfx gfx) {
        updateStates();
        // Header and footer are plain transparent bands over the blurred world, no separator lines.
        // White title, on the same baseline as the labels of the header buttons.
        gfx.text(getTitle(), titleX(), headerButtonY() + (BUTTON_H - 7) / 2, Palette.TEXT);
        drawVersion(gfx);

        // Flat square cards, each with a white title-case heading centered over its rows.
        Theme.card(gfx, left, top, leftW, cardAH, 0);
        gfx.centered("Tag Source", left + leftW / 2, top + PAD, Palette.TEXT);

        int cardB = top + cardAH + 6;
        Theme.card(gfx, left, cardB, leftW, cardBH, 0);
        gfx.centered("Display", left + leftW / 2, cardB + PAD, Palette.TEXT);

        if (narrow) {
            drawInlinePreview(gfx, left + PAD, cardB + FIRST_ROW + ROW_PITCH * 3 + grow * 2, leftW - PAD * 2, 18);
        } else {
            drawPreviewCard(gfx, previewX, top, previewW, blockH);
        }
    }

    /** The mod version, gray, left in the footer; shortened so it never runs under the buttons. */
    private void drawVersion(Gfx gfx) {
        int x = 8;
        String version = gfx.trim("v" + tagger.platform().modVersion(), footerButtonsLeft() - 6 - x);
        if (!version.isEmpty()) gfx.text(version, x, footerButtonY() + (BUTTON_H - 7) / 2, Palette.TEXT_GRAY);
    }

    @Override
    protected void draw(Gfx gfx, int mouseX, int mouseY, float delta) {
    }

    // ---- Preview ----

    /** What the preview shows: your real tag, a sample built from the settings, or nothing while loading. */
    private static final class Preview {
        final UUID uuid;
        final Component nametag;
        final String caption;

        Preview(UUID uuid, Component nametag, String caption) {
            this.uuid = uuid;
            this.nametag = nametag;
            this.caption = caption;
        }

        boolean loading() {
            return nametag == null;
        }
    }

    private Preview preview() {
        LocalPlayer player = minecraft.player;
        UUID uuid = player != null ? player.getUUID() : minecraft.getUser().getProfileId();
        String name = player != null ? player.getScoreboardName() : minecraft.getUser().getName();
        Component tagged = Components.decorate(uuid, name, Component.literal(name), false);
        if (tagged != null) return new Preview(uuid, tagged, "Your tag");

        TierList list = tagger.primaryList();
        ProfileStore.Entry entry = tagger.store().entry(list, uuid, name);
        if (list != settledList && entry.isLoading() && !entry.isResolved()) {
            return new Preview(uuid, null, "Loading...");
        }
        settledList = list;
        return new Preview(uuid, sampleTag(uuid, name), "Sample preview");
    }

    /** A made-up ranking run through the real tag builder, so every setting shows even for unranked players. */
    private Component sampleTag(UUID uuid, String name) {
        TaggerConfig config = tagger.config();
        TagBuilder builder = tagger.tagBuilder();
        PlayerProfile[] profile = new PlayerProfile[1];
        Text primary = sampleSlot(uuid, config.primary, settings.primaryMode(), Tier.HT3, "sword", profile);
        Text secondary = Text.EMPTY;
        if (config.secondary.enabled) {
            secondary = sampleSlot(uuid, config.secondary, settings.secondaryMode(), Tier.LT2, "axe",
                    new PlayerProfile[1]);
        }
        Text.Builder detailed = Text.builder().append(primary);
        Badge badge = config.showBadge ? new Badge("★", 0xFFAA00) : null;
        builder.appendDetails(detailed, profile[0], badge, config);
        Tag tag = builder.compose(detailed.build(), secondary, config);

        MutableComponent out = Component.empty();
        if (tag == null) return out.append(name);
        return out.append(Components.of(tag.prefix())).append(name).append(Components.of(tag.suffix()));
    }

    private Text sampleSlot(UUID uuid, TaggerConfig.Slot slot, GameMode selected, Tier tier, String fallbackMode,
                            PlayerProfile[] built) {
        GameMode mode = selected;
        if (mode == null) {
            List<GameMode> modes = tagger.list(slot.list).modes();
            mode = tagger.list(slot.list).findMode(fallbackMode);
            if (mode == null) mode = modes.isEmpty() ? new GameMode(fallbackMode, null) : modes.get(0);
        }
        PlayerProfile profile = PlayerProfile.builder(uuid)
                .ranking(mode, new Ranking(tier, null, false))
                .region(Region.parse("NA"))
                .rank(53)
                .build();
        built[0] = profile;
        DisplayMode display = TaggerConfig.Slot.BEST.equals(slot.mode) ? DisplayMode.BEST
                : TaggerConfig.Slot.RANK.equals(slot.mode) ? DisplayMode.RANK : DisplayMode.SELECTED_OR_BEST;
        TagBuilder builder = tagger.tagBuilder();
        return builder.slot(builder.pick(profile, mode, display, null), tagger.config());
    }

    private void drawPreviewCard(Gfx gfx, int x, int y, int w, int h) {
        Theme.card(gfx, x, y, w, h, 0);

        // The stage fills the card down to 4 px above the Refresh Cache button.
        int stageX = x + PAD;
        int stageY = y + PAD;
        int stageW = w - PAD * 2;
        int stageH = h - PAD * 2 - BUTTON_H - 4;
        drawStage(gfx, stageX, stageY, stageW, stageH);

        Preview preview = preview();
        int tagY = stageY + 6;
        if (preview.loading()) gfx.shimmer(stageX + stageW / 2 - 36, tagY - 1, 72, 10, 0, System.currentTimeMillis());
        else drawNametag(gfx, preview.nametag, stageX, tagY, stageW);

        int areaTop = tagY + 12;
        int areaBottom = stageY + stageH - 6;
        int area = areaBottom - areaTop;
        int bodyH = area >= 96 ? 96 : area >= 64 ? 64 : area & ~1;
        if (bodyH >= 32) {
            int bodyW = bodyH / 2;
            int bodyX = stageX + (stageW - bodyW) / 2;
            int bodyY = areaTop + (area - bodyH) / 2;
            if (Skins.has(preview.uuid)) Skins.body(gfx, preview.uuid, bodyX, bodyY, bodyW, bodyH);
            else drawSilhouette(gfx, bodyX, bodyY, bodyH);
        }
    }

    private void drawInlinePreview(Gfx gfx, int x, int y, int w, int h) {
        drawStage(gfx, x, y, w, h);
        Preview preview = preview();
        if (preview.loading()) {
            gfx.shimmer(x + w / 2 - 36, y + 4, 72, 10, 0, System.currentTimeMillis());
            return;
        }
        drawNametag(gfx, preview.nametag, x, y + 5, w);
    }

    /** A flat, square area one step darker than the card, with no border. */
    private void drawStage(Gfx gfx, int x, int y, int w, int h) {
        gfx.rect(x, y, w, h, STAGE);
    }

    /** The nametag as the game draws it; one too wide for the box scrolls back and forth. */
    private void drawNametag(Gfx gfx, Component nametag, int x, int y, int w) {
        int textW = gfx.width(nametag);
        if (textW <= w - 8) {
            int textX = x + (w - textW) / 2;
            gfx.rect(textX - 2, y - 1, textW + 3, 10, NAMETAG_BG);
            gfx.text(nametag, textX, y, Palette.TEXT);
            return;
        }
        int overflow = textW - (w - 8);
        long travel = overflow * 40L;
        long pause = 900;
        long t = System.currentTimeMillis() % (2 * (travel + pause));
        long moved;
        if (t < pause) moved = 0;
        else if (t < pause + travel) moved = t - pause;
        else if (t < 2 * pause + travel) moved = travel;
        else moved = 2 * (pause + travel) - t;
        gfx.scissor(x + 3, y - 2, x + w - 3, y + 11);
        int textX = x + 4 - (int) (moved / 40L);
        gfx.rect(textX - 2, y - 1, textW + 3, 10, NAMETAG_BG);
        gfx.text(nametag, textX, y, Palette.TEXT);
        gfx.endScissor();
    }

    /** Stands in for the body until the skin has loaded. */
    private void drawSilhouette(Gfx gfx, int x, int y, int h) {
        int unit = h / 8;
        int color = 0x12FFFFFF;
        gfx.rect(x + unit, y, unit * 2, unit * 2, color);
        gfx.rect(x, y + unit * 2, unit * 4, unit * 3, color);
        gfx.rect(x + unit, y + unit * 5, unit * 2, unit * 3, color);
    }
}
