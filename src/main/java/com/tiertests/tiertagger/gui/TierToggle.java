package com.tiertests.tiertagger.gui;

import net.minecraft.network.chat.Component;

import java.util.function.BooleanSupplier;

/** A vanilla Options-style on/off button: "Label: ON" or "Label: OFF", all in the button text color. */
public final class TierToggle extends TierWidget {
    public static final int HEIGHT = 20;

    private static final String ON = "ON";
    private static final String OFF = "OFF";

    private final String label;
    private final BooleanSupplier value;
    private final Runnable toggle;

    public TierToggle(int x, int y, int width, String label, BooleanSupplier value, Runnable toggle) {
        super(x, y, width, HEIGHT, label);
        this.label = label;
        this.value = value;
        this.toggle = toggle;
    }

    public TierToggle tooltip(String text) {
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

        boolean on = value.getAsBoolean();
        String valueText = on ? ON : OFF;
        String narration = label + ": " + valueText;
        if (!narration.equals(getMessage().getString())) setMessage(Component.literal(narration));
        int labelColor = Gfx.buttonTextColor(state);
        int valueColor = labelColor;

        String prefix = label + ": ";
        int valueW = gfx.width(valueText);
        String shownPrefix = gfx.width(prefix) + valueW <= w - 8 ? prefix : gfx.trim(label, w - 8 - valueW - gfx.width(": ")) + ": ";
        int total = gfx.width(shownPrefix) + valueW - 1;
        int left = x + (w - total) / 2;
        int textY = y + (HEIGHT - 7) / 2;
        gfx.text(shownPrefix, left, textY, labelColor, true);
        gfx.text(valueText, left + gfx.width(shownPrefix), textY, valueColor, true);
    }

    @Override
    protected boolean mouseDown(double x, double y, int button) {
        if (button != 0) return false;
        flip();
        return true;
    }

    @Override
    protected boolean key(int keyCode, int modifiers) {
        if (!isActivate(keyCode)) return false;
        flip();
        return true;
    }

    private void flip() {
        click();
        toggle.run();
    }
}
