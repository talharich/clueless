package pk.clueless.verdict;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.net.URISyntaxException;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.OptionalDouble;
import java.util.Set;
import java.util.function.Supplier;

import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;

import pk.clueless.dsl.RuleFileParser;
import pk.clueless.dsl.ast.Level;
import pk.clueless.dsl.ast.Rule;
import pk.clueless.dto.Clue;
import pk.clueless.dto.ClueKind;
import pk.clueless.dto.EvidenceType;
import pk.clueless.engine.Feature;
import pk.clueless.engine.FeatureIndex;
import pk.clueless.engine.NationwideLookup;
import pk.clueless.engine.OsmCandidateChecker;
import pk.clueless.engine.RuleEngine;
import pk.clueless.engine.SearchResult;
import pk.clueless.engine.ZoomSearch;
import pk.clueless.geo.FilePlaceTree;
import pk.clueless.geo.GuessMap;
import pk.clueless.geo.ScoredGuessMap;
import pk.clueless.geo.ScoredPlace;

/**
 * Tests for how deep the shipped rules let an answer go: the real rule files, map lookup, zoom search
 * and vote, on a small hand-written tree and map.
 *
 * Partitions: two different signs for one city | one sign alone (also when it is read as a landmark
 * too, in other letter case) | one phone code alone, for one city and shared by two (051)
 * | the agreed province has one city, several, or only a placeholder named after the province
 * | one city, but the province is not agreed, or a stop rule stops at the province
 */
class CityAnswersTest {

    private static final Clock CLOCK = Clock.fixed(Instant.parse("2026-01-01T00:00:00Z"), ZoneOffset.UTC);

    private final FilePlaceTree tree = tree();
    private final RuleEngine engine = new RuleEngine();
    private final Supplier<GuessMap> maps = () -> new ScoredGuessMap(tree);
    private final FeatureIndex features = new FeatureIndex(List.of(
            feature("Mall of Sargodha", "shop=mall", "Sargodha", Optional.of("PAF Colony, Sargodha")),
            feature("Faisal Mosque", "amenity=place_of_worship", "Islamabad", Optional.empty()),
            feature("Maryam Memorial Hospital", "amenity=hospital", "Islamabad", Optional.empty())), tree);

    private static FilePlaceTree tree() {
        try {
            return FilePlaceTree.load(Path.of(CityAnswersTest.class.getResource("/places/one-city-places.json").toURI()));
        } catch (URISyntaxException e) {
            throw new IllegalStateException(e);
        }
    }

    private static Feature feature(String name, String category, String city, Optional<String> area) {
        return new Feature(name, Optional.empty(), Optional.empty(), category, 32.0, 73.0, Optional.empty(), city, area);
    }

    private static List<Rule> shippedRules() throws IOException {
        List<Rule> rules = new ArrayList<>();
        for (String file : List.of("core.rules", "place-names.rules", "reference.rules")) {
            rules.addAll(RuleFileParser.parse(Path.of("rules", file)).rules());
        }
        return rules;
    }

    private Verdict answer(List<Rule> rules, Clue... photo) {
        List<Clue> clues = new ArrayList<>(List.of(photo));
        clues.addAll(new NationwideLookup(features, CLOCK).lookup(clues));
        SearchResult found = new ZoomSearch(engine, tree, maps).search(rules, clues,
                new OsmCandidateChecker(features, CLOCK));
        return new Voter(engine, tree).vote(found, rules, maps);
    }

    private Verdict answer(Clue... photo) throws IOException {
        return answer(shippedRules(), photo);
    }

    /** A TEXT clue as the text agent makes it: each carries its own text as its source. */
    private static Clue text(ClueKind kind, String value) {
        return new Clue(EvidenceType.TEXT, kind, value, Optional.empty(), Optional.empty(), 0.9,
                OptionalDouble.empty(), Optional.of(value));
    }

    private static Clue looksLike(String province) {
        return new Clue(EvidenceType.LOOK, ClueKind.PLACE_GUESS, province, Optional.of(province),
                Optional.of(Level.PROVINCE), 0.9, OptionalDouble.empty());
    }

    private static List<String> path(Verdict v) {
        return v.lockedPath().stream().map(ScoredPlace::place).toList();
    }

    @Nested
    class TwoSigns {
        @Test
        void phoneCodeAndAnotherSignOnTheMapLockSargodha() throws IOException {
            Verdict v = answer(text(ClueKind.SIGN_TEXT, "MALL OF SARGODHA"), text(ClueKind.SIGN_TEXT, "SHOE BOX"),
                    text(ClueKind.PHONE_CODE, "048"));
            assertEquals(Verdict.Status.LOCKED, v.status(), v.toString());
            assertEquals(List.of("Punjab", "Sargodha"), path(v));
            assertEquals(Set.of(EvidenceType.TEXT, EvidenceType.MAP), v.agreeing());
        }
    }

    @Nested
    class OneSign {
        @Test
        void aSignThatNamesTheCityAndIsOnTheMapLocksNothing() throws IOException {
            Verdict v = answer(text(ClueKind.SIGN_TEXT, "MALL OF SARGODHA"));
            assertEquals(Verdict.Status.UNKNOWN, v.status(), v.toString());
            assertTrue(v.votes().get(EvidenceType.TEXT).size() == 2 && v.votes().get(EvidenceType.MAP).size() >= 2,
                    "both types should support Sargodha, or this tests nothing: " + v.votes());
        }

        @Test
        void aSignAlsoReadAsALandmarkInOtherLetterCaseIsStillOneSign() throws IOException {
            Verdict v = answer(text(ClueKind.SIGN_TEXT, "FAISAL MOSQUE"), text(ClueKind.LANDMARK, "Faisal Mosque"));
            assertEquals(Verdict.Status.UNKNOWN, v.status(), v.toString());
        }

        @Test
        void aPhoneCodeOfOneCityLocksNothing() throws IOException {
            assertEquals(Verdict.Status.UNKNOWN, answer(text(ClueKind.PHONE_CODE, "048")).status());
        }

        @Test
        void aPhoneCodeSharedByTwoCitiesLocksNothing() throws IOException {
            assertEquals(Verdict.Status.UNKNOWN, answer(text(ClueKind.PHONE_CODE, "051")).status());
        }

        @Test
        void aSharedPhoneCodeAndTheLookOfPunjabStopAtTheProvince() throws IOException {
            Verdict v = answer(text(ClueKind.PHONE_CODE, "051"), looksLike("Punjab"));
            assertEquals(Verdict.Status.PARTIAL, v.status(), v.toString());
            assertEquals(List.of("Punjab"), path(v));
        }
    }

    @Nested
    class ProvinceWithOneCity {
        @Test
        void theAnswerIsThatCity() throws IOException {
            Verdict v = answer(text(ClueKind.SIGN_TEXT, "Maryam Memorial Hospital"),
                    looksLike("Islamabad Capital Territory"));
            assertEquals(Verdict.Status.LOCKED, v.status(), v.toString());
            assertEquals(List.of("Islamabad Capital Territory", "Islamabad"), path(v));
            assertEquals(Set.of(EvidenceType.LOOK, EvidenceType.MAP), v.agreeing());
            assertTrue(v.explanation().stream().anyMatch(l -> l.contains("only city")), v.explanation().toString());
        }

        @Test
        void aProvinceWithSeveralCitiesStaysAProvince() throws IOException {
            Verdict v = answer(text(ClueKind.SIGN_TEXT, "Sindh Police"), looksLike("Sindh"));
            assertEquals(Verdict.Status.PARTIAL, v.status(), v.toString());
            assertEquals(List.of("Sindh"), path(v));
        }

        @Test
        void aPlaceholderNamedAfterTheProvinceIsNotACity() {
            List<Rule> rules = RuleFileParser.parse("when sign shows \"AJK\" then boost province \"Azad Kashmir\" by 0.9\n")
                    .rules();
            Verdict v = answer(rules, text(ClueKind.SIGN_TEXT, "AJK"), looksLike("Azad Kashmir"));
            assertEquals(Verdict.Status.PARTIAL, v.status(), v.toString());
            assertEquals(List.of("Azad Kashmir"), path(v));
        }

        @Test
        void oneTypeAloneStillLocksNothing() throws IOException {
            assertEquals(Verdict.Status.UNKNOWN, answer(looksLike("Islamabad Capital Territory")).status());
        }

        @Test
        void aStopRuleAtTheProvinceIsRespected() {
            List<Rule> rules = RuleFileParser.parse("""
                    when sign shows "CDA" then boost province "Islamabad Capital Territory" by 0.8
                    when sign shows "CDA" then stop at province
                    """).rules();
            assertEquals(2, rules.size());
            Verdict v = answer(rules, text(ClueKind.SIGN_TEXT, "CDA"), looksLike("Islamabad Capital Territory"));
            assertEquals(Verdict.Status.PARTIAL, v.status(), v.toString());
        }
    }
}
