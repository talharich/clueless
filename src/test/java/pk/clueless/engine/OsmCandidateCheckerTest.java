package pk.clueless.engine;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.OptionalDouble;

import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;

import pk.clueless.dsl.ast.Level;
import pk.clueless.dto.Clue;
import pk.clueless.dto.ClueKind;
import pk.clueless.dto.EvidenceType;

/**
 * Tests for OsmCandidateChecker, on the small test data with a clock fixed at 2026-01-01.
 *
 * Partitions: which clues are used (sign, landmark, other kinds) | where (city, area, province,
 * not there) | how well it matches (exact, filler words, Urdu name, brand, exactly 0.85, just
 * below) | specificity (unique, chain) | several matches for one sign | several signs | data age
 * (timestamp, none, future) | already found before the zoom | nulls
 */
class OsmCandidateCheckerTest {

    private final OsmCandidateChecker checker = new OsmCandidateChecker(SmallData.index(), SmallData.CLOCK);

    static Clue sign(String text) {
        return new Clue(EvidenceType.TEXT, ClueKind.SIGN_TEXT, text, Optional.empty(), Optional.empty(), 0.6,
                OptionalDouble.empty());
    }

    static Clue landmark(String text) {
        return new Clue(EvidenceType.TEXT, ClueKind.LANDMARK, text, Optional.empty(), Optional.empty(), 0.6,
                OptionalDouble.empty());
    }

    private List<Clue> check(String place, Level level, Clue... photo) {
        return checker.check(place, level, List.of(photo));
    }

    @Nested
    class WhatIsUsed {
        @Test
        void signMatchingAShopInTheCity() {
            List<Clue> found = check("Lahore", Level.CITY, sign("Gourmet Bakers"));
            assertEquals(1, found.size());
            Clue c = found.get(0);
            assertEquals(EvidenceType.MAP, c.type());
            assertEquals(ClueKind.MAP_MATCH, c.kind());
            assertEquals(Optional.of("Lahore"), c.place());
            assertEquals(Optional.of(Level.CITY), c.level());
            assertEquals(0.95, c.strength(), 1e-12);
            assertTrue(c.value().contains("Gourmet Bakers"), c.value());
        }

        @Test
        void landmarkCountsToo() {
            List<Clue> found = check("Islamabad", Level.CITY, landmark("Faisal Mosque"));
            assertEquals(1, found.size());
            assertEquals(Optional.of("Islamabad"), found.get(0).place());
        }

        @Test
        void otherClueKindsAreIgnored() {
            Clue code = new Clue(EvidenceType.TEXT, ClueKind.PHONE_CODE, "Gourmet Bakers", Optional.empty(),
                    Optional.empty(), 0.6, OptionalDouble.empty());
            assertEquals(List.of(), check("Lahore", Level.CITY, code));
        }

        @Test
        void plateCityIsNeverMatched() {
            Clue plate = new Clue(EvidenceType.TEXT, ClueKind.PLATE_CITY, "Gourmet Bakers", Optional.empty(),
                    Optional.empty(), 0.3, OptionalDouble.empty());
            assertEquals(List.of(), check("Lahore", Level.CITY, plate));
        }

        @Test
        void matchNamesTheSignItCameFrom() {
            Clue urdu = new Clue(EvidenceType.TEXT, ClueKind.SIGN_TEXT, "Gourmet Bakers", Optional.empty(),
                    Optional.empty(), 0.9, OptionalDouble.empty(), Optional.of("Gourmet Bakers Gulberg"));
            assertEquals(Optional.of("Gourmet Bakers Gulberg"), check("Lahore", Level.CITY, urdu).get(0).sourceText());
        }

        @Test
        void signWithNoSourceIsItsOwnSource() {
            assertEquals(Optional.of("Gourmet Bakers"),
                    check("Lahore", Level.CITY, sign("Gourmet Bakers")).get(0).sourceText());
        }

        @Test
        void noCluesNoMatches() {
            assertEquals(List.of(), check("Lahore", Level.CITY));
        }
    }

    @Nested
    class Where {
        @Test
        void area() {
            List<Clue> found = check("Gulberg", Level.AREA, sign("Gourmet Bakers"));
            assertEquals(Optional.of("Gulberg"), found.get(0).place());
            assertEquals(Optional.of(Level.AREA), found.get(0).level());
        }

        @Test
        void province() {
            List<Clue> found = check("Punjab", Level.PROVINCE, sign("Gourmet Bakers"));
            assertEquals(Optional.of("Punjab"), found.get(0).place());
        }

        @Test
        void shopIsNotInThisCity() {
            assertEquals(List.of(), check("Karachi", Level.CITY, sign("Gourmet Bakers")));
        }
    }

    @Nested
    class HowWellItMatches {
        @Test
        void fillerWordsAreIgnored() {
            List<Clue> found = check("Lahore", Level.CITY, sign("AL FATAH"));
            assertEquals(1, found.size());
            assertEquals(0.95, found.get(0).strength(), 1e-12);
        }

        @Test
        void urduName() {
            assertEquals(1, check("Lahore", Level.CITY, sign("گورمے بیکرز")).size());
        }

        @Test
        void brand() {
            List<Clue> found = check("Karachi", Level.CITY, sign("Jazz"));
            assertEquals(1, found.size());
            assertTrue(found.get(0).value().contains("Jazz Franchise"), found.get(0).value());
        }

        @Test
        void exactlyPointEightFiveCountsAndJustBelowDoesNot() {
            FeatureIndex index = new FeatureIndex(List.of(SmallData.feature("abcdefghijklmnopqrst", "Lahore"),
                    SmallData.feature("abcdefghijklm", "Lahore")), SmallData.tree());
            OsmCandidateChecker c = new OsmCandidateChecker(index, SmallData.CLOCK);

            List<Clue> at = c.check("Lahore", Level.CITY, List.of(sign("abcdefghijklmnopqxyz")));
            assertEquals(1, at.size());
            assertEquals(0.85 * 0.95, at.get(0).strength(), 1e-12);

            assertEquals(List.of(), c.check("Lahore", Level.CITY, List.of(sign("abcdefghijkxy"))));
        }
    }

    @Nested
    class Specificity {
        @Test
        void chainStoreInThreeCitiesIsWeaker() {
            List<Clue> found = check("Lahore", Level.CITY, sign("HBL"));
            assertEquals(1, found.size());
            assertEquals(0.95 / 3, found.get(0).strength(), 1e-12);
        }

        @Test
        void bestMatchPerSignOnly() {
            // "Gourmet Bakers" also matches "Gourmet Bakery" (0.92) in Lahore; only the exact one is kept
            List<Clue> found = check("Lahore", Level.CITY, sign("Gourmet Bakers"));
            assertEquals(1, found.size());
            assertTrue(found.get(0).value().endsWith("Gourmet Bakers (shop=bakery)"), found.get(0).value());
        }

        @Test
        void eachSignGetsItsOwnClue() {
            List<Clue> found = check("Lahore", Level.CITY, sign("Gourmet Bakers"), sign("HBL"));
            assertEquals(2, found.size());
        }

        @Test
        void sameSignTwiceCountsOnce() {
            assertEquals(1, check("Lahore", Level.CITY, sign("Gourmet Bakers"), landmark("gourmet bakers")).size());
        }
    }

    @Nested
    class DataAge {
        @Test
        void ageFromTheEditTime() {
            Clue c = check("Lahore", Level.CITY, sign("Gourmet Bakers")).get(0);
            assertEquals(5.0, c.dataAgeYears().getAsDouble(), 0.01); // 2021-01-01 to 2026-01-01
        }

        @Test
        void noTimestampNoAge() {
            Clue c = check("DHA", Level.AREA, sign("Gourmet Bakery")).get(0);
            assertEquals(OptionalDouble.empty(), c.dataAgeYears());
        }

        @Test
        void editAfterNowCountsAsNew() {
            Feature future = new Feature("Tomorrow Mart", Optional.empty(), Optional.empty(), "shop=yes", 31.5,
                    74.3, Optional.of(Instant.parse("2027-01-01T00:00:00Z")), "Lahore", Optional.empty());
            OsmCandidateChecker c = new OsmCandidateChecker(new FeatureIndex(List.of(future), SmallData.tree()),
                    SmallData.CLOCK);
            assertEquals(0.0, c.check("Lahore", Level.CITY, List.of(sign("Tomorrow Mart"))).get(0)
                    .dataAgeYears().getAsDouble());
        }
    }

    @Nested
    class AlreadyFound {
        @Test
        void matchTheNationwideLookupAlreadyPlacedInsideThisPlaceIsNotRepeated() {
            List<Clue> photo = List.of(sign("Gourmet Bakers"));
            List<Clue> early = new NationwideLookup(SmallData.index(), SmallData.CLOCK).lookup(photo);
            assertEquals(Optional.of("Gulberg"), early.get(0).place());
            List<Clue> withEarly = new java.util.ArrayList<>(photo);
            withEarly.addAll(early);

            assertEquals(List.of(), checker.check("Punjab", Level.PROVINCE, withEarly));
            assertEquals(List.of(), checker.check("Lahore", Level.CITY, withEarly));
            assertEquals(List.of(), checker.check("Gulberg", Level.AREA, withEarly));
            // a different place is a different match
            assertEquals(1, checker.check("DHA", Level.AREA, withEarly).size());
        }
    }

    @Test
    void aNationwideBrandIsNotCheckedEither() {
        OsmCandidateChecker withBrands = new OsmCandidateChecker(SmallData.index(), SmallData.CLOCK, Set.of("jazz"));
        assertEquals(List.of(), withBrands.check("Karachi", Level.CITY, List.of(sign("Jazz"))));
    }

    @Test
    void nullsAreRejected() {
        assertThrows(NullPointerException.class, () -> new OsmCandidateChecker(null, SmallData.CLOCK));
        assertThrows(NullPointerException.class, () -> new OsmCandidateChecker(SmallData.index(), null));
        assertThrows(NullPointerException.class, () -> checker.check(null, Level.CITY, List.of()));
        assertThrows(NullPointerException.class, () -> checker.check("Lahore", null, List.of()));
        assertThrows(NullPointerException.class, () -> checker.check("Lahore", Level.CITY, null));
    }
}
