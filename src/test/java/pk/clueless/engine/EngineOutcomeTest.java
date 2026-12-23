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
 * Tests for EngineOutcome, FiredRule and Support.
 *
 * Partitions: collections copied in | collections unmodifiable out | refused with and without
 * stop/routes/support | null and blank fields | support strength at and outside (0, 1),
 * route level, blank sign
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
    class SupportList {
        private final Support lahore = new Support(Level.CITY, "Lahore", 0.9, Set.of("LESCO"));

        @Test
        void fiveArgumentOutcomeHasNoSupport() {
            assertEquals(List.of(), new EngineOutcome(false, Optional.empty(), Set.of(), List.of(), List.of()).support());
        }

        @Test
        void supportIsCopiedAndCannotBeChanged() {
            List<Support> support = new ArrayList<>(List.of(lahore));
            EngineOutcome out = new EngineOutcome(false, Optional.empty(), Set.of(), List.of(), List.of(), support);
            support.clear();
            assertEquals(List.of(lahore), out.support());
            assertThrows(UnsupportedOperationException.class, () -> out.support().clear());
        }

        @Test
        void refusedWithSupportIsRejected() {
            assertThrows(IllegalArgumentException.class,
                    () -> new EngineOutcome(true, Optional.empty(), Set.of(), List.of(), List.of(), List.of(lahore)));
        }

        @Test
        void signsAreCopiedAndCannotBeChanged() {
            Set<String> signs = new HashSet<>(Set.of("LESCO"));
            Support s = new Support(Level.CITY, "Lahore", 0.9, signs);
            signs.add("late");
            assertEquals(Set.of("LESCO"), s.signs());
            assertThrows(UnsupportedOperationException.class, () -> s.signs().add("x"));
        }

        @Test
        void strengthBoundaries() {
            assertEquals(0.99, new Support(Level.CITY, "Lahore", 0.99, Set.of()).strength());
            assertEquals(1e-9, new Support(Level.CITY, "Lahore", 1e-9, Set.of()).strength());
            assertThrows(IllegalArgumentException.class, () -> new Support(Level.CITY, "Lahore", 0.0, Set.of()));
            assertThrows(IllegalArgumentException.class, () -> new Support(Level.CITY, "Lahore", 1.0, Set.of()));
            assertThrows(IllegalArgumentException.class, () -> new Support(Level.CITY, "Lahore", Double.NaN, Set.of()));
        }

        @Test
        void badFieldsAreRejected() {
            assertThrows(IllegalArgumentException.class, () -> new Support(Level.ROUTE, "M-2", 0.5, Set.of()));
            assertThrows(IllegalArgumentException.class, () -> new Support(Level.CITY, " ", 0.5, Set.of()));
            assertThrows(IllegalArgumentException.class, () -> new Support(Level.CITY, "Lahore", 0.5, Set.of(" ")));
            assertThrows(NullPointerException.class, () -> new Support(null, "Lahore", 0.5, Set.of()));
            assertThrows(NullPointerException.class, () -> new Support(Level.CITY, null, 0.5, Set.of()));
            assertThrows(NullPointerException.class, () -> new Support(Level.CITY, "Lahore", 0.5, null));
            assertThrows(NullPointerException.class,
                    () -> new EngineOutcome(false, Optional.empty(), Set.of(), List.of(), List.of(), null));
        }
    }

    @Nested
    class FiredRuleTexts {
        @Test
        void twoArgumentFiredRuleHasNoTexts() {
            assertEquals(Set.of(), new FiredRule(RULE, "line 1: x").texts());
        }

        @Test
        void textsAreCopiedAndCannotBeChanged() {
            Set<String> texts = new HashSet<>(Set.of("LESCO Office"));
            FiredRule f = new FiredRule(RULE, "line 1: x", texts);
            texts.add("late");
            assertEquals(Set.of("LESCO Office"), f.texts());
            assertThrows(UnsupportedOperationException.class, () -> f.texts().add("y"));
        }

        @Test
        void nullOrBlankTextsAreRejected() {
            assertThrows(NullPointerException.class, () -> new FiredRule(RULE, "line 1: x", null));
            assertThrows(IllegalArgumentException.class, () -> new FiredRule(RULE, "line 1: x", Set.of(" ")));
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
