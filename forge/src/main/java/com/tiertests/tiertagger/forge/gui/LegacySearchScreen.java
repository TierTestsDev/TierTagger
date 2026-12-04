package com.tiertests.tiertagger.forge.gui;

import com.tiertests.tiertagger.core.LookupResult;
import com.tiertests.tiertagger.core.TierTagger;
import com.tiertests.tiertagger.core.model.GameMode;
import com.tiertests.tiertagger.core.model.PlayerProfile;
import com.tiertests.tiertagger.core.model.Ranking;
import com.tiertests.tiertagger.core.model.Strings;
import com.tiertests.tiertagger.core.model.TierFormat;
import com.tiertests.tiertagger.core.source.TierList;
import com.tiertests.tiertagger.core.ui.Palette;
import com.tiertests.tiertagger.core.ui.SearchReveal;
import com.tiertests.tiertagger.core.ui.TypingPrefetch;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiButton;
import net.minecraft.client.gui.GuiScreen;
import net.minecraft.client.gui.GuiTextField;
import net.minecraft.client.gui.ScaledResolution;
import org.lwjgl.input.Keyboard;
import org.lwjgl.input.Mouse;
import org.lwjgl.opengl.GL11;

import java.io.IOException;
import java.util.Map;
import java.util.function.BiConsumer;
import java.util.function.Consumer;

/** Vanilla styled player search screen for Forge 1.8.9, looking up a username across every tier list. */
public final class LegacySearchScreen extends GuiScreen {
    private static final int TOP = 50;
    private static final int FOOTER_H = 34;
    private static final int ROW_PITCH = 13;

    private final GuiScreen parent;
    private final String initialQuery;
    private final TierTagger tagger = TierTagger.get();
    private final SearchReveal reveal = new SearchReveal(tagger);
    private final TypingPrefetch prefetch = new TypingPrefetch(tagger);
    private GuiTextField field;
    private int fieldBoxX;
    private int fieldBoxY;
    private int fieldBoxW;
    private int fieldBoxH;
    private String status = "";
    private boolean statusError;
    /** What is shown: the search's result once {@link #reveal} lets it through (all lists in), else null. */
    private LookupResult result;
    private boolean searching;
    private int requestId;
    private int scroll;
    private int maxScroll;

    /** A vanilla widgets.png button with the 1.8.9 label colors. */
    private static final class StoneButton extends GuiButton {
        StoneButton(int id, int x, int y, int w, int h, String text) {
            super(id, x, y, w, h, text);
        }

        @Override
        public void drawButton(Minecraft mc, int mouseX, int mouseY) {
            if (!visible) return;
            hovered = mouseX >= xPosition && mouseY >= yPosition
                    && mouseX < xPosition + width && mouseY < yPosition + height;
            Draw.stoneButton(xPosition, yPosition, width, height, hovered, enabled,
                    displayString, Draw.buttonTextColor(hovered, enabled));
        }
    }

    public LegacySearchScreen(GuiScreen parent, String initialQuery) {
        this.parent = parent;
        this.initialQuery = initialQuery;
    }

    @Override
    public void initGui() {
        Keyboard.enableRepeatEvents(true);
        int left = width / 2 - 134;
        String previous = field != null ? field.getText() : initialQuery != null ? initialQuery : "";
        fieldBoxX = left;
        fieldBoxY = 23;
        fieldBoxW = 200;
        fieldBoxH = 20;
        field = new GuiTextField(0, fontRendererObj, fieldBoxX + 5, fieldBoxY + 6, fieldBoxW - 10, 12);
        field.setEnableBackgroundDrawing(false);
        field.setTextColor(Palette.TEXT);
        field.setDisabledTextColour(Palette.TEXT_DISABLED);
        field.setMaxStringLength(16);
        field.setText(previous);
        field.setFocused(true);

        buttonList.clear();
        buttonList.add(new StoneButton(1, left + 206, 23, 62, 20, "Search"));
        buttonList.add(new StoneButton(2, width / 2 - 100, height - FOOTER_H + 7, 200, 20, "Done"));
        tagger.warmUp();
        if (initialQuery != null && result == null && !searching && status.isEmpty()) search();
    }

    @Override
    public void onGuiClosed() {
        Keyboard.enableRepeatEvents(false);
        prefetch.close();
    }

    @Override
    protected void actionPerformed(GuiButton button) {
        if (button.id == 1) search();
        else if (button.id == 2) mc.displayGuiScreen(parent);
    }

    private void search() {
        final String name = field.getText().trim();
        if (name.isEmpty()) return;
        if (!Strings.isValidUsername(name)) {
            status = "That is not a valid Minecraft username.";
            statusError = true;
            result = null;
            reveal.reset();
            searching = false;
            return;
        }
        status = "";
        statusError = false;
        result = null;
        searching = true;
        scroll = 0;
        final int request = ++requestId;
        prefetch.searched();
        reveal.start();

        Consumer<LookupResult> onUpdate = new Consumer<LookupResult>() {
            @Override
            public void accept(final LookupResult partial) {
                mc.addScheduledTask(new Runnable() {
                    @Override
                    public void run() {
                        if (request != requestId || partial == null) return;
                        reveal.offer(partial);
                        sync();
                    }
                });
            }
        };

        tagger.searchProgressive(name, onUpdate).whenComplete(new BiConsumer<LookupResult, Throwable>() {
            @Override
            public void accept(final LookupResult found, final Throwable error) {
                mc.addScheduledTask(new Runnable() {
                    @Override
                    public void run() {
                        if (request != requestId) return;
                        searching = false;
                        if (error != null) {
                            reveal.finish(null);
                            if (reveal.latest() == null || reveal.latest().isEmpty()) {
                                reveal.reset();
                                status = "Could not reach the tier lists. Try again later.";
                                statusError = true;
                            }
                        } else if (found == null) {
                            reveal.reset();
                            status = "No Minecraft account is called " + name + ".";
                            statusError = true;
                        } else if (found.isEmpty()) {
                            reveal.reset();
                            status = found.name() + " is not ranked on any tier list.";
                            statusError = false;
                        } else {
                            reveal.finish(found);
                        }
                        sync();
                    }
                });
            }
        });
    }

    /**
     * Takes over what {@link #reveal} lets through. The client thread runs scheduled tasks right away when
     * it schedules them itself, so a cached player shows in the same frame as the search, without placeholders.
     */
    private void sync() {
        LookupResult shown = reveal.shown();
        if (shown == result) return;
        result = shown;
        if (result != null) Draw.hasSkin(result.uuid(), result.name());
    }

    @Override
    protected void keyTyped(char typedChar, int keyCode) throws IOException {
        if (keyCode == Keyboard.KEY_RETURN || keyCode == Keyboard.KEY_NUMPADENTER) {
            search();
        } else if (keyCode == Keyboard.KEY_ESCAPE) {
            mc.displayGuiScreen(parent);
        } else {
            String before = field.getText();
            field.textboxKeyTyped(typedChar, keyCode);
            if (!before.equals(field.getText())) prefetch.typed(field.getText());
        }
    }

    @Override
    protected void mouseClicked(int mouseX, int mouseY, int button) throws IOException {
        super.mouseClicked(mouseX, mouseY, button);
        boolean inField = mouseX >= fieldBoxX && mouseX < fieldBoxX + fieldBoxW
                && mouseY >= fieldBoxY && mouseY < fieldBoxY + fieldBoxH;
        field.setFocused(inField);
        if (inField) {
            field.mouseClicked(mouseX, mouseY, button);
        }
    }

    @Override
    public void handleMouseInput() throws IOException {
        super.handleMouseInput();
        int wheel = Mouse.getEventDWheel();
        if (wheel != 0) scroll = Math.max(0, Math.min(maxScroll, scroll - Integer.signum(wheel) * 20));
    }

    @Override
    public void updateScreen() {
        field.updateCursorCounter();
    }

    @Override
    public void drawScreen(int mouseX, int mouseY, float partialTicks) {
        long now = System.currentTimeMillis();
        drawDefaultBackground();
        prefetch.tick();
        sync();

        Draw.centered("Player Search", width / 2, 8, Palette.TEXT);
        int bottom = height - FOOTER_H;

        Draw.textField(fieldBoxX, fieldBoxY, fieldBoxW, fieldBoxH, field.isFocused());
        if (field.getText().isEmpty()) {
            Draw.text("Search a player...", fieldBoxX + 5, fieldBoxY + 6, Palette.TEXT_HINT);
        }
        field.drawTextBox();

        super.drawScreen(mouseX, mouseY, partialTicks);

        drawContent(bottom, now);

        // Drawn last so scrolled cards never cover the separators.
    }

    private void drawContent(int bottom, long now) {
        int centerX = width / 2;
        if (searching && result == null) {
            drawStatusCard(centerX, TOP + 16, "Searching tier lists" + dots(now), Palette.TEXT_GRAY);
            maxScroll = 0;
            return;
        }
        if (!status.isEmpty() && result == null) {
            drawStatusCard(centerX, TOP + 16, status, statusError ? Palette.RED : Palette.TEXT_GRAY);
            maxScroll = 0;
            return;
        }
        if (result == null) {
            String hint = "Search for a player across every tier list";
            Draw.centered(Draw.trim(hint, width - 16), centerX, TOP + 26, Palette.TEXT_GRAY);
            maxScroll = 0;
            return;
        }

        if (bottom <= TOP) return;
        int contentW = Math.min(284, width - 32);
        int left = centerX - contentW / 2;
        TierFormat format = tagger.config().tierFormat;

        int scale = new ScaledResolution(mc).getScaleFactor();
        GL11.glEnable(GL11.GL_SCISSOR_TEST);
        GL11.glScissor(0, mc.displayHeight - bottom * scale, mc.displayWidth, (bottom - TOP) * scale);

        int y = TOP + 10 - scroll;

        // Player summary card
        int headerH = 40;
        if (y + headerH > TOP && y < bottom) {
            Draw.panel(left, y, contentW, headerH);
            Draw.avatarTile(result.uuid(), result.name(), left + 6, y + 6, 28, now);
            Draw.text(Draw.trim(result.name(), contentW - 48), left + 40, y + 9, Palette.TEXT);
            int count = result.profiles().size();
            String sub = "Ranked on " + count + " tier list" + (count == 1 ? "" : "s");
            Draw.text(sub, left + 40, y + 22, Palette.TEXT_GRAY);
            if (reveal.waiting()) {
                Draw.text("  Updating...", left + 40 + Draw.width(sub), y + 22, Palette.TEXT_DARK_GRAY);
            }
        }
        y += headerH + 6;

        // Tier list cards
        for (Map.Entry<TierList, PlayerProfile> entry : result.profiles().entrySet()) {
            TierList list = entry.getKey();
            PlayerProfile profile = entry.getValue();
            int cardH = 28 + profile.rankings().size() * ROW_PITCH + 4;
            if (y + cardH > TOP && y < bottom) {
                drawListCard(left, y, contentW, cardH, list, profile, format);
            }
            y += cardH + 6;
        }

        GL11.glDisable(GL11.GL_SCISSOR_TEST);

        int totalH = (y + scroll) - TOP + 4;
        int viewH = bottom - TOP;
        maxScroll = Math.max(0, totalH - viewH);
        if (scroll > maxScroll) scroll = maxScroll;
        if (maxScroll > 0) {
            int trackX = left + contentW + 4;
            if (trackX + Draw.SCROLLBAR_W <= width) {
                Draw.scrollbar(trackX, TOP + 2, viewH - 2, scroll, maxScroll, totalH);
            }
        }
    }

    private void drawStatusCard(int centerX, int y, String message, int textColor) {
        int cardW = Math.min(284, Math.max(190, Draw.width(message) + 28));
        int cardH = 28;
        int x = centerX - cardW / 2;
        Draw.panel(x, y, cardW, cardH);
        String shown = Draw.trim(message, cardW - 20);
        Draw.text(shown, x + (cardW - Draw.width(shown)) / 2, y + 10, textColor);
    }

    /** Up to three dots that come and go while a search runs. */
    private static String dots(long now) {
        int count = (int) ((now / 350L) % 4L);
        return "...".substring(0, count);
    }

    private void drawListCard(int x, int y, int w, int h, TierList list, PlayerProfile profile, TierFormat format) {
        Draw.panel(x, y, w, h);

        int rightEdge = x + w - 8;
        if (profile.rank() > 0) {
            String rankText = "#" + profile.rank();
            rightEdge = Draw.textRight(rankText, rightEdge, y + 8, Palette.rankColor(profile.rank())) - 6;
        }
        if (profile.region() != null) {
            String code = profile.region().code();
            rightEdge -= Draw.regionTagWidth(code);
            Draw.regionTag(rightEdge, y + 8, code);
            rightEdge -= 6;
        }
        Draw.text(Draw.trim(list.displayName(), Math.max(24, rightEdge - (x + 8))), x + 8, y + 8, Palette.TEXT);
        Draw.hDivider(x + 6, x + w - 6, y + 22);

        int tierColW = Draw.width("LT1");
        for (Ranking r : profile.rankings().values()) {
            tierColW = Math.max(tierColW, Draw.tierTextWidth(r, format));
        }

        int tierRight = x + w - 8;
        int tierLeft = tierRight - tierColW;
        int rowY = y + 27;
        for (Map.Entry<GameMode, Ranking> row : profile.rankings().entrySet()) {
            Ranking ranking = row.getValue();
            int labelLimit = tierLeft - 8;
            if (ranking.hasHigherPeak()) {
                String peakCode = ranking.peak().format(format);
                int peakTotalW = 5 + 2 + Draw.width(peakCode);
                int peakX = tierLeft - 10 - peakTotalW;
                Draw.caretUp(peakX, rowY + 4, Palette.TEXT_DARK_GRAY);
                Draw.text(peakCode, peakX + 7, rowY + 2, Palette.TEXT_DARK_GRAY);
                labelLimit = peakX - 6;
            }
            Draw.modeLabel(tagger, row.getKey(), x + 8, rowY + 2, Math.max(16, labelLimit - (x + 8)));
            Draw.tierTextRight(tierRight, rowY + 2, ranking, format);
            rowY += ROW_PITCH;
        }
    }

    @Override
    public boolean doesGuiPauseGame() {
        return false;
    }
}
