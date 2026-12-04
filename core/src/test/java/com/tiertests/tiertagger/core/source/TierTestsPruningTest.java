package com.tiertests.tiertagger.core.source;

import com.tiertests.tiertagger.core.model.Tier;
import com.tiertests.tiertagger.core.net.Http;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

class TierTestsPruningTest {
    @Test
    void prunesExpiredPeaksAndRespectsBoundedCap() {
        TierTestsList list = new TierTestsList(TierTestsList.Edition.MODERN, new Http("test"));
        long now = System.currentTimeMillis();
        list.putCachedPeakForTest("acc1", "sword", Tier.HT1, now - 10_000L);
        list.putCachedPeakForTest("acc2", "sword", Tier.HT2, now - 5_000L);
        list.putCachedPeakForTest("acc3", "sword", Tier.HT3, now + 60_000L);

        assertEquals(3, list.cachedPeakCount());
        list.prune();
        assertEquals(1, list.cachedPeakCount());
    }
}
