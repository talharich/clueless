package pk.clueless.verdict;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static pk.clueless.dto.EvidenceType.LOOK;
import static pk.clueless.dto.EvidenceType.MAP;
import static pk.clueless.dto.EvidenceType.TEXT;
import static pk.clueless.testsupport.Clues.at;

import java.util.List;
import java.util.Optional;
import java.util.Set;

import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;

import pk.clueless.dsl.ast.Level;
import pk.clueless.dto.Clue;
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
        void shareOfExactlyHalfVotes() {
            // equal evidence for Lahore and Rawalpindi: each is exactly 0.5, Lahore wins the tie by name
            Verdict v = vote(at(TEXT, "Lahore", Level.CITY, 0.8), at(TEXT, "Rawalpindi", Level.CITY, 0.8),
                    at(LOOK, "Lahore", Level.CITY, 0.8), at(LOOK, "Rawalpindi", Level.CITY, 0.8));
            assertEquals(0.5, v.votes().get(TEXT).get(1).share());
            assertEquals(Verdict.Status.LOCKED, v.status());
            assertEquals(List.of("Punjab", "Lahore"), places(v.lockedPath()));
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
        void twoPlacesEquallyBoostedDoNotStandOut() {
            Verdict v = wideVote(at(TEXT, "C1", Level.CITY, 0.6), at(TEXT, "C2", Level.CITY, 0.6));
            assertEquals(List.of(), v.votes().get(TEXT));
        }

        @Test
        void leadConstant() {
            assertEquals(2.0, Voter.VOTE_LEAD);
        }
    }

    @Nested
    class Explanation {
        @Test
        void linesNameTheLevelPlaceAndAgreeingTypes() {
            Verdict v = vote(at(TEXT, "Lahore", Level.CITY, 0.9), at(MAP, "Lahore", Level.CITY, 0.9),
                    at(LOOK, "Karachi", Level.CITY, 0.9));
            assertTrue(v.explanation().contains("province Punjab: TEXT and MAP agree"), v.explanation().toString());
            assertTrue(v.explanation().contains("city Lahore: TEXT and MAP agree"), v.explanation().toString());
        }

        @Test
        void stopLevelIsExplained() {
            Verdict v = vote(Optional.of(Level.PROVINCE), at(TEXT, "Lahore", Level.CITY, 0.9),
                    at(LOOK, "Lahore", Level.CITY, 0.9));
            assertTrue(v.explanation().stream().anyMatch(l -> l.contains("stop")), v.explanation().toString());
        }
    }
}
