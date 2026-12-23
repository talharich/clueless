package pk.clueless.eval;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.net.URISyntaxException;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.OptionalDouble;
import java.util.Set;

import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;

import pk.clueless.dsl.ast.Level;
import pk.clueless.dto.Clue;
import pk.clueless.dto.ClueKind;
import pk.clueless.dto.EvidenceType;
import pk.clueless.geo.FilePlaceTree;
import pk.clueless.geo.ScoredPlace;
import pk.clueless.stream.PhotoResult;
import pk.clueless.verdict.Verdict;

/**
 * Tests for Evaluator, on the small place tree (Lahore centre 31.52, 74.36; Punjab 31.0, 72.5).
 *
 * Partitions: status (locked right city, locked wrong city right province, locked wrong province,
 * partial right, partial wrong, unknown, refused) | distance (0, exactly at a threshold, just past
 * it) | median (odd, even, no answers) | missing ground truth | empty input
 * | best guess: top-1 and top-3, province and district, photos with no guess, the most common
 *   province baseline
 */
class EvaluatorTest {

    private static FilePlaceTree tree() {
        try {
            return FilePlaceTree.load(Path.of(EvaluatorTest.class.getResource("/places/small-places.json").toURI()));
        } catch (URISyntaxException e) {
            throw new IllegalStateException(e);
        }
    }

    private static final Set<EvidenceType> TWO = Set.of(EvidenceType.TEXT, EvidenceType.MAP);

    private static PhotoResult locked(String id, String province, String city) {
        List<ScoredPlace> path = List.of(new ScoredPlace(province, Level.PROVINCE, 0.9),
                new ScoredPlace(city, Level.CITY, 0.8));
        return new PhotoResult(id, new Verdict(Verdict.Status.LOCKED, path,
                Map.of(EvidenceType.TEXT, path, EvidenceType.MAP, path), TWO, List.of()), List.of(), List.of());
    }

    private static PhotoResult partial(String id, String province) {
        List<ScoredPlace> path = List.of(new ScoredPlace(province, Level.PROVINCE, 0.9));
        return new PhotoResult(id, new Verdict(Verdict.Status.PARTIAL, path,
                Map.of(EvidenceType.TEXT, path, EvidenceType.MAP, path), TWO, List.of()), List.of(), List.of());
    }

    private static PhotoResult none(String id, Verdict.Status status) {
        return new PhotoResult(id, new Verdict(status, List.of(), Map.of(), Set.of(), List.of("x")), List.of(),
                List.of());
    }

    private static GroundTruth truth(String id, double lat, double lon, String province, String district) {
        return new GroundTruth(id, lat, lon, province, district);
    }

    /** a and b share an uploader. */
    private static final Map<String, String> UPLOADERS = Map.of("a", "ann", "b", "ann", "c", "cat", "d", "dan", "e", "eve");

    private final Evaluator evaluator = new Evaluator(tree());

    @Nested
    class PerPhoto {
        @Test
        void lockedRightCityAtItsCentreIsZeroKm() {
            Evaluation e = evaluator.score(List.of(locked("a", "Punjab", "Lahore")),
                    Map.of("a", truth("a", 31.52, 74.36, "Punjab", "Lahore")));
            Evaluation.Outcome o = e.outcomes().get(0);
            assertEquals(Optional.of(true), o.provinceRight());
            assertEquals(Optional.of(true), o.cityRight());
            assertEquals(Optional.of("Lahore"), o.answer());
            assertEquals(0.0, o.distanceKm().getAsDouble(), 1e-9);
        }

        @Test
        void lockedWrongCityRightProvince() {
            Evaluation.Outcome o = evaluator.score(List.of(locked("a", "Punjab", "Lahore")),
                    Map.of("a", truth("a", 33.6, 73.05, "Punjab", "Rawalpindi"))).outcomes().get(0);
            assertEquals(Optional.of(true), o.provinceRight());
            assertEquals(Optional.of(false), o.cityRight());
            assertTrue(o.distanceKm().getAsDouble() > 200 && o.distanceKm().getAsDouble() < 300);
        }

        @Test
        void partialIsScoredOnProvinceOnlyFromTheProvinceCentre() {
            Evaluation.Outcome o = evaluator.score(List.of(partial("a", "Sindh")),
                    Map.of("a", truth("a", 31.5, 74.3, "Punjab", "Lahore"))).outcomes().get(0);
            assertEquals(Optional.of(false), o.provinceRight());
            assertEquals(Optional.empty(), o.cityRight());
            assertEquals(Optional.of("Sindh"), o.answer());
            assertTrue(o.distanceKm().isPresent());
        }

        @Test
        void unknownAndRefusedHaveNoAnswer() {
            Evaluation e = evaluator.score(List.of(none("a", Verdict.Status.UNKNOWN), none("b", Verdict.Status.REFUSED)),
                    Map.of("a", truth("a", 31.5, 74.3, "Punjab", "Lahore"), "b", truth("b", 31.5, 74.3, "Punjab", "Lahore")));
            for (Evaluation.Outcome o : e.outcomes()) {
                assertEquals(Optional.empty(), o.answer());
                assertEquals(Optional.empty(), o.provinceRight());
                assertEquals(OptionalDouble.empty(), o.distanceKm());
            }
        }
    }

    @Nested
    class Votes {
        @Test
        void eachTypesDeepestVoteAndTheLooksLikeGuess() {
            Clue guess = new Clue(EvidenceType.LOOK, ClueKind.PLACE_GUESS, "a street in Sindh, Pakistan",
                    Optional.of("Sindh"), Optional.of(Level.PROVINCE), 0.45, OptionalDouble.empty());
            PhotoResult r = locked("a", "Punjab", "Lahore");
            PhotoResult withGuess = new PhotoResult("a", r.verdict(), List.of(), List.of(), List.of(guess));
            Evaluation.Outcome o = evaluator.score(List.of(withGuess),
                    Map.of("a", truth("a", 31.52, 74.36, "Punjab", "Lahore"))).outcomes().get(0);
            assertEquals("Lahore", o.votes().get(EvidenceType.TEXT));
            assertEquals("Lahore", o.votes().get(EvidenceType.MAP));
            assertEquals("", o.votes().get(EvidenceType.LOOK));
            assertEquals(Optional.of("Sindh"), o.lookGuess());
        }
    }

    @Nested
    class Totals {
        private final Evaluation e = evaluator.score(List.of(
                        locked("a", "Punjab", "Lahore"), locked("b", "Punjab", "Lahore"), partial("c", "Punjab"),
                        none("d", Verdict.Status.UNKNOWN), none("e", Verdict.Status.REFUSED)),
                Map.of("a", truth("a", 31.52, 74.36, "Punjab", "Lahore"),
                        "b", truth("b", 33.6, 73.05, "Punjab", "Rawalpindi"),
                        "c", truth("c", 31.0, 72.5, "Punjab", "Lahore"),
                        "d", truth("d", 24.86, 67.01, "Sindh", "Karachi"),
                        "e", truth("e", 24.86, 67.01, "Sindh", "Karachi")));

        @Test
        void countsByStatus() {
            assertEquals(5, e.photos());
            assertEquals(Map.of(Verdict.Status.LOCKED, 2, Verdict.Status.PARTIAL, 1, Verdict.Status.UNKNOWN, 1,
                    Verdict.Status.REFUSED, 1), e.byStatus());
            assertEquals(3, e.answered());
        }

        @Test
        void correctnessAmongAnswers() {
            assertEquals(3, e.provinceRight()); // a, b, c
            assertEquals(1, e.cityRight());     // a
        }

        @Test
        void withinThresholdsCountOverAllPhotos() {
            // a 0 km, c 0 km, b about 240 km; d and e have no answer
            assertEquals(2, e.within(25));
            assertEquals(3, e.within(750));
        }

        @Test
        void medianOfAnswers() {
            assertEquals(0.0, e.medianKm().getAsDouble(), 1e-9);
        }

        @Test
        void summaryLines() {
            String all = String.join("\n", e.summary(UPLOADERS));
            assertTrue(all.contains("photos: 5"), all);
            // 3 of 5 have the right province answered: 3 of 3 in Punjab, 0 of 2 in Sindh
            assertTrue(all.contains("right province answered: 3 of 5 (60%); average over provinces 50%; 95% range "), all);
            assertTrue(all.contains("from resampling 4 uploaders"), all);
            assertTrue(all.contains("answered: 3 of 5 (60%)"), all);
            assertTrue(all.contains("province right: 3 of 3 answers (100%)"), all);
            assertTrue(all.contains("city right: 1 of 2 locked (50%)"), all);
            assertTrue(all.contains("within 25 km: 2 of 5 (40%)"), all);
        }
    }

    @Nested
    class LocationPrecision {
        private final Evaluation e = evaluator.score(List.of(locked("a", "Punjab", "Lahore"), locked("b", "Punjab", "Lahore"),
                        locked("c", "Punjab", "Lahore")),
                Map.of("a", truth("a", 31.52, 74.36, "Punjab", "Lahore"),
                        "b", new GroundTruth("b", OptionalDouble.empty(), OptionalDouble.empty(), "Punjab", "Lahore",
                                GroundTruth.Precision.AREA),
                        "c", new GroundTruth("c", OptionalDouble.empty(), OptionalDouble.empty(), "Punjab", "Rawalpindi",
                                GroundTruth.Precision.DISTRICT)));

        @Test
        void areaAndDistrictPhotosCountForProvinceAndDistrict() {
            assertEquals(3, e.provinceRight());
            assertEquals(2, e.cityRight());
        }

        @Test
        void theyAreLeftOutOfDistances() {
            assertEquals(OptionalDouble.empty(), e.outcomes().get(1).distanceKm());
            assertEquals(1, e.located());
            assertEquals(1, e.within(25));
            String all = String.join("\n", e.summary(Map.of("a", "x", "b", "y", "c", "z")));
            assertTrue(all.contains("within 25 km: 1 of 1 (100%)"), all);
            assertTrue(all.contains("left out of the distances: 2 photos known only by area or district"), all);
        }
    }

    @Nested
    class GuessAccuracy {
        private PhotoResult withGuess(PhotoResult r, List<String> provinces, List<String> districts) {
            List<ScoredPlace> ps = new java.util.ArrayList<>();
            for (int i = 0; i < provinces.size(); i++) {
                ps.add(new ScoredPlace(provinces.get(i), Level.PROVINCE, 0.5 - 0.1 * i));
            }
            List<ScoredPlace> ds = new java.util.ArrayList<>();
            for (int i = 0; i < districts.size(); i++) {
                ds.add(new ScoredPlace(districts.get(i), Level.CITY, 0.4 - 0.1 * i));
            }
            return new PhotoResult(r.photoId(), r.verdict(), r.warnings(), r.firedRules(), r.clues(),
                    Optional.of(new pk.clueless.verdict.BestGuess(ps, ds)));
        }

        private final Evaluation e = evaluator.score(List.of(
                        withGuess(none("a", Verdict.Status.UNKNOWN), List.of("Punjab", "Sindh"), List.of("Rawalpindi", "Lahore")),
                        withGuess(none("b", Verdict.Status.UNKNOWN), List.of("Sindh", "Punjab"), List.of()),
                        withGuess(locked("c", "Punjab", "Lahore"), List.of("Punjab"), List.of("Lahore")),
                        none("d", Verdict.Status.REFUSED),
                        none("e", Verdict.Status.UNKNOWN)),
                Map.of("a", truth("a", 31.52, 74.36, "Punjab", "Lahore"),
                        "b", truth("b", 33.6, 73.05, "Punjab", "Rawalpindi"),
                        "c", truth("c", 31.52, 74.36, "Punjab", "Lahore"),
                        "d", truth("d", 24.86, 67.01, "Sindh", "Karachi"),
                        "e", truth("e", 24.86, 67.01, "Sindh", "Karachi")));

        @Test
        void topOneAndTopThreeOverAllPhotos() {
            assertEquals(2, e.guessProvinceRight(1)); // a, c
            assertEquals(3, e.guessProvinceRight(3)); // a, b, c
            assertEquals(1, e.guessDistrictRight(1)); // c
            assertEquals(2, e.guessDistrictRight(3)); // a, c
        }

        @Test
        void mostCommonProvinceBaseline() {
            assertEquals(Optional.of("Punjab"), e.mostCommonProvince());
            assertEquals(3, e.mostCommonProvinceRight());
        }

        @Test
        void outcomeKeepsTheGuessesEvenWhenLocked() {
            assertEquals(List.of("Punjab"), e.outcomes().get(2).guessProvinces());
            assertEquals(List.of(), e.outcomes().get(3).guessProvinces());
        }

        @Test
        void summaryLines() {
            String all = String.join("\n", e.summary(UPLOADERS));
            assertTrue(all.contains("best guess, province top-1: 2 of 5 (40%); average over provinces 33%"), all);
            assertTrue(all.contains("best guess, province top-3: 3 of 5 (60%); average over provinces 50%"), all);
            assertTrue(all.contains("best guess, district top-1: 1 of 5 (20%)"), all);
            assertTrue(all.contains("best guess, district top-3: 2 of 5 (40%)"), all);
            assertTrue(all.contains("always guessing the most common province (Punjab): 3 of 5 (60%); "
                    + "average over provinces 50%"), all);
        }
    }

    @Test
    void thresholdIsInclusive() {
        assertTrue(Evaluation.isWithin(25.0, 25));
        assertTrue(!Evaluation.isWithin(25.000001, 25));
    }

    @Test
    void haversineKnownDistance() {
        // Lahore to Karachi, centre to centre: about 1,030 km
        double km = Evaluator.distanceKm(31.52, 74.36, 24.86, 67.01);
        assertTrue(km > 1000 && km < 1060, "km " + km);
        assertEquals(0.0, Evaluator.distanceKm(31.5, 74.3, 31.5, 74.3), 1e-12);
    }

    @Test
    void medianEvenCountAndNoAnswers() {
        Evaluation e = evaluator.score(List.of(locked("a", "Punjab", "Lahore"), locked("b", "Punjab", "Lahore")),
                Map.of("a", truth("a", 31.52, 74.36, "Punjab", "Lahore"), "b", truth("b", 31.52, 76.36, "Punjab", "Lahore")));
        double b = e.outcomes().get(1).distanceKm().getAsDouble();
        assertEquals(b / 2, e.medianKm().getAsDouble(), 1e-9);
        assertEquals(OptionalDouble.empty(), evaluator.score(List.of(), Map.of()).medianKm());
    }

    @Test
    void summaryNeedsEveryPhotosUploader() {
        Evaluation e = evaluator.score(List.of(locked("a", "Punjab", "Lahore")),
                Map.of("a", truth("a", 31.52, 74.36, "Punjab", "Lahore")));
        assertThrows(IllegalArgumentException.class, () -> e.summary(Map.of("b", "bob")));
    }

    @Test
    void missingGroundTruthIsAnError() {
        assertThrows(IllegalArgumentException.class,
                () -> evaluator.score(List.of(locked("a", "Punjab", "Lahore")), Map.of()));
    }
}
