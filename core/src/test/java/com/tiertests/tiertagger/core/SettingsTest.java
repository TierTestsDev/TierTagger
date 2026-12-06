package com.tiertests.tiertagger.core;

import com.tiertests.tiertagger.core.model.GameMode;
import com.tiertests.tiertagger.core.model.PlayerProfile;
import com.tiertests.tiertagger.core.model.TierFormat;
import com.tiertests.tiertagger.core.net.Http;
import com.tiertests.tiertagger.core.source.TierList;
import org.junit.jupiter.api.Test;

import java.nio.file.Path;
import java.util.Collections;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

import static org.junit.jupiter.api.Assertions.assertEquals;

class SettingsTest {
    private static Platform testPlatform() {
        return new Platform() {
            @Override public String modVersion() { return "1.0.0"; }
            @Override public String minecraftVersion() { return "1.21.4"; }
            @Override public String loader() { return "fabric"; }
            @Override public Path configDir() { return null; }
            @Override public boolean legacyCombat() { return false; }
            @Override public boolean supportsIconFont() { return true; }
        };
    }

    @Test
    void tierFormatCyclesForwardBackwardAndIgnoresNoOps() {
        TierList primary = new TierList("primary", "Primary", (char) 0, new Http("test")) {
            @Override protected List<GameMode> fetchModes() { return Collections.emptyList(); }
            @Override public PlayerProfile fetchProfile(UUID uuid, String name) { return null; }
        };
        ExecutorService bg = Executors.newSingleThreadExecutor();
        ExecutorService interactive = Executors.newSingleThreadExecutor();
        MojangApi mojang = new MojangApi(u -> MojangApi.FetchResult.missing(), null);
        TierTagger tagger = new TierTagger(testPlatform(), Collections.singletonList(primary), null, mojang, bg, interactive, null);
        try {
            Settings settings = tagger.settings();
            int rev = tagger.revision();

            assertEquals(TierFormat.CODE, settings.tierFormat());
            assertEquals("HT1 / LT5", settings.tierFormatLabel());

            settings.cycleTierFormat();
            assertEquals(TierFormat.LETTER, settings.tierFormat());
            assertEquals("S / F", settings.tierFormatLabel());
            assertEquals(rev + 1, tagger.revision());

            settings.cycleTierFormat();
            assertEquals(TierFormat.CODE, settings.tierFormat());
            assertEquals(rev + 2, tagger.revision());

            // Negative step from index 0 wraps to the last format.
            settings.cycleTierFormat(-1);
            assertEquals(TierFormat.LETTER, settings.tierFormat());
            assertEquals(rev + 3, tagger.revision());

            // Same value or null does not bump config revision.
            settings.setTierFormat(null);
            settings.setTierFormat(TierFormat.LETTER);
            assertEquals(rev + 3, tagger.revision());

            settings.setTierFormat(TierFormat.CODE);
            assertEquals(TierFormat.CODE, settings.tierFormat());
            assertEquals(rev + 4, tagger.revision());
        } finally {
            tagger.shutdown();
        }
    }
}
