package com.tiertests.tiertagger.forge.gui;

import com.mojang.authlib.GameProfile;
import com.mojang.authlib.minecraft.MinecraftProfileTexture;
import com.tiertests.tiertagger.core.TierTagger;
import com.tiertests.tiertagger.core.config.IconStyle;
import com.tiertests.tiertagger.core.model.GameMode;
import com.tiertests.tiertagger.core.model.Ranking;
import com.tiertests.tiertagger.core.model.Tier;
import com.tiertests.tiertagger.core.model.TierFormat;
import com.tiertests.tiertagger.core.ui.Palette;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.FontRenderer;
import net.minecraft.client.gui.Gui;
import net.minecraft.client.network.NetHandlerPlayClient;
import net.minecraft.client.network.NetworkPlayerInfo;
import net.minecraft.client.renderer.GlStateManager;
import net.minecraft.util.ResourceLocation;

import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Vanilla styled drawing helpers for the 1.8.9 Forge screens and HUD, including skin lookup.
 * Buttons come from vanilla's widgets.png, everything else is square, flat and pure gray.
 */
public final class Draw {
    public static final int BTN_DEFAULT = 0;
    public static final int BTN_GOLD = 2;

    /** Scrollbar width, like the 1.8.9 world and server lists. */
    public static final int SCROLLBAR_W = 6;

    /** 1.8.9 button label colors (GuiButton): light gray, pale yellow on hover, gray when disabled. */
    public static final int BUTTON_TEXT = 0xFFE0E0E0;
    public static final int BUTTON_TEXT_HOT = 0xFFFFFFA0;

    /** The translucent black box vanilla draws behind nametags. */
    public static final int NAMETAG_BG = 0x40000000;
    /** The dark half of the header and footer separators. */
    private static final int SEPARATOR_DARK = 0x66000000;

    private static final ResourceLocation WIDGETS = new ResourceLocation("textures/gui/widgets.png");
    private static final int BUTTON_TEX_W = 200;
    private static final int BUTTON_TEX_H = 20;

    private static final Map<UUID, ResourceLocation> skins = new ConcurrentHashMap<UUID, ResourceLocation>();
    private static final long RETRY_MS = 60_000;
    /** When each unresolved skin may be looked up again. */
    private static final Map<UUID, Long> retryAt = new ConcurrentHashMap<UUID, Long>();

    private Draw() {
    }

    public static FontRenderer font() {
        return Minecraft.getMinecraft().fontRendererObj;
    }

    public static void rect(int x, int y, int w, int h, int argb) {
        if (w <= 0 || h <= 0 || (argb >>> 24) == 0) return;
        Gui.drawRect(x, y, x + w, y + h, argb);
    }

    public static void fill(int x0, int y0, int x1, int y1, int argb) {
        if (x1 <= x0 || y1 <= y0 || (argb >>> 24) == 0) return;
        Gui.drawRect(x0, y0, x1, y1, argb);
    }

    public static void border(int x, int y, int w, int h, int argb) {
        if (w <= 0 || h <= 0 || (argb >>> 24) == 0) return;
        rect(x, y, w, 1, argb);
        if (h > 1) rect(x, y + h - 1, w, 1, argb);
        if (h > 2) {
            rect(x, y + 1, 1, h - 2, argb);
            if (w > 1) rect(x + w - 1, y + 1, 1, h - 2, argb);
        }
    }

    /** A flat, square, translucent black card with no border, like the cards on the reference screen. */
    public static void panel(int x, int y, int w, int h) {
        rect(x, y, w, h, Palette.PANEL);
    }

    public static void hDivider(int x1, int x2, int y) {
        if (x2 > x1) rect(x1, y, x2 - x1, 1, Palette.LINE);
    }

    /** Header separator: a faint light line over a dark one, two rows starting at {@code y}. */
    public static void headerSeparator(int x, int y, int w) {
        rect(x, y, w, 1, Palette.LINE);
        rect(x, y + 1, w, 1, SEPARATOR_DARK);
    }

    /** Footer separator: a dark line over a faint light one, two rows starting at {@code y}. */
    public static void footerSeparator(int x, int y, int w) {
        rect(x, y, w, 1, SEPARATOR_DARK);
        rect(x, y + 1, w, 1, Palette.LINE);
    }

    /**
     * A vanilla stone button from widgets.png at any size, drawn as left and right halves like GuiButton
     * and split into top and bottom slices when it is not 20 pixels tall.
     */
    public static void stoneButton(int x, int y, int w, int h, boolean hovered, boolean enabled) {
        if (w <= 0 || h <= 0) return;
        int v = !enabled ? 46 : hovered ? 86 : 66;
        bind(WIDGETS);
        if (h <= BUTTON_TEX_H) {
            int top = h / 2;
            int bottom = h - top;
            buttonRows(x, y, w, v, top);
            buttonRows(x, y + top, w, v + BUTTON_TEX_H - bottom, bottom);
        } else {
            int edge = BUTTON_TEX_H / 2;
            buttonRows(x, y, w, v, edge);
            int cy = y + edge;
            int middle = h - edge * 2;
            while (middle > 0) {
                int chunk = Math.min(BUTTON_TEX_H - 6, middle);
                buttonRows(x, cy, w, v + 3, chunk);
                cy += chunk;
                middle -= chunk;
            }
            buttonRows(x, cy, w, v + BUTTON_TEX_H - edge, edge);
        }
    }

    private static void buttonRows(int x, int y, int w, int v, int rows) {
        if (rows <= 0) return;
        if (w <= BUTTON_TEX_W) {
            int left = w / 2;
            int right = w - left;
            tex(x, y, 0, v, left, rows);
            tex(x + left, y, BUTTON_TEX_W - right, v, right, rows);
            return;
        }
        int half = BUTTON_TEX_W / 2;
        tex(x, y, 0, v, half, rows);
        int cx = x + half;
        int middle = w - BUTTON_TEX_W;
        while (middle > 0) {
            int chunk = Math.min(BUTTON_TEX_W - 4, middle);
            tex(cx, y, 2, v, chunk, rows);
            cx += chunk;
            middle -= chunk;
        }
        tex(cx, y, half, v, half, rows);
    }

    private static void tex(int x, int y, int u, int v, int w, int h) {
        if (w <= 0 || h <= 0) return;
        Gui.drawModalRectWithCustomSizedTexture(x, y, u, v, w, h, 256, 256);
    }

    /** The label color vanilla 1.8.9 uses for a button in this state. */
    public static int buttonTextColor(boolean hovered, boolean enabled) {
        return !enabled ? Palette.TEXT_DISABLED : hovered ? BUTTON_TEXT_HOT : BUTTON_TEXT;
    }

    /** A vanilla button with a centered, trimmed, shadowed label. */
    public static void stoneButton(int x, int y, int w, int h, boolean hovered, boolean enabled,
                                   String label, int color) {
        stoneButton(x, y, w, h, hovered, enabled);
        String shown = trim(label, w - 6);
        centered(shown, x + w / 2, y + (h - 8) / 2, color);
    }

    /** A text box like GuiTextField: black fill with a 1 px gray border that turns white when focused. */
    public static void textField(int x, int y, int w, int h, boolean focused) {
        if (w <= 2 || h <= 2) return;
        border(x, y, w, h, focused ? Palette.FIELD_BORDER_FOCUSED : Palette.FIELD_BORDER);
        rect(x + 1, y + 1, w - 2, h - 2, Palette.FIELD_BG);
    }

    /**
     * A 1.8.9 list scrollbar, {@link #SCROLLBAR_W} wide from {@code x}: black track, gray thumb with a
     * lighter top-left face.
     */
    public static void scrollbar(int x, int y, int h, int scroll, int maxScroll, int contentH) {
        if (h <= 0 || maxScroll <= 0 || contentH <= 0) return;
        rect(x, y, SCROLLBAR_W, h, Palette.SCROLLBAR_TRACK);
        int thumbH = Math.max(32, Math.min(h, Math.round(h * (h / (float) contentH))));
        if (thumbH > h) thumbH = h;
        int thumbY = y + Math.round((h - thumbH) * (scroll / (float) maxScroll));
        rect(x, thumbY, SCROLLBAR_W, thumbH, Palette.SCROLLBAR_THUMB);
        rect(x, thumbY, SCROLLBAR_W - 1, thumbH - 1, Palette.SCROLLBAR_THUMB_LIGHT);
    }

    /** Width of {@link #tierTextRight} for this ranking (including the "R" of a retired tier). */
    public static int tierTextWidth(Ranking ranking, TierFormat format) {
        return width((ranking.retired() ? "R" : "") + ranking.tier().format(format));
    }

    /**
     * A tier code ending at {@code right}, in its in-world tag color with a shadow and no box behind it,
     * like a right-aligned tab list column. Retired tiers are gray, "R" included. Returns the left x.
     */
    public static int tierTextRight(int right, int y, Ranking ranking, TierFormat format) {
        Tier tier = ranking.tier();
        int left = textRight(tier.format(format), right, y, Palette.tierText(tier, ranking.retired()));
        if (ranking.retired()) left = textRight("R", left, y, Palette.TIER_RETIRED_MARK);
        return left;
    }

    /** The region like the nametag shows it: gray brackets around a light code. Returns the drawn width. */
    public static int regionTag(int x, int y, String code) {
        text("[", x, y, Palette.REGION_BRACKET, true);
        int cx = x + width("[");
        text(code, cx, y, Palette.REGION_CODE, true);
        cx += width(code);
        text("]", cx, y, Palette.REGION_BRACKET, true);
        return cx + width("]") - x;
    }

    public static int regionTagWidth(String code) {
        return width("[" + code + "]");
    }

    /** Crisp 5x3 pixel upward caret for peak tier indicators, with a text-like drop shadow. */
    public static void caretUp(int x, int y, int color) {
        if ((color >>> 24) == 0) return;
        caretPixels(x + 1, y + 1, shadowOf(color));
        caretPixels(x, y, color);
    }

    private static void caretPixels(int x, int y, int color) {
        rect(x + 2, y, 1, 1, color);
        rect(x + 1, y + 1, 1, 1, color);
        rect(x + 3, y + 1, 1, 1, color);
        rect(x, y + 2, 1, 1, color);
        rect(x + 4, y + 2, 1, 1, color);
    }

    /** The color vanilla uses for a text drop shadow of {@code argb} (a quarter of the brightness). */
    public static int shadowOf(int argb) {
        return (argb & 0xFF000000) | ((argb & 0xFCFCFC) >> 2);
    }

    /** Square, flat skeleton placeholder with a faint band sweeping across it. */
    public static void shimmer(int x, int y, int w, int h, long nowMs) {
        if (w <= 0 || h <= 0) return;
        rect(x, y, w, h, Palette.SHIMMER_BASE);
        float phase = (nowMs % 1400L) / 1400f;
        int bandW = Math.max(4, w / 3);
        int bx = x - bandW + Math.round(phase * (w + bandW));
        int startX = Math.max(x, bx);
        int endX = Math.min(x + w, bx + bandW);
        if (endX > startX) rect(startX, y, endX - startX, h, Palette.SHIMMER_BAND);
    }

    /** Trims text with an ellipsis so it fits within {@code maxW} pixels. */
    public static String trim(String text, int maxW) {
        if (text == null || maxW <= 0) return "";
        if (width(text) <= maxW) return text;
        String ellipsis = "...";
        int ellipsisW = width(ellipsis);
        if (maxW <= ellipsisW) return "";
        int end = text.length();
        while (end > 0 && width(text.substring(0, end)) + ellipsisW > maxW) {
            end--;
        }
        return text.substring(0, end) + ellipsis;
    }

    /**
     * The player's face (with hat layer) inside a 1 px black frame like the tab list, or a square shimmer
     * with their initial while the skin loads.
     */
    public static void avatarTile(UUID uuid, String name, int x, int y, int size, long nowMs) {
        rect(x, y, size, size, Palette.FACE_FRAME);
        int inner = size - 2;
        if (inner <= 0) return;
        if (hasSkin(uuid, name)) {
            face(uuid, name, x + 1, y + 1, inner);
        } else {
            shimmer(x + 1, y + 1, inner, inner, nowMs);
            String initial = initialOf(name);
            text(initial, x + (size - width(initial) + 1) / 2, y + (size - 7) / 2, Palette.TEXT_GRAY, true);
        }
    }

    /** Draws a gamemode's icon (if enabled) followed by its title in white, with text shadows. */
    public static void modeLabel(TierTagger tagger, GameMode mode, int x, int y, int maxW) {
        int curX = x;
        int avail = maxW;
        IconStyle icons = tagger.config().icons;
        if (icons == IconStyle.PIXEL && mode.kind().glyph() != 0) {
            String glyph = String.valueOf(mode.kind().glyph());
            int gw = width(glyph) + 3;
            if (avail > gw) {
                text(glyph, curX, y, 0xFFFFFFFF, true);
                curX += gw;
                avail -= gw;
            }
        } else if (icons == IconStyle.CLASSIC) {
            String sym = String.valueOf(mode.kind().symbol());
            int sw = width(sym) + 3;
            if (avail > sw) {
                text(sym, curX, y, Palette.opaque(mode.kind().color()), true);
                curX += sw;
                avail -= sw;
            }
        }
        text(trim(mode.title(), avail), curX, y, Palette.TEXT, true);
    }

    public static int modeLabelWidth(TierTagger tagger, GameMode mode) {
        int iconW = 0;
        IconStyle icons = tagger.config().icons;
        if (icons == IconStyle.PIXEL && mode.kind().glyph() != 0) {
            iconW = width(String.valueOf(mode.kind().glyph())) + 3;
        } else if (icons == IconStyle.CLASSIC) {
            iconW = width(String.valueOf(mode.kind().symbol())) + 3;
        }
        return iconW + width(mode.title());
    }

    private static String initialOf(String name) {
        if (name == null) return "?";
        String trimmed = name.trim();
        return trimmed.isEmpty() ? "?" : trimmed.substring(0, 1).toUpperCase(Locale.ROOT);
    }

    public static void text(String text, int x, int y, int argb, boolean shadow) {
        font().drawString(text, x, y, argb, shadow);
    }

    /** Text with the vanilla drop shadow. */
    public static void text(String text, int x, int y, int argb) {
        text(text, x, y, argb, true);
    }

    /** Right-aligned shadowed text ending at {@code right}. Returns the x it starts at. */
    public static int textRight(String text, int right, int y, int argb) {
        int x = right - width(text);
        text(text, x, y, argb, true);
        return x;
    }

    public static void centered(String text, int centerX, int y, int argb) {
        text(text, centerX - font().getStringWidth(text) / 2, y, argb, true);
    }

    public static int width(String text) {
        return font().getStringWidth(text);
    }

    public static boolean hasSkin(UUID uuid, String name) {
        return skin(uuid, name) != null;
    }

    public static void face(UUID uuid, String name, int x, int y, int size) {
        ResourceLocation skin = skin(uuid, name);
        if (skin == null) return;
        bind(skin);
        Gui.drawScaledCustomSizeModalRect(x, y, 8, 8, 8, 8, size, size, 64, 64);
        Gui.drawScaledCustomSizeModalRect(x, y, 40, 8, 8, 8, size, size, 64, 64);
    }

    /** Front view of a body scaled into the box; arms are drawn 4 pixels wide for every model. */
    public static void body(UUID uuid, String name, int x, int y, int maxW, int maxH) {
        ResourceLocation skin = skin(uuid, name);
        if (skin == null) return;
        float scale = Math.min(maxW / 16f, maxH / 32f);
        bind(skin);
        GlStateManager.pushMatrix();
        GlStateManager.translate(x + (maxW - 16 * scale) / 2f, y + (maxH - 32 * scale) / 2f, 0);
        GlStateManager.scale(scale, scale, 1);
        part(4, 0, 8, 8, 8, 8);
        part(4, 8, 8, 12, 20, 20);
        part(0, 8, 4, 12, 44, 20);
        part(12, 8, 4, 12, 36, 52);
        part(4, 20, 4, 12, 4, 20);
        part(8, 20, 4, 12, 20, 52);
        part(4, 0, 8, 8, 40, 8);
        GlStateManager.popMatrix();
    }

    private static void part(int x, int y, int w, int h, int u, int v) {
        Gui.drawModalRectWithCustomSizedTexture(x, y, u, v, w, h, 64, 64);
    }

    private static void bind(ResourceLocation texture) {
        GlStateManager.color(1, 1, 1, 1);
        GlStateManager.enableBlend();
        GlStateManager.blendFunc(770, 771);
        Minecraft.getMinecraft().getTextureManager().bindTexture(texture);
    }

    private static ResourceLocation skin(UUID uuid, String name) {
        if (uuid == null) return null;
        Minecraft mc = Minecraft.getMinecraft();
        NetHandlerPlayClient handler = mc.getNetHandler();
        NetworkPlayerInfo info = handler == null ? null : handler.getPlayerInfo(uuid);
        if (info != null) return info.getLocationSkin();
        ResourceLocation known = skins.get(uuid);
        Long next = retryAt.get(uuid);
        if (known != null || next != null && System.currentTimeMillis() < next) return known;
        retryAt.put(uuid, System.currentTimeMillis() + RETRY_MS);
        final GameProfile profile = new GameProfile(uuid, name);
        new Thread(new Runnable() {
            @Override
            public void run() {
                final GameProfile filled = Minecraft.getMinecraft().getSessionService().fillProfileProperties(profile, false);
                Minecraft.getMinecraft().addScheduledTask(new Runnable() {
                    @Override
                    public void run() {
                        Map<MinecraftProfileTexture.Type, MinecraftProfileTexture> textures =
                                Minecraft.getMinecraft().getSkinManager().loadSkinFromCache(filled);
                        MinecraftProfileTexture texture = textures.get(MinecraftProfileTexture.Type.SKIN);
                        if (texture != null) {
                            skins.put(filled.getId(), Minecraft.getMinecraft().getSkinManager()
                                    .loadSkin(texture, MinecraftProfileTexture.Type.SKIN));
                        }
                    }
                });
            }
        }, "TierTagger-Skin").start();
        return null;
    }
}
