package com.tiertests.tiertagger.core.ui;

import com.tiertests.tiertagger.core.LookupResult;
import com.tiertests.tiertagger.core.ProfileStore;
import com.tiertests.tiertagger.core.TierTagger;
import com.tiertests.tiertagger.core.model.PlayerProfile;
import com.tiertests.tiertagger.core.source.TierList;

/**
 * Holds a progressive search's snapshots back until every tier list has given its first (base) answer, so the
 * results appear at once and in list order instead of popping in one list at a time. Peaks that arrive later
 * fill in silently. When a list is slow, everything that is in shows after {@link #DEADLINE_MS} and the rest
 * fills in place. A fully cached search shows on the spot. Main (render) thread only.
 */
public final class SearchReveal {
    /** How long a search may hold back results that are already in while slower lists answer. */
    public static final long DEADLINE_MS = 1200L;

    private final TierTagger tagger;
    private LookupResult latest;
    private boolean running;
    private boolean revealed;
    private long startedAt;

    public SearchReveal(TierTagger tagger) {
        this.tagger = tagger;
    }

    /** A new search started: nothing shows until its lists answer. */
    public void start() {
        latest = null;
        running = true;
        revealed = false;
        startedAt = System.currentTimeMillis();
    }

    /** Forgets the search (invalid name, account not found). */
    public void reset() {
        latest = null;
        running = false;
        revealed = false;
    }

    /** A progressive snapshot from {@link TierTagger#searchProgressive}. */
    public void offer(LookupResult snapshot) {
        if (!running || snapshot == null) return;
        if (latest != null && (latest.isComplete() || snapshot.profiles().size() < latest.profiles().size())) return;
        if (snapshot.isEmpty() && !snapshot.isComplete()) return;
        latest = snapshot;
        update();
    }

    /** The search finished: shows its final result, or with null (an error) whatever came in before. */
    public void finish(LookupResult result) {
        if (result != null) latest = result;
        running = false;
        revealed = true;
    }

    /** The result to show right now, or null while it is held back (or nothing came in yet). */
    public LookupResult shown() {
        update();
        return revealed ? latest : null;
    }

    /** The newest snapshot, shown or not. */
    public LookupResult latest() {
        return latest;
    }

    public boolean running() {
        return running;
    }

    /** True while the search runs and at least one list has not given its base answer. */
    public boolean waiting() {
        return running && !allAnswered();
    }

    /** Whether {@code list} gave its base answer for the searched player (ranked or not). */
    public boolean answered(TierList list) {
        if (!running) return true;
        if (latest == null) return false;
        if (latest.profiles().containsKey(list)) return true;
        ProfileStore.Entry entry = tagger.store().peek(list, latest.uuid());
        if (entry == null) return false;
        PlayerProfile cached = entry.profile();
        // The store has a profile the snapshots do not show yet: it is on its way in the next one.
        if (cached != null && !cached.isEmpty()) return false;
        return entry.isResolved();
    }

    private boolean allAnswered() {
        if (latest == null) return false;
        for (TierList list : tagger.lists()) {
            if (!answered(list)) return false;
        }
        return true;
    }

    private void update() {
        if (revealed) return;
        if (!running || allAnswered() || System.currentTimeMillis() - startedAt >= DEADLINE_MS) revealed = true;
    }
}
