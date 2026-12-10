package com.tiertests.tiertagger.gui;

import com.tiertests.tiertagger.core.model.Ranking;
import com.tiertests.tiertagger.core.model.Tier;
import com.tiertests.tiertagger.core.model.TierFormat;
import com.tiertests.tiertagger.core.ui.Palette;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.Identifier;
import net.minecraft.util.FormattedCharSequence;

import java.util.List;
//? if >=26.1 {
import net.minecraft.client.gui.GuiGraphicsExtractor;
//?} else
/*import net.minecraft.client.gui.GuiGraphics;*/
//? if >=26.4 {
/*import net.minecraft.client.gui.GuiPipeline;
*///?} else if >=1.21.6 {
import net.minecraft.client.renderer.RenderPipelines;
//?} else if >=1.21.2
/*import net.minecraft.client.renderer.RenderType;*/
//? if <1.21.2
/*import com.mojang.blaze3d.systems.RenderSystem;*/

/**
 * Thin wrapper over the GUI drawing context. Every drawing call that changed between Minecraft
 * versions goes through here, so screens and HUDs are written once.
 * Colors are always ARGB. Controls use the real vanilla GUI sprites, so they match vanilla and
 * follow resource packs; everything else is square and flat (see {@link Palette}).
 */
public final class Gfx {
    /** Height of {@link #pill} and {@link #tierChip}. */
    public static final int CHIP_H = 11;
    /** Width of the vanilla scrollbar sprites. */
    public static final int SCROLLER_W = 6;
    /** Height of the vanilla header and footer separator textures. */
    public static final int SEPARATOR_H = 2;

    // ---- Vanilla GUI sprites (nine-sliced by the sprite system, any size works)
    public static final Identifier BUTTON = vanilla("widget/button");
    public static final Identifier BUTTON_HIGHLIGHTED = vanilla("widget/button_highlighted");
    public static final Identifier BUTTON_DISABLED = vanilla("widget/button_disabled");
    public static final Identifier TEXT_FIELD = vanilla("widget/text_field");
    public static final Identifier TEXT_FIELD_HIGHLIGHTED = vanilla("widget/text_field_highlighted");
    public static final Identifier SCROLLER = vanilla("widget/scroller");
    public static final Identifier SCROLLER_BACKGROUND = vanilla("widget/scroller_background");
    public static final Identifier TAB = vanilla("widget/tab");
    public static final Identifier TAB_SELECTED = vanilla("widget/tab_selected");
    public static final Identifier TAB_HIGHLIGHTED = vanilla("widget/tab_highlighted");
    public static final Identifier TAB_SELECTED_HIGHLIGHTED = vanilla("widget/tab_selected_highlighted");

    // Screen made its own in-world separator ids private in 26.4.
    private static final Identifier INWORLD_HEADER_SEPARATOR = vanilla("textures/gui/inworld_header_separator.png");
    private static final Identifier INWORLD_FOOTER_SEPARATOR = vanilla("textures/gui/inworld_footer_separator.png");

    /** Look of a vanilla control. */
    public enum State {
        NORMAL, HIGHLIGHTED, DISABLED;

        /** DISABLED when not active, HIGHLIGHTED when hovered or focused, otherwise NORMAL. */
        public static State of(boolean active, boolean hot) {
            return !active ? DISABLED : hot ? HIGHLIGHTED : NORMAL;
        }
    }

    //? if >=26.1 {
    private final GuiGraphicsExtractor g;
    //?} else
    /*private final GuiGraphics g;*/
    private final Font font;

    //? if >=26.1 {
    public Gfx(GuiGraphicsExtractor g) {
    //?} else
    /*public Gfx(GuiGraphics g) {*/
        this.g = g;
        this.font = Minecraft.getInstance().font;
    }

    //? if >=26.1 {
    public GuiGraphicsExtractor raw() {
    //?} else
    /*public GuiGraphics raw() {*/
        return g;
    }

    public Font font() {
        return font;
    }

    public int width(Component text) {
        return font.width(text);
    }

    public int width(String text) {
        return font.width(text);
    }

    public void fill(int x1, int y1, int x2, int y2, int argb) {
        g.fill(x1, y1, x2, y2, argb);
    }

    public void rect(int x, int y, int w, int h, int argb) {
        g.fill(x, y, x + w, y + h, argb);
    }

    public void border(int x, int y, int w, int h, int argb) {
        g.fill(x, y, x + w, y + 1, argb);
        g.fill(x, y + h - 1, x + w, y + h, argb);
        g.fill(x, y + 1, x + 1, y + h - 1, argb);
        g.fill(x + w - 1, y + 1, x + w, y + h - 1, argb);
    }

    /** Vertical linear gradient inside [x0, y0, x1, y1). */
    public void fillGradient(int x0, int y0, int x1, int y1, int topArgb, int bottomArgb) {
        if (x1 <= x0 || y1 <= y0) return;
        g.fillGradient(x0, y0, x1, y1, topArgb, bottomArgb);
    }

    /** A 1 px line ({@link Palette#LINE}); use only where a split is genuinely needed. */
    public void hDivider(int x1, int x2, int y) {
        g.fill(x1, y, x2, y + 1, Palette.LINE);
    }

    /** Width of {@link #pill} for this text. */
    public int pillWidth(String text) {
        return font.width(text) + 8;
    }

    /**
     * A small square chip, {@link #CHIP_H} pixels high, with shadowed text. A transparent {@code bg} gives
     * plain text with the same padding; {@code border} is drawn only when it is not transparent.
     * Returns its width.
     */
    public int pill(int x, int y, String text, int bg, int border, int textC) {
        int w = pillWidth(text);
        if ((bg >>> 24) != 0) rect(x, y, w, CHIP_H, bg);
        if ((border >>> 24) != 0) border(x, y, w, CHIP_H, border);
        text(text, x + 4, y + 2, textC, true);
        return w;
    }

    /** Natural width of {@link #tierChip} for this ranking; use the widest of a column as {@code fixedW}. */
    public int tierChipWidth(Ranking ranking, TierFormat format) {
        return font.width((ranking.retired() ? "R" : "") + ranking.tier().format(format)) + 8;
    }

    /**
     * A tier as a square, flat black chip {@code fixedW} wide (so columns line up) with the tier code in
     * its in-world tag color and a text shadow. Retired tiers are gray, "R" included.
     */
    public void tierChip(int x, int y, Ranking ranking, TierFormat format, int fixedW) {
        rect(x, y, fixedW, CHIP_H, Palette.TIER_CHIP_BG);
        tierText(x, y + 2, ranking, format, fixedW);
    }

    /**
     * Just the tier code, centered in {@code fixedW}, in its tag color with a shadow (no chip). Use this
     * for plain right-aligned tier columns.
     */
    public void tierText(int x, int y, Ranking ranking, TierFormat format, int fixedW) {
        Tier tier = ranking.tier();
        boolean retired = ranking.retired();
        String code = tier.format(format);
        String prefix = retired ? "R" : "";
        int textX = x + (fixedW - font.width(prefix + code) + 2) / 2;
        if (retired) {
            text(prefix, textX, y, Palette.TIER_RETIRED_MARK, true);
            textX += font.width(prefix);
        }
        text(code, textX, y, Palette.tierText(tier, retired), true);
    }

    /** Width of {@link #tierTextRight} for this ranking (including the "R" of a retired tier). */
    public int tierTextWidth(Ranking ranking, TierFormat format) {
        return font.width((ranking.retired() ? "R" : "") + ranking.tier().format(format));
    }

    /**
     * A tier code ending at {@code right}, in its in-world tag color with a shadow (no chip), like a
     * right-aligned tab list column. Retired tiers are gray, "R" included. Returns the left x.
     */
    public int tierTextRight(int right, int y, Ranking ranking, TierFormat format) {
        Tier tier = ranking.tier();
        int left = textRight(tier.format(format), right, y, Palette.tierText(tier, ranking.retired()));
        if (ranking.retired()) left = textRight("R", left, y, Palette.TIER_RETIRED_MARK);
        return left;
    }

    /** Width of {@link #region} for this code. */
    public int regionWidth(String code) {
        return font.width("[" + code + "]");
    }

    /** A region the way the nametag shows it: gray brackets around a light code. Returns its width. */
    public int region(String code, int x, int y) {
        text("[", x, y, Palette.REGION_BRACKET);
        int codeX = x + font.width("[");
        text(code, codeX, y, Palette.regionColor(code));
        int closeX = codeX + font.width(code);
        text("]", closeX, y, Palette.REGION_BRACKET);
        return closeX + font.width("]") - x;
    }

    /** The color vanilla uses for a text drop shadow of {@code argb} (a quarter of the brightness). */
    public static int shadowOf(int argb) {
        return (argb & 0xFF000000) | ((argb & 0xFCFCFC) >> 2);
    }

    /** Small upward arrow, 5 by 3 pixels. */
    public void caretUp(int x, int y, int color) {
        g.fill(x + 2, y, x + 3, y + 1, color);
        g.fill(x + 1, y + 1, x + 4, y + 2, color);
        g.fill(x, y + 2, x + 5, y + 3, color);
    }

    /** {@link #caretUp} with a vanilla-style drop shadow one pixel down and right. */
    public void caretUpShadowed(int x, int y, int color) {
        caretUp(x + 1, y + 1, shadowOf(color));
        caretUp(x, y, color);
    }

    /** Magnifying glass, 6 by 6 pixels. */
    public void magnifier(int x, int y, int color) {
        g.fill(x + 1, y, x + 3, y + 1, color);
        g.fill(x, y + 1, x + 1, y + 3, color);
        g.fill(x + 3, y + 1, x + 4, y + 3, color);
        g.fill(x + 1, y + 3, x + 3, y + 4, color);
        g.fill(x + 3, y + 3, x + 5, y + 5, color);
        g.fill(x + 4, y + 4, x + 6, y + 6, color);
    }

    /** Close mark, 5 by 5 pixels. */
    public void cross(int x, int y, int color) {
        for (int i = 0; i < 5; i++) {
            g.fill(x + i, y + i, x + i + 1, y + i + 1, color);
            if (i != 2) g.fill(x + 4 - i, y + i, x + 5 - i, y + i + 1, color);
        }
    }

    /** Check mark, 7 by 5 pixels. */
    public void check(int x, int y, int color) {
        g.fill(x, y + 2, x + 1, y + 4, color);
        g.fill(x + 1, y + 3, x + 2, y + 5, color);
        g.fill(x + 2, y + 4, x + 3, y + 5, color);
        g.fill(x + 3, y + 2, x + 4, y + 4, color);
        g.fill(x + 4, y + 1, x + 5, y + 3, color);
        g.fill(x + 5, y, x + 6, y + 2, color);
    }

    /** Vanilla scrollbar ("widget/scroller_background" track and "widget/scroller" thumb), 6 pixels wide. */
    public void vanillaScroller(int x, int y, int h, double scroll, int contentH) {
        if (contentH <= h || h <= 0) return;
        int thumbH = Math.max(Math.min(32, h / 2), Math.min(h, h * h / contentH));
        double progress = Math.max(0, Math.min(1, scroll / (contentH - h)));
        int thumbY = y + (int) Math.round((h - thumbH) * progress);
        sprite(SCROLLER_BACKGROUND, x, y, SCROLLER_W, h);
        sprite(SCROLLER, x, thumbY, SCROLLER_W, thumbH);
    }

    /** Loading placeholder with a light band sweeping across it. Square; {@code r} is ignored. */
    public void shimmer(int x, int y, int w, int h, int r, long nowMs) {
        if (w <= 2 || h <= 2) return;
        rect(x, y, w, h, Palette.SHIMMER_BASE);
        int band = Math.max(6, w / 3);
        int start = x - band + (int) ((w + band) * (nowMs % 1300L) / 1300f);
        int from = Math.max(x, start);
        int to = Math.min(x + w, start + band);
        if (to > from) g.fill(from, y, to, y + h, Palette.SHIMMER_BAND);
    }

    /** The text, shortened with "..." when wider than {@code maxW}. */
    public String trim(String text, int maxW) {
        if (text == null) return "";
        if (font.width(text) <= maxW) return text;
        int room = maxW - font.width("...");
        if (room <= 0) return "";
        return font.plainSubstrByWidth(text, room).trim() + "...";
    }

    public List<FormattedCharSequence> wrap(String text, int maxW) {
        return font.split(Component.literal(text), maxW);
    }

    public void text(FormattedCharSequence text, int x, int y, int argb, boolean shadow) {
        //? if >=26.1 {
        g.text(font, text, x, y, argb, shadow);
        //?} else
        /*g.drawString(font, text, x, y, argb, shadow);*/
    }

    public void text(Component text, int x, int y, int argb, boolean shadow) {
        //? if >=26.1 {
        g.text(font, text, x, y, argb, shadow);
        //?} else
        /*g.drawString(font, text, x, y, argb, shadow);*/
    }

    public void text(String text, int x, int y, int argb, boolean shadow) {
        text(Component.literal(text), x, y, argb, shadow);
    }

    /** Text with the vanilla drop shadow (the default for anything on a dark surface). */
    public void text(String text, int x, int y, int argb) {
        text(Component.literal(text), x, y, argb, true);
    }

    /** Text with the vanilla drop shadow. */
    public void text(Component text, int x, int y, int argb) {
        text(text, x, y, argb, true);
    }

    /** Text with the vanilla drop shadow. */
    public void text(FormattedCharSequence text, int x, int y, int argb) {
        text(text, x, y, argb, true);
    }

    /** Right-aligned text with shadow ending at {@code right}. Returns the x it started at. */
    public int textRight(String text, int right, int y, int argb) {
        int x = right - font.width(text);
        text(text, x, y, argb, true);
        return x;
    }

    public void centered(Component text, int centerX, int y, int argb) {
        text(text, centerX - font.width(text) / 2, y, argb, true);
    }

    public void centered(String text, int centerX, int y, int argb) {
        centered(Component.literal(text), centerX, y, argb);
    }

    /** Draws a region of a texture; {@code tint} multiplies the texture colors (0xFFFFFFFF for none). */
    public void texture(Identifier id, int x, int y, int w, int h, float u, float v, int regionW, int regionH,
                        int textureW, int textureH, int tint) {
        //? if >=26.4 {
        /*g.blit(GuiPipeline.TEXTURED, id, x, y, u, v, w, h, regionW, regionH, textureW, textureH, tint);
        *///?} else if >=1.21.6 {
        g.blit(RenderPipelines.GUI_TEXTURED, id, x, y, u, v, w, h, regionW, regionH, textureW, textureH, tint);
        //?} else if >=1.21.2 {
        /*g.blit(RenderType::guiTextured, id, x, y, u, v, w, h, regionW, regionH, textureW, textureH, tint);
        *///?} else {
        /*RenderSystem.enableBlend();
        g.setColor((tint >> 16 & 0xFF) / 255f, (tint >> 8 & 0xFF) / 255f, (tint & 0xFF) / 255f, (tint >>> 24) / 255f);
        g.blit(id, x, y, w, h, u, v, regionW, regionH, textureW, textureH);
        g.setColor(1f, 1f, 1f, 1f);
        *///?}
    }

    /** Draws a vanilla (or resource pack) GUI sprite; nine-slice and tiling come from its .mcmeta. */
    public void sprite(Identifier id, int x, int y, int w, int h) {
        sprite(id, x, y, w, h, 0xFFFFFFFF);
    }

    /** Draws a GUI sprite multiplied by {@code tint} (ARGB, alpha included). */
    public void sprite(Identifier id, int x, int y, int w, int h, int tint) {
        if (w <= 0 || h <= 0) return;
        //? if >=26.4 {
        /*g.blitSprite(GuiPipeline.TEXTURED, id, x, y, w, h, tint);
        *///?} else if >=1.21.6 {
        g.blitSprite(RenderPipelines.GUI_TEXTURED, id, x, y, w, h, tint);
        //?} else if >=1.21.2 {
        /*g.blitSprite(RenderType::guiTextured, id, x, y, w, h, tint);
        *///?} else {
        /*RenderSystem.enableBlend();
        g.setColor((tint >> 16 & 0xFF) / 255f, (tint >> 8 & 0xFF) / 255f, (tint & 0xFF) / 255f, (tint >>> 24) / 255f);
        g.blitSprite(id, x, y, w, h);
        g.setColor(1f, 1f, 1f, 1f);
        *///?}
    }

    /** A vanilla stone button background ("widget/button", "_highlighted", "_disabled"). */
    public void vanillaButton(int x, int y, int w, int h, State state) {
        sprite(state == State.DISABLED ? BUTTON_DISABLED : state == State.HIGHLIGHTED ? BUTTON_HIGHLIGHTED : BUTTON,
                x, y, w, h);
    }

    /** Vanilla button text color: white, or 0xA0A0A0 when disabled. */
    public static int buttonTextColor(State state) {
        return state == State.DISABLED ? Palette.TEXT_DISABLED : Palette.TEXT;
    }

    /** A complete vanilla button: sprite plus centered, shadowed, trimmed label. */
    public void vanillaButton(int x, int y, int w, int h, State state, String label) {
        vanillaButton(x, y, w, h, state);
        buttonLabel(label, x, y, w, h, buttonTextColor(state));
    }

    /** A label centered in a button box the way vanilla places it, trimmed with "..." to fit. */
    public void buttonLabel(String label, int x, int y, int w, int h, int argb) {
        String text = trim(label, w - 8);
        if (text.isEmpty()) return;
        text(text, x + (w - font.width(text) + 1) / 2, y + (h - 7) / 2, argb, true);
    }

    /** The vanilla edit box background: black with a gray border, white when focused. */
    public void vanillaTextField(int x, int y, int w, int h, boolean focused) {
        sprite(focused ? TEXT_FIELD_HIGHLIGHTED : TEXT_FIELD, x, y, w, h);
    }

    /**
     * A vanilla tab ("widget/tab*"). Tabs are open at the bottom and meant to sit on a header
     * separator, like the Create World screen.
     */
    public void vanillaTab(int x, int y, int w, int h, boolean selected, boolean hot) {
        Identifier id = selected ? (hot ? TAB_SELECTED_HIGHLIGHTED : TAB_SELECTED) : (hot ? TAB_HIGHLIGHTED : TAB);
        sprite(id, x, y, w, h);
    }

    /** True while a world is loaded, which switches separators to their in-world variants. */
    public static boolean inWorld() {
        return Minecraft.getInstance().level != null;
    }

    /**
     * The vanilla header separator (light line over a dark line), {@link #SEPARATOR_H} pixels high,
     * tiled across {@code w} with its top row at {@code y}. Uses the in-world variant when a world is loaded.
     */
    public void headerSeparator(int x, int y, int w) {
        separator(inWorld() ? INWORLD_HEADER_SEPARATOR : Screen.HEADER_SEPARATOR, x, y, w);
    }

    /** The vanilla footer separator (dark line over a light line), top row at {@code y}. */
    public void footerSeparator(int x, int y, int w) {
        separator(inWorld() ? INWORLD_FOOTER_SEPARATOR : Screen.FOOTER_SEPARATOR, x, y, w);
    }

    private void separator(Identifier id, int x, int y, int w) {
        if (w <= 0) return;
        texture(id, x, y, w, SEPARATOR_H, 0, 0, w, SEPARATOR_H, 32, SEPARATOR_H, 0xFFFFFFFF);
    }

    /** A square flat card ({@link Palette#PANEL}), no border, no shadow. */
    public void panel(int x, int y, int w, int h) {
        rect(x, y, w, h, Palette.PANEL);
    }

    /** A square flat card in {@code argb}. */
    public void panel(int x, int y, int w, int h, int argb) {
        rect(x, y, w, h, argb);
    }

    /**
     * Vanilla list selection: a selected entry gets a 1 px white outline over a faint black fill,
     * a hovered one a 1 px gray outline. Draws nothing when neither.
     */
    public void selection(int x, int y, int w, int h, boolean selected, boolean hovered) {
        if (selected) {
            rect(x + 1, y + 1, w - 2, h - 2, Palette.ROW_SELECTED);
            border(x, y, w, h, Palette.OUTLINE_SELECTED);
        } else if (hovered) {
            border(x, y, w, h, Palette.OUTLINE_HOVER);
        }
    }

    /** A tiny square status dot (online/live), 3 by 3 pixels, with a dark shadow pixel row like text. */
    public void dot(int x, int y, int argb) {
        g.fill(x + 1, y + 1, x + 4, y + 4, Palette.blend(argb, 0xFF000000, 0.75f));
        g.fill(x, y, x + 3, y + 3, argb);
    }

    private static Identifier vanilla(String path) {
        return Identifier.fromNamespaceAndPath("minecraft", path);
    }

    public void push() {
        //? if >=1.21.6 {
        g.pose().pushMatrix();
        //?} else
        /*g.pose().pushPose();*/
    }

    public void pop() {
        //? if >=1.21.6 {
        g.pose().popMatrix();
        //?} else
        /*g.pose().popPose();*/
    }

    public void translate(float x, float y) {
        //? if >=1.21.6 {
        g.pose().translate(x, y);
        //?} else
        /*g.pose().translate(x, y, 0);*/
    }

    public void scale(float factor) {
        //? if >=1.21.6 {
        g.pose().scale(factor, factor);
        //?} else
        /*g.pose().scale(factor, factor, 1f);*/
    }

    /** Starts drawing above everything drawn so far; close with {@link #endOverlay}. */
    public void beginOverlay() {
        //? if >=1.21.6 {
        g.nextStratum();
        g.pose().pushMatrix();
        //?} else {
        /*g.pose().pushPose();
        g.pose().translate(0, 0, 400);
        *///?}
    }

    public void endOverlay() {
        pop();
    }

    public void scissor(int x1, int y1, int x2, int y2) {
        g.enableScissor(x1, y1, x2, y2);
    }

    public void endScissor() {
        g.disableScissor();
    }
}
