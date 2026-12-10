package com.tiertests.tiertagger.gui;

import com.tiertests.tiertagger.core.ui.Palette;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.components.events.GuiEventListener;
import net.minecraft.client.gui.screens.ConfirmLinkScreen;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.resources.sounds.SimpleSoundInstance;
import net.minecraft.network.chat.Component;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.util.FormattedCharSequence;

import java.util.List;
//? if >=26.1 {
import net.minecraft.client.gui.GuiGraphicsExtractor;
//?} else
/*import net.minecraft.client.gui.GuiGraphics;*/
//? if >=1.21.9 {
import net.minecraft.client.input.KeyEvent;
import net.minecraft.client.input.MouseButtonEvent;
//?}

/**
 * Screen base that hides the render and input signatures that changed between versions and draws the
 * mod's tooltips. The background is vanilla's own (blurred world, or panorama plus menu darkening).
 * Subclasses paint panels in {@link #drawBackground} (behind the widgets) and everything else in
 * {@link #draw} (above them).
 */
public abstract class BaseScreen extends Screen {
    private static final long WIDGET_TIP_DELAY_MS = 350;
    private static final long DATA_TIP_DELAY_MS = 250;
    private static final int TIP_MAX_W = 170;
    private static final int TIP_PADDING = 5;
    private static final int TIP_LINE = 10;

    private static float frameSeconds;

    protected final Screen parent;
    private long lastFrameNanos;
    private String requestedTip;
    private Object tipSource;
    private long tipSince;
    private GuiEventListener focusAfterClick;

    protected BaseScreen(Component title, Screen parent) {
        super(title);
        this.parent = parent;
    }

    protected abstract void draw(Gfx gfx, int mouseX, int mouseY, float delta);

    /** Draws behind the widgets, on top of the vanilla background. */
    protected void drawBackground(Gfx gfx) {
    }

    /** Return true to consume a key press. */
    protected boolean onKey(int keyCode) {
        return false;
    }

    /** A click no widget took. Buttons are numbered 0 left, 1 right, 2 middle. */
    protected boolean onClick(double x, double y, int button) {
        return false;
    }

    /** A wheel movement no widget took. */
    protected boolean onScroll(double x, double y, double vertical) {
        return false;
    }

    /** Seconds since the previous frame, at most a tenth, for animations. */
    static float frameSeconds() {
        return frameSeconds;
    }

    /** Asks for a tooltip this frame; call from {@link #draw} while something drawn there is hovered. */
    protected void setTooltip(String text) {
        requestedTip = text;
    }

    /** Moves focus once the current click has been handled, overriding the clicked widget's own claim. */
    void focusAfterClick(GuiEventListener target) {
        focusAfterClick = target;
    }

    protected <T extends TierWidget> T add(T widget) {
        return addRenderableWidget(widget);
    }

    protected void playClick() {
        //? if >=26.4 {
        /*Minecraft.getInstance().getSoundManager().play(SimpleSoundInstance.forUI(SoundEvents.UI_BUTTON_CLICK));
        *///?} else
        Minecraft.getInstance().getSoundManager().play(SimpleSoundInstance.forUI(SoundEvents.UI_BUTTON_CLICK, 1.0F));
    }

    private void beginFrame() {
        long now = System.nanoTime();
        frameSeconds = lastFrameNanos == 0 ? 0f : Math.max(0f, Math.min(0.1f, (now - lastFrameNanos) / 1.0e9f));
        lastFrameNanos = now;
        requestedTip = null;
    }

    private void drawForeground(Gfx gfx, int mouseX, int mouseY, float delta) {
        draw(gfx, mouseX, mouseY, delta);
        drawTooltip(gfx, mouseX, mouseY);
    }

    private void paintBackground(Gfx gfx) {
        drawBackground(gfx);
    }

    private void drawTooltip(Gfx gfx, int mouseX, int mouseY) {
        String text = requestedTip;
        Object source = text;
        long delay = DATA_TIP_DELAY_MS;
        if (text == null) {
            for (GuiEventListener child : children()) {
                if (child instanceof TierWidget) {
                    TierWidget widget = (TierWidget) child;
                    if (widget.tip() != null && widget.contains(mouseX, mouseY)) {
                        text = widget.tip();
                        source = widget;
                        delay = WIDGET_TIP_DELAY_MS;
                        break;
                    }
                }
            }
        }
        long now = System.currentTimeMillis();
        if (source == null || !source.equals(tipSource)) {
            tipSource = source;
            tipSince = now;
        }
        if (text == null || now - tipSince < delay) return;

        List<FormattedCharSequence> lines = gfx.wrap(text, TIP_MAX_W - TIP_PADDING * 2);
        int textW = 0;
        for (FormattedCharSequence line : lines) textW = Math.max(textW, gfx.font().width(line));
        int w = textW + TIP_PADDING * 2 - 1;
        int h = lines.size() * TIP_LINE + TIP_PADDING * 2 - 2;
        int x = Math.max(4, Math.min(mouseX + 8, width - w - 4));
        int y = mouseY + 12;
        if (y + h > height - 4) y = mouseY - h - 6;
        y = Math.max(4, y);

        gfx.beginOverlay();
        gfx.rect(x, y, w, h, Palette.TOOLTIP_BG);
        gfx.border(x, y, w, h, Palette.TOOLTIP_BORDER);
        int lineY = y + TIP_PADDING;
        for (FormattedCharSequence line : lines) {
            gfx.text(line, x + TIP_PADDING, lineY, Palette.TEXT, true);
            lineY += TIP_LINE;
        }
        gfx.endOverlay();
    }

    //? if >=26.4 {
    /*@Override
    public void extractRenderState(GuiGraphicsExtractor graphics) {
        beginFrame();
        super.extractRenderState(graphics);
        drawForeground(new Gfx(graphics), graphics.mouseX(), graphics.mouseY(), graphics.partialTicks());
    }
    *///?} else if >=26.1 {
    @Override
    public void extractRenderState(GuiGraphicsExtractor graphics, int mouseX, int mouseY, float delta) {
        beginFrame();
        super.extractRenderState(graphics, mouseX, mouseY, delta);
        drawForeground(new Gfx(graphics), mouseX, mouseY, delta);
    }
    //?} else {
    /*@Override
    public void render(GuiGraphics graphics, int mouseX, int mouseY, float delta) {
        beginFrame();
        super.render(graphics, mouseX, mouseY, delta);
        drawForeground(new Gfx(graphics), mouseX, mouseY, delta);
    }
    *///?}

    //? if >=26.4 {
    /*@Override
    public void extractBackground(GuiGraphicsExtractor graphics) {
        super.extractBackground(graphics);
        paintBackground(new Gfx(graphics));
    }
    *///?} else if >=26.1 {
    @Override
    public void extractBackground(GuiGraphicsExtractor graphics, int mouseX, int mouseY, float delta) {
        super.extractBackground(graphics, mouseX, mouseY, delta);
        paintBackground(new Gfx(graphics));
    }
    //?} else {
    /*@Override
    public void renderBackground(GuiGraphics graphics, int mouseX, int mouseY, float delta) {
        super.renderBackground(graphics, mouseX, mouseY, delta);
        paintBackground(new Gfx(graphics));
    }
    *///?}

    //? if >=1.21.9 {
    @Override
    public boolean keyPressed(KeyEvent event) {
        return onKey(event.key()) || super.keyPressed(event);
    }

    @Override
    public boolean mouseClicked(MouseButtonEvent event, boolean doubleClick) {
        boolean handled = super.mouseClicked(event, doubleClick);
        applyFocus();
        return handled || onClick(event.x(), event.y(), TierWidget.button(event.button()));
    }
    //?} else {
    /*@Override
    public boolean keyPressed(int keyCode, int scanCode, int modifiers) {
        return onKey(keyCode) || super.keyPressed(keyCode, scanCode, modifiers);
    }

    @Override
    public boolean mouseClicked(double x, double y, int button) {
        boolean handled = super.mouseClicked(x, y, button);
        applyFocus();
        return handled || onClick(x, y, TierWidget.button(button));
    }
    *///?}

    @Override
    public boolean mouseScrolled(double x, double y, double horizontal, double vertical) {
        return super.mouseScrolled(x, y, horizontal, vertical) || onScroll(x, y, vertical);
    }

    private void applyFocus() {
        GuiEventListener target = focusAfterClick;
        if (target == null) return;
        focusAfterClick = null;
        setFocused(target);
    }

    /** Opens a web link after the vanilla confirmation prompt. */
    protected void openLink(String url) {
        ConfirmLinkScreen.confirmLinkNow(this, java.net.URI.create(url));
    }

    public void open(Screen screen) {
        show(screen);
    }

    public static void show(Screen screen) {
        //? if >=26.2 {
        net.minecraft.client.Minecraft.getInstance().gui.setScreen(screen);
        //?} else
        /*net.minecraft.client.Minecraft.getInstance().setScreen(screen);*/
    }

    /** The screen that is open right now, or null in game. */
    public static Screen current() {
        //? if >=26.2 {
        return net.minecraft.client.Minecraft.getInstance().gui.screen();
        //?} else
        /*return net.minecraft.client.Minecraft.getInstance().screen;*/
    }

    @Override
    public void onClose() {
        show(parent);
    }

    @Override
    public boolean isPauseScreen() {
        return false;
    }
}
