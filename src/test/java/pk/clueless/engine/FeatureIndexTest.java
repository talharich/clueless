package pk.clueless.engine;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.OptionalDouble;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

import pk.clueless.dsl.ast.Level;
import pk.clueless.dto.Clue;
import pk.clueless.dto.ClueKind;
import pk.clueless.dto.EvidenceType;

/**
 * Tests for FeatureIndex.
 *
 * Partitions: loading (good file, blank line, bad JSON, missing field, bad timestamp, missing
 * file) | featuresIn per level (province, city, area, unknown place, route) | cities per name
 * (chain, unique, brand, unknown) | cache (one thread, eight threads, different keys) | nulls
 * | the feature behind a map match: one, several that look the same, none, not a map match
 */
class FeatureIndexTest {

    private final FeatureIndex index = SmallData.index();

    private static List<String> names(List<Feature> features) {
        return features.stream().map(Feature::name).toList();
    }

    @Nested
    class Loading {
        @TempDir
        Path dir;

        private FeatureIndex loadText(String text) throws IOException {
            Path file = dir.resolve("features.jsonl");
            Files.writeString(file, text, StandardCharsets.UTF_8);
            return FeatureIndex.load(file, SmallData.tree());
        }

        private static final String GOOD = "{\"name\": \"HBL\", \"name_ur\": null, \"brand\": null, \"category\":"
                + " \"amenity=bank\", \"lat\": 31.5, \"lon\": 74.3, \"timestamp\": null, \"city\": \"Lahore\","
                + " \"area\": null}";

        @Test
        void everyLineIsAFeatureAndBlankLinesAreSkipped() {
            assertEquals(8, index.size());
        }

        @Test
        void fieldsAreRead() {
            Feature f = index.featuresIn("Gulberg", Level.AREA).get(0);
            assertEquals("Gourmet Bakers", f.name());
            assertEquals(Optional.of("گورمے بیکرز"), f.nameUr());
            assertEquals(Optional.empty(), f.brand());
            assertEquals("shop=bakery", f.category());
            assertEquals(31.511, f.lat());
            assertEquals(74.341, f.lon());
            assertEquals(Optional.of(Instant.parse("2021-01-01T00:00:00Z")), f.timestamp());
            assertEquals("Lahore", f.city());
            assertEquals(Optional.of("Gulberg"), f.area());
        }

        @Test
        void nullFieldsBecomeEmpty() {
            Feature hbl = index.featuresIn("Lahore", Level.CITY).stream().filter(f -> f.name().equals("HBL"))
                    .findFirst().orElseThrow();
            assertEquals(Optional.of("HBL"), hbl.brand());
            assertEquals(Optional.empty(), hbl.timestamp());
            assertEquals(Optional.empty(), hbl.area());
        }

        @Test
        void badJsonNamesTheLine() {
            IllegalArgumentException e = assertThrows(IllegalArgumentException.class,
                    () -> loadText(GOOD + "\n{not json\n"));
            assertTrue(e.getMessage().contains("line 2"), e.getMessage());
        }

        @Test
        void missingFieldIsNamed() {
            IllegalArgumentException e = assertThrows(IllegalArgumentException.class,
                    () -> loadText(GOOD.replace("\"city\": \"Lahore\",", "")));
            assertTrue(e.getMessage().contains("city") && e.getMessage().contains("line 1"), e.getMessage());
        }

        @Test
        void badTimestamp() {
            IllegalArgumentException e = assertThrows(IllegalArgumentException.class,
                    () -> loadText(GOOD.replace("\"timestamp\": null", "\"timestamp\": \"yesterday\"")));
            assertTrue(e.getMessage().contains("timestamp"), e.getMessage());
        }

        @Test
        void missingFile() {
            assertThrows(UncheckedIOException.class,
                    () -> FeatureIndex.load(dir.resolve("nope.jsonl"), SmallData.tree()));
        }

        @Test
        void featureChecksItsFields() {
            assertThrows(IllegalArgumentException.class, () -> SmallData.feature(" ", "Lahore"));
            assertThrows(IllegalArgumentException.class, () -> new Feature("A", Optional.empty(), Optional.empty(),
                    "shop", 91, 74, Optional.empty(), "Lahore", Optional.empty()));
            assertThrows(NullPointerException.class, () -> new Feature("A", null, Optional.empty(),
                    "shop", 31, 74, Optional.empty(), "Lahore", Optional.empty()));
        }
    }

    @Nested
    class FeaturesIn {
        @Test
        void city() {
            assertEquals(List.of("Gourmet Bakers", "Gourmet Bakery", "Al-Fatah Store (Pvt.) Ltd", "HBL"),
                    names(index.featuresIn("Lahore", Level.CITY)));
        }

        @Test
        void area() {
            assertEquals(List.of("Gourmet Bakers", "Al-Fatah Store (Pvt.) Ltd"),
                    names(index.featuresIn("Gulberg", Level.AREA)));
        }

        @Test
        void provinceTakesEveryCityInIt() {
            assertEquals(List.of("Gourmet Bakers", "Gourmet Bakery", "Al-Fatah Store (Pvt.) Ltd", "HBL", "HBL"),
                    names(index.featuresIn("Punjab", Level.PROVINCE)));
        }

        @Test
        void placeAtTheWrongLevelOrUnknownHasNothing() {
            assertEquals(List.of(), index.featuresIn("Lahore", Level.AREA));
            assertEquals(List.of(), index.featuresIn("Lahore", Level.PROVINCE));
            assertEquals(List.of(), index.featuresIn("Atlantis", Level.CITY));
            assertEquals(List.of(), index.featuresIn("Lahore", Level.ROUTE));
        }

        @Test
        void answerCannotBeChanged() {
            assertThrows(UnsupportedOperationException.class,
                    () -> index.featuresIn("Lahore", Level.CITY).add(SmallData.feature("X", "Lahore")));
        }

        @Test
        void nullsAreRejected() {
            assertThrows(NullPointerException.class, () -> index.featuresIn(null, Level.CITY));
            assertThrows(NullPointerException.class, () -> index.featuresIn("Lahore", null));
            assertThrows(NullPointerException.class, () -> index.citiesWithName(null));
            assertThrows(NullPointerException.class, () -> new FeatureIndex(null, SmallData.tree()));
            assertThrows(NullPointerException.class, () -> new FeatureIndex(List.of(), null));
        }
    }

    @Nested
    class CitiesWithName {
        @Test
        void chainInThreeCities() {
            assertEquals(3, index.citiesWithName("HBL"));
            assertEquals(3, index.citiesWithName("  h.b.l "));
        }

        @Test
        void uniqueName() {
            assertEquals(1, index.citiesWithName("Gourmet Bakers"));
            assertEquals(1, index.citiesWithName("گورمے بیکرز"));
        }

        @Test
        void brandCounts() {
            assertEquals(1, index.citiesWithName("Jazz"));
        }

        @Test
        void unknownOrEmpty() {
            assertEquals(0, index.citiesWithName("Nowhere Mart"));
            assertEquals(0, index.citiesWithName("Ltd"));
        }
    }

    @Nested
    class Cache {
        @Test
        void samePlaceTwiceLoadsOnce() {
            FeatureIndex fresh = SmallData.index();
            List<Feature> first = fresh.featuresIn("Lahore", Level.CITY);
            List<Feature> second = fresh.featuresIn("Lahore", Level.CITY);
            assertEquals(first, second);
            assertEquals(1, fresh.placeLoads());
        }

        @Test
        void differentPlaceOrLevelIsADifferentLoad() {
            FeatureIndex fresh = SmallData.index();
            fresh.featuresIn("Lahore", Level.CITY);
            fresh.featuresIn("Karachi", Level.CITY);
            fresh.featuresIn("Lahore", Level.AREA);
            assertEquals(3, fresh.placeLoads());
        }

        @Test
        @Timeout(10)
        void eightThreadsAskingTheSamePlaceLoadItOnce() throws Exception {
            FeatureIndex fresh = SmallData.index();
            CountDownLatch start = new CountDownLatch(1);
            ExecutorService pool = Executors.newFixedThreadPool(8);
            try {
                List<Future<List<Feature>>> answers = new ArrayList<>();
                for (int t = 0; t < 8; t++) {
                    answers.add(pool.submit(() -> {
                        start.await();
                        return fresh.featuresIn("Punjab", Level.PROVINCE);
                    }));
                }
                start.countDown();
                for (Future<List<Feature>> f : answers) {
                    assertEquals(5, f.get().size());
                }
            } finally {
                pool.shutdownNow();
            }
            assertEquals(1, fresh.placeLoads());
        }
    }

    @Nested
    class MatchedFeature {
        private final FeatureIndex index = new FeatureIndex(List.of(SmallData.feature("Shaheen Mall", "Lahore"),
                SmallData.feature("Twin Shop", "Lahore"), SmallData.feature("Twin Shop", "Lahore"),
                SmallData.feature("Twin Shop", "Karachi")), SmallData.tree());

        private Clue only(String sign, String city) {
            Clue text = new Clue(EvidenceType.TEXT, ClueKind.SIGN_TEXT, sign, Optional.empty(), Optional.empty(), 0.9,
                    OptionalDouble.empty());
            return new OsmCandidateChecker(index, SmallData.CLOCK).check(city, Level.CITY, List.of(text)).get(0);
        }

        @Test
        void theOnlyFeatureItCanMeanIsFound() {
            assertEquals("Shaheen Mall", index.matched(only("SHAHEEN MALL", "Lahore")).orElseThrow().name());
            assertEquals("Karachi", index.matched(only("Twin Shop", "Karachi")).orElseThrow().city());
        }

        @Test
        void severalWithTheSameNameAreNotGuessedBetween() {
            assertEquals(Optional.empty(), index.matched(only("Twin Shop", "Lahore")));
        }

        @Test
        void aMatchOfSomethingNotInTheIndexIsNotFound() {
            assertEquals(Optional.empty(), SmallData.index().matched(only("SHAHEEN MALL", "Lahore")));
        }

        @Test
        void aClueThatIsNoMapMatchHasNoFeature() {
            assertEquals(Optional.empty(), index.matched(new Clue(EvidenceType.LOOK, ClueKind.PLACE_GUESS, "Punjab",
                    Optional.of("Punjab"), Optional.of(Level.PROVINCE), 0.9, OptionalDouble.empty())));
        }
    }

    @Test
    void aProvincesFeaturesNeedOneQuestionPerCity() {
        CountingPlaceTree tree = new CountingPlaceTree();
        java.util.List<Feature> features = java.util.stream.IntStream.range(0, 50)
                .mapToObj(i -> SmallData.feature("Shop Number " + i, i % 2 == 0 ? "Lahore" : "Karachi")).toList();
        FeatureIndex index = new FeatureIndex(features, tree);
        tree.asks.set(0);
        assertEquals(25, index.featuresIn("Punjab", Level.PROVINCE).size());
        assertEquals(2, tree.asks.get());
    }
}
