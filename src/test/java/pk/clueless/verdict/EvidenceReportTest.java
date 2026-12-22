package pk.clueless.verdict;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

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
import pk.clueless.geo.ScoredPlace;
import pk.clueless.stream.PhotoResult;

/**
 * Tests for EvidenceReport.
 *
 * Partitions: status (locked at city, locked at area, partial, unknown, refused) | votes (some,
 * none for a type) | clues (with place and age, without place) | optional sections (empty, not
 * empty) | nulls
 */
class EvidenceReportTest {

    private static final ScoredPlace PUNJAB = new ScoredPlace("Punjab", Level.PROVINCE, 0.95);
    private static final ScoredPlace LAHORE = new ScoredPlace("Lahore", Level.CITY, 0.9);
    private static final ScoredPlace GULBERG = new ScoredPlace("Gulberg", Level.AREA, 0.8);

    private static Verdict locked(List<ScoredPlace> path) {
        return new Verdict(Verdict.Status.LOCKED, path,
                Map.of(EvidenceType.TEXT, List.of(PUNJAB, LAHORE), EvidenceType.MAP, path,
                        EvidenceType.LOOK, List.of()),
                Set.of(EvidenceType.TEXT, EvidenceType.MAP), List.of("TEXT and MAP agree on Lahore"));
    }

    private static PhotoResult result(Verdict v, List<Clue> clues, List<String> warnings, List<String> fired) {
        return new PhotoResult("p1", v, warnings, fired, clues);
    }

    /** Sign text that fired no rule and matched nothing is not shown: poster names stay out. */
    @Nested
    class OnlyUsedSignText {
        private Clue text(ClueKind kind, String value, String from) {
            return new Clue(EvidenceType.TEXT, kind, value, Optional.empty(), Optional.empty(), 0.9,
                    OptionalDouble.empty(), Optional.of(from));
        }

        private final Clue mapMatch = new Clue(EvidenceType.MAP, ClueKind.MAP_MATCH,
                "sign \"Hafiz Halwa\" matches Hafiz Halwa (shop=confectionery)", Optional.of("Lahore"),
                Optional.of(Level.CITY), 0.95, OptionalDouble.empty(), Optional.of("Hafiz Halwa"));

        private final PhotoResult result = new PhotoResult("p1",
                new Verdict(Verdict.Status.UNKNOWN, List.of(), Map.of(), Set.of(), List.of()), List.of(), List.of(),
                List.of(text(ClueKind.SIGN_TEXT, "Malik Shakeel Ahmed", "Malik Shakeel Ahmed"),
                        text(ClueKind.SIGN_TEXT, "Gourmet Bakers", "Gourmet Bakers"),
                        text(ClueKind.SIGN_TEXT, "گورمے بیکرز", "Gourmet Bakers"),
                        text(ClueKind.SIGN_TEXT, "Hafiz Halwa", "Hafiz Halwa"),
                        text(ClueKind.SCRIPT, "Urdu", "Malik Shakeel Ahmed"),
                        text(ClueKind.PHONE_CODE, "051", "051"), mapMatch),
                Optional.empty(), Set.of("Gourmet Bakers"));

        @Test
        void signThatFiredNothingIsNotShownAnywhere() {
            EvidenceReport r = EvidenceReport.of(result);
            assertFalse(r.lines().stream().anyMatch(l -> l.contains("Malik")), r.lines().toString());
            assertTrue(r.lines().contains("  (1 other sign text not shown: it fired no rule and matched nothing on the map)"),
                    r.lines().toString());
        }

        @Test
        void signsThatFiredARuleOrMatchedTheMapAreShown() {
            List<String> shown = EvidenceReport.shownClues(result).stream().map(Clue::value).toList();
            assertEquals(List.of("Gourmet Bakers", "گورمے بیکرز", "Hafiz Halwa", "Urdu", "051", mapMatch.value()), shown);
        }

        @Test
        void nothingHiddenNoNote() {
            PhotoResult all = new PhotoResult("p1", result.verdict(), List.of(), List.of(),
                    List.of(text(ClueKind.SIGN_TEXT, "Gourmet Bakers", "Gourmet Bakers")), Optional.empty(),
                    Set.of("Gourmet Bakers"));
            assertFalse(EvidenceReport.of(all).lines().stream().anyMatch(l -> l.contains("not shown")));
        }
    }

    @Nested
    class BestGuessSection {
        private final BestGuess guess = new BestGuess(
                List.of(new ScoredPlace("Punjab", Level.PROVINCE, 0.893),
                        new ScoredPlace("Islamabad Capital Territory", Level.PROVINCE, 0.089)),
                List.of(new ScoredPlace("Rawalpindi", Level.CITY, 0.744), new ScoredPlace("Islamabad", Level.CITY, 0.089)));

        private EvidenceReport report(Verdict v, BestGuess g) {
            return EvidenceReport.of(new PhotoResult("p1", v, List.of(), List.of(), List.of(), Optional.of(g)));
        }

        private final Verdict unknown = new Verdict(Verdict.Status.UNKNOWN, List.of(), Map.of(), Set.of(), List.of());

        @Test
        void unknownShowsTheBestGuessLabelledAndKeepsItsHeadline() {
            EvidenceReport r = report(unknown, guess);
            assertEquals("Can't tell: no two kinds of evidence agree", r.headline());
            assertTrue(r.lines().contains("Best guess, not confirmed:"), r.lines().toString());
            assertTrue(r.lines().contains("  provinces: Punjab 89%, Islamabad Capital Territory 9%"), r.lines().toString());
            assertTrue(r.lines().contains("  districts: Rawalpindi 74%, Islamabad 9%"), r.lines().toString());
        }

        @Test
        void partialShowsItToo() {
            Verdict partial = new Verdict(Verdict.Status.PARTIAL, List.of(PUNJAB),
                    Map.of(EvidenceType.TEXT, List.of(PUNJAB), EvidenceType.LOOK, List.of(PUNJAB)),
                    Set.of(EvidenceType.TEXT, EvidenceType.LOOK), List.of());
            assertTrue(report(partial, guess).lines().contains("Best guess, not confirmed:"));
        }

        @Test
        void noDistrictEvidenceIsSaid() {
            EvidenceReport r = report(unknown, new BestGuess(List.of(PUNJAB), List.of()));
            assertTrue(r.lines().contains("  districts: none (no evidence at district level)"), r.lines().toString());
        }

        @Test
        void lockedAndRefusedNeverShowIt() {
            assertFalse(report(locked(List.of(PUNJAB, LAHORE)), guess).lines().stream()
                    .anyMatch(l -> l.contains("Best guess")));
            Verdict refused = new Verdict(Verdict.Status.REFUSED, List.of(), Map.of(), Set.of(), List.of("private home"));
            assertFalse(report(refused, guess).lines().stream().anyMatch(l -> l.contains("Best guess")));
        }

        @Test
        void noBestGuessNoSection() {
            EvidenceReport r = EvidenceReport.of(new PhotoResult("p1", unknown, List.of(), List.of()));
            assertFalse(r.lines().stream().anyMatch(l -> l.contains("Best guess")));
        }
    }

    @Nested
    class Headline {
        @Test
        void lockedAtCityNamesTheCityAndProvinceAndWhoAgreed() {
            EvidenceReport r = EvidenceReport.of(result(locked(List.of(PUNJAB, LAHORE)), List.of(), List.of(), List.of()));
            assertEquals("Lahore, Punjab (city), agreed by TEXT and MAP", r.headline());
            assertEquals("p1", r.photoId());
        }

        @Test
        void lockedAtArea() {
            EvidenceReport r = EvidenceReport.of(result(locked(List.of(PUNJAB, LAHORE, GULBERG)), List.of(), List.of(),
                    List.of()));
            assertEquals("Gulberg, Lahore, Punjab (area), agreed by TEXT and MAP", r.headline());
        }

        @Test
        void partial() {
            Verdict v = new Verdict(Verdict.Status.PARTIAL, List.of(PUNJAB),
                    Map.of(EvidenceType.TEXT, List.of(PUNJAB), EvidenceType.LOOK, List.of(PUNJAB)),
                    Set.of(EvidenceType.LOOK, EvidenceType.TEXT), List.of());
            assertEquals("Punjab, not sure which city, agreed by TEXT and LOOK",
                    EvidenceReport.of(result(v, List.of(), List.of(), List.of())).headline());
        }

        @Test
        void unknown() {
            Verdict v = new Verdict(Verdict.Status.UNKNOWN, List.of(), Map.of(), Set.of(), List.of());
            assertEquals("Can't tell: no two kinds of evidence agree",
                    EvidenceReport.of(result(v, List.of(), List.of(), List.of())).headline());
        }

        @Test
        void refusedGivesTheReason() {
            Verdict v = new Verdict(Verdict.Status.REFUSED, List.of(), Map.of(), Set.of(),
                    List.of("refused by the privacy check: looks like a private home"));
            assertEquals("Refused: refused by the privacy check: looks like a private home",
                    EvidenceReport.of(result(v, List.of(), List.of(), List.of())).headline());
        }
    }

    @Nested
    class Lines {
        private final Clue sign = new Clue(EvidenceType.TEXT, ClueKind.SIGN_TEXT, "Gourmet Bakers", Optional.empty(),
                Optional.empty(), 0.9, OptionalDouble.empty());
        private final Clue match = new Clue(EvidenceType.MAP, ClueKind.MAP_MATCH,
                "sign \"Gourmet Bakers\" matches Gourmet Bakers (shop=bakery)", Optional.of("Gulberg"),
                Optional.of(Level.AREA), 0.95, OptionalDouble.of(5.0), Optional.of("Gourmet Bakers"));

        private final EvidenceReport report = EvidenceReport.of(result(locked(List.of(PUNJAB, LAHORE)),
                List.of(sign, match), List.of("agent LOOK timed out"), List.of("when sign has code 042 ...")));

        @Test
        void votesPerTypeWithShares() {
            assertTrue(report.lines().contains("  TEXT: Punjab 95% > Lahore 90%"), report.lines().toString());
            assertTrue(report.lines().contains("  LOOK: no vote"), report.lines().toString());
        }

        @Test
        void tiedPlacesAtOneLevelAreJoinedWithOr() {
            List<ScoredPlace> tied = List.of(new ScoredPlace("Islamabad Capital Territory", Level.PROVINCE, 0.45),
                    new ScoredPlace("Punjab", Level.PROVINCE, 0.45), new ScoredPlace("Islamabad", Level.CITY, 1.0),
                    new ScoredPlace("Rawalpindi", Level.CITY, 0.83));
            Verdict v = new Verdict(Verdict.Status.UNKNOWN, List.of(), Map.of(EvidenceType.TEXT, tied), Set.of(),
                    List.of());
            EvidenceReport r = EvidenceReport.of(result(v, List.of(), List.of(), List.of()));
            assertTrue(r.lines().contains("  TEXT: Islamabad Capital Territory 45% or Punjab 45% > Islamabad 100% or "
                    + "Rawalpindi 83%"), r.lines().toString());
        }

        @Test
        void cluesWithAndWithoutPlace() {
            assertTrue(report.lines().contains("  TEXT sign text: Gourmet Bakers (strength 0.90)"),
                    report.lines().toString());
            assertTrue(report.lines().contains("  MAP map match: sign \"Gourmet Bakers\" matches Gourmet Bakers "
                    + "(shop=bakery) -> Gulberg (area) (strength 0.95, map data 5.0 years old)"),
                    report.lines().toString());
        }

        @Test
        void sectionsInOrder() {
            List<String> l = report.lines();
            assertTrue(l.indexOf("Votes:") < l.indexOf("Clues:"));
            assertTrue(l.indexOf("Clues:") < l.indexOf("Rules fired:"));
            assertTrue(l.indexOf("Rules fired:") < l.indexOf("Notes:"));
            assertTrue(l.indexOf("Notes:") < l.indexOf("Warnings:"));
            assertEquals(report.headline(), l.get(0));
        }

        @Test
        void emptySectionsAreLeftOut() {
            EvidenceReport bare = EvidenceReport.of(result(
                    new Verdict(Verdict.Status.UNKNOWN, List.of(), Map.of(), Set.of(), List.of()), List.of(), List.of(),
                    List.of()));
            assertFalse(bare.lines().contains("Warnings:"));
            assertFalse(bare.lines().contains("Rules fired:"));
            assertFalse(bare.lines().contains("Clues:"));
        }

        @Test
        void linesCannotBeChanged() {
            assertThrows(UnsupportedOperationException.class, () -> report.lines().add("x"));
        }
    }

    @Test
    void nullIsRejected() {
        assertThrows(NullPointerException.class, () -> EvidenceReport.of(null));
    }
}
