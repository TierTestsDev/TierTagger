package com.tiertests.tiertagger.gui;

import com.mojang.blaze3d.platform.InputConstants;
import com.tiertests.tiertagger.core.ui.Palette;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.components.AbstractWidget;
import net.minecraft.client.gui.narration.NarrationElementOutput;
import net.minecraft.network.chat.Component;
//? if >=26.1 {
import net.minecraft.client.gui.GuiGraphicsExtractor;
//?} else
/*import net.minecraft.client.gui.GuiGraphics;*/
//? if >=1.21.9 {
import net.minecraft.client.input.KeyEvent;
import net.minecraft.client.input.MouseButtonEvent;
//?}

/**
 * Base of the mod's own controls: a vanilla {@link AbstractWidget} (so focus, narration and tab order
 * keep working) whose drawing and input arrive through version-neutral methods.
 * Mouse buttons are numbered 0 left, 1 right, 2 middle on every version.
 */
public abstract class TierWidget extends AbstractWidget {
    private String tip;

    protected TierWidget(int x, int y, int width, int height, String label) {
        super(x, y, width, height, Component.literal(label));
    }

    protected abstract void draw(Gfx gfx, int mouseX, int mouseY, float delta);

    /** A press inside the widget. Return true to consume it. */
    protected boolean mouseDown(double x, double y, int button) {
        return false;
    }

    protected boolean mouseScroll(double x, double y, double vertical) {
        return false;
    }

    /** A key press while focused. */
    protected boolean key(int keyCode, int modifiers) {
        return false;
    }

    /** Tooltip text, or null. */
    public String tip() {
        return tip;
    }

    public void setTip(String text) {
        tip = text;
    }

    /** Shows or hides the widget. Minecraft 26.4 made {@code visible} protected. */
    public void setShown(boolean shown) {
        visible = shown;
    }

    /** True when the pointer is inside the widget's box, whether or not it is enabled. */
    public boolean contains(double x, double y) {
        return visible && x >= getX() && y >= getY() && x < getX() + getWidth() && y < getY() + getHeight();
    }

    /** True while the widget has focus that came from the keyboard, which gets a visible ring. */
    protected boolean keyboardFocus() {
        return isFocused() && Minecraft.getInstance().getLastInputType().isKeyboard();
    }

    /** Hovered or keyboard focused, and enabled. */
    protected boolean hot() {
        return active && (isHovered() || keyboardFocus());
    }

    /** The vanilla sprite state: disabled, highlighted (hovered or keyboard focused) or normal. */
    protected Gfx.State state() {
        return Gfx.State.of(active, hot());
    }

    /**
     * A square 1 px white outline around the widget while it has keyboard focus. Widgets drawn with
     * vanilla sprites do not need it: their highlighted sprite already shows focus. {@code radius} is ignored.
     */
    protected void focusRing(Gfx gfx, int radius) {
        if (keyboardFocus()) {
            gfx.border(getX() - 1, getY() - 1, getWidth() + 2, getHeight() + 2, Palette.OUTLINE_SELECTED);
        }
    }

    /** The vanilla button click sound. */
    protected void click() {
        playDownSound(Minecraft.getInstance().getSoundManager());
    }

    protected static boolean isActivate(int keyCode) {
        return keyCode == InputConstants.KEY_RETURN || keyCode == InputConstants.KEY_NUMPADENTER
                || keyCode == InputConstants.KEY_SPACE;
    }

    /** The game's mouse button as 0 left, 1 right, 2 middle; 26.3 moved to SDL numbering. */
    static int button(int game) {
        if (game == InputConstants.MOUSE_BUTTON_LEFT) return 0;
        if (game == InputConstants.MOUSE_BUTTON_RIGHT) return 1;
        if (game == InputConstants.MOUSE_BUTTON_MIDDLE) return 2;
        //? if >=26.3 {
        return game - 1;
        //?} else
        /*return game;*/
    }

    private boolean press(double x, double y, int button) {
        return active && contains(x, y) && mouseDown(x, y, button);
    }

    @Override
    public boolean mouseScrolled(double x, double y, double horizontal, double vertical) {
        return active && contains(x, y) && mouseScroll(x, y, vertical);
    }

    //? if >=26.4 {
    /*@Override
    protected void extractWidgetRenderState(GuiGraphicsExtractor graphics) {
        draw(new Gfx(graphics), graphics.mouseX(), graphics.mouseY(), graphics.partialTicks());
    }
    *///?} else if >=26.1 {
    @Override
    protected void extractWidgetRenderState(GuiGraphicsExtractor graphics, int mouseX, int mouseY, float delta) {
        draw(new Gfx(graphics), mouseX, mouseY, delta);
    }
    //?} else {
    /*@Override
    protected void renderWidget(GuiGraphics graphics, int mouseX, int mouseY, float delta) {
        draw(new Gfx(graphics), mouseX, mouseY, delta);
    }
    *///?}

    //? if >=1.21.9 {
    @Override
    public boolean mouseClicked(MouseButtonEvent event, boolean doubleClick) {
        return press(event.x(), event.y(), button(event.button()));
    }

    @Override
    public boolean keyPressed(KeyEvent event) {
        return active && visible && key(event.key(), event.modifiers());
    }
    //?} else {
    /*@Override
    public boolean mouseClicked(double x, double y, int button) {
        return press(x, y, button(button));
    }

    @Override
    public boolean keyPressed(int keyCode, int scanCode, int modifiers) {
        return active && visible && key(keyCode, modifiers);
    }
    *///?}

    @Override
    protected void updateWidgetNarration(NarrationElementOutput output) {
        defaultButtonNarrationText(output);
    }
}
