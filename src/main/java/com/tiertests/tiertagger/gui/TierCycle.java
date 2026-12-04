package com.tiertests.tiertagger.gui;

import com.mojang.blaze3d.platform.InputConstants;
import com.tiertests.tiertagger.core.TierTagger;
import com.tiertests.tiertagger.core.config.IconStyle;
import com.tiertests.tiertagger.core.model.GameMode;
import net.minecraft.network.chat.Component;

import java.util.function.IntConsumer;
import java.util.function.Supplier;

/**
 * A value picker drawn like vanilla's CycleButton: a stone button reading "Label: Value". Left click steps
 * forward, right click steps back, and the mouse wheel does both.
 */
public final class TierCycle extends TierWidget {
    public static final int HEIGHT = 20;

    private final String label;
    private final Supplier<String> value;
    private final Supplier<GameMode> modeIcon;
    private final IntConsumer cycle;

    /**
     * @param label    shown before the value as "Label: "; may be null for just the value
     * @param modeIcon gamemode whose icon prefixes the value; may be null or return null
     */
    public TierCycle(int x, int y, int width, String label, Supplier<String> value, Supplier<GameMode> modeIcon,
                     IntConsumer cycle) {
        super(x, y, width, HEIGHT, label == null ? value.get() : label + ": " + value.get());
        this.label = label;
        this.value = value;
        this.modeIcon = modeIcon;
        this.cycle = cycle;
    }

    public TierCycle tooltip(String text) {
        setTip(text);
        return this;
    }

    @Override
    protected void draw(Gfx gfx, int mouseX, int mouseY, float delta) {
        int x = getX();
        int y = getY();
        int w = getWidth();
        Gfx.State state = state();
        gfx.vanillaButton(x, y, w, HEIGHT, state);

        String text = value.get();
        String narration = label == null ? text : label + ": " + text;
        if (!narration.equals(getMessage().getString())) setMessage(Component.literal(narration));

        GameMode mode = active && modeIcon != null ? modeIcon.get() : null;
        Component icon = null;
        if (mode != null) {
            IconStyle style = TierTagger.get().config().icons;
            icon = Theme.modeIcon(mode, style == IconStyle.NONE ? IconStyle.PIXEL : style);
        }
        int room = w - 8;
        int iconW = icon == null ? 0 : gfx.width(icon);
        // The value wins over the label: shorten the value only once the label is gone.
        String prefix = label == null ? "" : label + ": ";
        if (gfx.width(prefix) + iconW + gfx.width(text) > room) prefix = "";
        String shown = shorten(gfx, text, room - iconW - gfx.width(prefix));
        int total = gfx.width(prefix) + iconW + gfx.width(shown) - 1;
        int left = x + (w - total) / 2;
        int textY = y + (HEIGHT - 7) / 2;
        int color = Gfx.buttonTextColor(state);
        if (!prefix.isEmpty()) gfx.text(prefix, left, textY, color, true);
        left += gfx.width(prefix);
        if (icon != null) gfx.text(icon, left, textY, 0xFFFFFFFF, true);
        gfx.text(shown, left + iconW, textY, color, true);
    }

    private static String shorten(Gfx gfx, String text, int room) {
        if (gfx.width(text) > room && text.endsWith(" Legacy") && text.startsWith("Tier ")) {
            return gfx.trim(text.substring(5), room);
        }
        return gfx.trim(text, room);
    }

    @Override
    protected boolean mouseDown(double x, double y, int button) {
        if (button != 0 && button != 1) return false;
        step(button == 1 ? -1 : 1);
        return true;
    }

    @Override
    protected boolean mouseScroll(double x, double y, double vertical) {
        if (vertical == 0) return false;
        step(vertical > 0 ? -1 : 1);
        return true;
    }

    @Override
    protected boolean key(int keyCode, int modifiers) {
        if (keyCode == InputConstants.KEY_LEFT) step(-1);
        else if (keyCode == InputConstants.KEY_RIGHT || isActivate(keyCode)) step(1);
        else return false;
        return true;
    }

    private void step(int direction) {
        click();
        cycle.accept(direction);
    }
}
