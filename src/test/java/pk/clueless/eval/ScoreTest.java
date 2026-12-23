package pk.clueless.eval;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;

/**
 * Tests for Score.
 *
 * Partitions: photos (none, some) | provinces (one, several of different sizes) | uploaders (one,
 * several, one with most of the photos) | answers (all right, all wrong, mixed) | bad arguments
 */
class ScoreTest {

    private static Score.Item item(String province, String uploader, boolean right) {
        return new Score.Item(province, uploader, right);
    }

    @Nested
    class Counts {
        @Test
        void averageOverProvincesCountsEachProvinceOnce() {
            Score s = Score.of(List.of(item("Punjab", "a", true), item("Punjab", "a", true), item("Punjab", "b", true),
                    item("Punjab", "b", false), item("Sindh", "c", false)));
            assertEquals(3, s.right());
            assertEquals(5, s.total());
            assertEquals(0.375, s.provinceAverage(), 1e-12); // (3/4 + 0/1) / 2
        }

        @Test
        void noPhotos() {
            Score s = Score.of(List.of());
            assertEquals(0, s.total());
            assertEquals(0.0, s.provinceAverage());
            assertEquals(0.0, s.low());
            assertEquals(0.0, s.high());
            assertTrue(s.line().contains("0 of 0 (-)"), s.line());
        }
    }

    @Nested
    class Range {
        @Test
        void oneUploaderHasNoSpread() {
            Score s = Score.of(List.of(item("Punjab", "a", true), item("Punjab", "a", false)));
            assertEquals(0.5, s.low(), 1e-12);
            assertEquals(0.5, s.high(), 1e-12);
            assertEquals(1, s.uploaders());
        }

        @Test
        void allRightHasNoSpread() {
            Score s = Score.of(List.of(item("Punjab", "a", true), item("Sindh", "b", true)));
            assertEquals(1.0, s.low());
            assertEquals(1.0, s.high());
        }

        @Test
        void wholeUploadersAreDrawnSoManyPhotosOfOneDoNotNarrowIt() {
            List<Score.Item> items = new ArrayList<>(Collections.nCopies(50, item("Punjab", "a", true)));
            items.addAll(Collections.nCopies(50, item("Punjab", "b", false)));
            Score s = Score.of(items);
            assertEquals(0.0, s.low());
            assertEquals(1.0, s.high());
        }

        @Test
        void containsTheValueAndIsTheSameEveryTime() {
            List<Score.Item> items = new ArrayList<>();
            for (int i = 0; i < 60; i++) {
                items.add(item(i % 3 == 0 ? "Sindh" : "Punjab", "u" + i / 3, i % 4 == 0));
            }
            Score s = Score.of(items);
            assertTrue(s.low() < 0.25 && 0.25 < s.high(), s.line());
            assertEquals(s, Score.of(items));
        }
    }

    @Test
    void theLineGivesCountsAverageAndRange() {
        String line = Score.of(List.of(item("Punjab", "a", true), item("Sindh", "b", false))).line();
        assertEquals("1 of 2 (50%); average over provinces 50%; 95% range 0% to 100%, from resampling 2 uploaders", line);
    }

    @Test
    void nullsAreErrors() {
        assertThrows(NullPointerException.class, () -> Score.of(null));
        assertThrows(NullPointerException.class, () -> new Score.Item(null, "a", true));
        assertThrows(NullPointerException.class, () -> new Score.Item("Punjab", null, true));
    }
}
