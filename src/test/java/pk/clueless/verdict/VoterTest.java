package pk.clueless.verdict;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static pk.clueless.dto.EvidenceType.LOOK;
import static pk.clueless.dto.EvidenceType.MAP;
import static pk.clueless.dto.EvidenceType.TEXT;
import static pk.clueless.testsupport.Clues.at;

import java.util.List;
import java.util.Optional;
import java.util.OptionalDouble;
import java.util.Set;

import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;

import pk.clueless.dsl.ParseResult;
import pk.clueless.dsl.RuleFileParser;
import pk.clueless.dsl.ast.Level;
import pk.clueless.dsl.ast.Rule;
import pk.clueless.dto.Clue;
import pk.clueless.dto.ClueKind;
import pk.clueless.engine.EngineOutcome;
import pk.clueless.engine.RuleEngine;
import pk.clueless.engine.SearchResult;
import pk.clueless.geo.ScoredGuessMap;
import pk.clueless.geo.ScoredPlace;
import pk.clueless.testsupport.SmallTree;

/**
 * Tests for the 2-of-3 vote.
 *
 * Partitions: all three agree | two agree | agree on province only | no two agree | refused
 * | stop level | vote threshold at 0.5 and just below | explanation text
 * | TEXT and MAP from one sign, from different signs, from one sign plus LOOK, independent at
 *   province only, a second sign that is too weak to count
 * | clue strength behind a vote at 0.5 and just below, from a clue and from a rule
 * | ties: a type supporting two tied places (051), the same tie in two types, a tie and one sign,
 *   a pair at and just under twice the next place, a three-way tie
 * | best guess: provinces and districts with evidence, none below province, no evidence, refused,
 *   at most three
 */
class VoterTest {

    private final SmallTree tree = new SmallTree();
    private final Voter voter = new Voter(new RuleEngine(), tree);

    private Verdict vote(Optional<Level> stopAt, Clue... clues) {
        EngineOutcome outcome = new EngineOutcome(false, stopAt, Set.of(), List.of(), List.of());
        SearchResult result = new SearchResult(false, outcome, List.of(), List.of(), 0, List.of(), List.of(clues));
        return voter.vote(result, List.of(), () -> new ScoredGuessMap(tree));
    }

    private Verdict vote(Clue... clues) {
        return vote(Optional.empty(), clues);
    }

    private static List<String> places(List<ScoredPlace> path) {
        return path.stream().map(ScoredPlace::place).toList();
    }

    @Nested
    class Agreement {
        @Test
        void allThreeOnLahoreLocksTheCity() {
            Verdict v = vote(at(TEXT, "Lahore", Level.CITY, 0.9), at(LOOK, "Lahore", Level.CITY, 0.9),
                    at(MAP, "Lahore", Level.CITY, 0.9));
            assertEquals(Verdict.Status.LOCKED, v.status());
            assertEquals(List.of("Punjab", "Lahore"), places(v.lockedPath()));
            assertEquals(Set.of(TEXT, LOOK, MAP), v.agreeing());
        }

        @Test
        void twoOfThreeIsEnoughToLock() {
            Verdict v = vote(at(TEXT, "Lahore", Level.CITY, 0.9), at(LOOK, "Lahore", Level.CITY, 0.9),
                    at(MAP, "Karachi", Level.CITY, 0.9));
            assertEquals(Verdict.Status.LOCKED, v.status());
            assertEquals(List.of("Punjab", "Lahore"), places(v.lockedPath()));
            assertEquals(Set.of(TEXT, LOOK), v.agreeing());
        }

        @Test
        void agreeOnProvinceButSplitOnCityIsPartial() {
            Verdict v = vote(at(TEXT, "Lahore", Level.CITY, 0.9), at(LOOK, "Rawalpindi", Level.CITY, 0.9),
                    at(MAP, "Punjab", Level.PROVINCE, 0.9));
            assertEquals(Verdict.Status.PARTIAL, v.status());
            assertEquals(List.of("Punjab"), places(v.lockedPath()));
        }

        @Test
        void areaAgreementLocksTheArea() {
            Verdict v = vote(at(TEXT, "Gulberg", Level.AREA, 0.9), at(MAP, "Gulberg", Level.AREA, 0.9));
            assertEquals(Verdict.Status.LOCKED, v.status());
            assertEquals(List.of("Punjab", "Lahore", "Gulberg"), places(v.lockedPath()));
        }

        @Test
        void noTwoAgreeIsUnknown() {
            Verdict v = vote(at(TEXT, "Lahore", Level.CITY, 0.9), at(LOOK, "Karachi", Level.CITY, 0.9),
                    at(MAP, "Islamabad", Level.CITY, 0.9));
            assertEquals(Verdict.Status.UNKNOWN, v.status());
            assertEquals(List.of(), v.lockedPath());
        }

        @Test
        void oneTypeAloneNeverLocks() {
            assertEquals(Verdict.Status.UNKNOWN, vote(at(TEXT, "Lahore", Level.CITY, 0.99)).status());
        }

        @Test
        void typeWithNoEvidenceAtALevelDoesNotVoteThere() {
            // MAP only knows the province; Lahore and Rawalpindi are 0.5 each in its map, but
            // that is no evidence, so it must not vote for Lahore (first by name)
            Verdict v = vote(at(TEXT, "Lahore", Level.CITY, 0.9), at(MAP, "Punjab", Level.PROVINCE, 0.9));
            assertEquals(Verdict.Status.PARTIAL, v.status());
            assertEquals(List.of("Punjab"), places(v.votes().get(MAP)));
        }
    }

    @Nested
    class RefusedAndStopped {
        @Test
        void refusedSearchGivesRefused() {
            EngineOutcome refused = new EngineOutcome(true, Optional.empty(), Set.of(), List.of(), List.of());
            SearchResult result = new SearchResult(true, refused, List.of(), List.of(), 0, List.of(),
                    List.of(at(TEXT, "Lahore", Level.CITY, 0.9), at(LOOK, "Lahore", Level.CITY, 0.9)));
            Verdict v = voter.vote(result, List.of(), () -> new ScoredGuessMap(tree));
            assertEquals(Verdict.Status.REFUSED, v.status());
            assertEquals(List.of(), v.lockedPath());
        }

        @Test
        void stopAtProvinceNeverLocksACity() {
            Verdict v = vote(Optional.of(Level.PROVINCE), at(TEXT, "Lahore", Level.CITY, 0.9),
                    at(LOOK, "Lahore", Level.CITY, 0.9), at(MAP, "Lahore", Level.CITY, 0.9));
            assertEquals(Verdict.Status.PARTIAL, v.status());
            assertEquals(List.of("Punjab"), places(v.lockedPath()));
        }

        @Test
        void stopAtCityNeverLocksAnArea() {
            Verdict v = vote(Optional.of(Level.CITY), at(TEXT, "Gulberg", Level.AREA, 0.9),
                    at(MAP, "Gulberg", Level.AREA, 0.9));
            assertEquals(Verdict.Status.LOCKED, v.status());
            assertEquals(List.of("Punjab", "Lahore"), places(v.lockedPath()));
        }
    }

    @Nested
    class Threshold {
        @Test
        void twoTypesWithTheSameTieAtCityLockOnlyTheProvince() {
            // equal evidence for Lahore and Rawalpindi in both types: each type supports both cities,
            // so two cities have two types each and the city level does not lock
            Verdict v = vote(at(TEXT, "Lahore", Level.CITY, 0.8), at(TEXT, "Rawalpindi", Level.CITY, 0.8),
                    at(LOOK, "Lahore", Level.CITY, 0.8), at(LOOK, "Rawalpindi", Level.CITY, 0.8));
            assertEquals(List.of("Punjab", "Lahore", "Rawalpindi"), places(v.votes().get(TEXT)));
            assertEquals(0.5, v.votes().get(TEXT).get(1).share());
            assertEquals(Verdict.Status.PARTIAL, v.status());
            assertEquals(List.of("Punjab"), places(v.lockedPath()));
        }

        @Test
        void shareJustBelowHalfDoesNotVote() {
            // Punjab x5, Sindh x4.2, Islamabad Capital Territory x1: Punjab is 5 / 10.2 = 0.49
            double sindh = 1 - 1 / 4.2;
            Verdict v = vote(at(TEXT, "Punjab", Level.PROVINCE, 0.8), at(TEXT, "Sindh", Level.PROVINCE, sindh),
                    at(LOOK, "Punjab", Level.PROVINCE, 0.8), at(LOOK, "Sindh", Level.PROVINCE, sindh));
            assertEquals(Verdict.Status.UNKNOWN, v.status());
            assertEquals(List.of(), v.votes().get(TEXT));
        }
    }

    /**
     * A tree with five provinces, P1 to P5, each with one city (C1 to C5), as on the real map where
     * one clue can never give a province half the share among seven.
     */
    @Nested
    class StandsOut {
        private final pk.clueless.geo.FilePlaceTree wide;
        private final Voter wideVoter;

        StandsOut() throws java.io.IOException {
            StringBuilder json = new StringBuilder("[{\"name\":\"Pakistan\",\"level\":\"COUNTRY\",\"parent\":null,"
                    + "\"lat\":30,\"lon\":70,\"aliases\":[]}");
            for (int i = 1; i <= 5; i++) {
                json.append(",{\"name\":\"P").append(i).append("\",\"level\":\"PROVINCE\",\"parent\":\"Pakistan\","
                        + "\"lat\":30,\"lon\":70,\"aliases\":[]}");
                json.append(",{\"name\":\"C").append(i).append("\",\"level\":\"CITY\",\"parent\":\"P").append(i)
                        .append("\",\"lat\":30,\"lon\":70,\"aliases\":[]}");
            }
            java.nio.file.Path file = java.nio.file.Files.createTempFile("wide-places", ".json");
            java.nio.file.Files.writeString(file, json.append("]"));
            wide = pk.clueless.geo.FilePlaceTree.load(file);
            java.nio.file.Files.delete(file);
            wideVoter = new Voter(new RuleEngine(), wide);
        }

        private Verdict wideVote(Clue... clues) {
            EngineOutcome outcome = new EngineOutcome(false, Optional.empty(), Set.of(), List.of(), List.of());
            SearchResult result = new SearchResult(false, outcome, List.of(), List.of(), 0, List.of(), List.of(clues));
            return wideVoter.vote(result, List.of(), () -> new ScoredGuessMap(wide));
        }

        @Test
        void oneClueAmongFiveProvincesStandsOutAndVotes() {
            // C1 x2.5: P1 has 2.5 / 6.5 = 0.38, under half, but 2.5 times every other province
            Verdict v = wideVote(at(TEXT, "C1", Level.CITY, 0.6), at(MAP, "C1", Level.CITY, 0.6));
            assertTrue(v.votes().get(TEXT).get(0).share() < Voter.VOTE_SHARE);
            assertEquals(List.of("P1", "C1"), places(v.votes().get(TEXT)));
            assertEquals(Verdict.Status.LOCKED, v.status());
        }

        @Test
        void exactlyTwiceTheNextBestVotes() {
            Verdict v = wideVote(at(TEXT, "C1", Level.CITY, 0.5));
            assertEquals(List.of("P1", "C1"), places(v.votes().get(TEXT)));
        }

        @Test
        void justUnderTwiceDoesNotVote() {
            Verdict v = wideVote(at(TEXT, "C1", Level.CITY, 1 - 1 / 1.9));
            assertEquals(List.of(), v.votes().get(TEXT));
        }

        @Test
        void twoPlacesEquallyBoostedAreBothSupported() {
            // P1 and P2 tie at x2.5 each: together 5 / 8 of the provinces, so the type supports both
            Verdict v = wideVote(at(TEXT, "C1", Level.CITY, 0.6), at(TEXT, "C2", Level.CITY, 0.6));
            assertEquals(List.of("P1", "P2", "C1", "C2"), places(v.votes().get(TEXT)));
        }

        @Test
        void threeWayTieIsNoVote() {
            Verdict v = wideVote(at(TEXT, "C1", Level.CITY, 0.6), at(TEXT, "C2", Level.CITY, 0.6),
                    at(TEXT, "C3", Level.CITY, 0.6));
            assertEquals(List.of(), v.votes().get(TEXT));
        }

        @Test
        void bestGuessListsAtMostThree() {
            EngineOutcome outcome = new EngineOutcome(false, Optional.empty(), Set.of(), List.of(), List.of());
            SearchResult result = new SearchResult(false, outcome, List.of(), List.of(), 0, List.of(),
                    List.of(at(TEXT, "C1", Level.CITY, 0.9), at(TEXT, "C2", Level.CITY, 0.8),
                            at(TEXT, "C3", Level.CITY, 0.7), at(TEXT, "C4", Level.CITY, 0.6)));
            BestGuess g = wideVoter.bestGuess(result, List.of(), () -> new ScoredGuessMap(wide)).orElseThrow();
            assertEquals(List.of("P1", "P2", "P3"), places(g.provinces()));
            assertEquals(List.of("C1", "C2", "C3"), places(g.districts()));
        }

        @Test
        void leadConstant() {
            assertEquals(2.0, Voter.VOTE_LEAD);
        }
    }

    /** The minimum strength of the clue behind a vote: from a clue and from a rule, at and below 0.5. */
    @Nested
    class StrengthBehindAVote {
        @Test
        void minimumConstant() {
            assertEquals(0.5, Voter.VOTE_MIN_STRENGTH);
        }

        @Test
        void clueOfExactlyTheMinimumVotes() {
            // Lahore x2 against Rawalpindi: two thirds of Punjab
            Verdict v = vote(at(TEXT, "Punjab", Level.PROVINCE, 0.9), at(TEXT, "Lahore", Level.CITY, 0.5));
            assertEquals(List.of("Punjab", "Lahore"), places(v.votes().get(TEXT)));
        }

        @Test
        void clueJustBelowTheMinimumDoesNotVoteEvenWhenItStandsOut() {
            // Lahore x1.96 is 66% of Punjab, which used to be a vote
            Verdict v = vote(at(TEXT, "Punjab", Level.PROVINCE, 0.9), at(TEXT, "Lahore", Level.CITY, 0.49));
            assertEquals(List.of("Punjab"), places(v.votes().get(TEXT)));
        }

        @Test
        void aStrongCityClueAlsoBacksItsProvince() {
            Verdict v = vote(at(TEXT, "Islamabad", Level.CITY, 0.5));
            assertEquals(List.of("Islamabad Capital Territory", "Islamabad"), places(v.votes().get(TEXT)));
        }

        @Test
        void ruleBoostOfExactlyTheMinimumVotes() {
            Verdict v = voteWith("when sign shows \"LESCO\" then boost city Lahore by 0.5",
                    at(TEXT, "Punjab", Level.PROVINCE, 0.9), sign("LESCO", "LESCO"));
            assertEquals(List.of("Punjab", "Lahore"), places(v.votes().get(TEXT)));
        }

        @Test
        void ruleBoostJustBelowTheMinimumDoesNotVoteThoughItsSignIsStrong() {
            // the sign clue is 0.9, but what reaches Lahore is the rule's 0.49
            Verdict v = voteWith("when sign shows \"LESCO\" then boost city Lahore by 0.49",
                    at(TEXT, "Punjab", Level.PROVINCE, 0.9), sign("LESCO", "LESCO"));
            assertEquals(List.of("Punjab"), places(v.votes().get(TEXT)));
        }
    }

    /**
     * Whether TEXT and MAP are two votes or one. A tree with Multan:
     * Pakistan > Punjab > Multan, Lahore; Sindh > Karachi; Islamabad Capital Territory > Islamabad.
     */
    @Nested
    class OneSignBehindTextAndMap {
        private static final String MULTAN_RULE =
                "when sign matches pattern \"(?<![a-z])multan(?![a-z])\" then boost city Multan by 0.6\n";

        private final pk.clueless.geo.FilePlaceTree multanTree;
        private final Voter multanVoter;

        OneSignBehindTextAndMap() throws java.io.IOException {
            String json = "[{\"name\":\"Pakistan\",\"level\":\"COUNTRY\",\"parent\":null,\"lat\":30,\"lon\":70,\"aliases\":[]}"
                    + place("Punjab", "PROVINCE", "Pakistan") + place("Sindh", "PROVINCE", "Pakistan")
                    + place("Islamabad Capital Territory", "PROVINCE", "Pakistan")
                    + place("Multan", "CITY", "Punjab") + place("Lahore", "CITY", "Punjab")
                    + place("Karachi", "CITY", "Sindh") + place("Islamabad", "CITY", "Islamabad Capital Territory")
                    + "]";
            java.nio.file.Path file = java.nio.file.Files.createTempFile("multan-places", ".json");
            java.nio.file.Files.writeString(file, json);
            multanTree = pk.clueless.geo.FilePlaceTree.load(file);
            java.nio.file.Files.delete(file);
            multanVoter = new Voter(new RuleEngine(), multanTree);
        }

        private static String place(String name, String level, String parent) {
            return ",{\"name\":\"" + name + "\",\"level\":\"" + level + "\",\"parent\":\"" + parent
                    + "\",\"lat\":30,\"lon\":70,\"aliases\":[]}";
        }

        private Verdict multanVote(String extraRules, Clue... clues) {
            EngineOutcome outcome = new EngineOutcome(false, Optional.empty(), Set.of(), List.of(), List.of());
            SearchResult result = new SearchResult(false, outcome, List.of(), List.of(), 0, List.of(), List.of(clues));
            return multanVoter.vote(result, rules(MULTAN_RULE + extraRules), () -> new ScoredGuessMap(multanTree));
        }

        /** A MAP_MATCH for a shop in Multan, matched with the sign {@code from}. */
        private static Clue mapMatch(String from) {
            return new Clue(MAP, ClueKind.MAP_MATCH, "sign \"" + from + "\" matches " + from + " (shop=confectionery)",
                    Optional.of("Multan"), Optional.of(Level.CITY), 0.95, OptionalDouble.empty(), Optional.of(from));
        }

        @Test
        void multanSweetsOneSignIsNotLocked() {
            // the reader gives the sign in Latin and Urdu; the place-name rule and the map match both use it
            Verdict v = multanVote("", sign("Multan Sweets", "Multan Sweets"), sign("ملتان سویٹس", "Multan Sweets"),
                    mapMatch("Multan Sweets"));
            assertEquals(List.of("Punjab", "Multan"), places(v.votes().get(TEXT)));
            assertEquals(List.of("Punjab", "Multan"), places(v.votes().get(MAP)));
            assertEquals(Verdict.Status.UNKNOWN, v.status());
            assertTrue(v.explanation().stream().anyMatch(l -> l.contains("only one sign behind this")),
                    v.explanation().toString());
            assertTrue(v.explanation().stream().anyMatch(l -> l.contains("\"Multan Sweets\"")),
                    v.explanation().toString());
        }

        @Test
        void differentSignsLock() {
            Verdict v = multanVote("", sign("Multan Sweets", "Multan Sweets"), mapMatch("Hafiz Halwa House"));
            assertEquals(Verdict.Status.LOCKED, v.status());
            assertEquals(List.of("Punjab", "Multan"), places(v.lockedPath()));
            assertEquals(Set.of(TEXT, MAP), v.agreeing());
            assertTrue(v.explanation().stream().anyMatch(l -> l.startsWith("city Multan: TEXT and MAP agree")
                    && l.contains("agreeing because of different signs")), v.explanation().toString());
        }

        @Test
        void oneSignPlusLookStillLocks() {
            Verdict v = multanVote("", sign("Multan Sweets", "Multan Sweets"), mapMatch("Multan Sweets"),
                    at(LOOK, "Multan", Level.CITY, 0.9));
            assertEquals(Verdict.Status.LOCKED, v.status());
            assertEquals(Set.of(TEXT, LOOK, MAP), v.agreeing());
            assertTrue(v.explanation().stream().anyMatch(l -> l.startsWith("city Multan:")
                    && l.contains("only one sign behind this")), v.explanation().toString());
        }

        @Test
        void textFromASecondSignTooIsTwoVotes() {
            Verdict v = multanVote("", sign("Multan Sweets", "Multan Sweets"), sign("Multan Hotel", "Multan Hotel"),
                    mapMatch("Multan Sweets"));
            assertEquals(Verdict.Status.LOCKED, v.status());
        }

        @Test
        void independentAtProvinceButOneSignAtCityIsPartial() {
            Verdict v = multanVote("when sign shows \"Punjab Bank\" then boost province Punjab by 0.7\n",
                    sign("Multan Sweets", "Multan Sweets"), sign("Punjab Bank", "Punjab Bank"),
                    mapMatch("Multan Sweets"));
            assertEquals(Verdict.Status.PARTIAL, v.status());
            assertEquals(List.of("Punjab"), places(v.lockedPath()));
            assertTrue(v.explanation().stream().anyMatch(l -> l.startsWith("province Punjab: TEXT and MAP agree")
                    && l.contains("agreeing because of different signs")), v.explanation().toString());
            assertTrue(v.explanation().stream().anyMatch(l -> l.startsWith("city:")
                    && l.contains("only one sign behind this")), v.explanation().toString());
        }

        @Test
        void aSecondSignTooWeakToVoteDoesNotCount() {
            // "Multan Hotel" only reaches Multan through a 0.3 rule, under the vote minimum
            Verdict v = multanVote("when sign shows \"hotel\" then boost city Multan by 0.3\n",
                    sign("Multan Sweets", "Multan Sweets"), sign("Hotel", "Hotel"), mapMatch("Multan Sweets"));
            assertEquals(Verdict.Status.UNKNOWN, v.status());
        }
    }

    /** Ties: a type may support two places that tie for top and together stand out. */
    @Nested
    class TiedVotes {
        private static final String CODE_051 = """
                when sign has code "051" then boost city Islamabad by 0.8
                when sign has code "051" then boost city Rawalpindi by 0.8
                """;

        private Clue code051() {
            return new Clue(TEXT, ClueKind.PHONE_CODE, "051", Optional.empty(), Optional.empty(), 0.9,
                    OptionalDouble.empty(), Optional.of("051"));
        }

        @Test
        void maxPlacesConstant() {
            assertEquals(2, Voter.MAX_PLACES_PER_LEVEL);
        }

        @Test
        void phoneCode051AndLookPunjabIsPartialPunjab() {
            // 051 serves Rawalpindi (Punjab) and Islamabad (its own territory): TEXT supports both provinces
            Verdict v = voteWith(CODE_051, code051(), at(LOOK, "Punjab", Level.PROVINCE, 0.9));
            assertEquals(List.of("Islamabad Capital Territory", "Punjab", "Islamabad", "Rawalpindi"),
                    places(v.votes().get(TEXT)));
            assertEquals(Verdict.Status.PARTIAL, v.status());
            assertEquals(List.of("Punjab"), places(v.lockedPath()));
            assertEquals(Set.of(TEXT, LOOK), v.agreeing());
        }

        @Test
        void tieAtProvinceThenAgreementAtCityLocks() {
            Verdict v = voteWith(CODE_051, code051(), at(LOOK, "Rawalpindi", Level.CITY, 0.9));
            assertEquals(Verdict.Status.LOCKED, v.status());
            assertEquals(List.of("Punjab", "Rawalpindi"), places(v.lockedPath()));
        }

        @Test
        void sameTwoWayTieInTwoTypesDoesNotLock() {
            Verdict v = voteWith(CODE_051, code051(), at(LOOK, "Rawalpindi", Level.CITY, 0.8),
                    at(LOOK, "Islamabad", Level.CITY, 0.8));
            assertEquals(Verdict.Status.UNKNOWN, v.status());
            assertTrue(v.explanation().stream().anyMatch(l -> l.startsWith("province:")
                    && l.contains("more than one place")), v.explanation().toString());
        }

        @Test
        void aTieDoesNotLetOneSignCountAsTextAndMap() {
            String rules = """
                    when sign shows "Hafiz" then boost city Lahore by 0.6
                    when sign shows "Hafiz" then boost city Islamabad by 0.6
                    """;
            Clue match = new Clue(MAP, ClueKind.MAP_MATCH, "sign \"Hafiz Halwa\" matches Hafiz Halwa (shop=confectionery)",
                    Optional.of("Lahore"), Optional.of(Level.CITY), 0.95, OptionalDouble.empty(), Optional.of("Hafiz Halwa"));
            Verdict alone = voteWith(rules, sign("Hafiz Halwa", "Hafiz Halwa"), match);
            assertEquals(Verdict.Status.UNKNOWN, alone.status());
            Verdict withLook = voteWith(rules, sign("Hafiz Halwa", "Hafiz Halwa"), match,
                    at(LOOK, "Punjab", Level.PROVINCE, 0.9));
            assertEquals(Verdict.Status.PARTIAL, withLook.status());
            assertTrue(withLook.explanation().stream().anyMatch(l -> l.contains("only one sign behind this")),
                    withLook.explanation().toString());
        }

        @Test
        void explanationNamesTheOtherTiedPlace() {
            Verdict v = voteWith(CODE_051, code051(), at(LOOK, "Punjab", Level.PROVINCE, 0.9));
            assertTrue(v.explanation().stream().anyMatch(l -> l.startsWith("province Punjab: TEXT and LOOK agree")
                    && l.contains("TEXT also supports Islamabad Capital Territory")), v.explanation().toString());
        }
    }

    /** A tied pair must stand out: ten provinces Q1..Q10, each with one city D1..D10. */
    @Nested
    class TiedPairStandsOut {
        private final pk.clueless.geo.FilePlaceTree ten;
        private final Voter tenVoter;

        TiedPairStandsOut() throws java.io.IOException {
            StringBuilder json = new StringBuilder("[{\"name\":\"Pakistan\",\"level\":\"COUNTRY\",\"parent\":null,"
                    + "\"lat\":30,\"lon\":70,\"aliases\":[]}");
            for (int i = 1; i <= 10; i++) {
                json.append(",{\"name\":\"Q").append(i).append("\",\"level\":\"PROVINCE\",\"parent\":\"Pakistan\","
                        + "\"lat\":30,\"lon\":70,\"aliases\":[]}");
                json.append(",{\"name\":\"D").append(i).append("\",\"level\":\"CITY\",\"parent\":\"Q").append(i)
                        .append("\",\"lat\":30,\"lon\":70,\"aliases\":[]}");
            }
            java.nio.file.Path file = java.nio.file.Files.createTempFile("ten-places", ".json");
            java.nio.file.Files.writeString(file, json.append("]"));
            ten = pk.clueless.geo.FilePlaceTree.load(file);
            java.nio.file.Files.delete(file);
            tenVoter = new Voter(new RuleEngine(), ten);
        }

        private Verdict tenVote(Clue... clues) {
            EngineOutcome outcome = new EngineOutcome(false, Optional.empty(), Set.of(), List.of(), List.of());
            SearchResult result = new SearchResult(false, outcome, List.of(), List.of(), 0, List.of(), List.of(clues));
            return tenVoter.vote(result, List.of(), () -> new ScoredGuessMap(ten));
        }

        @Test
        void pairExactlyTwiceTheNextPlaceIsSupported() {
            // Q1 and Q2 at x2, the other eight at x1: together 4 / 12, under half, but each twice the next
            Verdict v = tenVote(at(TEXT, "D1", Level.CITY, 0.5), at(TEXT, "D2", Level.CITY, 0.5));
            assertEquals(List.of("Q1", "Q2", "D1", "D2"), places(v.votes().get(TEXT)));
        }

        @Test
        void pairJustUnderTwiceTheNextPlaceIsNoVote() {
            Verdict v = tenVote(at(TEXT, "D1", Level.CITY, 0.5), at(TEXT, "D2", Level.CITY, 0.5),
                    at(TEXT, "D3", Level.CITY, 1 - 1 / 1.05));
            assertEquals(List.of(), v.votes().get(TEXT));
        }
    }

    /** The best guess from the combined map, for when the vote does not lock. */
    @Nested
    class BestGuessFromTheCombinedMap {
        private Optional<BestGuess> guessWith(String ruleText, Clue... clues) {
            EngineOutcome outcome = new EngineOutcome(false, Optional.empty(), Set.of(), List.of(), List.of());
            SearchResult result = new SearchResult(false, outcome, List.of(), List.of(), 0, List.of(), List.of(clues));
            return voter.bestGuess(result, rules(ruleText), () -> new ScoredGuessMap(tree));
        }

        private Clue code051() {
            return new Clue(TEXT, ClueKind.PHONE_CODE, "051", Optional.empty(), Optional.empty(), 0.9,
                    OptionalDouble.empty(), Optional.of("051"));
        }

        @Test
        void provincesAndDistrictsWithEvidenceRankedByProbability() {
            BestGuess g = guessWith("""
                    when sign has code "051" then boost city Islamabad by 0.8
                    when sign has code "051" then boost city Rawalpindi by 0.8
                    """, code051(), at(LOOK, "Punjab", Level.PROVINCE, 0.9)).orElseThrow();
            // Punjab x5 (Rawalpindi) x10 (LOOK) = 50, Islamabad Capital Territory x5, Sindh 1
            assertEquals(List.of("Punjab", "Islamabad Capital Territory"), places(g.provinces()));
            assertEquals(50.0 / 56, g.provinces().get(0).share(), 1e-9);
            // a district's share is its province's times its own within the province
            assertEquals(List.of("Rawalpindi", "Islamabad"), places(g.districts()));
            assertEquals(50.0 / 56 * 5 / 6, g.districts().get(0).share(), 1e-9);
        }

        @Test
        void evidenceOnlyAtProvinceLevelGivesNoDistricts() {
            BestGuess g = guessWith("", at(LOOK, "Punjab", Level.PROVINCE, 0.9)).orElseThrow();
            assertEquals(List.of("Punjab"), places(g.provinces()));
            assertEquals(List.of(), g.districts());
        }

        @Test
        void noEvidenceGivesNone() {
            assertEquals(Optional.empty(), guessWith("", sign("Hello", "Hello")));
            assertEquals(Optional.empty(), guessWith(""));
        }

        @Test
        void refusedGivesNone() {
            EngineOutcome refused = new EngineOutcome(true, Optional.empty(), Set.of(), List.of(), List.of());
            SearchResult result = new SearchResult(true, refused, List.of(), List.of(), 0, List.of(),
                    List.of(at(LOOK, "Punjab", Level.PROVINCE, 0.9)));
            assertEquals(Optional.empty(), voter.bestGuess(result, List.of(), () -> new ScoredGuessMap(tree)));
        }
    }

    private static List<Rule> rules(String text) {
        ParseResult parsed = RuleFileParser.parse(text);
        assertTrue(parsed.errors().isEmpty(), parsed.errors().toString());
        return parsed.rules();
    }

    /** A TEXT sign clue at 0.9 read from the sign {@code from}. */
    private static Clue sign(String text, String from) {
        return new Clue(TEXT, ClueKind.SIGN_TEXT, text, Optional.empty(), Optional.empty(), 0.9,
                OptionalDouble.empty(), Optional.of(from));
    }

    private Verdict voteWith(String ruleText, Clue... clues) {
        EngineOutcome outcome = new EngineOutcome(false, Optional.empty(), Set.of(), List.of(), List.of());
        SearchResult result = new SearchResult(false, outcome, List.of(), List.of(), 0, List.of(), List.of(clues));
        return voter.vote(result, rules(ruleText), () -> new ScoredGuessMap(tree));
    }

    @Nested
    class Explanation {
        @Test
        void linesNameTheLevelPlaceAndAgreeingTypes() {
            Verdict v = vote(at(TEXT, "Lahore", Level.CITY, 0.9), at(MAP, "Lahore", Level.CITY, 0.9),
                    at(LOOK, "Karachi", Level.CITY, 0.9));
            assertTrue(v.explanation().stream().anyMatch(l -> l.startsWith("province Punjab: TEXT and MAP agree")),
                    v.explanation().toString());
            assertTrue(v.explanation().stream().anyMatch(l -> l.startsWith("city Lahore: TEXT and MAP agree")),
                    v.explanation().toString());
        }

        @Test
        void stopLevelIsExplained() {
            Verdict v = vote(Optional.of(Level.PROVINCE), at(TEXT, "Lahore", Level.CITY, 0.9),
                    at(LOOK, "Lahore", Level.CITY, 0.9));
            assertTrue(v.explanation().stream().anyMatch(l -> l.contains("stop")), v.explanation().toString());
        }
    }
}
