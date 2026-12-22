package pk.clueless.app;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

/**
 * Tests for the look-province setting. Partitions: default | turned on | other fields kept.
 */
class SettingsTest {

    @Test
    void lookProvinceIsOffByDefault() {
        assertFalse(Settings.defaults().lookProvince());
    }

    @Test
    void itCanBeTurnedOnAndTheRestIsKept() {
        Settings on = Settings.defaults().withLookProvince(true);
        assertTrue(on.lookProvince());
        assertEquals(Settings.defaults().dataDir(), on.dataDir());
        assertEquals(Settings.defaults().workers(), on.workers());
        assertFalse(on.withLookProvince(false).lookProvince());
    }

    @Test
    void otherCopiesKeepIt() {
        Settings on = Settings.defaults().withLookProvince(true);
        assertTrue(on.withTimeout(java.time.Duration.ofSeconds(9)).lookProvince());
        assertTrue(on.with(null, null, null, 3).lookProvince());
    }
}
