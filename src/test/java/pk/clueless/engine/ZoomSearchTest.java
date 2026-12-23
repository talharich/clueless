package pk.clueless.engine;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.OptionalDouble;

import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;

import pk.clueless.dsl.ParseResult;
import pk.clueless.dsl.RuleFileParser;
import pk.clueless.dsl.ast.Level;
import pk.clueless.dsl.ast.Rule;
import pk.clueless.dto.Clue;
import pk.clueless.dto.ClueKind;
import pk.clueless.dto.EvidenceType;
import pk.clueless.geo.GuessMap;
import pk.clueless.geo.ScoredGuessMap;
import pk.clueless.geo.ScoredPlace;

/**
 * Tests for the zoom search, using the real ScoredGuessMap.
 *
 * Partitions:
 *   null arguments | refuse from photo clues or from a checker clue | stop rule limits depth
 *   | which children are explored (top 2, share at least 0.3, ties by name, share after checks)
 *   | search limits on a wide tree | checker failures | repeat runs and double counting
 *   | the result's top path | the real core.rules file
 */
class ZoomSearchTest {

    private static final double EPS = 1e-9;
    private static final String REFUSE_PRIVATE = "when scene is private_house then refuse";

    private final FakePlaceTree places = new FakePlaceTree();
    private final List<ScoredGuessMap> mapsMade = new ArrayList<>();
    private final ZoomSearch search = new ZoomSearch(new RuleEngine(), places, () -> {
        ScoredGuessMap m = new ScoredGuessMap(places);
        mapsMade.add(m);
        return m;
    });

    // ---------- helpers ----------

    private static List<Rule> rules(String source) {
        ParseResult r = RuleFileParser.parse(source);
        assertFalse(r.hasErrors(), () -> "rule text has errors: " + r.errors());
        return r.rules();
    }

    private static Clue placeClue(EvidenceType type, String place, Level level, double strength) {
        return new Clue(type, ClueKind.PLACE_GUESS, place, Optional.of(place), Optional.of(level),
                strength, OptionalDouble.empty());
    }

    private static Clue look(String place, Level level, double strength) {
        return placeClue(EvidenceType.LOOK, place, level, strength);
    }

    private static Clue mapMatch(String place, Level level, double strength) {
        return new Clue(EvidenceType.MAP, ClueKind.MAP_MATCH, "match in " + place, Optional.of(place),
                Optional.of(level), strength, OptionalDouble.empty(), Optional.of("sign in " + place));
    }

    private static Clue privateHouse() {
        return new Clue(EvidenceType.LOOK, ClueKind.SCENE_KIND, "private_house", Optional.empty(), Optional.empty(),
                0.9, OptionalDouble.empty());
    }

    private static Clue textClue(ClueKind kind, String value) {
        return new Clue(EvidenceType.TEXT, kind, value, Optional.empty(), Optional.empty(), 0.9, OptionalDouble.empty());
    }

    // ---------- tests ----------

    @Nested
    class NullArguments {
        @Test
        void constructorRejectsNulls() {
            assertThrows(NullPointerException.class, () -> new ZoomSearch(null, places, () -> null));
            assertThrows(NullPointerException.class, () -> new ZoomSearch(new RuleEngine(), null, () -> null));
            assertThrows(NullPointerException.class, () -> new ZoomSearch(new RuleEngine(), places, null));
        }

        @Test
        void searchRejectsNulls() {
            FakeCandidateChecker checker = FakeCandidateChecker.empty();
            assertThrows(NullPointerException.class, () -> search.search(null, List.of(), checker));
            assertThrows(NullPointerException.class, () -> search.search(List.of(), null, checker));
            assertThrows(NullPointerException.class, () -> search.search(List.of(), List.of(), null));
        }

        @Test
        void factoryReturningNullIsRejected() {
            ZoomSearch broken = new ZoomSearch(new RuleEngine(), places, () -> null);
            assertThrows(NullPointerException.class,
                    () -> broken.search(List.of(), List.of(), FakeCandidateChecker.empty()));
        }
    }

    @Nested
    class Refuse {
        @Test
        void refusedPhotoNeverReachesTheChecker() {
            FakeCandidateChecker checker = FakeCandidateChecker.empty();
            SearchResult r = search.search(rules(REFUSE_PRIVATE),
                    List.of(privateHouse(), look("Lahore", Level.CITY, 0.9)), checker);
            assertTrue(r.refused());
            assertTrue(r.outcome().refused());
            assertEquals(List.of(), checker.calls());
            assertEquals(0, r.checkerCalls());
            assertEquals(List.of(), r.topPath());
        }

        @Test
        void refuseFromACheckerClueStopsTheSearch() {
            FakeCandidateChecker checker = new FakeCandidateChecker(Map.of("Punjab", List.of(privateHouse())));
            SearchResult r = search.search(rules(REFUSE_PRIVATE), List.of(look("Lahore", Level.CITY, 0.9)), checker);
            assertTrue(r.refused());
            assertEquals(List.of("Punjab"), checker.checkedPlaces()); // Lahore is never checked
            assertEquals(1, r.checkerCalls());
            assertEquals(1, r.steps().size());
            SearchStep step = r.steps().get(0);
            assertEquals("Punjab", step.place());
            assertEquals(Level.PROVINCE, step.level());
            assertEquals(10.0 / 13, step.share(), EPS);
            assertEquals(1, step.clueCount());
            assertEquals(List.of(), r.topPath());
        }
    }

    @Nested
    class StopRules {
        @Test
        void stopAtProvinceMeansNoCityIsChecked() {
            FakeCandidateChecker checker = FakeCandidateChecker.empty();
            SearchResult r = search.search(rules("when sign shows \"LESCO\" then stop at province"),
                    List.of(textClue(ClueKind.SIGN_TEXT, "LESCO"), look("Lahore", Level.CITY, 0.9)), checker);
            assertEquals(List.of("Punjab"), checker.checkedPlaces());
            assertEquals(Optional.of(Level.PROVINCE), r.outcome().stopAt());
        }

        @Test
        void stopAtCityMeansNoAreaIsChecked() {
            FakeCandidateChecker checker = FakeCandidateChecker.empty();
            search.search(rules("when sign shows \"LESCO\" then stop at city"),
                    List.of(textClue(ClueKind.SIGN_TEXT, "LESCO"), look("Lahore", Level.CITY, 0.9)), checker);
            assertTrue(checker.calls().stream().noneMatch(c -> c.level() == Level.AREA), checker.calls().toString());
            assertTrue(checker.checkedPlaces().contains("Lahore"));
        }

        @Test
        void stopRuleTriggeredByACheckerClueLimitsWhatFollows() {
            // the old map match the checker finds for Punjab makes the stop rule hold,
            // so Punjab's cities are never checked
            Clue oldMatch = new Clue(EvidenceType.MAP, ClueKind.MAP_MATCH, "old match", Optional.of("Punjab"),
                    Optional.of(Level.PROVINCE), 0.6, OptionalDouble.of(5), Optional.of("old sign"));
            FakeCandidateChecker checker = new FakeCandidateChecker(Map.of("Punjab", List.of(oldMatch)));
            SearchResult r = search.search(rules("when match age > 2 years then stop at province"),
                    List.of(look("Lahore", Level.CITY, 0.9)), checker);
            assertEquals(List.of("Punjab"), checker.checkedPlaces());
            assertEquals(Optional.of(Level.PROVINCE), r.outcome().stopAt());
        }

        @Test
        void withoutTheStopRuleTheSameCluesGoDeeper() {
            FakeCandidateChecker checker = FakeCandidateChecker.empty();
            search.search(rules("when match age > 2 years then stop at province"),
                    List.of(look("Lahore", Level.CITY, 0.9)), checker);
            assertTrue(checker.checkedPlaces().contains("Lahore"));
        }
    }

    @Nested
    class WhichChildren {
        @Test
        void freshMapExploresNothing() {
            // four provinces at 0.25 each, all below 0.3
            FakeCandidateChecker checker = FakeCandidateChecker.empty();
            SearchResult r = search.search(List.of(), List.of(), checker);
            assertEquals(List.of(), checker.calls());
            assertFalse(r.refused());
        }

        @Test
        void childBelowMinimumShareIsSkipped() {
            // Punjab 5/8, the other three 1/8 each
            FakeCandidateChecker checker = FakeCandidateChecker.empty();
            search.search(List.of(), List.of(look("Punjab", Level.PROVINCE, 0.8)), checker);
            assertTrue(checker.checkedPlaces().stream().noneMatch(p -> List.of("Sindh", "Balochistan",
                    "Islamabad Capital Territory", "Karachi", "Islamabad").contains(p)), checker.checkedPlaces().toString());
            assertEquals("Punjab", checker.checkedPlaces().get(0));
        }

        @Test
        void onlyTheTopTwoAreExploredAndTiesGoByName() {
            // Punjab, Sindh, Islamabad Capital Territory all at 5/16 (above 0.3): the two names
            // that sort first win, so Sindh and Karachi are never checked
            FakeCandidateChecker checker = FakeCandidateChecker.empty();
            search.search(List.of(), List.of(look("Punjab", Level.PROVINCE, 0.8), look("Sindh", Level.PROVINCE, 0.8),
                    look("Islamabad Capital Territory", Level.PROVINCE, 0.8)), checker);
            assertEquals(List.of("Islamabad Capital Territory", "Punjab",   // provinces
                    "Islamabad",                                              // inside ICT
                    "Lahore", "Rawalpindi",                                   // inside Punjab
                    "Gulberg"), checker.checkedPlaces());                     // inside Lahore
        }

        @Test
        void stepsRecordLevelShareWhenPickedAndClueCount() {
            FakeCandidateChecker checker = new FakeCandidateChecker(
                    Map.of("Punjab", List.of(mapMatch("Punjab", Level.PROVINCE, 0.5), mapMatch("Lahore", Level.CITY, 0.5))));
            SearchResult r = search.search(List.of(), List.of(look("Punjab", Level.PROVINCE, 0.8)), checker);
            SearchStep first = r.steps().get(0);
            assertEquals("Punjab", first.place());
            assertEquals(Level.PROVINCE, first.level());
            assertEquals(5.0 / 8, first.share(), EPS);
            assertEquals(2, first.clueCount());
            assertEquals(Level.CITY, r.steps().get(1).level());
            assertEquals(r.steps().size(), r.checkerCalls());
        }

        @Test
        void candidateThatDropsBelowMinimumAfterChecksIsNotEntered() {
            // Punjab and Sindh start at 5/12 each; the check on Punjab finds strong evidence,
            // so Sindh falls below 0.3 and its cities are never checked
            FakeCandidateChecker checker = new FakeCandidateChecker(
                    Map.of("Punjab", List.of(mapMatch("Punjab", Level.PROVINCE, 0.95))));
            SearchResult r = search.search(List.of(),
                    List.of(look("Punjab", Level.PROVINCE, 0.8), look("Sindh", Level.PROVINCE, 0.8)), checker);
            List<String> checked = checker.checkedPlaces();
            assertEquals(List.of("Punjab", "Sindh"), checked.subList(0, 2)); // both candidates are checked
            assertFalse(checked.contains("Karachi"));
            assertTrue(checked.contains("Lahore"));
            assertEquals(5.0 / 12, r.steps().get(1).share(), EPS); // Sindh's share when it was picked
        }
    }

    @Nested
    class SearchLimits {
        private final FakePlaceTree wide = FakePlaceTree.wide(5);

        /** Every check finds evidence for the place's first two children (or the area itself). */
        private List<Clue> boostEverything(String place, Level level) {
            List<String> kids = wide.childrenOf(place);
            if (kids.isEmpty()) {
                return List.of(mapMatch(place, level, 0.9));
            }
            Level kidLevel = level == Level.PROVINCE ? Level.CITY : Level.AREA;
            return List.of(mapMatch(kids.get(0), kidLevel, 0.8), mapMatch(kids.get(1), kidLevel, 0.8));
        }

        @Test
        void wideTreeNeverPassesFourteenChecksOrThreeLevels() {
            ZoomSearch wideSearch = new ZoomSearch(new RuleEngine(), wide, () -> new ScoredGuessMap(wide));
            FakeCandidateChecker checker = new FakeCandidateChecker(this::boostEverything);
            SearchResult r = wideSearch.search(List.of(),
                    List.of(look("P1", Level.PROVINCE, 0.8), look("P2", Level.PROVINCE, 0.8)), checker);

            assertTrue(r.checkerCalls() <= 14, "checker calls: " + r.checkerCalls());
            assertEquals(14, r.checkerCalls()); // this checker keeps two children alive everywhere
            assertEquals(2, checker.calls().stream().filter(c -> c.level() == Level.PROVINCE).count());
            assertEquals(4, checker.calls().stream().filter(c -> c.level() == Level.CITY).count());
            assertEquals(8, checker.calls().stream().filter(c -> c.level() == Level.AREA).count());
            assertTrue(r.topPath().size() <= ZoomSearch.MAX_DEPTH);
        }

        @Test
        void limitsAreTheDocumentedConstants() {
            assertEquals(3, ZoomSearch.MAX_DEPTH);
            assertEquals(2, ZoomSearch.TOP_K);
            assertEquals(0.3, ZoomSearch.MIN_SHARE);
        }
    }

    @Nested
    class CheckerFailures {
        @Test
        void throwingCheckerGivesWarningAndSearchGoesOn() {
            FakeCandidateChecker checker = FakeCandidateChecker.empty().throwingFor("Punjab");
            SearchResult r = search.search(List.of(), List.of(look("Lahore", Level.CITY, 0.9)), checker);
            assertEquals(1, r.warnings().size());
            assertTrue(r.warnings().get(0).contains("Punjab"), r.warnings().get(0));
            assertTrue(checker.checkedPlaces().contains("Lahore"), checker.checkedPlaces().toString());
            assertEquals(0, r.steps().get(0).clueCount());
        }

        @Test
        void nullAnswerIsTreatedAsNoClues() {
            FakeCandidateChecker checker = new FakeCandidateChecker((place, level) -> null);
            SearchResult r = search.search(List.of(), List.of(look("Lahore", Level.CITY, 0.9)), checker);
            assertFalse(r.warnings().isEmpty());
            assertTrue(r.warnings().get(0).contains("Punjab"));
        }
    }

    @Nested
    class NoDoubleCounting {
        private FakeCandidateChecker checker() {
            return new FakeCandidateChecker(Map.of(
                    "Punjab", List.of(mapMatch("Punjab", Level.PROVINCE, 0.6)),
                    "Lahore", List.of(mapMatch("Lahore", Level.CITY, 0.7)),
                    "Gulberg", List.of(mapMatch("Gulberg", Level.AREA, 0.5))));
        }

        @Test
        void runningTwiceGivesIdenticalResults() {
            List<Rule> rules = rules("when sign shows \"LESCO\" then boost city Lahore by 0.9");
            List<Clue> photo = List.of(textClue(ClueKind.SIGN_TEXT, "LESCO"));
            SearchResult first = search.search(rules, photo, checker());
            SearchResult second = search.search(rules, photo, checker());
            assertEquals(first, second);
        }

        @Test
        void finalMapEqualsOneRunWithEveryClue() {
            List<Rule> rules = rules("when sign shows \"LESCO\" then boost city Lahore by 0.9");
            List<Clue> photo = List.of(textClue(ClueKind.SIGN_TEXT, "LESCO"));
            SearchResult r = search.search(rules, photo, checker());

            List<Clue> all = new ArrayList<>(photo);
            all.add(mapMatch("Punjab", Level.PROVINCE, 0.6));
            all.add(mapMatch("Lahore", Level.CITY, 0.7));
            all.add(mapMatch("Gulberg", Level.AREA, 0.5));
            GuessMap once = new ScoredGuessMap(places);
            new RuleEngine().apply(rules, all, once, places);

            assertEquals(all, r.allClues()); // photo clues first, then checker clues in order
            assertEquals(once.topPath(), r.topPath());
            assertEquals(once.childShares(FakePlaceTree.ROOT), mapsMade.get(mapsMade.size() - 1)
                    .childShares(FakePlaceTree.ROOT));
        }

        @Test
        void photoClueListIsNotModified() {
            List<Clue> photo = new ArrayList<>(List.of(look("Lahore", Level.CITY, 0.9)));
            List<Clue> before = List.copyOf(photo);
            search.search(List.of(), photo, checker());
            assertEquals(before, photo);
        }

        @Test
        void everyRebuildUsesAFreshMap() {
            SearchResult r = search.search(List.of(), List.of(look("Lahore", Level.CITY, 0.9)), checker());
            // Punjab (10/13), then Lahore (Rawalpindi is under 0.3), then Gulberg
            assertEquals(List.of("Punjab", "Lahore", "Gulberg"), r.steps().stream().map(SearchStep::place).toList());
            // the first rebuild, plus one per checker call
            assertEquals(1 + r.checkerCalls(), mapsMade.size());
            assertEquals(mapsMade.size(), mapsMade.stream().distinct().count());
        }
    }

    @Nested
    class PhotoCluesGoToTheChecker {
        @Test
        void everyCheckGetsThePhotosOwnClues() {
            List<Clue> photo = List.of(textClue(ClueKind.SIGN_TEXT, "Gourmet Bakers"), look("Lahore", Level.CITY, 0.9));
            FakeCandidateChecker checker = new FakeCandidateChecker(
                    Map.of("Punjab", List.of(mapMatch("Punjab", Level.PROVINCE, 0.6))));
            search.search(List.of(), photo, checker);
            assertFalse(checker.calls().isEmpty());
            for (FakeCandidateChecker.Call call : checker.calls()) {
                // only what the photo showed, not the checker's own earlier findings
                assertEquals(photo, call.photoClues(), call.place());
            }
        }

        @Test
        void checkerCannotChangeTheSearchsClues() {
            List<Clue> photo = List.of(look("Lahore", Level.CITY, 0.9));
            FakeCandidateChecker checker = new FakeCandidateChecker((place, level) -> List.of());
            CandidateChecker meddling = (place, level, clues) -> {
                assertThrows(UnsupportedOperationException.class, () -> clues.add(look("Sindh", Level.PROVINCE, 0.9)));
                return checker.check(place, level, clues);
            };
            SearchResult r = search.search(List.of(), photo, meddling);
            assertEquals(photo, r.allClues());
        }
    }

    @Nested
    class TopPathInResult {
        @Test
        void matchesTheFinalMap() {
            FakeCandidateChecker checker = new FakeCandidateChecker(
                    Map.of("Lahore", List.of(mapMatch("Lahore", Level.CITY, 0.9))));
            SearchResult r = search.search(List.of(), List.of(look("Punjab", Level.PROVINCE, 0.8)), checker);
            List<ScoredPlace> finalPath = mapsMade.get(mapsMade.size() - 1).topPath();
            assertEquals(finalPath, r.topPath());
            assertEquals("Lahore", r.topPath().get(1).place());
        }
    }

    @Nested
    class CoreRulesFile {
        @Test
        void lescoAndLahoreCodeEndThroughPunjabAndLahore() throws IOException {
            // the rules the app ships: core.rules plus the generated reference.rules (LESCO, 042)
            List<pk.clueless.dsl.ast.Rule> rules = new java.util.ArrayList<>();
            for (String f : List.of("core.rules", "reference.rules")) {
                ParseResult parsed = RuleFileParser.parse(Path.of("rules", f));
                assertFalse(parsed.hasErrors());
                rules.addAll(parsed.rules());
            }
            FakeCandidateChecker checker = new FakeCandidateChecker(
                    Map.of("Punjab", List.of(mapMatch("Punjab", Level.PROVINCE, 0.7))));
            List<Clue> photo = List.of(textClue(ClueKind.SIGN_TEXT, "LESCO"), textClue(ClueKind.PHONE_CODE, "042"));

            SearchResult r = search.search(rules, photo, checker);

            assertFalse(r.refused());
            assertEquals("Punjab", r.topPath().get(0).place());
            assertEquals("Lahore", r.topPath().get(1).place());
            // only text and map evidence, and they can't agree on a city yet, so the stop rule
            // keeps the search at province level
            assertEquals(Optional.of(Level.PROVINCE), r.outcome().stopAt());
            assertEquals(List.of("Punjab"), checker.checkedPlaces());
            assertTrue(r.warnings().isEmpty(), () -> "warnings: " + r.warnings());
            // LESCO also serves Kasur, Okara and Sheikhpura, which the small test tree lacks: the
            // engine skips those boosts with a warning, and nothing else is wrong
            assertTrue(r.outcome().warnings().stream().allMatch(w -> w.contains("is not a known city")),
                    () -> "warnings: " + r.outcome().warnings());
        }
    }
}
