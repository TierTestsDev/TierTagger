package com.tiertests.tiertagger.core.ui;

import com.tiertests.tiertagger.core.TierTagger;
import com.tiertests.tiertagger.core.model.Strings;

/**
 * Starts loading a player while their name is still being typed (or a recent player is hovered), so pressing
 * Enter usually finds everything cached. Call {@link #typed} on every change to the search field and
 * {@link #tick} every frame. Main (render) thread only.
 */
public final class TypingPrefetch {
    /**
     * Pause after the last keystroke before handing the name to {@link TierTagger#prefetchSearch}, which waits
     * a further 150 ms itself: about 250 ms in all, so half-typed names rarely cost a request.
     */
    public static final long DELAY_MS = 100L;

    private final TierTagger tagger;
    private String pending;
    private long dueAt;
    private String hovered;

    public TypingPrefetch(TierTagger tagger) {
        this.tagger = tagger;
    }

    /** The search field now holds {@code text}. */
    public void typed(String text) {
        tagger.warmUp();
        String name = text == null ? "" : text.trim();
        if (!Strings.isValidUsername(name)) {
            pending = null;
            tagger.cancelPrefetch();
            return;
        }
        pending = name;
        dueAt = System.currentTimeMillis() + DELAY_MS;
    }

    /** Sends the prefetch once typing paused long enough. */
    public void tick() {
        if (pending == null || System.currentTimeMillis() < dueAt) return;
        String name = pending;
        pending = null;
        tagger.prefetchSearch(name);
    }

    /** A recent player is under the mouse ({@code name}), or none is (null). Cheap to call every frame. */
    public void hover(String name) {
        if (name == null) {
            hovered = null;
            return;
        }
        if (name.equalsIgnoreCase(hovered)) return;
        hovered = name;
        tagger.prefetchSearch(name);
    }

    /** A search started: a prefetch still waiting for the typing pause is no longer needed. */
    public void searched() {
        pending = null;
    }

    /** The screen closed: stops any prefetch from sending further requests. */
    public void close() {
        pending = null;
        hovered = null;
        tagger.cancelPrefetch();
    }
}
