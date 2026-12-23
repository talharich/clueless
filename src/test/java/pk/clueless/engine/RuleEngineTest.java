package pk.clueless.engine;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.OptionalDouble;
import java.util.Set;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;

import pk.clueless.dsl.ParseResult;
import pk.clueless.dsl.RuleFileParser;
import pk.clueless.dsl.ast.Level;
import pk.clueless.dsl.ast.Rule;
import pk.clueless.dto.Clue;
import pk.clueless.dto.ClueKind;
import pk.clueless.dto.EvidenceType;
import pk.clueless.geo.ScoredGuessMap;
import pk.clueless.geo.ScoredPlace;

/**
 * Tests for the rule engine, grouped by input partition.
 *
 * Partitions:
 *   null arguments | no rules and/or no clues | refuse fires or not
 *   | each condition type true and false (with boundary values) | several conditions joined by "and"
 *   | clue contributions (with and without a place, strength 0, 1 and the 0.99 cap)
 *   | boost and restrict rules (province/city and route) | stop rules (none, one, several)
 *   | lower rules (by match age, every match, disagreeing clues, several at once)
 *   | unknown places | input lists unchanged | fired-rule explanations | the real core.rules file
 *   | the real place-names.rules file (a place name on a sign, the same name as a plate city)
 *   | support trail: clue boosts and rule boosts, with no, one and several source signs
 *   | fired-rule texts: boost, restrict and stop rules on signs; a sign with and without a source
 *     text; a rule about the clues as a whole
 */
class RuleEngineTest {

    private static final double EPS = 1e-9;

    private final RuleEngine engine = new RuleEngine();
    private FakePlaceTree places;
    private FakeGuessMap map;

    @BeforeEach
    void setUp() {
        places = new FakePlaceTree();
        map = new FakeGuessMap(places);
    }

    // ---------- helpers ----------

    private static List<Rule> rules(String source) {
        ParseResult r = RuleFileParser.parse(source);
        assertFalse(r.hasErrors(), () -> "rule text has errors: " + r.errors());
        return r.rules();
    }

    private static Clue clue(EvidenceType type, ClueKind kind, String value, double strength) {
        return new Clue(type, kind, value, Optional.empty(), Optional.empty(), strength, OptionalDouble.empty());
    }

    private static Clue sign(String text) {
        return clue(EvidenceType.TEXT, ClueKind.SIGN_TEXT, text, 0.9);
    }

    /** A TEXT clue at 0.9 read from the sign {@code from}. */
    private static Clue fromSign(ClueKind kind, String value, String from) {
        return new Clue(EvidenceType.TEXT, kind, value, Optional.empty(), Optional.empty(), 0.9,
                OptionalDouble.empty(), Optional.of(from));
    }

    private static Clue placeClue(EvidenceType type, String place, Level level, double strength) {
        return new Clue(type, ClueKind.PLACE_GUESS, place, Optional.of(place), Optional.of(level),
                strength, OptionalDouble.empty());
    }

    private static Clue mapMatch(String place, double strength, OptionalDouble age) {
        return new Clue(EvidenceType.MAP, ClueKind.MAP_MATCH, "match in " + place, Optional.of(place),
                Optional.of(Level.CITY), strength, age, Optional.of("sign in " + place));
    }

    private EngineOutcome run(String ruleText, List<Clue> clues) {
        return engine.apply(rules(ruleText), clues, map, places);
    }

    /** True if a rule with this single condition fires for these clues. */
    private boolean fires(String condition, Clue... clues) {
        EngineOutcome out = engine.apply(rules("when " + condition + " then stop at city"),
                List.of(clues), new FakeGuessMap(places), places);
        return !out.fired().isEmpty();
    }

    /** The strength of the boost call the map got for this place (from a clue or a rule). */
    private double boostFor(String place) {
        List<FakeGuessMap.Call> found = map.boosts().stream().filter(c -> c.place().equals(place)).toList();
        assertEquals(1, found.size(), () -> "expected one boost for " + place + ", got " + map.calls());
        return found.get(0).strength();
    }

    // ---------- tests ----------

    @Nested
    class NullArguments {
        @Test
        void nullRulesIsRejectedWithItsName() {
            NullPointerException e = assertThrows(NullPointerException.class,
                    () -> engine.apply(null, List.of(), map, places));
            assertTrue(e.getMessage().contains("rules"));
        }

        @Test
        void nullCluesIsRejectedWithItsName() {
            NullPointerException e = assertThrows(NullPointerException.class,
                    () -> engine.apply(List.of(), null, map, places));
            assertTrue(e.getMessage().contains("clues"));
        }

        @Test
        void nullMapIsRejectedWithItsName() {
            NullPointerException e = assertThrows(NullPointerException.class,
                    () -> engine.apply(List.of(), List.of(), null, places));
            assertTrue(e.getMessage().contains("map"));
        }

        @Test
        void nullPlacesIsRejectedWithItsName() {
            NullPointerException e = assertThrows(NullPointerException.class,
                    () -> engine.apply(List.of(), List.of(), map, null));
            assertTrue(e.getMessage().contains("places"));
        }

        @Test
        void nullElementsAreRejected() {
            List<Rule> withNullRule = new ArrayList<>();
            withNullRule.add(null);
            List<Clue> withNullClue = new ArrayList<>();
            withNullClue.add(null);
            assertThrows(NullPointerException.class, () -> engine.apply(withNullRule, List.of(), map, places));
            assertThrows(NullPointerException.class, () -> engine.apply(List.of(), withNullClue, map, places));
        }
    }

    @Nested
    class EmptyInputs {
        @Test
        void noRulesAndNoCluesGivesAnEmptyOutcome() {
            EngineOutcome out = engine.apply(List.of(), List.of(), map, places);
            assertFalse(out.refused());
            assertEquals(Optional.empty(), out.stopAt());
            assertTrue(out.allowedRoutes().isEmpty());
            assertTrue(out.fired().isEmpty());
            assertTrue(out.warnings().isEmpty());
            assertTrue(map.calls().isEmpty());
        }

        @Test
        void noRulesStillAddsClueContributions() {
            EngineOutcome out = engine.apply(List.of(),
                    List.of(placeClue(EvidenceType.LOOK, "Sindh", Level.PROVINCE, 0.6)), map, places);
            assertTrue(out.fired().isEmpty());
            assertEquals(List.of(new FakeGuessMap.Call("boost", Level.PROVINCE, "Sindh", 0.6, List.of())),
                    map.calls());
        }

        @Test
        void noCluesFiresNothingForCluePresenceRules() {
            EngineOutcome out = run("""
                    when sign shows "LESCO" then boost city Lahore by 0.9
                    when scene is private_house then refuse
                    when match age > 3 years then lower match by 0.5
                    """, List.of());
            assertFalse(out.refused());
            assertTrue(out.fired().isEmpty());
            assertTrue(map.calls().isEmpty());
        }

        @Test
        void noCluesMeansFewerThanTwoTypesAgree() {
            // zero evidence types agree, and 0 < 2, so the "don't name a city" rule holds
            EngineOutcome out = run("when agreeing evidence < 2 at city then stop at province", List.of());
            assertEquals(Optional.of(Level.PROVINCE), out.stopAt());
        }
    }

    @Nested
    class Refuse {
        private static final String RULES = """
                when sign shows "LESCO" then boost city Lahore by 0.9
                when scene shows "canal" then restrict route to "M-2"
                when scene shows "canal" then stop at city
                when scene is private_house then refuse
                """;

        @Test
        void refuseLeavesTheMapUntouched() {
            Clue privateHouse = clue(EvidenceType.LOOK, ClueKind.SCENE_KIND, "private_house", 0.9);
            Clue canal = clue(EvidenceType.LOOK, ClueKind.SCENE_TAG, "canal", 0.9);
            Clue lahore = placeClue(EvidenceType.LOOK, "Lahore", Level.CITY, 0.8);
            EngineOutcome out = run(RULES, List.of(sign("LESCO"), privateHouse, canal, lahore));
            assertTrue(out.refused());
            assertTrue(map.calls().isEmpty(), () -> "map was touched: " + map.calls());
            assertEquals(Optional.empty(), out.stopAt());
            assertTrue(out.allowedRoutes().isEmpty());
            assertEquals(1, out.fired().size());
            assertEquals(4, out.fired().get(0).rule().line());
        }

        @Test
        void noRefuseWhenConditionIsFalse() {
            EngineOutcome out = run(RULES,
                    List.of(sign("LESCO"), clue(EvidenceType.LOOK, ClueKind.SCENE_KIND, "street", 0.9)));
            assertFalse(out.refused());
            assertEquals(0.9, boostFor("Lahore"), EPS);
        }
    }

    @Nested
    class SignShows {
        @Test
        void exactTextMatches() {
            assertTrue(fires("sign shows \"LESCO\"", sign("LESCO")));
        }

        @Test
        void caseIsIgnored() {
            assertTrue(fires("sign shows \"lesco\"", sign("LESCO")));
            assertTrue(fires("sign shows \"LESCO\"", sign("Lesco")));
        }

        @Test
        void textInsideLongerSignMatches() {
            assertTrue(fires("sign shows \"LESCO\"", sign("LESCO Gulberg Division Office")));
        }

        @Test
        void wholeWordMatchesAtTheStartMiddleAndEnd() {
            assertTrue(fires("sign shows \"لیہ\"", sign("لیہ سیشن ہاؤس")));
            assertTrue(fires("sign shows \"لیہ\"", sign("ضلع لیہ پنجاب")));
            assertTrue(fires("sign shows \"لیہ\"", sign("سیشن ہاؤس لیہ")));
            assertTrue(fires("sign shows \"M-2\"", sign("(M-2)")));
        }

        @Test
        void textInsideAWordDoesNotMatch() {
            assertFalse(fires("sign shows \"کیل\"", sign("ملک شکیل اعوان"))); // Kel in Shakeel
            assertFalse(fires("sign shows \"للہ\"", sign("اللہ تبارک")));      // Lilla in Allah
            assertFalse(fires("sign shows \"CDA\"", sign("ACDA")));
            assertFalse(fires("sign shows \"M-2\"", sign("M-25")));
        }

        @Test
        void aLaterWholeWordStillMatches() {
            assertTrue(fires("sign shows \"کیل\"", sign("شکیل ہوٹل کیل")));
        }

        @Test
        void vowelMarksBelongToTheWord() {
            assertFalse(fires("sign shows \"کیل\"", sign("کیلَ")));
        }

        @Test
        void surroundingSpacesAreIgnored() {
            assertTrue(fires("sign shows \" LESCO \"", sign("  LESCO  ")));
        }

        @Test
        void differentTextDoesNotMatch() {
            assertFalse(fires("sign shows \"LESCO\"", sign("IESCO")));
        }

        @Test
        void otherClueKindsDoNotCount() {
            assertFalse(fires("sign shows \"LESCO\"", clue(EvidenceType.LOOK, ClueKind.SCENE_TAG, "LESCO", 0.9)));
        }
    }

    @Nested
    class SignMatches {
        @Test
        void patternFoundInsideSign() {
            assertTrue(fires("sign matches pattern \"[A-I]-[0-9]+\"", sign("Street 5, G-9/4")));
        }

        @Test
        void caseIsIgnored() {
            assertTrue(fires("sign matches pattern \"[A-I]-[0-9]+\"", sign("street 5, g-9/4")));
        }

        @Test
        void noMatchIsFalse() {
            assertFalse(fires("sign matches pattern \"[A-I]-[0-9]+\"", sign("Model Town")));
        }

        @Test
        void otherClueKindsDoNotCount() {
            assertFalse(fires("sign matches pattern \"[A-I]-[0-9]+\"",
                    clue(EvidenceType.LOOK, ClueKind.SCENE_TAG, "G-9", 0.9)));
        }
    }

    @Nested
    class SignHasCode {
        @Test
        void equalCodeMatches() {
            assertTrue(fires("sign has code \"042\"", clue(EvidenceType.TEXT, ClueKind.PHONE_CODE, "042", 0.8)));
        }

        @Test
        void surroundingSpacesAreIgnored() {
            assertTrue(fires("sign has code \"042\"", clue(EvidenceType.TEXT, ClueKind.PHONE_CODE, " 042 ", 0.8)));
        }

        @Test
        void longerCodeDoesNotMatch() {
            assertFalse(fires("sign has code \"042\"", clue(EvidenceType.TEXT, ClueKind.PHONE_CODE, "0423", 0.8)));
        }

        @Test
        void codeInSignTextDoesNotCount() {
            assertFalse(fires("sign has code \"042\"", sign("042")));
        }
    }

    @Nested
    class ScriptIs {
        @Test
        void sameScriptAnyCaseMatches() {
            assertTrue(fires("script is Sindhi", clue(EvidenceType.TEXT, ClueKind.SCRIPT, "sindhi", 0.8)));
        }

        @Test
        void otherScriptDoesNotMatch() {
            assertFalse(fires("script is Sindhi", clue(EvidenceType.TEXT, ClueKind.SCRIPT, "Urdu", 0.8)));
        }
    }

    @Nested
    class LandmarkIs {
        @Test
        void sameLandmarkAnyCaseMatches() {
            assertTrue(fires("landmark is \"Faisal Mosque\"",
                    clue(EvidenceType.LOOK, ClueKind.LANDMARK, " faisal mosque ", 0.9)));
        }

        @Test
        void otherLandmarkDoesNotMatch() {
            assertFalse(fires("landmark is \"Faisal Mosque\"",
                    clue(EvidenceType.LOOK, ClueKind.LANDMARK, "Badshahi Mosque", 0.9)));
        }
    }

    @Nested
    class SceneShows {
        @Test
        void sameTagAnyCaseMatches() {
            assertTrue(fires("scene shows \"canal\"", clue(EvidenceType.LOOK, ClueKind.SCENE_TAG, "Canal", 0.7)));
        }

        @Test
        void tagMustBeEqualNotJustContained() {
            assertFalse(fires("scene shows \"canal\"",
                    clue(EvidenceType.LOOK, ClueKind.SCENE_TAG, "canal bank", 0.7)));
        }
    }

    @Nested
    class SceneIs {
        @Test
        void sameKindMatches() {
            assertTrue(fires("scene is private_house",
                    clue(EvidenceType.LOOK, ClueKind.SCENE_KIND, "PRIVATE_HOUSE", 0.6)));
        }

        @Test
        void otherKindDoesNotMatch() {
            assertFalse(fires("scene is private_house", clue(EvidenceType.LOOK, ClueKind.SCENE_KIND, "street", 0.6)));
        }
    }

    @Nested
    class MatchAgeOver {
        @Test
        void olderThanLimitMatches() {
            assertTrue(fires("match age > 3 years", mapMatch("Lahore", 0.6, OptionalDouble.of(3.5))));
        }

        @Test
        void exactlyAtLimitDoesNotMatch() {
            assertFalse(fires("match age > 3 years", mapMatch("Lahore", 0.6, OptionalDouble.of(3.0))));
        }

        @Test
        void unknownAgeDoesNotMatch() {
            assertFalse(fires("match age > 3 years", mapMatch("Lahore", 0.6, OptionalDouble.empty())));
        }

        @Test
        void ageOnOtherClueKindsDoesNotCount() {
            Clue oldSign = new Clue(EvidenceType.TEXT, ClueKind.SIGN_TEXT, "LESCO", Optional.empty(),
                    Optional.empty(), 0.9, OptionalDouble.of(10));
            assertFalse(fires("match age > 3 years", oldSign));
        }
    }

    @Nested
    class CluesDisagree {
        @Test
        void strongCluesInDifferentProvincesDisagree() {
            assertTrue(fires("strong clues disagree at province",
                    placeClue(EvidenceType.TEXT, "Lahore", Level.CITY, 0.9),
                    placeClue(EvidenceType.LOOK, "Karachi", Level.CITY, 0.8)));
        }

        @Test
        void cityAndItsOwnProvinceAgree() {
            assertFalse(fires("strong clues disagree at province",
                    placeClue(EvidenceType.TEXT, "Lahore", Level.CITY, 0.9),
                    placeClue(EvidenceType.LOOK, "Punjab", Level.PROVINCE, 0.8)));
        }

        @Test
        void justBelowStrongDoesNotCount() {
            assertFalse(fires("strong clues disagree at province",
                    placeClue(EvidenceType.TEXT, "Lahore", Level.CITY, 0.9),
                    placeClue(EvidenceType.LOOK, "Karachi", Level.CITY, 0.69)));
        }

        @Test
        void exactlyStrongCounts() {
            assertTrue(fires("strong clues disagree at province",
                    placeClue(EvidenceType.TEXT, "Lahore", Level.CITY, 0.9),
                    placeClue(EvidenceType.LOOK, "Karachi", Level.CITY, 0.7)));
        }

        @Test
        void differentCitiesInSameProvinceDisagreeAtCityOnly() {
            Clue lahore = placeClue(EvidenceType.TEXT, "Lahore", Level.CITY, 0.9);
            Clue pindi = placeClue(EvidenceType.LOOK, "Rawalpindi", Level.CITY, 0.9);
            assertTrue(fires("strong clues disagree at city", lahore, pindi));
            assertFalse(fires("strong clues disagree at province", lahore, pindi));
        }

        @Test
        void oneStrongClueCannotDisagree() {
            assertFalse(fires("strong clues disagree at province",
                    placeClue(EvidenceType.TEXT, "Lahore", Level.CITY, 0.95)));
        }
    }

    @Nested
    class AgreeingEvidenceBelow {
        @Test
        void twoTypesOnSameCityIsNotBelowTwo() {
            assertFalse(fires("agreeing evidence < 2 at city",
                    placeClue(EvidenceType.TEXT, "Lahore", Level.CITY, 0.9),
                    placeClue(EvidenceType.LOOK, "Lahore", Level.CITY, 0.6)));
        }

        @Test
        void typesOnDifferentCitiesIsBelowTwo() {
            assertTrue(fires("agreeing evidence < 2 at city",
                    placeClue(EvidenceType.TEXT, "Lahore", Level.CITY, 0.9),
                    placeClue(EvidenceType.LOOK, "Karachi", Level.CITY, 0.9)));
        }

        @Test
        void exactlyHalfStrengthStillVotes() {
            assertFalse(fires("agreeing evidence < 2 at city",
                    placeClue(EvidenceType.TEXT, "Lahore", Level.CITY, 0.9),
                    placeClue(EvidenceType.MAP, "Lahore", Level.CITY, 0.5)));
        }

        @Test
        void justBelowHalfDoesNotVote() {
            assertTrue(fires("agreeing evidence < 2 at city",
                    placeClue(EvidenceType.TEXT, "Lahore", Level.CITY, 0.9),
                    placeClue(EvidenceType.MAP, "Lahore", Level.CITY, 0.49)));
        }

        @Test
        void onlyTheStrongestClueOfEachTypeVotes() {
            assertTrue(fires("agreeing evidence < 2 at city",
                    placeClue(EvidenceType.TEXT, "Lahore", Level.CITY, 0.9),
                    placeClue(EvidenceType.TEXT, "Karachi", Level.CITY, 0.6),
                    placeClue(EvidenceType.LOOK, "Karachi", Level.CITY, 0.8)));
        }

        @Test
        void provinceClueVotesAtProvinceButNotAtCity() {
            Clue punjab = placeClue(EvidenceType.TEXT, "Punjab", Level.PROVINCE, 0.9);
            Clue lahore = placeClue(EvidenceType.LOOK, "Lahore", Level.CITY, 0.9);
            assertTrue(fires("agreeing evidence < 2 at city", punjab, lahore));
            assertFalse(fires("agreeing evidence < 2 at province", punjab, lahore));
        }

        @Test
        void threeAgreeingTypesIsNotBelowThree() {
            assertFalse(fires("agreeing evidence < 3 at province",
                    placeClue(EvidenceType.TEXT, "Lahore", Level.CITY, 0.9),
                    placeClue(EvidenceType.LOOK, "Punjab", Level.PROVINCE, 0.7),
                    mapMatch("Lahore", 0.6, OptionalDouble.empty())));
        }
    }

    @Nested
    class AndConditions {
        private static final String RULE =
                "when sign shows \"LESCO\" and sign has code \"042\" then boost city Lahore by 0.9";

        @Test
        void firesWhenEveryConditionHolds() {
            EngineOutcome out = run(RULE,
                    List.of(sign("LESCO"), clue(EvidenceType.TEXT, ClueKind.PHONE_CODE, "042", 0.8)));
            assertEquals(1, out.fired().size());
            assertEquals(0.9, boostFor("Lahore"), EPS);
        }

        @Test
        void doesNotFireWhenOneConditionFails() {
            EngineOutcome out = run(RULE,
                    List.of(sign("LESCO"), clue(EvidenceType.TEXT, ClueKind.PHONE_CODE, "021", 0.8)));
            assertTrue(out.fired().isEmpty());
            assertTrue(map.calls().isEmpty());
        }
    }

    @Nested
    class ClueContributions {
        @Test
        void clueWithPlaceBoostsItsPlace() {
            run("", List.of(placeClue(EvidenceType.LOOK, "Karachi", Level.CITY, 0.7)));
            assertEquals(List.of(new FakeGuessMap.Call("boost", Level.CITY, "Karachi", 0.7, List.of())),
                    map.calls());
        }

        @Test
        void clueWithoutPlaceAddsNothing() {
            run("", List.of(sign("LESCO")));
            assertTrue(map.calls().isEmpty());
        }

        @Test
        void zeroStrengthClueIsSkipped() {
            run("", List.of(placeClue(EvidenceType.LOOK, "Karachi", Level.CITY, 0.0)));
            assertTrue(map.calls().isEmpty());
        }

        @Test
        void fullStrengthIsCappedAt099() {
            run("", List.of(placeClue(EvidenceType.LOOK, "Karachi", Level.CITY, 1.0)));
            assertEquals(0.99, boostFor("Karachi"), EPS);
        }

        @Test
        void justAboveCapIsCapped() {
            run("", List.of(placeClue(EvidenceType.LOOK, "Karachi", Level.CITY, 0.995)));
            assertEquals(0.99, boostFor("Karachi"), EPS);
        }

        @Test
        void exactlyAtCapIsKept() {
            run("", List.of(placeClue(EvidenceType.LOOK, "Karachi", Level.CITY, 0.99)));
            assertEquals(0.99, boostFor("Karachi"), EPS);
        }

        @Test
        void clueWithUnknownPlaceGivesWarning() {
            EngineOutcome out = run("", List.of(placeClue(EvidenceType.LOOK, "Atlantis", Level.CITY, 0.7)));
            assertTrue(map.calls().isEmpty());
            assertEquals(1, out.warnings().size());
            assertTrue(out.warnings().get(0).contains("Atlantis"));
        }

        @Test
        void clueAtRouteLevelGivesWarning() {
            EngineOutcome out = run("", List.of(placeClue(EvidenceType.MAP, "M-2", Level.ROUTE, 0.7)));
            assertTrue(map.calls().isEmpty());
            assertEquals(1, out.warnings().size());
        }
    }

    @Nested
    class BoostAndRestrict {
        @Test
        void boostReachesTheMap() {
            EngineOutcome out = run("when sign shows \"Sindh Police\" then boost province Sindh by 0.7",
                    List.of(sign("Sindh Police")));
            assertEquals(List.of(new FakeGuessMap.Call("boost", Level.PROVINCE, "Sindh", 0.7, List.of())),
                    map.calls());
            assertEquals(1, out.fired().size());
        }

        @Test
        void restrictReachesTheMap() {
            run("when sign shows \"SSGC\" then restrict province to Sindh, Balochistan", List.of(sign("SSGC")));
            assertEquals(List.of(new FakeGuessMap.Call("restrict", Level.PROVINCE, null, 0.0,
                    List.of("Sindh", "Balochistan"))), map.calls());
            assertEquals(0.0, map.score(Level.PROVINCE, "Punjab"), EPS);
        }

        @Test
        void routeRestrictionIsRecordedButMapUntouched() {
            EngineOutcome out = run("when sign shows \"M-2\" then restrict route to \"M-2\"",
                    List.of(sign("M-2 Motorway")));
            assertEquals(Set.of("M-2"), out.allowedRoutes());
            assertTrue(map.calls().isEmpty());
            assertEquals(1, out.fired().size());
        }

        @Test
        void severalRouteRestrictionsAreCombined() {
            EngineOutcome out = run("""
                    when sign shows "M-2" then restrict route to "M-2"
                    when sign shows "N-5" then restrict route to "N-5", "M-2"
                    """, List.of(sign("M-2 / N-5 interchange")));
            assertEquals(Set.of("M-2", "N-5"), out.allowedRoutes());
        }

        @Test
        void noRouteRuleMeansNoRestriction() {
            EngineOutcome out = run("when sign shows \"LESCO\" then boost city Lahore by 0.9", List.of(sign("LESCO")));
            assertTrue(out.allowedRoutes().isEmpty());
        }

        @Test
        void boostAtRouteLevelIsSkippedWithWarning() {
            EngineOutcome out = run("when sign shows \"M-2\" then boost route \"M-2\" by 0.9", List.of(sign("M-2")));
            assertTrue(map.calls().isEmpty());
            assertTrue(out.fired().isEmpty());
            assertEquals(1, out.warnings().size());
        }
    }

    @Nested
    class Stop {
        @Test
        void noStopRuleMeansNoLimit() {
            EngineOutcome out = run("when sign shows \"LESCO\" then boost city Lahore by 0.9", List.of(sign("LESCO")));
            assertEquals(Optional.empty(), out.stopAt());
        }

        @Test
        void oneStopRuleSetsTheLevel() {
            EngineOutcome out = run("when sign shows \"LESCO\" then stop at city", List.of(sign("LESCO")));
            assertEquals(Optional.of(Level.CITY), out.stopAt());
            assertTrue(map.calls().isEmpty());
        }

        @Test
        void shallowestLevelWins() {
            EngineOutcome out = run("""
                    when sign shows "LESCO" then stop at area
                    when sign shows "LESCO" then stop at province
                    when sign shows "LESCO" then stop at city
                    """, List.of(sign("LESCO")));
            assertEquals(Optional.of(Level.PROVINCE), out.stopAt());
            assertEquals(3, out.fired().size());
        }

        @Test
        void stopRuleThatDoesNotFireIsIgnored() {
            EngineOutcome out = run("""
                    when sign shows "LESCO" then stop at city
                    when sign shows "KESC" then stop at province
                    """, List.of(sign("LESCO")));
            assertEquals(Optional.of(Level.CITY), out.stopAt());
        }
    }

    @Nested
    class Lower {
        @Test
        void matchAgeLowersOnlyOldMatches() {
            Clue old = mapMatch("Lahore", 0.8, OptionalDouble.of(5));
            Clue fresh = mapMatch("Karachi", 0.8, OptionalDouble.of(1));
            Clue noAge = mapMatch("Islamabad", 0.8, OptionalDouble.empty());
            run("when match age > 3 years then lower match by 0.5", List.of(old, fresh, noAge));
            assertEquals(0.4, boostFor("Lahore"), EPS);
            assertEquals(0.8, boostFor("Karachi"), EPS);
            assertEquals(0.8, boostFor("Islamabad"), EPS);
        }

        @Test
        void lowerWithoutAgeConditionLowersEveryMatch() {
            Clue old = mapMatch("Lahore", 0.8, OptionalDouble.of(5));
            Clue noAge = mapMatch("Karachi", 0.6, OptionalDouble.empty());
            Clue look = placeClue(EvidenceType.LOOK, "Islamabad", Level.CITY, 0.8);
            Clue street = clue(EvidenceType.LOOK, ClueKind.SCENE_KIND, "street", 0.9);
            run("when scene is street then lower match by 0.5", List.of(old, noAge, look, street));
            assertEquals(0.4, boostFor("Lahore"), EPS);
            assertEquals(0.3, boostFor("Karachi"), EPS);
            assertEquals(0.8, boostFor("Islamabad"), EPS); // not a map match, so not lowered
        }

        @Test
        void twoLowerRulesMultiply() {
            Clue old = mapMatch("Lahore", 0.8, OptionalDouble.of(5));
            Clue street = clue(EvidenceType.LOOK, ClueKind.SCENE_KIND, "street", 0.9);
            run("""
                    when match age > 3 years then lower match by 0.5
                    when scene is street then lower match by 0.25
                    """, List.of(old, street));
            assertEquals(0.8 * 0.5 * 0.75, boostFor("Lahore"), EPS);
        }

        @Test
        void disagreeingStrongCluesAreLowered() {
            Clue lahore = placeClue(EvidenceType.TEXT, "Lahore", Level.CITY, 0.9);
            Clue karachi = placeClue(EvidenceType.LOOK, "Karachi", Level.CITY, 0.8);
            Clue weak = placeClue(EvidenceType.MAP, "Islamabad", Level.CITY, 0.6);
            run("when strong clues disagree at province then lower disagreeing clues by 0.3",
                    List.of(lahore, karachi, weak));
            assertEquals(0.63, boostFor("Lahore"), EPS);
            assertEquals(0.56, boostFor("Karachi"), EPS);
            assertEquals(0.6, boostFor("Islamabad"), EPS); // weak clue is not part of the disagreement
        }

        @Test
        void agreeingStrongCluesAreNotLowered() {
            Clue lahore = placeClue(EvidenceType.TEXT, "Lahore", Level.CITY, 0.9);
            Clue punjab = placeClue(EvidenceType.LOOK, "Punjab", Level.PROVINCE, 0.8);
            Clue street = clue(EvidenceType.LOOK, ClueKind.SCENE_KIND, "street", 0.9);
            // no "disagree" condition, so the level is province; both are in Punjab
            run("when scene is street then lower disagreeing clues by 0.5", List.of(lahore, punjab, street));
            assertEquals(0.9, boostFor("Lahore"), EPS);
            assertEquals(0.8, boostFor("Punjab"), EPS);
        }

        @Test
        void disagreeingDefaultsToProvinceLevel() {
            Clue lahore = placeClue(EvidenceType.TEXT, "Lahore", Level.CITY, 0.9);
            Clue islamabad = placeClue(EvidenceType.LOOK, "Islamabad", Level.CITY, 0.8);
            Clue street = clue(EvidenceType.LOOK, ClueKind.SCENE_KIND, "street", 0.9);
            run("when scene is street then lower disagreeing clues by 0.5", List.of(lahore, islamabad, street));
            assertEquals(0.45, boostFor("Lahore"), EPS);
            assertEquals(0.4, boostFor("Islamabad"), EPS);
        }

        @Test
        void loweredContributionsReachTheMapBeforeRuleBoosts() {
            Clue old = mapMatch("Lahore", 0.8, OptionalDouble.of(5));
            run("""
                    when sign shows "LESCO" then boost city Lahore by 0.9
                    when match age > 3 years then lower match by 0.5
                    """, List.of(sign("LESCO"), old));
            List<FakeGuessMap.Call> boosts = map.boosts();
            assertEquals(2, boosts.size());
            assertEquals(0.4, boosts.get(0).strength(), EPS); // lowered clue contribution first
            assertEquals(0.9, boosts.get(1).strength(), EPS); // then the rule's boost
        }

        @Test
        void laterRulesSeeTheLoweredStrengths() {
            Clue text = placeClue(EvidenceType.TEXT, "Lahore", Level.CITY, 0.9);
            Clue old = mapMatch("Lahore", 0.8, OptionalDouble.of(5));
            // before lowering, TEXT and MAP agree on Lahore; after, the map match is 0.4 and can't vote
            EngineOutcome out = run("""
                    when agreeing evidence < 2 at city then stop at province
                    when match age > 3 years then lower match by 0.5
                    """, List.of(text, old));
            assertEquals(Optional.of(Level.PROVINCE), out.stopAt());
        }
    }

    @Nested
    class UnknownPlaces {
        @Test
        void boostOfUnknownPlaceIsSkippedWithWarning() {
            EngineOutcome out = run("""
                    when sign shows "LESCO" then boost city Atlantis by 0.9
                    when sign shows "LESCO" then boost city Lahore by 0.9
                    """, List.of(sign("LESCO")));
            assertEquals(1, out.warnings().size());
            assertTrue(out.warnings().get(0).contains("Atlantis"));
            assertTrue(out.warnings().get(0).contains("line 1"));
            assertEquals(1, out.fired().size());
            assertEquals(0.9, boostFor("Lahore"), EPS);
        }

        @Test
        void restrictWithOneUnknownPlaceIsSkippedWithWarning() {
            EngineOutcome out = run("when sign shows \"SSGC\" then restrict province to Sindh, Narnia",
                    List.of(sign("SSGC")));
            assertTrue(map.calls().isEmpty());
            assertEquals(1, out.warnings().size());
            assertTrue(out.warnings().get(0).contains("Narnia"));
        }

        @Test
        void boostOfPlaceAtTheWrongLevelIsSkippedWithWarning() {
            EngineOutcome out = run("when sign shows \"LESCO\" then boost city Punjab by 0.9", List.of(sign("LESCO")));
            assertTrue(map.calls().isEmpty());
            assertTrue(out.fired().isEmpty());
            assertEquals(1, out.warnings().size());
            assertTrue(out.warnings().get(0).contains("Punjab"));
        }

        @Test
        void restrictWithAPlaceAtTheWrongLevelIsSkippedWithWarning() {
            EngineOutcome out = run("when sign shows \"SSGC\" then restrict city to Karachi, Sindh",
                    List.of(sign("SSGC")));
            assertTrue(map.calls().isEmpty());
            assertEquals(1, out.warnings().size());
            assertTrue(out.warnings().get(0).contains("Sindh"));
        }

        @Test
        void clueWithPlaceAtTheWrongLevelGivesWarning() {
            EngineOutcome out = run("", List.of(placeClue(EvidenceType.LOOK, "Lahore", Level.PROVINCE, 0.7)));
            assertTrue(map.calls().isEmpty());
            assertEquals(1, out.warnings().size());
        }

        @Test
        void realMapNeverSeesAWrongLevelPlace() {
            // ScoredGuessMap throws for a wrong-level place; the engine must catch it first
            ScoredGuessMap real = new ScoredGuessMap(places);
            EngineOutcome out = engine.apply(rules("when sign shows \"LESCO\" then boost province Lahore by 0.9"),
                    List.of(sign("LESCO"), placeClue(EvidenceType.TEXT, "Punjab", Level.CITY, 0.8)), real, places);
            assertEquals(2, out.warnings().size());
        }
    }

    @Nested
    class InputsUnchanged {
        @Test
        void listsAndCluesAreNotModified() {
            List<Rule> rules = new ArrayList<>(rules("""
                    when match age > 3 years then lower match by 0.5
                    when sign shows "LESCO" then boost city Lahore by 0.9
                    """));
            Clue old = mapMatch("Lahore", 0.8, OptionalDouble.of(5));
            List<Clue> clues = new ArrayList<>(List.of(sign("LESCO"), old));
            List<Rule> rulesBefore = List.copyOf(rules);
            List<Clue> cluesBefore = List.copyOf(clues);

            engine.apply(rules, clues, map, places);

            assertEquals(rulesBefore, rules);
            assertEquals(cluesBefore, clues);
            assertEquals(0.8, clues.get(1).strength(), EPS);
        }

        @Test
        void unmodifiableInputsAreAccepted() {
            EngineOutcome out = engine.apply(List.copyOf(rules("when sign shows \"LESCO\" then stop at city")),
                    List.of(sign("LESCO")), map, places);
            assertEquals(Optional.of(Level.CITY), out.stopAt());
        }
    }

    @Nested
    class Explanations {
        @Test
        void boostExplanationMatchesReportFormat() {
            EngineOutcome out = run("""
                    # comment line

                    when sign shows "LESCO" then boost city Lahore by 0.9
                    """, List.of(sign("LESCO")));
            assertEquals("line 3: sign shows LESCO -> boost city Lahore by 0.9", out.fired().get(0).explanation());
        }

        @Test
        void severalConditionsAndRestrictAreSpelledOut() {
            EngineOutcome out = run(
                    "when sign shows \"SSGC\" and script is Sindhi then restrict province to Sindh, Balochistan",
                    List.of(sign("SSGC"), clue(EvidenceType.TEXT, ClueKind.SCRIPT, "Sindhi", 0.8)));
            assertEquals("line 1: sign shows SSGC and script is Sindhi -> restrict province to Sindh, Balochistan",
                    out.fired().get(0).explanation());
        }

        @Test
        void everyFiredRuleStartsWithItsLineNumber() {
            EngineOutcome out = run("""
                    when match age > 3 years then lower match by 0.5
                    when strong clues disagree at province then lower disagreeing clues by 0.3
                    when agreeing evidence < 2 at city then stop at province
                    when scene shows "canal" then restrict route to "M-2"
                    """, List.of(mapMatch("Lahore", 0.8, OptionalDouble.of(5)),
                    placeClue(EvidenceType.TEXT, "Karachi", Level.CITY, 0.9),
                    clue(EvidenceType.LOOK, ClueKind.SCENE_TAG, "canal", 0.8)));
            assertEquals(4, out.fired().size());
            for (FiredRule f : out.fired()) {
                assertTrue(f.explanation().startsWith("line " + f.rule().line() + ": "), f.explanation());
            }
        }
    }

    @Nested
    class SupportTrail {
        @Test
        void placedClueWithNoSignIsSupportWithNoSigns() {
            EngineOutcome out = run("", List.of(placeClue(EvidenceType.LOOK, "Lahore", Level.CITY, 0.7)));
            assertEquals(List.of(new Support(Level.CITY, "Lahore", 0.7, Set.of())), out.support());
        }

        @Test
        void mapMatchIsSupportFromItsSign() {
            EngineOutcome out = run("", List.of(mapMatch("Lahore", 0.8, OptionalDouble.empty())));
            assertEquals(List.of(new Support(Level.CITY, "Lahore", 0.8, Set.of("sign in Lahore"))), out.support());
        }

        @Test
        void clueSupportIsCappedLikeTheBoost() {
            EngineOutcome out = run("", List.of(placeClue(EvidenceType.LOOK, "Lahore", Level.CITY, 1.0)));
            assertEquals(RuleEngine.MAX_STRENGTH, out.support().get(0).strength());
        }

        @Test
        void loweredClueSupportsWithItsLoweredStrength() {
            EngineOutcome out = run("when match age > 3 years then lower match by 0.5",
                    List.of(mapMatch("Lahore", 0.8, OptionalDouble.of(4))));
            assertEquals(0.4, out.support().get(0).strength(), EPS);
        }

        @Test
        void zeroStrengthAndUnknownPlacesGiveNoSupport() {
            EngineOutcome out = run("", List.of(placeClue(EvidenceType.LOOK, "Lahore", Level.CITY, 0.0),
                    placeClue(EvidenceType.LOOK, "Atlantis", Level.CITY, 0.9)));
            assertEquals(List.of(), out.support());
        }

        @Test
        void ruleBoostIsSupportFromTheSignThatMatched() {
            EngineOutcome out = run("when sign shows \"LESCO\" then boost city Lahore by 0.9",
                    List.of(fromSign(ClueKind.SIGN_TEXT, "LESCO Office", "LESCO Office")));
            assertEquals(List.of(new Support(Level.CITY, "Lahore", 0.9, Set.of("LESCO Office"))), out.support());
            assertEquals("line 1: sign shows LESCO -> boost city Lahore by 0.9 (from sign \"LESCO Office\")",
                    out.fired().get(0).explanation());
        }

        @Test
        void originalTextOfASignTracesToTheSign() {
            EngineOutcome out = run("when sign shows \"ملتان\" then boost city Lahore by 0.6",
                    List.of(fromSign(ClueKind.SIGN_TEXT, "ملتان سویٹس", "Multan Sweets")));
            assertEquals(Set.of("Multan Sweets"), out.support().get(0).signs());
        }

        @Test
        void twoSignsMatchingOneRuleAreBothBehindIt() {
            EngineOutcome out = run("when sign matches pattern \"lahore\" then boost city Lahore by 0.6",
                    List.of(fromSign(ClueKind.SIGN_TEXT, "Lahore Hotel", "Lahore Hotel"),
                            fromSign(ClueKind.SIGN_TEXT, "Lahore Bakers", "Lahore Bakers"),
                            fromSign(ClueKind.SIGN_TEXT, "Gourmet", "Gourmet")));
            assertEquals(Set.of("Lahore Hotel", "Lahore Bakers"), out.support().get(0).signs());
            assertTrue(out.fired().get(0).explanation()
                    .endsWith("(from signs \"Lahore Hotel\", \"Lahore Bakers\")"), out.fired().get(0).explanation());
        }

        @Test
        void everyConditionAddsItsSigns() {
            EngineOutcome out = run("when sign shows \"SSGC\" and sign has code \"021\" then boost province Sindh by 0.7",
                    List.of(fromSign(ClueKind.SIGN_TEXT, "SSGC", "SSGC"),
                            fromSign(ClueKind.PHONE_CODE, "021", "021")));
            assertEquals(Set.of("SSGC", "021"), out.support().get(0).signs());
        }

        @Test
        void ruleOnAClueWithNoSignHasNoSigns() {
            EngineOutcome out = run("when sign shows \"LESCO\" then boost city Lahore by 0.9", List.of(sign("LESCO")));
            assertEquals(List.of(new Support(Level.CITY, "Lahore", 0.9, Set.of())), out.support());
        }

        @Test
        void restrictIsNotSupport() {
            EngineOutcome out = run("when sign shows \"SSGC\" then restrict province to Sindh, Balochistan",
                    List.of(fromSign(ClueKind.SIGN_TEXT, "SSGC", "SSGC")));
            assertEquals(List.of(), out.support());
            assertTrue(out.fired().get(0).explanation().endsWith("(from sign \"SSGC\")"));
        }

        @Test
        void plateCityIsNeverASignForARule() {
            EngineOutcome out = run("when sign shows \"Lahore\" then boost city Lahore by 0.6",
                    List.of(clue(EvidenceType.TEXT, ClueKind.PLATE_CITY, "Lahore", 0.3)));
            assertEquals(List.of(), out.fired());
            assertEquals(List.of(), out.support());
        }

        @Test
        void refusedHasNoSupport() {
            EngineOutcome out = run("when scene is private_house then refuse",
                    List.of(clue(EvidenceType.LOOK, ClueKind.SCENE_KIND, "private_house", 0.9),
                            placeClue(EvidenceType.LOOK, "Lahore", Level.CITY, 0.9)));
            assertEquals(List.of(), out.support());
        }
    }

    @Nested
    class FiredRuleTexts {
        @Test
        void boostRuleRecordsTheSignThatFiredIt() {
            EngineOutcome out = run("when sign shows \"Gourmet\" then boost city Lahore by 0.6",
                    List.of(sign("Gourmet Bakers"), sign("Malik Shakeel Ahmed")));
            assertEquals(Set.of("Gourmet Bakers"), out.fired().get(0).texts());
        }

        @Test
        void textOfASignWithASourceIsTheSign() {
            EngineOutcome out = run("when sign shows \"ملتان\" then boost city Lahore by 0.6",
                    List.of(fromSign(ClueKind.SIGN_TEXT, "ملتان سویٹس", "Multan Sweets")));
            assertEquals(Set.of("Multan Sweets"), out.fired().get(0).texts());
        }

        @Test
        void restrictAndStopRulesRecordTheirSignsToo() {
            EngineOutcome out = run("""
                    when sign shows "SSGC" then restrict province to Sindh, Balochistan
                    when sign shows "M-2" then stop at city
                    """, List.of(sign("SSGC Office"), sign("M-2 Motorway")));
            assertEquals(Set.of("SSGC Office"), out.fired().get(0).texts());
            assertEquals(Set.of("M-2 Motorway"), out.fired().get(1).texts());
        }

        @Test
        void ruleAboutTheCluesAsAWholeHasNoTexts() {
            EngineOutcome out = run("when strong clues disagree at province then stop at province",
                    List.of(placeClue(EvidenceType.TEXT, "Lahore", Level.CITY, 0.9),
                            placeClue(EvidenceType.LOOK, "Karachi", Level.CITY, 0.9)));
            assertEquals(Set.of(), out.fired().get(0).texts());
        }
    }

    @Nested
    class PlaceNamesFile {
        private List<Rule> placeNames() throws IOException {
            ParseResult parsed = RuleFileParser.parse(Path.of("rules", "place-names.rules"));
            assertFalse(parsed.hasErrors());
            return parsed.rules();
        }

        @Test
        void lahorePlateCityFiresNoRule() throws IOException {
            Clue plate = clue(EvidenceType.TEXT, ClueKind.PLATE_CITY, "Lahore", 0.3);
            EngineOutcome out = engine.apply(placeNames(), List.of(plate), map, places);
            assertEquals(List.of(), out.fired());
            assertEquals(List.of(), out.warnings());
            assertEquals(List.of(), map.calls());
        }

        @Test
        void lahoreOnASignDoesFire() throws IOException {
            EngineOutcome out = engine.apply(placeNames(), List.of(sign("Lahore")), map, places);
            assertTrue(out.fired().stream().anyMatch(f -> f.explanation().contains("boost city Lahore")),
                    () -> "fired: " + out.fired());
        }
    }

    @Nested
    class CoreRulesFile {
        /** True if the Islamabad sector rule of the real core.rules fires for this sign. */
        private boolean sectorRuleFires(String signText) throws IOException {
            List<Rule> core = RuleFileParser.parse(Path.of("rules", "core.rules")).rules();
            EngineOutcome out = engine.apply(core, List.of(sign(signText)), new FakeGuessMap(places), places);
            return out.fired().stream().anyMatch(f -> f.explanation().contains("sign matches pattern")
                    && f.explanation().contains("boost city Islamabad"));
        }

        @Test
        void sectorCodesStillPointToIslamabad() throws IOException {
            assertTrue(sectorRuleFires("Street 5, G-9/4"));
            assertTrue(sectorRuleFires("F-7 Markaz"));
            assertTrue(sectorRuleFires("street 5, g-9/4"));
            assertTrue(sectorRuleFires("Sector I-8"));
            assertTrue(sectorRuleFires("E-11"));
        }

        @Test
        void unionCouncilAndHouseNumbersAreNotSectors() throws IOException {
            // "UC-46" on a Rawalpindi election poster boosted Islamabad through its "C-46"
            assertFalse(sectorRuleFires("UC-46"));
            assertFalse(sectorRuleFires("UC 46"));
            assertFalse(sectorRuleFires("PC-1 Hotel"));
            assertFalse(sectorRuleFires("House B-123, Block 13"));
        }

        @Test
        void cdaSignAndSectorCodePointToIslamabad() throws IOException {
            ParseResult parsed = RuleFileParser.parse(Path.of("rules", "core.rules"));
            assertFalse(parsed.hasErrors());
            double ictBefore = map.score(Level.PROVINCE, "Islamabad Capital Territory");

            List<Clue> clues = List.of(
                    clue(EvidenceType.TEXT, ClueKind.SIGN_TEXT, "CDA", 0.9),
                    clue(EvidenceType.TEXT, ClueKind.SIGN_TEXT, "F-7 Markaz", 0.9),
                    clue(EvidenceType.TEXT, ClueKind.SCRIPT, "Urdu", 0.9),
                    clue(EvidenceType.LOOK, ClueKind.SCENE_KIND, "street", 0.7));
            EngineOutcome out = engine.apply(parsed.rules(), clues, map, places);

            assertFalse(out.refused());
            assertTrue(out.warnings().isEmpty(), () -> "warnings: " + out.warnings());
            // rules fire in file order: the sector pattern, then CDA
            assertEquals(List.of(
                    new FakeGuessMap.Call("boost", Level.CITY, "Islamabad", 0.9, List.of()),
                    new FakeGuessMap.Call("boost", Level.CITY, "Islamabad", 0.8, List.of())), map.calls());
            assertTrue(map.score(Level.PROVINCE, "Islamabad Capital Territory") > ictBefore);
            // no shipped rule limits the depth: whether the city may be named is up to the vote
            assertEquals(Optional.empty(), out.stopAt());
            assertTrue(out.fired().stream().anyMatch(f -> f.explanation().contains("sign shows CDA")));
        }

        @Test
        void withTheRealGuessMapTheTopPathGoesThroughIslamabad() throws IOException {
            ParseResult parsed = RuleFileParser.parse(Path.of("rules", "core.rules"));
            assertFalse(parsed.hasErrors());
            ScoredGuessMap real = new ScoredGuessMap(places);
            List<Clue> clues = List.of(
                    clue(EvidenceType.TEXT, ClueKind.SIGN_TEXT, "CDA", 0.9),
                    clue(EvidenceType.TEXT, ClueKind.SIGN_TEXT, "F-7 Markaz", 0.8));

            EngineOutcome out = engine.apply(parsed.rules(), clues, real, places);

            assertTrue(out.warnings().isEmpty(), () -> "warnings: " + out.warnings());
            List<ScoredPlace> path = real.topPath();
            assertEquals("Islamabad Capital Territory", path.get(0).place());
            assertEquals(Level.PROVINCE, path.get(0).level());
            assertEquals(50.0 / 53, path.get(0).share(), EPS); // four provinces: x10 then x5 on ICT
            assertEquals("Islamabad", path.get(1).place());
            assertEquals(Level.CITY, path.get(1).level());
            assertEquals(1.0, path.get(1).share(), EPS); // ICT has one city
        }
    }

    /** The real constituencies.rules file. Partitions: a code on a poster | codes that only look close. */
    @Nested
    class ConstituenciesFile {
        private List<Rule> constituencies() throws IOException {
            ParseResult parsed = RuleFileParser.parse(Path.of("rules", "constituencies.rules"));
            assertFalse(parsed.hasErrors());
            return parsed.rules();
        }

        private boolean pointsToLahore(String signText) throws IOException {
            EngineOutcome out = engine.apply(constituencies(), List.of(sign(signText)), new FakeGuessMap(places), places);
            return out.fired().stream().anyMatch(f -> f.explanation().contains("boost city Lahore"));
        }

        @Test
        void na125OnAPosterPointsToLahore() throws IOException {
            assertTrue(pointsToLahore("Vote for NA-125"));
            assertTrue(pointsToLahore("NA 125"));
        }

        @Test
        void codesThatOnlyLookCloseDoNot() throws IOException {
            assertFalse(pointsToLahore("NA-1250"));
            assertFalse(pointsToLahore("NA-12"));
            assertFalse(pointsToLahore("DNA-125"));
        }
    }
}
