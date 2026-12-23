package pk.clueless.geo;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import org.junit.jupiter.api.Test;

import pk.clueless.dsl.ast.Level;

/** Tests for ScoredPlace. Partitions: share at 0, 1, inside, outside; route level; null and blank. */
class ScoredPlaceTest {

    @Test
    void boundarySharesAreAllowed() {
        assertEquals(0.0, new ScoredPlace("Sindh", Level.PROVINCE, 0.0).share());
        assertEquals(1.0, new ScoredPlace("Sindh", Level.PROVINCE, 1.0).share());
    }

    @Test
    void sharesOutsideZeroToOneAreRejected() {
        assertThrows(IllegalArgumentException.class, () -> new ScoredPlace("Sindh", Level.PROVINCE, -0.001));
        assertThrows(IllegalArgumentException.class, () -> new ScoredPlace("Sindh", Level.PROVINCE, 1.001));
        assertThrows(IllegalArgumentException.class, () -> new ScoredPlace("Sindh", Level.PROVINCE, Double.NaN));
    }

    @Test
    void routeLevelIsRejected() {
        assertThrows(IllegalArgumentException.class, () -> new ScoredPlace("M-2", Level.ROUTE, 0.5));
    }

    @Test
    void nullAndBlankAreRejected() {
        assertThrows(NullPointerException.class, () -> new ScoredPlace(null, Level.CITY, 0.5));
        assertThrows(NullPointerException.class, () -> new ScoredPlace("Lahore", null, 0.5));
        assertThrows(IllegalArgumentException.class, () -> new ScoredPlace(" ", Level.CITY, 0.5));
    }
}
