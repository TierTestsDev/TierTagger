package com.tiertests.tiertagger.gui;

import com.tiertests.tiertagger.core.ui.Palette;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.Identifier;

/**
 * A vanilla stone button (real "widget/button" sprites) with an optional icon and a short "done" state.
 * Every style uses the same vanilla sprite; the style only picks the label color.
 */
public final class TierButton extends TierWidget {
    public enum Style {
        /** White label. Primary actions are plain vanilla buttons (place them rightmost or wider). */
        PRIMARY,
        /** White label. */
        SECONDARY,
        /** White label. */
        GHOST,
        /** Gold label (updates, highlights). */
        GOLD,
        /** Red label (destructive actions). */
        DANGER
    }

    private final Style style;
    private final Runnable action;
    private String label;
    private Identifier icon;
    private int iconSize;
    private int iconTextureSize;
    private String successLabel;
    private long successUntil;

    public TierButton(int x, int y, int width, int height, String label, Style style, Runnable action) {
        super(x, y, width, height, label);
        this.label = label;
        this.style = style;
        this.action = action;
    }

    /** Draws a square texture left of the label, or centered when the label is empty. */
    public TierButton icon(Identifier texture, int size, int textureSize) {
        icon = texture;
        iconSize = size;
        iconTextureSize = textureSize;
        return this;
    }

    public TierButton tooltip(String text) {
        setTip(text);
        return this;
    }

    public TierButton narration(String text) {
        setMessage(Component.literal(text));
        return this;
    }

    /** Shows a check mark and {@code text} for a moment. */
    public void success(String text, long millis) {
        successLabel = text;
        successUntil = System.currentTimeMillis() + millis;
    }

    @Override
    protected void draw(Gfx gfx, int mouseX, int mouseY, float delta) {
        int x = getX();
        int y = getY();
        int w = getWidth();
        int h = getHeight();
        Gfx.State state = state();
        gfx.vanillaButton(x, y, w, h, state);

        int textColor;
        if (state == Gfx.State.DISABLED) textColor = Palette.TEXT_DISABLED;
        else if (style == Style.GOLD) textColor = Palette.GOLD;
        else if (style == Style.DANGER) textColor = Palette.RED;
        else textColor = Palette.TEXT;

        int textY = y + (h - 7) / 2;
        if (successLabel != null && System.currentTimeMillis() < successUntil) {
            int total = 10 + gfx.width(successLabel);
            int left = x + (w - total) / 2;
            gfx.check(left, textY + 1, Palette.GREEN);
            gfx.text(successLabel, left + 10, textY, Palette.GREEN, true);
            return;
        }

        int iconW = icon == null ? 0 : iconSize;
        String text = gfx.trim(label, w - 8 - (iconW == 0 ? 0 : iconW + 4));
        int textW = text.isEmpty() ? 0 : gfx.width(text) - 1;
        int gap = iconW > 0 && textW > 0 ? 4 : 0;
        int left = x + (w - iconW - gap - textW) / 2;
        if (icon != null) {
            gfx.texture(icon, left, y + (h - iconSize) / 2, iconSize, iconSize, 0, 0, iconTextureSize, iconTextureSize,
                    iconTextureSize, iconTextureSize, active ? 0xFFFFFFFF : 0x80FFFFFF);
        }
        if (textW > 0) gfx.text(text, left + iconW + gap, textY, textColor, true);
    }

    @Override
    protected boolean mouseDown(double x, double y, int button) {
        if (button != 0) return false;
        press();
        return true;
    }

    @Override
    protected boolean key(int keyCode, int modifiers) {
        if (!isActivate(keyCode)) return false;
        press();
        return true;
    }

    private void press() {
        click();
        action.run();
    }
}
