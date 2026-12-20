package pk.clueless.engine;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.Set;

import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;

import pk.clueless.dsl.ast.Level;
import pk.clueless.geo.ScoredPlace;

/**
 * Tests for SearchResult and SearchStep.
 *
 * Partitions: lists copied | refused matches outcome | refused with a path | call count vs steps
 * | step share and clue count at and outside their bounds
 */
class SearchResultTest {

    private static final EngineOutcome OK = new EngineOutcome(false, Optional.empty(), Set.of(), List.of(), List.of());
    private static final EngineOutcome REFUSED = new EngineOutcome(true, Optional.empty(), Set.of(), List.of(), List.of());
    private static final SearchStep STEP = new SearchStep("Punjab", Level.PROVINCE, 0.5, 1);

    @Nested
    class Result {
        @Test
        void listsAreCopied() {
            List<SearchStep> steps = new ArrayList<>(List.of(STEP));
            SearchResult r = new SearchResult(false, OK, List.of(), steps, 1, List.of(), List.of());
            steps.clear();
            assertEquals(List.of(STEP), r.steps());
            assertThrows(UnsupportedOperationException.class, () -> r.steps().clear());
        }

        @Test
        void allCluesAreCopiedAndCannotBeChanged() {
            List<pk.clueless.dto.Clue> clues = new ArrayList<>();
            SearchResult r = new SearchResult(false, OK, List.of(), List.of(), 0, List.of(), clues);
            clues.add(new pk.clueless.dto.Clue(pk.clueless.dto.EvidenceType.TEXT, pk.clueless.dto.ClueKind.SIGN_TEXT,
                    "LESCO", Optional.empty(), Optional.empty(), 0.9, java.util.OptionalDouble.empty()));
            assertEquals(List.of(), r.allClues());
            assertThrows(UnsupportedOperationException.class, () -> r.allClues().clear());
        }

        @Test
        void refusedMustMatchOutcome() {
            assertThrows(IllegalArgumentException.class, () -> new SearchResult(true, OK, List.of(), List.of(), 0, List.of(), List.of()));
            assertThrows(IllegalArgumentException.class,
                    () -> new SearchResult(false, REFUSED, List.of(), List.of(), 0, List.of(), List.of()));
        }

        @Test
        void refusedResultHasNoPath() {
            List<ScoredPlace> path = List.of(new ScoredPlace("Punjab", Level.PROVINCE, 0.9));
            assertThrows(IllegalArgumentException.class, () -> new SearchResult(true, REFUSED, path, List.of(), 0, List.of(), List.of()));
        }

        @Test
        void callCountMustMatchSteps() {
            assertThrows(IllegalArgumentException.class,
                    () -> new SearchResult(false, OK, List.of(), List.of(STEP), 2, List.of(), List.of()));
        }

        @Test
        void nullsAreRejected() {
            assertThrows(NullPointerException.class, () -> new SearchResult(false, null, List.of(), List.of(), 0, List.of(), List.of()));
            assertThrows(NullPointerException.class, () -> new SearchResult(false, OK, null, List.of(), 0, List.of(), List.of()));
        }
    }

    @Nested
    class Step {
        @Test
        void boundaryValuesAreAllowed() {
            assertEquals(0.0, new SearchStep("Sindh", Level.PROVINCE, 0.0, 0).share());
            assertEquals(1.0, new SearchStep("Karachi", Level.CITY, 1.0, 0).share());
        }

        @Test
        void badValuesAreRejected() {
            assertThrows(IllegalArgumentException.class, () -> new SearchStep("Sindh", Level.PROVINCE, 1.01, 0));
            assertThrows(IllegalArgumentException.class, () -> new SearchStep("Sindh", Level.PROVINCE, 0.5, -1));
            assertThrows(IllegalArgumentException.class, () -> new SearchStep("M-2", Level.ROUTE, 0.5, 0));
            assertThrows(IllegalArgumentException.class, () -> new SearchStep(" ", Level.CITY, 0.5, 0));
            assertThrows(NullPointerException.class, () -> new SearchStep(null, Level.CITY, 0.5, 0));
        }
    }
}
