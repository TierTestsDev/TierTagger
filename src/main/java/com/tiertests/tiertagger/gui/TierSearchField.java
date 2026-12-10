package com.tiertests.tiertagger.gui;

import com.mojang.blaze3d.platform.InputConstants;
import com.tiertests.tiertagger.core.ui.Palette;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.network.chat.Component;

import java.util.function.Consumer;

/**
 * Vanilla edit box ("widget/text_field" sprites: black box, gray border, white when focused) with a gray
 * magnifier and a clear button around an unbordered vanilla {@link EditBox}.
 * The screen registers {@link #box()} for input only (this widget draws it) and before this widget,
 * so clicks on the text land in the box.
 */
public final class TierSearchField extends TierWidget {
    public static final int HEIGHT = 20;
    /** Drawn by this widget whenever the box is empty, also while it is focused (vanilla hides its hint then). */
    private static final String HINT = "Search a player...";

    private final EditBox box;
    private final BaseScreen screen;
    private final Runnable submit;

    public TierSearchField(BaseScreen screen, int x, int y, int width, String value, Consumer<String> changed,
                           Runnable submit) {
        super(x, y, width, HEIGHT, "Search");
        this.screen = screen;
        this.submit = submit;
        box = new EditBox(Minecraft.getInstance().font, x + 17, y + 6, width - 31, 9, Component.literal(HINT));
        box.setBordered(false);
        box.setMaxLength(16);
        box.setTextColor(Palette.TEXT);
        box.setValue(value);
        box.setResponder(changed);
    }

    public EditBox box() {
        return box;
    }

    public String value() {
        return box.getValue();
    }

    public void setValue(String value) {
        box.setValue(value);
    }

    /** Runs the search when {@code keyCode} is Enter. */
    public boolean submitOnEnter(int keyCode) {
        if (keyCode != InputConstants.KEY_RETURN && keyCode != InputConstants.KEY_NUMPADENTER) return false;
        submit.run();
        return true;
    }

    private boolean overClear(double x) {
        return !box.getValue().isEmpty() && x >= getX() + getWidth() - 14;
    }

    @Override
    protected void draw(Gfx gfx, int mouseX, int mouseY, float delta) {
        int x = getX();
        int y = getY();
        int w = getWidth();
        boolean focused = box.isFocused();
        gfx.vanillaTextField(x, y, w, HEIGHT, focused);
        gfx.magnifier(x + 6, y + 7, focused ? Palette.TEXT_GRAY : Palette.TEXT_DARK_GRAY);
        if (box.getValue().isEmpty()) {
            gfx.text(gfx.trim(HINT, w - 31), x + 17, y + 6, Palette.TEXT_HINT);
        } else {
            gfx.cross(x + w - 11, y + 7, isHovered() && overClear(mouseX) ? Palette.TEXT : Palette.TEXT_DARK_GRAY);
        }
        //? if >=26.4 {
        /*box.extractRenderState(gfx.raw());
        *///?} else if >=26.1 {
        box.extractRenderState(gfx.raw(), mouseX, mouseY, delta);
        //?} else
        /*box.render(gfx.raw(), mouseX, mouseY, delta);*/
    }

    @Override
    protected boolean mouseDown(double x, double y, int button) {
        if (button != 0) return false;
        if (overClear(x)) {
            click();
            box.setValue("");
        }
        screen.focusAfterClick(box);
        return true;
    }

    @Override
    protected boolean key(int keyCode, int modifiers) {
        return submitOnEnter(keyCode);
    }
}
