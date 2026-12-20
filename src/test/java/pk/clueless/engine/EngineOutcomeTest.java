package pk.clueless.engine;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;

import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;

import pk.clueless.dsl.ast.Action;
import pk.clueless.dsl.ast.Condition;
import pk.clueless.dsl.ast.Level;
import pk.clueless.dsl.ast.Rule;

/**
 * Tests for EngineOutcome and FiredRule.
 *
 * Partitions: collections copied in | collections unmodifiable out | refused with and without
 * stop/routes | null and blank fields
 */
class EngineOutcomeTest {

    private static final Rule RULE = new Rule(List.of(new Condition.SceneIs("private_house")), new Action.Refuse(), 1);

    @Nested
    class Copying {
        @Test
        void laterChangesToInputCollectionsDoNotLeakIn() {
            Set<String> routes = new HashSet<>(Set.of("M-2"));
            List<FiredRule> fired = new ArrayList<>();
            List<String> warnings = new ArrayList<>();
            EngineOutcome out = new EngineOutcome(false, Optional.empty(), routes, fired, warnings);
            routes.add("N-5");
            fired.add(new FiredRule(RULE, "line 1: scene is private_house -> refuse"));
            warnings.add("late");
            assertEquals(Set.of("M-2"), out.allowedRoutes());
            assertEquals(List.of(), out.fired());
            assertEquals(List.of(), out.warnings());
        }

        @Test
        void returnedCollectionsCannotBeChanged() {
            EngineOutcome out = new EngineOutcome(false, Optional.empty(), Set.of(), List.of(), List.of("w"));
            assertThrows(UnsupportedOperationException.class, () -> out.allowedRoutes().add("x"));
            assertThrows(UnsupportedOperationException.class, () -> out.warnings().clear());
        }
    }

    @Nested
    class RefusedInvariant {
        @Test
        void refusedWithStopLevelIsRejected() {
            assertThrows(IllegalArgumentException.class,
                    () -> new EngineOutcome(true, Optional.of(Level.CITY), Set.of(), List.of(), List.of()));
        }

        @Test
        void refusedWithRoutesIsRejected() {
            assertThrows(IllegalArgumentException.class,
                    () -> new EngineOutcome(true, Optional.empty(), Set.of("M-2"), List.of(), List.of()));
        }

        @Test
        void plainRefusedIsAllowed() {
            EngineOutcome out = new EngineOutcome(true, Optional.empty(), Set.of(), List.of(), List.of());
            assertEquals(true, out.refused());
        }
    }

    @Nested
    class BadFields {
        @Test
        void nullsAreRejected() {
            assertThrows(NullPointerException.class,
                    () -> new EngineOutcome(false, null, Set.of(), List.of(), List.of()));
            assertThrows(NullPointerException.class,
                    () -> new EngineOutcome(false, Optional.empty(), null, List.of(), List.of()));
            assertThrows(NullPointerException.class, () -> new FiredRule(null, "x"));
            assertThrows(NullPointerException.class, () -> new FiredRule(RULE, null));
        }

        @Test
        void blankExplanationIsRejected() {
            assertThrows(IllegalArgumentException.class, () -> new FiredRule(RULE, "  "));
        }
    }
}
