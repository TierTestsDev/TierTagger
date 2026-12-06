package com.tiertests.tiertagger.ornithe.gui;

import com.tiertests.tiertagger.core.Settings;
import com.tiertests.tiertagger.core.TierTagger;
import com.tiertests.tiertagger.core.text.Tag;
import com.tiertests.tiertagger.core.ui.Palette;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screen.ConfirmationListener;
import net.minecraft.client.gui.screen.Screen;
import net.minecraft.client.gui.screen.game.ConfirmChatLinkScreen;
import net.minecraft.client.gui.widget.ButtonWidget;

import java.awt.Desktop;
import java.net.URI;
import java.util.ArrayList;
import java.util.List;

/** Vanilla styled settings screen for Ornithe 1.8.9, with a live preview of your own nametag. */
public final class ConfigScreen extends Screen implements ConfirmationListener {
    private static final int SEARCH = 100;
    private static final int DONE = 101;
    private static final int UPDATE = 102;
    private static final int DISCORD = 103;

    private static final int HEADER_H = 28;
    private static final int FOOTER_H = 34;
    private static final int GRID_TOP = 42;
    private static final int CARD_W = 310;

    private final Screen parent;
    private final TierTagger tagger = TierTagger.get();
    private final Settings settings = tagger.settings();
    private final List<Option> options = new ArrayList<Option>();
    private int previewTop;
    private int previewBottom;
    private String pendingLink;

    private interface Value {
        String get();
    }

    private static final class Option {
        final StoneButton button;
        final String label;
        final Value value;
        final Runnable action;

        Option(StoneButton button, String label, Value value, Runnable action) {
            this.button = button;
            this.label = label;
            this.value = value;
            this.action = action;
        }
    }

    /** A vanilla widgets.png button; option buttons read "Label: Value" in the button text color, like Options. */
    private static final class StoneButton extends ButtonWidget {
        private final int style;
        private String label;
        private String valueText;

        StoneButton(int id, int x, int y, int w, int h, String text, int style) {
            super(id, x, y, w, h, text);
            this.style = style;
        }

        void setOption(String label, String valueText) {
            this.label = label;
            this.valueText = valueText;
            this.message = label + ": " + valueText;
        }

        @Override
        public void render(Minecraft client, int mouseX, int mouseY) {
            if (!visible) return;
            hovered = mouseX >= x && mouseY >= y && mouseX < x + width && mouseY < y + height;
            Draw.stoneButton(x, y, width, height, hovered, active);
            int textY = y + (height - 8) / 2;
            int base = Draw.buttonTextColor(hovered, active);
            if (label != null) {
                int valColor = base;
                String prefix = label + ": ";
                int valW = Draw.width(valueText);
                String shownPrefix = Draw.trim(label, Math.max(8, width - 8 - valW - Draw.width(": "))) + ": ";
                if (Draw.width(prefix) + valW <= width - 8) shownPrefix = prefix;
                int totalW = Draw.width(shownPrefix) + valW;
                int tx = x + (width - totalW) / 2;
                Draw.text(shownPrefix, tx, textY, base);
                Draw.text(valueText, tx + Draw.width(shownPrefix), textY, valColor);
            } else {
                int color = active && style == Draw.BTN_GOLD ? (hovered ? Palette.YELLOW : Palette.GOLD) : base;
                Draw.centered(Draw.trim(message, width - 6), x + width / 2, textY, color);
            }
        }
    }

    public ConfigScreen(Screen parent) {
        this.parent = parent;
    }

    @Override
    public void init() {
        buttons.clear();
        options.clear();
        add("Tier List", new Value() { public String get() { return settings.primaryListLabel(); } },
                new Runnable() { public void run() { settings.cyclePrimaryList(); } });
        add("Gamemode", new Value() { public String get() { return settings.primaryModeLabel(); } },
                new Runnable() { public void run() { settings.cyclePrimaryMode(); } });
        add("Second Tag", new Value() { public String get() { return settings.secondaryListLabel(); } },
                new Runnable() { public void run() { settings.cycleSecondaryList(); } });
        add("Second Gamemode", new Value() { public String get() { return settings.secondaryModeLabel(); } },
                new Runnable() { public void run() { settings.cycleSecondaryMode(); } });
        add("Position", new Value() { public String get() { return settings.layoutLabel(); } },
                new Runnable() { public void run() { settings.cycleLayout(); } });
        add("Tier Format", new Value() { public String get() { return settings.tierFormatLabel(); } },
                new Runnable() { public void run() { settings.cycleTierFormat(); } });
        add("Icons", new Value() { public String get() { return onOff(settings.iconsOn()); } },
                new Runnable() { public void run() { settings.toggleIcons(); } });
        add("Region", new Value() { public String get() { return onOff(settings.regionOn()); } },
                new Runnable() { public void run() { settings.toggleRegion(); } });
        add("Badge", new Value() { public String get() { return onOff(settings.badgeOn()); } },
                new Runnable() { public void run() { settings.toggleBadge(); } });
        add("Tab List", new Value() { public String get() { return onOff(settings.tabOn()); } },
                new Runnable() { public void run() { settings.toggleTab(); } });

        int footerY = height - FOOTER_H + 7;
        buttons.add(new StoneButton(SEARCH, width / 2 - 155, footerY, 150, 20, "Search Player", Draw.BTN_DEFAULT));
        buttons.add(new StoneButton(DONE, width / 2 + 5, footerY, 150, 20, "Done", Draw.BTN_DEFAULT));
        buttons.add(new StoneButton(DISCORD, width - 58, footerY, 50, 20, "Discord", Draw.BTN_DEFAULT));
        String update = tagger.availableUpdate();
        if (update != null) {
            buttons.add(new StoneButton(UPDATE, width - 108, 4, 100, 20, "Update " + update, Draw.BTN_GOLD));
        }

        Option last = options.get(options.size() - 1);
        previewTop = last.button.y + 20 + 10;
        previewBottom = height - FOOTER_H - 8;
        updateLabels();
    }

    private void add(String label, Value value, Runnable action) {
        int index = options.size();
        int x = index % 2 == 0 ? width / 2 - 155 : width / 2 + 5;
        int y = GRID_TOP + 24 * (index / 2);
        StoneButton button = new StoneButton(index, x, y, 150, 20, "", Draw.BTN_DEFAULT);
        buttons.add(button);
        options.add(new Option(button, label, value, action));
    }

    private void updateLabels() {
        for (Option option : options) option.button.setOption(option.label, option.value.get());
        options.get(3).button.active = settings.secondaryEnabled();
    }

    @Override
    protected void buttonClicked(ButtonWidget button) {
        if (button.id < options.size()) {
            options.get(button.id).action.run();
        } else if (button.id == SEARCH) {
            minecraft.openScreen(new SearchScreen(this, null));
        } else if (button.id == DONE) {
            minecraft.openScreen(parent);
        } else if (button.id == UPDATE) {
            confirmLink(TierTagger.MODRINTH_URL);
        } else if (button.id == DISCORD && TierTagger.isTrustedInvite(tagger.discordInvite())) {
            confirmLink(tagger.discordInvite());
        }
        updateLabels();
    }

    private void confirmLink(String url) {
        pendingLink = url;
        minecraft.openScreen(new ConfirmChatLinkScreen(this, url, 0, false));
    }

    @Override
    public void confirmResult(boolean result, int id) {
        if (result && pendingLink != null) {
            try {
                Desktop.getDesktop().browse(new URI(pendingLink));
            } catch (Exception ignored) {
            }
        }
        pendingLink = null;
        minecraft.openScreen(this);
    }

    @Override
    public void tick() {
        updateLabels();
    }

    @Override
    public void render(int mouseX, int mouseY, float partialTicks) {
        renderBackground();

        Draw.centered("Tier Tagger", width / 2, 10, Palette.TEXT);

        drawPreview(width / 2 - CARD_W / 2);
        super.render(mouseX, mouseY, partialTicks);
    }

    /** Your own nametag on your skin inside a flat card, so changes show up right away. */
    private void drawPreview(int cardX) {
        int cardH = previewBottom - previewTop;
        if (minecraft.player == null || cardH < 20) return;

        Draw.panel(cardX, previewTop, CARD_W, cardH);

        String name = minecraft.player.getName();
        Tag tag = tagger.tag(minecraft.player.getUuid(), name, false);
        boolean resolved = tagger.store().entry(tagger.primaryList(), minecraft.player.getUuid(), name).isResolved();
        String text = tag != null ? tag.decorateLegacy(name) : resolved ? name : "Loading...";
        int textColor = tag == null && !resolved ? Palette.TEXT_GRAY : Palette.TEXT;

        int innerTop = previewTop + 6;
        int innerH = cardH - 12;
        int bodyH = Math.min(88, innerH - 16) & ~1;
        int tagY = bodyH >= 32 ? innerTop + 2 : previewTop + (cardH - 8) / 2;
        int textW = Draw.width(text);
        // Same box and unshadowed text as the real nametag in the world.
        Draw.rect(width / 2 - textW / 2 - 1, tagY - 1, textW + 2, 10, Draw.NAMETAG_BG);
        Draw.text(text, width / 2 - textW / 2, tagY, textColor, false);

        if (bodyH >= 32) {
            Draw.body(minecraft.player.getUuid(), name, width / 2 - bodyH / 4, tagY + 13, bodyH / 2, bodyH);
        }
    }

    @Override
    protected void keyPressed(char typedChar, int keyCode) {
        if (keyCode == 1) {
            minecraft.openScreen(parent);
            return;
        }
        super.keyPressed(typedChar, keyCode);
    }

    @Override
    public boolean shouldPauseGame() {
        return false;
    }

    private static String onOff(boolean value) {
        return value ? "ON" : "OFF";
    }
}
