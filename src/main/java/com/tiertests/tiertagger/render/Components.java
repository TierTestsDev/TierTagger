package com.tiertests.tiertagger.render;

import com.tiertests.tiertagger.TierTaggerClient;
import com.tiertests.tiertagger.core.TierTagger;
import com.tiertests.tiertagger.core.text.Tag;
import com.tiertests.tiertagger.core.text.Text;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.MutableComponent;
import net.minecraft.network.chat.Style;
import net.minecraft.resources.Identifier;
//? if >=1.21.9
import net.minecraft.network.chat.FontDescription;

import java.util.List;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/** Converts core text into Minecraft components and puts tags around names. */
public final class Components {
    //? if >=1.21.9 {
    private static final FontDescription ICON_FONT = new FontDescription.Resource(TierTaggerClient.id("icons"));
    //?} else
    /*private static final Identifier ICON_FONT = TierTaggerClient.id("icons");*/

    /** Empty sibling that marks a component as already tagged, so nothing gets tagged twice. */
    private static final Component MARKER = Component.literal("");
    private static final int MAX_CACHED_PLAYERS = 1024;
    private static final ConcurrentHashMap<UUID, CachedSlot> COMPILED = new ConcurrentHashMap<>();

    private Components() {
    }

    public static MutableComponent of(Text text) {
        MutableComponent out = Component.empty();
        if (text == null || text.isEmpty()) return out;
        List<Text.Span> spans = text.spans();
        for (int i = 0, n = spans.size(); i < n; i++) {
            Text.Span span = spans.get(i);
            Style style = Style.EMPTY;
            if (span.color() >= 0) style = style.withColor(span.color());
            if (span.icon()) style = style.withFont(ICON_FONT);
            out.append(Component.literal(span.text()).setStyle(style));
        }
        return out;
    }

    public static MutableComponent icon(char glyph) {
        return Component.literal(String.valueOf(glyph)).setStyle(Style.EMPTY.withFont(ICON_FONT));
    }

    public static boolean isTagged(Component component) {
        if (component == null) return false;
        List<Component> siblings = component.getSiblings();
        for (int i = 0, n = siblings.size(); i < n; i++) {
            if (siblings.get(i) == MARKER) return true;
        }
        return false;
    }

    /** Clears compiled component cache (safe to call on disconnect or manual refresh). */
    public static void clearCache() {
        COMPILED.clear();
    }

    /** The name with the player's tag around it, or null when there is no tag (yet). */
    public static Component decorate(UUID uuid, String name, Component displayName, boolean compact) {
        TierTagger tagger = TierTagger.get();
        if (tagger == null || uuid == null || displayName == null || isTagged(displayName)) return null;
        Tag tag = tagger.tag(uuid, name, compact);
        if (tag == null || tag.isEmpty()) return null;

        CompiledTag compiled = compiled(uuid, tag, compact);
        MutableComponent out = Component.empty().append(MARKER);
        if (compiled.prefix != null) out.append(compiled.prefix);
        out.append(displayName);
        if (compiled.suffix != null) out.append(compiled.suffix);
        return out;
    }

    private static CompiledTag compiled(UUID uuid, Tag tag, boolean compact) {
        CachedSlot slot = COMPILED.get(uuid);
        if (slot != null) {
            CompiledTag cached = compact ? slot.compact : slot.full;
            if (cached != null && cached.tag == tag) {
                return cached;
            }
        } else {
            if (COMPILED.size() >= MAX_CACHED_PLAYERS) {
                COMPILED.clear();
            }
            slot = COMPILED.computeIfAbsent(uuid, ignored -> new CachedSlot());
        }

        Component prefix = tag.prefix().isEmpty() ? null : of(tag.prefix());
        Component suffix = tag.suffix().isEmpty() ? null : of(tag.suffix());
        CompiledTag fresh = new CompiledTag(tag, prefix, suffix);
        if (compact) slot.compact = fresh;
        else slot.full = fresh;
        return fresh;
    }

    private static final class CachedSlot {
        volatile CompiledTag full;
        volatile CompiledTag compact;
    }

    private static final class CompiledTag {
        final Tag tag;
        final Component prefix;
        final Component suffix;

        CompiledTag(Tag tag, Component prefix, Component suffix) {
            this.tag = tag;
            this.prefix = prefix;
            this.suffix = suffix;
        }
    }
}
