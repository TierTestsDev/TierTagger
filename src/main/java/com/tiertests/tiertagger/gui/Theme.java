package com.tiertests.tiertagger.gui;

import com.tiertests.tiertagger.TierTaggerClient;
import com.tiertests.tiertagger.core.TierTagger;
import com.tiertests.tiertagger.core.config.IconStyle;
import com.tiertests.tiertagger.core.model.GameMode;
import com.tiertests.tiertagger.core.source.TierList;
import com.tiertests.tiertagger.core.text.Text;
import com.tiertests.tiertagger.core.ui.Palette;
import com.tiertests.tiertagger.render.Components;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.Identifier;

/**
 * The "Vanilla+" look shared by the screens and the lookup popup: vanilla background, vanilla header and
 * footer separators, flat square black cards, white text with shadow. Colors come from {@link Palette}.
 */
public final class Theme {
    public static final int TEXT = Palette.TEXT;
    public static final int TEXT_SECONDARY = Palette.TEXT_GRAY;
    public static final int TEXT_DIM = Palette.TEXT_DARK_GRAY;
    public static final int TEXT_MUTED = Palette.TEXT_INACTIVE;
    public static final int BORDER = Palette.PANEL_BORDER;

    /** Background behind a player face (shown while the skin loads). */
    public static final int AVATAR_BG = Palette.FACE_FRAME;

    private static final Identifier LOGO_MCTIERS = TierTaggerClient.id("textures/tierlists/mctiers.png");
    private static final Identifier LOGO_SUBTIERS = TierTaggerClient.id("textures/tierlists/subtiers.png");
    private static final Identifier LOGO_TIERTESTS = TierTaggerClient.id("textures/tierlists/tiertests.png");
    private static final Identifier LOGO_PVPTIERS = TierTaggerClient.id("textures/tierlists/pvptiers.png");
    private static final Identifier LOGO_MCPVP = TierTaggerClient.id("textures/tierlists/mcpvp.png");
    private static final int LOGO_SIZE = 64;

    private Theme() {
    }

    /** Flat translucent black card, square, no border, no shadow. {@code r} is ignored. */
    public static void card(Gfx g, int x, int y, int w, int h, int r) {
        g.panel(x, y, w, h, Palette.PANEL);
    }

    /**
     * Flat black HUD box (tab list / chat-like), square, no border, no shadow. {@code r} and
     * {@code border} are ignored; show state with text color instead.
     */
    public static void hudCard(Gfx g, int x, int y, int w, int h, int r, int border) {
        g.panel(x, y, w, h, Palette.HUD_BG);
    }

    /**
     * A player's face with a 1 px black frame like the vanilla tab list, or a shimmer with their initial
     * while the skin loads.
     */
    public static void avatar(Gfx g, java.util.UUID uuid, String name, int x, int y, int size) {
        g.rect(x, y, size, size, Palette.FACE_FRAME);
        if (uuid != null && Skins.has(uuid)) {
            Skins.face(g, uuid, x + 1, y + 1, size - 2);
        } else {
            g.shimmer(x + 1, y + 1, size - 2, size - 2, 0, System.currentTimeMillis());
            if (name != null && !name.isEmpty()) {
                String initial = name.substring(0, 1).toUpperCase(java.util.Locale.ROOT);
                g.text(initial, x + (size - g.width(initial) + 1) / 2, y + (size - 7) / 2, Palette.TEXT_GRAY, true);
            }
        }
    }

    /**
     * A tier list's logo at {@code size} pixels (8 or 16). Lists without artwork get a stone-gray square
     * with a white letter.
     */
    public static void listLogo(Gfx g, TierList list, int x, int y, int size) {
        Identifier logo = logoTexture(list);
        if (logo != null) {
            g.texture(logo, x, y, size, size, 0, 0, LOGO_SIZE, LOGO_SIZE, LOGO_SIZE, LOGO_SIZE, 0xFFFFFFFF);
            return;
        }
        g.rect(x, y, size, size, Palette.MONOGRAM_BG);
        if (size >= 12) g.border(x, y, size, size, Palette.MONOGRAM_BORDER);
        String letter = list == null || "mcpvp".equals(list.id()) ? "M"
                : list.displayName().substring(0, 1).toUpperCase(java.util.Locale.ROOT);
        int textY = size >= 12 ? y + (size - 7) / 2 : y + 1;
        g.text(letter, x + (size - g.width(letter) + 1) / 2, textY, Palette.MONOGRAM_TEXT, true);
    }

    /** Whether the list has logo artwork (lists without one get a monogram from {@link #listLogo}). */
    public static boolean hasLogo(TierList list) {
        return logoTexture(list) != null;
    }

    private static Identifier logoTexture(TierList list) {
        if (list == null) return null;
        String id = list.id();
        if ("mctiers".equals(id)) return LOGO_MCTIERS;
        if ("mcpvp".equals(id)) return LOGO_MCPVP;
        if ("subtiers".equals(id)) return LOGO_SUBTIERS;
        if ("pvptiers".equals(id)) return LOGO_PVPTIERS;
        if (id.startsWith("tiertests")) return LOGO_TIERTESTS;
        return null;
    }

    /** The gamemode's icon in the configured style, or null when icons are off or it has none. */
    public static Component modeIcon(GameMode mode, IconStyle style) {
        TierTagger tagger = TierTagger.get();
        if (tagger == null || mode == null) return null;
        Text.Builder text = Text.builder();
        tagger.tagBuilder().appendIcon(text, mode, style);
        return text.isEmpty() ? null : Components.of(text.build());
    }

    public static float easeOut(float t) {
        float inv = 1f - clamp01(t);
        return 1f - inv * inv * inv;
    }

    public static float easeIn(float t) {
        float c = clamp01(t);
        return c * c * c;
    }

    /** Share of the remaining distance to cover this frame for a frame-rate independent approach. */
    public static float damp(float speed, float dtSeconds) {
        return 1f - (float) Math.exp(-speed * Math.max(0f, dtSeconds));
    }

    private static float clamp01(float t) {
        return t < 0f ? 0f : t > 1f ? 1f : t;
    }

    public static int clamp(int value, int min, int max) {
        return Math.max(min, Math.min(max, value));
    }

    public static int lerpColor(int a, int b, float t) {
        return Palette.lerpColor(a, b, t);
    }

    public static int blend(int base, int accent, float amount) {
        return Palette.blend(base, accent, amount);
    }

    public static int opaque(int rgb) {
        return Palette.opaque(rgb);
    }
}
