package pk.clueless.dto;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.util.Optional;
import java.util.OptionalDouble;

import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;

import pk.clueless.dsl.ast.Level;

/**
 * Tests for the Clue record, grouped by input partition.
 *
 * Partitions:
 *   valid clue with a place | valid clue without a place | place and level mismatched
 *   | strength at, inside and outside [0, 1] | data age present, absent, negative
 *   | null and blank fields | withStrength
 *   | source text present, absent, blank | map match with and without a source text
 */
class ClueTest {

    private static Clue lesco(double strength) {
        return new Clue(EvidenceType.TEXT, ClueKind.SIGN_TEXT, "LESCO",
                Optional.of("Lahore"), Optional.of(Level.CITY), strength, OptionalDouble.empty());
    }

    @Nested
    class ValidClues {
        @Test
        void clueWithPlaceKeepsEveryField() {
            Clue c = new Clue(EvidenceType.MAP, ClueKind.MAP_MATCH, "Liberty Market",
                    Optional.of("Lahore"), Optional.of(Level.CITY), 0.6, OptionalDouble.of(4.5),
                    Optional.of("Liberty Market"));
            assertEquals(EvidenceType.MAP, c.type());
            assertEquals(ClueKind.MAP_MATCH, c.kind());
            assertEquals("Liberty Market", c.value());
            assertEquals(Optional.of("Lahore"), c.place());
            assertEquals(Optional.of(Level.CITY), c.level());
            assertEquals(0.6, c.strength());
            assertEquals(OptionalDouble.of(4.5), c.dataAgeYears());
            assertEquals(Optional.of("Liberty Market"), c.sourceText());
        }

        @Test
        void clueWithoutPlaceIsAllowed() {
            Clue c = new Clue(EvidenceType.TEXT, ClueKind.SCRIPT, "Urdu",
                    Optional.empty(), Optional.empty(), 0.8, OptionalDouble.empty());
            assertEquals(Optional.empty(), c.place());
            assertEquals(Optional.empty(), c.level());
        }

        @Test
        void dataAgeOfZeroIsAllowed() {
            Clue c = new Clue(EvidenceType.MAP, ClueKind.MAP_MATCH, "x",
                    Optional.empty(), Optional.empty(), 0.5, OptionalDouble.of(0.0), Optional.of("x"));
            assertEquals(OptionalDouble.of(0.0), c.dataAgeYears());
        }
    }

    @Nested
    class StrengthBoundaries {
        @Test
        void zeroIsAllowed() {
            assertEquals(0.0, lesco(0.0).strength());
        }

        @Test
        void oneIsAllowed() {
            assertEquals(1.0, lesco(1.0).strength());
        }

        @Test
        void justBelowZeroIsRejected() {
            assertThrows(IllegalArgumentException.class, () -> lesco(-0.0001));
        }

        @Test
        void justAboveOneIsRejected() {
            assertThrows(IllegalArgumentException.class, () -> lesco(1.0001));
        }

        @Test
        void nanIsRejected() {
            assertThrows(IllegalArgumentException.class, () -> lesco(Double.NaN));
        }
    }

    @Nested
    class PlaceAndLevelTogether {
        @Test
        void placeWithoutLevelIsRejected() {
            assertThrows(IllegalArgumentException.class, () -> new Clue(EvidenceType.TEXT, ClueKind.SIGN_TEXT,
                    "LESCO", Optional.of("Lahore"), Optional.empty(), 0.9, OptionalDouble.empty()));
        }

        @Test
        void levelWithoutPlaceIsRejected() {
            assertThrows(IllegalArgumentException.class, () -> new Clue(EvidenceType.TEXT, ClueKind.SIGN_TEXT,
                    "LESCO", Optional.empty(), Optional.of(Level.CITY), 0.9, OptionalDouble.empty()));
        }

        @Test
        void blankPlaceIsRejected() {
            assertThrows(IllegalArgumentException.class, () -> new Clue(EvidenceType.TEXT, ClueKind.SIGN_TEXT,
                    "LESCO", Optional.of("  "), Optional.of(Level.CITY), 0.9, OptionalDouble.empty()));
        }
    }

    @Nested
    class BadFields {
        @Test
        void negativeDataAgeIsRejected() {
            assertThrows(IllegalArgumentException.class, () -> new Clue(EvidenceType.MAP, ClueKind.MAP_MATCH,
                    "x", Optional.empty(), Optional.empty(), 0.5, OptionalDouble.of(-1.0), Optional.of("x")));
        }

        @Test
        void infiniteDataAgeIsRejected() {
            assertThrows(IllegalArgumentException.class, () -> new Clue(EvidenceType.MAP, ClueKind.MAP_MATCH,
                    "x", Optional.empty(), Optional.empty(), 0.5, OptionalDouble.of(Double.POSITIVE_INFINITY),
                    Optional.of("x")));
        }

        @Test
        void blankValueIsRejected() {
            assertThrows(IllegalArgumentException.class, () -> new Clue(EvidenceType.TEXT, ClueKind.SIGN_TEXT,
                    " ", Optional.empty(), Optional.empty(), 0.5, OptionalDouble.empty()));
        }

        @Test
        void nullFieldsAreRejected() {
            assertThrows(NullPointerException.class, () -> new Clue(null, ClueKind.SIGN_TEXT,
                    "x", Optional.empty(), Optional.empty(), 0.5, OptionalDouble.empty()));
            assertThrows(NullPointerException.class, () -> new Clue(EvidenceType.TEXT, null,
                    "x", Optional.empty(), Optional.empty(), 0.5, OptionalDouble.empty()));
            assertThrows(NullPointerException.class, () -> new Clue(EvidenceType.TEXT, ClueKind.SIGN_TEXT,
                    null, Optional.empty(), Optional.empty(), 0.5, OptionalDouble.empty()));
            assertThrows(NullPointerException.class, () -> new Clue(EvidenceType.TEXT, ClueKind.SIGN_TEXT,
                    "x", null, Optional.empty(), 0.5, OptionalDouble.empty()));
            assertThrows(NullPointerException.class, () -> new Clue(EvidenceType.TEXT, ClueKind.SIGN_TEXT,
                    "x", Optional.empty(), null, 0.5, OptionalDouble.empty()));
            assertThrows(NullPointerException.class, () -> new Clue(EvidenceType.TEXT, ClueKind.SIGN_TEXT,
                    "x", Optional.empty(), Optional.empty(), 0.5, null));
            assertThrows(NullPointerException.class, () -> new Clue(EvidenceType.TEXT, ClueKind.SIGN_TEXT,
                    "x", Optional.empty(), Optional.empty(), 0.5, OptionalDouble.empty(), null));
        }
    }

    @Nested
    class WithStrength {
        @Test
        void returnsNewClueWithOnlyStrengthChanged() {
            Clue original = lesco(0.9);
            Clue lowered = original.withStrength(0.45);
            assertNotSame(original, lowered);
            assertEquals(0.45, lowered.strength());
            assertEquals(new Clue(EvidenceType.TEXT, ClueKind.SIGN_TEXT, "LESCO",
                    Optional.of("Lahore"), Optional.of(Level.CITY), 0.45, OptionalDouble.empty()), lowered);
        }

        @Test
        void leavesOriginalUnchanged() {
            Clue original = lesco(0.9);
            original.withStrength(0.1);
            assertEquals(0.9, original.strength());
        }

        @Test
        void boundaryStrengthsAreAllowed() {
            assertEquals(0.0, lesco(0.9).withStrength(0.0).strength());
            assertEquals(1.0, lesco(0.9).withStrength(1.0).strength());
        }

        @Test
        void outOfRangeStrengthIsRejected() {
            assertThrows(IllegalArgumentException.class, () -> lesco(0.9).withStrength(1.5));
            assertThrows(IllegalArgumentException.class, () -> lesco(0.9).withStrength(-0.1));
        }

        @Test
        void keepsTheSourceText() {
            Clue c = new Clue(EvidenceType.TEXT, ClueKind.SIGN_TEXT, "لیسکو", Optional.empty(), Optional.empty(),
                    0.9, OptionalDouble.empty(), Optional.of("LESCO"));
            assertEquals(Optional.of("LESCO"), c.withStrength(0.3).sourceText());
        }
    }

    @Nested
    class SourceText {
        @Test
        void sevenArgumentClueHasNoSourceText() {
            assertEquals(Optional.empty(), lesco(0.9).sourceText());
        }

        @Test
        void signTextKeepsTheSignItWasReadFrom() {
            Clue c = new Clue(EvidenceType.TEXT, ClueKind.SIGN_TEXT, "ملتان سویٹس", Optional.empty(),
                    Optional.empty(), 0.9, OptionalDouble.empty(), Optional.of("Multan Sweets"));
            assertEquals(Optional.of("Multan Sweets"), c.sourceText());
        }

        @Test
        void blankSourceTextIsRejected() {
            assertThrows(IllegalArgumentException.class, () -> new Clue(EvidenceType.TEXT, ClueKind.SIGN_TEXT,
                    "x", Optional.empty(), Optional.empty(), 0.5, OptionalDouble.empty(), Optional.of(" ")));
        }

        @Test
        void mapMatchWithoutSourceTextIsRejected() {
            assertThrows(IllegalArgumentException.class, () -> new Clue(EvidenceType.MAP, ClueKind.MAP_MATCH,
                    "sign \"Multan Sweets\" matches Multan Sweets (shop=confectionery)", Optional.of("Multan"),
                    Optional.of(Level.CITY), 0.95, OptionalDouble.empty()));
        }

        @Test
        void mapMatchWithSourceTextIsAllowed() {
            Clue c = new Clue(EvidenceType.MAP, ClueKind.MAP_MATCH,
                    "sign \"Multan Sweets\" matches Multan Sweets (shop=confectionery)", Optional.of("Multan"),
                    Optional.of(Level.CITY), 0.95, OptionalDouble.empty(), Optional.of("Multan Sweets"));
            assertEquals(Optional.of("Multan Sweets"), c.sourceText());
        }

        @Test
        void plateCityIsItsOwnKind() {
            Clue c = new Clue(EvidenceType.TEXT, ClueKind.PLATE_CITY, "Lahore", Optional.empty(), Optional.empty(),
                    0.3, OptionalDouble.empty());
            assertEquals(ClueKind.PLATE_CITY, c.kind());
        }
    }
}
