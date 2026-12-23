package pk.clueless.app;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Duration;

import org.junit.jupiter.api.Test;

import pk.clueless.agents.LooksLikeAgent;

/**
 * Tests for the look-province settings. Partitions: default | turned off | another cut-off (0, 1, just
 * outside, not a number) | other fields kept.
 */
class SettingsTest {

    @Test
    void lookProvinceIsOnByDefaultWithTheAgentsCutOff() {
        assertTrue(Settings.defaults().lookProvince());
        assertEquals(LooksLikeAgent.PROVINCE_MIN_SCORE, Settings.defaults().lookMinScore());
    }

    @Test
    void itCanBeTurnedOffAndTheRestIsKept() {
        Settings off = Settings.defaults().withLookProvince(false);
        assertFalse(off.lookProvince());
        assertEquals(Settings.defaults().dataDir(), off.dataDir());
        assertEquals(Settings.defaults().workers(), off.workers());
        assertEquals(Settings.defaults(), off.withLookProvince(true));
    }

    @Test
    void theCutOffCanBeAnythingFromZeroToOne() {
        assertEquals(0.0, Settings.defaults().withLookMinScore(0).lookMinScore());
        assertEquals(1.0, Settings.defaults().withLookMinScore(1).lookMinScore());
        for (double bad : new double[] {-0.01, 1.01, Double.NaN}) {
            assertThrows(IllegalArgumentException.class, () -> Settings.defaults().withLookMinScore(bad));
        }
    }

    @Test
    void otherCopiesKeepBoth() {
        Settings s = Settings.defaults().withLookProvince(false).withLookMinScore(0.5);
        for (Settings copy : java.util.List.of(s.withTimeout(Duration.ofSeconds(9)), s.with(null, null, null, 3))) {
            assertFalse(copy.lookProvince());
            assertEquals(0.5, copy.lookMinScore());
        }
    }
}
