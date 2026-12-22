package pk.clueless.verdict;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.util.ArrayList;
import java.util.List;

import org.junit.jupiter.api.Test;

import pk.clueless.dsl.ast.Level;
import pk.clueless.geo.ScoredPlace;

/**
 * Tests for the BestGuess record.
 *
 * Partitions: valid (with and without districts) | more than three | none at province level
 * | a place at the wrong level | not sorted by share | lists copied | nulls | constants
 */
class BestGuessTest {

    private static ScoredPlace p(String name, double share) {
        return new ScoredPlace(name, Level.PROVINCE, share);
    }

    private static ScoredPlace d(String name, double share) {
        return new ScoredPlace(name, Level.CITY, share);
    }

    @Test
    void validGuessKeepsItsPlaces() {
        BestGuess g = new BestGuess(List.of(p("Punjab", 0.8), p("Sindh", 0.1)), List.of(d("Lahore", 0.5)));
        assertEquals("Punjab", g.provinces().get(0).place());
        assertEquals("Lahore", g.districts().get(0).place());
    }

    @Test
    void noDistrictsIsAllowed() {
        assertEquals(List.of(), new BestGuess(List.of(p("Punjab", 0.8)), List.of()).districts());
    }

    @Test
    void threeIsTheMostAndFourIsRejected() {
        new BestGuess(List.of(p("A", 0.4), p("B", 0.3), p("C", 0.2)), List.of());
        assertThrows(IllegalArgumentException.class,
                () -> new BestGuess(List.of(p("A", 0.4), p("B", 0.3), p("C", 0.2), p("D", 0.1)), List.of()));
        assertThrows(IllegalArgumentException.class, () -> new BestGuess(List.of(p("A", 0.4)),
                List.of(d("a", 0.4), d("b", 0.3), d("c", 0.2), d("d", 0.1))));
    }

    @Test
    void noProvinceIsRejected() {
        assertThrows(IllegalArgumentException.class, () -> new BestGuess(List.of(), List.of()));
    }

    @Test
    void placeAtTheWrongLevelIsRejected() {
        assertThrows(IllegalArgumentException.class, () -> new BestGuess(List.of(d("Lahore", 0.5)), List.of()));
        assertThrows(IllegalArgumentException.class,
                () -> new BestGuess(List.of(p("Punjab", 0.5)), List.of(p("Sindh", 0.2))));
    }

    @Test
    void notSortedIsRejected() {
        assertThrows(IllegalArgumentException.class,
                () -> new BestGuess(List.of(p("Sindh", 0.1), p("Punjab", 0.8)), List.of()));
    }

    @Test
    void listsAreCopiedAndCannotBeChanged() {
        List<ScoredPlace> provinces = new ArrayList<>(List.of(p("Punjab", 0.8)));
        BestGuess g = new BestGuess(provinces, List.of());
        provinces.add(p("Sindh", 0.1));
        assertEquals(1, g.provinces().size());
        assertThrows(UnsupportedOperationException.class, () -> g.provinces().clear());
    }

    @Test
    void nullsAreRejected() {
        assertThrows(NullPointerException.class, () -> new BestGuess(null, List.of()));
        assertThrows(NullPointerException.class, () -> new BestGuess(List.of(p("Punjab", 0.8)), null));
    }

    @Test
    void constants() {
        assertEquals(3, BestGuess.TOP);
        assertEquals("best guess, not confirmed", BestGuess.LABEL);
    }
}
