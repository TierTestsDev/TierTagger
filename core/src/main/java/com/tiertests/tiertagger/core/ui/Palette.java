package com.tiertests.tiertagger.core.ui;

import com.tiertests.tiertagger.core.model.Tier;

/**
 * Shared "Vanilla+" color tokens and tier/region/rank palette helpers (ARGB).
 * Lives in core (Java 8) so Fabric, Forge 1.8.9 and Ornithe 1.8.9 render identically.
 *
 * <p>Rules: neutrals are pure grays (R == G == B); the only hues are Minecraft formatting-code colors
 * and they mark data (tiers, online, errors), never chrome. Shapes are square and flat.
 */
public final class Palette {
    // =====================================================================================
    // Vanilla+ tokens
    // =====================================================================================

    // ---- Text (draw with shadow on dark surfaces)
    /** Primary text and titles. */
    public static final int TEXT = 0xFFFFFFFF;
    /** Secondary text, formatting-code gray (section 7). */
    public static final int TEXT_GRAY = 0xFFAAAAAA;
    /** Tertiary text such as hints and captions. */
    public static final int TEXT_DARK_GRAY = 0xFF808080;
    /** Label of a disabled vanilla button. */
    public static final int TEXT_DISABLED = 0xFFA0A0A0;
    /** Only for truly inactive bits, formatting-code dark gray (section 8). */
    public static final int TEXT_INACTIVE = 0xFF555555;
    /** Hint text inside an edit box (vanilla EditBox hint gray). */
    public static final int TEXT_HINT = 0xFF707070;

    // ---- Surfaces
    /**
     * Flat translucent black card over the blurred world. Square, no border. Dark enough that a bright
     * sky behind it does not tint it blue (the world shows through at about 30%).
     */
    public static final int PANEL = 0xB0000000;
    /** A hovered card or a panel that must stand out a little more. */
    public static final int PANEL_HOVER = 0xC0000000;
    /** Popups, dropdowns and the HUD when it must stay readable over bright terrain. */
    public static final int PANEL_STRONG = 0xC0000000;
    /** Optional, very subtle 1 px card outline. Prefer none. */
    public static final int PANEL_BORDER = 0x28FFFFFF;
    /** Whole-row hover tint inside a list or card. */
    public static final int ROW_HOVER = 0x18FFFFFF;
    /** Fill of a selected row (vanilla server list uses black behind the white outline). */
    public static final int ROW_SELECTED = 0x33000000;
    /** 1 px outline of the selected entry (vanilla world/server list). */
    public static final int OUTLINE_SELECTED = 0xFFFFFFFF;
    /** 1 px outline of a hovered entry. */
    public static final int OUTLINE_HOVER = 0xFF808080;
    /** Rare 1 px separator, only where it is genuinely needed (HUD header and body). */
    public static final int LINE = 0x33FFFFFF;
    /** Lookup HUD box (tab list / chat-like), dark enough to stay neutral and readable over bright sky. */
    public static final int HUD_BG = 0xC0000000;
    /** Tooltip box. */
    public static final int TOOLTIP_BG = 0xF0101010;
    /** Tooltip 1 px frame. */
    public static final int TOOLTIP_BORDER = 0xFF505050;
    /** Black frame around a player face (vanilla tab list). */
    public static final int FACE_FRAME = 0xFF000000;
    /** Loading placeholder fill and its moving highlight. */
    public static final int SHIMMER_BASE = 0xFF2A2A2A;
    public static final int SHIMMER_BAND = 0x18FFFFFF;

    // ---- Vanilla edit box drawn by hand (1.8.9 and fallbacks)
    public static final int FIELD_BG = 0xFF000000;
    public static final int FIELD_BORDER = 0xFFA0A0A0;
    public static final int FIELD_BORDER_FOCUSED = 0xFFFFFFFF;

    // ---- Stone button drawn by hand (fallback where the vanilla sprite is unavailable)
    public static final int STONE = 0xFF6F6F6F;
    public static final int STONE_HOT = 0xFF8B8B8B;
    public static final int STONE_DARK = 0xFF3A3A3A;
    public static final int STONE_DISABLED = 0xFF2C2C2C;

    // ---- Scrollbar drawn by hand (1.8.9 style)
    public static final int SCROLLBAR_TRACK = 0xFF000000;
    public static final int SCROLLBAR_THUMB = 0xFF808080;
    public static final int SCROLLBAR_THUMB_LIGHT = 0xFFC0C0C0;

    // ---- Monogram logo fallback (lists without artwork)
    public static final int MONOGRAM_BG = 0xFF555555;
    public static final int MONOGRAM_BORDER = 0xFF3A3A3A;
    public static final int MONOGRAM_TEXT = 0xFFFFFFFF;

    // ---- Formatting-code hues, for DATA only
    /** Positive, on, live, online (section a). */
    public static final int GREEN = 0xFF55FF55;
    /** Error and danger (section c). */
    public static final int RED = 0xFFFF5555;
    /** Rank #1 and peaks (section 6). */
    public static final int GOLD = 0xFFFFAA00;
    /** Warnings (section e). */
    public static final int YELLOW = 0xFFFFFF55;

    // ---- Tier chip (square, flat black, tier-colored text, no border)
    public static final int TIER_CHIP_BG = 0x80000000;
    /** Text of a retired tier. */
    public static final int TIER_RETIRED_TEXT = 0xFFAAAAAA;
    /** The "R" marker in front of a retired tier: the same gray, so "R" and the code read as one token. */
    public static final int TIER_RETIRED_MARK = TIER_RETIRED_TEXT;

    // ---- Region (like the nametag: gray brackets, light gray code)
    public static final int REGION_BRACKET = 0xFFAAAAAA;
    public static final int REGION_CODE = 0xFFE0E0E0;

    private static final int TRANSPARENT = 0x00000000;

    private Palette() {
    }

    // =====================================================================================
    // Tiers
    // =====================================================================================

    /** The exact in-world tag color of a tier (Tier.color()), opaque. */
    public static int tierColor(Tier tier) {
        return tier == null ? TEXT_GRAY : opaque(tier.color());
    }

    /**
     * Tier color for UI text: exactly the tag color (blue stays vanilla 5555FF, like chat and the tab
     * list), except dark red AA0000, which is lifted a little so it stays readable on black.
     */
    public static int tierText(Tier tier) {
        if (tier == null) return TEXT_GRAY;
        int rgb = tier.color() & 0xFFFFFF;
        if (rgb == 0xAA0000) return 0xFFCC3333;
        return opaque(rgb);
    }

    /** Text color of a tier, gray when retired. */
    public static int tierText(Tier tier, boolean retired) {
        return retired ? TIER_RETIRED_TEXT : tierText(tier);
    }

    /**
     * Returns {bg, border, text} ARGB colors for a tier chip: flat black, no border (transparent),
     * tier-colored text (gray when retired).
     */
    public static int[] tierStyle(Tier tier, boolean retired) {
        return new int[]{TIER_CHIP_BG, TRANSPARENT, tierText(tier, retired)};
    }

    // =====================================================================================
    // Region and rank
    // =====================================================================================

    /** Text color of a region code: the same light gray for every region, like the nametag. */
    public static int regionColor(String code) {
        return code == null ? TEXT_DARK_GRAY : REGION_CODE;
    }

    /** Text color of an overall rank: #1 gold, everything else plain. */
    public static int rankColor(int rank) {
        if (rank == 1) return GOLD;
        if (rank > 0 && rank <= 10) return TEXT;
        return TEXT_GRAY;
    }

    // =====================================================================================
    // Color math
    // =====================================================================================

    /** Mixes {@code amount} of {@code accent} RGB into {@code base}, preserving base alpha. */
    public static int blend(int base, int accent, float amount) {
        if (amount <= 0f) return base;
        if (amount >= 1f) return (base & 0xFF000000) | (accent & 0x00FFFFFF);
        int r = mix((base >> 16) & 0xFF, (accent >> 16) & 0xFF, amount);
        int g = mix((base >> 8) & 0xFF, (accent >> 8) & 0xFF, amount);
        int b = mix(base & 0xFF, accent & 0xFF, amount);
        return (base & 0xFF000000) | (r << 16) | (g << 8) | b;
    }

    /** Smooth ARGB linear interpolation (including alpha). */
    public static int lerpColor(int a, int b, float t) {
        if (t <= 0f) return a;
        if (t >= 1f) return b;
        int aa = (a >>> 24) & 0xFF, ar = (a >>> 16) & 0xFF, ag = (a >>> 8) & 0xFF, ab = a & 0xFF;
        int ba = (b >>> 24) & 0xFF, br = (b >>> 16) & 0xFF, bg = (b >>> 8) & 0xFF, bb = b & 0xFF;
        return (Math.round(aa + (ba - aa) * t) << 24)
                | (Math.round(ar + (br - ar) * t) << 16)
                | (Math.round(ag + (bg - ag) * t) << 8)
                | Math.round(ab + (bb - ab) * t);
    }

    /** The color with its alpha multiplied by {@code factor} (0..1). */
    public static int withAlpha(int argb, float factor) {
        int a = Math.round(((argb >>> 24) & 0xFF) * Math.max(0f, Math.min(1f, factor)));
        return (a << 24) | (argb & 0x00FFFFFF);
    }

    public static int opaque(int rgb) {
        return 0xFF000000 | rgb;
    }

    private static int mix(int a, int b, float amount) {
        return (int) (a + (b - a) * amount);
    }
}
