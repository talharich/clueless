package pk.clueless.engine;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;

import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;

/**
 * Tests for TextMatch.
 *
 * Partitions: normalising (case, punctuation, spaces, filler words, other scripts, nothing left)
 * | similarity (identical, reordered, one typo, unrelated, empty) | threshold (exactly 0.85, just
 * below) | nulls
 */
class TextMatchTest {

    @Nested
    class Normalising {
        @Test
        void caseAndPunctuationAndSpaces() {
            assertEquals(List.of("gourmet", "bakers"), TextMatch.tokens("  GOURMET -- Bakers!! "));
        }

        @Test
        void dotsAndApostrophesJoinOtherPunctuationSplits() {
            assertEquals(List.of("hbl"), TextMatch.tokens("H.B.L."));
            assertEquals(List.of("mcdonalds"), TextMatch.tokens("McDonald's"));
            assertEquals(List.of("al", "fatah"), TextMatch.tokens("Al-Fatah"));
            assertEquals(List.of("a", "b"), TextMatch.tokens("a/b"));
        }

        @Test
        void fillerWordsAreDropped() {
            assertEquals(List.of("al", "fatah"), TextMatch.tokens("Al-Fatah Store (Pvt.) Ltd"));
            assertEquals(List.of("chase", "up"), TextMatch.tokens("Chase Up Shop Private Limited"));
        }

        @Test
        void otherScriptsAreKept() {
            assertEquals(List.of("گورمے", "بیکرز"), TextMatch.tokens("گورمے بیکرز"));
        }

        @Test
        void nothingLeft() {
            assertEquals(List.of(), TextMatch.tokens(" (Pvt.) Ltd. "));
            assertEquals("", TextMatch.key("..."));
        }

        @Test
        void keyJoinsTheTokens() {
            assertEquals("al fatah", TextMatch.key("AL-FATAH STORE"));
        }
    }

    @Nested
    class Similarity {
        @Test
        void identicalAfterNormalising() {
            assertEquals(1.0, TextMatch.similarity("Al-Fatah Store (Pvt.) Ltd", "AL FATAH"));
        }

        @Test
        void wordOrderDoesNotMatter() {
            assertEquals(1.0, TextMatch.similarity("Bakers Gourmet", "Gourmet Bakers"));
        }

        @Test
        void oneTypoStillMatches() {
            double s = TextMatch.similarity("Gourmet Bakerz", "Gourmet Bakers");
            assertEquals((1 + 5.0 / 6) / 2, s, 1e-12);
            assertTrue(TextMatch.isMatch(s));
        }

        @Test
        void aShortWordMustMatchExactly() {
            // one letter in a five-letter word makes another name
            assertFalse(TextMatch.isMatch(TextMatch.similarity("KIRAN MOTORS", "Miran Motors")));
            double s = TextMatch.similarity("kiran motors", "miran motors");
            assertTrue(s < 0.6, "similarity " + s); // "kiran" earns nothing against "miran"
        }

        @Test
        void aSixLetterWordMayHaveOneTypo() {
            assertTrue(TextMatch.isMatch(TextMatch.similarity("Gourmet Bakerz", "Gourmet Bakers")));
        }

        @Test
        void shortDifferentNamesDoNotMatch() {
            assertFalse(TextMatch.isMatch(TextMatch.similarity("HBL", "UBL")));
        }

        @Test
        void emptyTextMatchesNothing() {
            assertEquals(0.0, TextMatch.similarity("", "HBL"));
            assertEquals(0.0, TextMatch.similarity("Ltd", "Ltd"));
        }

        @Test
        void symmetric() {
            assertEquals(TextMatch.similarity("Gourmet Bakers", "Gourmet Bakery Lahore"),
                    TextMatch.similarity("Gourmet Bakery Lahore", "Gourmet Bakers"));
        }
    }

    @Nested
    class Threshold {
        @Test
        void exactlyPointEightFiveCounts() {
            // 3 letters changed out of 20: 17 / 20 = 0.85
            double s = TextMatch.similarity("abcdefghijklmnopqrst", "abcdefghijklmnopqxyz");
            assertEquals(0.85, s);
            assertTrue(TextMatch.isMatch(s));
        }

        @Test
        void justBelowDoesNot() {
            // 2 letters changed out of 13: 11 / 13 = 0.846
            double s = TextMatch.similarity("abcdefghijklm", "abcdefghijkxy");
            assertTrue(s < 0.85 && s > 0.84, "similarity " + s);
            assertFalse(TextMatch.isMatch(s));
        }

        @Test
        void thresholdConstant() {
            assertEquals(0.85, TextMatch.MATCH_THRESHOLD);
        }
    }

    @Test
    void nullsAreRejected() {
        assertThrows(NullPointerException.class, () -> TextMatch.tokens(null));
        assertThrows(NullPointerException.class, () -> TextMatch.similarity(null, "a"));
        assertThrows(NullPointerException.class, () -> TextMatch.similarity("a", null));
    }
}
