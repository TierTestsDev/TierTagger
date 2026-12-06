package com.tiertests.tiertagger.core;

import com.tiertests.tiertagger.core.config.IconStyle;
import com.tiertests.tiertagger.core.config.Layout;
import com.tiertests.tiertagger.core.config.TaggerConfig;
import com.tiertests.tiertagger.core.model.GameMode;
import com.tiertests.tiertagger.core.model.TierFormat;
import com.tiertests.tiertagger.core.source.TierList;

import java.util.ArrayList;
import java.util.List;

/**
 * The actions behind the settings screen, shared by every platform so the screens only do layout.
 * Each change is saved right away.
 */
public final class Settings {
    private final TierTagger tagger;

    Settings(TierTagger tagger) {
        this.tagger = tagger;
    }

    private TaggerConfig config() {
        return tagger.config();
    }

    public String primaryListLabel() {
        return tagger.primaryList().displayName();
    }

    /** The second tag's tier list, or "Off". */
    public String secondaryListLabel() {
        return config().secondary.enabled ? tagger.secondaryList().displayName() : "Off";
    }

    public String primaryModeLabel() {
        return modeLabel(config().primary);
    }

    public String secondaryModeLabel() {
        return config().secondary.enabled ? modeLabel(config().secondary) : "-";
    }

    public String layoutLabel() {
        return config().layout.label();
    }

    public Layout layout() {
        return config().layout;
    }

    public void setLayout(Layout layout) {
        if (layout == null) return;
        if (layout == Layout.SPLIT && !config().secondary.enabled) return;
        if (config().layout == layout) return;
        config().layout = layout;
        tagger.configChanged();
    }

    public String tierFormatLabel() {
        return config().tierFormat.label();
    }

    public TierFormat tierFormat() {
        return config().tierFormat;
    }

    public void setTierFormat(TierFormat format) {
        if (format == null || config().tierFormat == format) return;
        config().tierFormat = format;
        tagger.configChanged();
    }

    /** Returns the selected primary GameMode when a specific gamemode is chosen, or null for Best/Rank. */
    public GameMode primaryMode() {
        return explicitMode(config().primary);
    }

    /** Returns the selected secondary GameMode when enabled and specific, or null otherwise. */
    public GameMode secondaryMode() {
        return config().secondary.enabled ? explicitMode(config().secondary) : null;
    }

    private GameMode explicitMode(TaggerConfig.Slot slot) {
        if (TaggerConfig.Slot.BEST.equals(slot.mode) || TaggerConfig.Slot.RANK.equals(slot.mode)) return null;
        return tagger.selectedMode(slot);
    }

    public boolean secondaryEnabled() {
        return config().secondary.enabled;
    }

    public boolean iconsOn() {
        return config().icons != IconStyle.NONE;
    }

    public boolean regionOn() {
        return config().showRegion;
    }

    public boolean badgeOn() {
        return config().showBadge;
    }

    public boolean tabOn() {
        return config().showInTab;
    }

    private String modeLabel(TaggerConfig.Slot slot) {
        if (TaggerConfig.Slot.BEST.equals(slot.mode)) return "Best Tier";
        if (TaggerConfig.Slot.RANK.equals(slot.mode)) return "Rank";
        GameMode mode = tagger.selectedMode(slot);
        if (mode != null) return mode.title();
        TierList list = tagger.list(slot.list);
        tagger.loadModes(list);
        return list.modesLoaded() ? "Best Tier" : "Loading...";
    }

    public void cyclePrimaryList() {
        cyclePrimaryList(1);
    }

    public void cyclePrimaryList(int dir) {
        TaggerConfig.Slot slot = config().primary;
        slot.list = step(tagger.lists(), tagger.list(slot.list), dir).id();
        resetMode(slot);
        avoidDuplicate(slot, config().secondary, dir);
        tagger.configChanged();
    }

    public void cyclePrimaryMode() {
        cyclePrimaryMode(1);
    }

    public void cyclePrimaryMode(int dir) {
        cycleMode(config().primary, config().secondary, dir);
    }

    /** Off, then each tier list in turn, then off again. */
    public void cycleSecondaryList() {
        cycleSecondaryList(1);
    }

    public void cycleSecondaryList(int dir) {
        TaggerConfig.Slot slot = config().secondary;
        List<TierList> lists = tagger.lists();
        int delta = dir < 0 ? -1 : 1;
        if (!slot.enabled) {
            slot.enabled = true;
            slot.list = (delta > 0 ? lists.get(0) : lists.get(lists.size() - 1)).id();
            if (config().layout == Layout.PREFIX) config().layout = Layout.SPLIT;
        } else {
            int index = lists.indexOf(tagger.list(slot.list));
            int nextIndex = index + delta;
            if (nextIndex < 0 || nextIndex >= lists.size()) {
                slot.enabled = false;
                if (config().layout == Layout.SPLIT) config().layout = Layout.PREFIX;
                tagger.configChanged();
                return;
            }
            slot.list = lists.get(nextIndex).id();
        }
        resetMode(slot);
        avoidDuplicate(slot, config().primary, delta);
        tagger.configChanged();
    }

    public void cycleSecondaryMode() {
        cycleSecondaryMode(1);
    }

    public void cycleSecondaryMode(int dir) {
        if (config().secondary.enabled) cycleMode(config().secondary, config().primary, dir);
    }

    public void cycleLayout() {
        cycleLayout(1);
    }

    /** Steps the layout forward ({@code dir > 0}) or back, skipping Both Sides while there is no second list. */
    public void cycleLayout(int dir) {
        Layout[] values = Layout.values();
        int delta = dir < 0 ? -1 : 1;
        int index = config().layout.ordinal();
        Layout layout = config().layout;
        for (int step = 1; step <= values.length; step++) {
            Layout candidate = values[((index + delta * step) % values.length + values.length) % values.length];
            if (candidate != Layout.SPLIT || config().secondary.enabled) {
                layout = candidate;
                break;
            }
        }
        config().layout = layout;
        tagger.configChanged();
    }

    public void cycleTierFormat() {
        cycleTierFormat(1);
    }

    public void cycleTierFormat(int dir) {
        TierFormat[] values = TierFormat.values();
        int delta = dir < 0 ? -1 : 1;
        int index = config().tierFormat.ordinal();
        config().tierFormat = values[((index + delta) % values.length + values.length) % values.length];
        tagger.configChanged();
    }

    public void toggleIcons() {
        config().icons = iconsOn() ? IconStyle.NONE : IconStyle.PIXEL;
        tagger.configChanged();
    }

    public void toggleRegion() {
        config().showRegion = !config().showRegion;
        tagger.configChanged();
    }

    public void toggleBadge() {
        config().showBadge = !config().showBadge;
        tagger.configChanged();
    }

    public void toggleTab() {
        config().showInTab = !config().showInTab;
        tagger.configChanged();
    }

    private void resetMode(TaggerConfig.Slot slot) {
        if (!TaggerConfig.Slot.BEST.equals(slot.mode) && !TaggerConfig.Slot.RANK.equals(slot.mode)) slot.mode = null;
        tagger.loadModes(tagger.list(slot.list));
    }

    /** Best tier, rank, then each gamemode, skipping whatever the other tag already shows. */
    private void cycleMode(TaggerConfig.Slot slot, TaggerConfig.Slot other, int dir) {
        List<GameMode> modes = tagger.list(slot.list).modes();
        if (modes.isEmpty()) tagger.loadModes(tagger.list(slot.list));
        List<String> choices = new ArrayList<String>();
        choices.add(TaggerConfig.Slot.BEST);
        choices.add(TaggerConfig.Slot.RANK);
        for (GameMode mode : modes) choices.add(mode.id());

        int delta = dir < 0 ? -1 : 1;
        int size = choices.size();
        int index = choices.indexOf(choice(slot));
        if (index < 0) index = 0;
        for (int step = 1; step <= size; step++) {
            String candidate = choices.get(((index + step * delta) % size + size) % size);
            if (!duplicates(slot, candidate, other)) {
                slot.mode = candidate;
                break;
            }
        }
        tagger.configChanged();
    }

    private String choice(TaggerConfig.Slot slot) {
        if (TaggerConfig.Slot.BEST.equals(slot.mode) || TaggerConfig.Slot.RANK.equals(slot.mode)) return slot.mode;
        GameMode mode = tagger.selectedMode(slot);
        return mode != null ? mode.id() : TaggerConfig.Slot.BEST;
    }

    private void avoidDuplicate(TaggerConfig.Slot slot, TaggerConfig.Slot other, int dir) {
        if (!other.enabled || !duplicates(slot, choice(slot), other)) return;
        cycleMode(slot, other, dir);
    }

    private boolean duplicates(TaggerConfig.Slot slot, String candidate, TaggerConfig.Slot other) {
        return other.enabled && slot.list.equals(other.list) && candidate.equals(choice(other));
    }

    private static TierList step(List<TierList> values, TierList current, int dir) {
        int index = values.indexOf(current);
        if (index < 0) index = 0;
        int delta = dir < 0 ? -1 : 1;
        int size = values.size();
        return values.get(((index + delta) % size + size) % size);
    }
}
