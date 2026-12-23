package pk.clueless.engine;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static pk.clueless.engine.OsmCandidateCheckerTest.landmark;
import static pk.clueless.engine.OsmCandidateCheckerTest.sign;

import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.OptionalDouble;
import java.util.stream.Collectors;

import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;

import pk.clueless.dsl.ast.Level;
import pk.clueless.dto.Clue;
import pk.clueless.dto.ClueKind;
import pk.clueless.dto.EvidenceType;

/**
 * Tests for NationwideLookup, on the small test data with a clock fixed at 2026-01-01.
 *
 * Partitions: unique name (with area, without area) | name in a few cities | name in too many
 * cities | no match | no sign clues | feature in a city the tree does not know | same sign twice
 * | data age | source sign recorded | many features in few cities | plate city never looked up | nulls
 */
class NationwideLookupTest {

    private final NationwideLookup lookup = new NationwideLookup(SmallData.index(), SmallData.CLOCK);

    private static Map<String, Double> byPlace(List<Clue> clues) {
        return clues.stream().collect(Collectors.toMap(c -> c.place().orElseThrow(), Clue::strength));
    }

    @Nested
    class UniqueName {
        @Test
        void findsTheCityOfAUniqueShopThroughItsArea() {
            List<Clue> found = lookup.lookup(List.of(sign("Gourmet Bakers")));
            assertEquals(1, found.size());
            Clue c = found.get(0);
            assertEquals(EvidenceType.MAP, c.type());
            assertEquals(ClueKind.MAP_MATCH, c.kind());
            assertEquals(Optional.of("Gulberg"), c.place()); // inside Lahore
            assertEquals(Optional.of(Level.AREA), c.level());
            assertEquals(0.95, c.strength(), 1e-12);
            assertEquals(5.0, c.dataAgeYears().getAsDouble(), 0.01);
        }

        @Test
        void matchRecordsTheSignItCameFrom() {
            Clue fromSign = new Clue(EvidenceType.TEXT, ClueKind.SIGN_TEXT, "Gourmet Bakers", Optional.empty(),
                    Optional.empty(), 0.9, OptionalDouble.empty(), Optional.of("Gourmet Bakers & Sweets"));
            assertEquals(Optional.of("Gourmet Bakers & Sweets"), lookup.lookup(List.of(fromSign)).get(0).sourceText());
            assertEquals(Optional.of("Gourmet Bakers"), lookup.lookup(List.of(sign("Gourmet Bakers"))).get(0).sourceText());
        }

        @Test
        void plateCityIsNeverLookedUp() {
            Clue plate = new Clue(EvidenceType.TEXT, ClueKind.PLATE_CITY, "Gourmet Bakers", Optional.empty(),
                    Optional.empty(), 0.3, OptionalDouble.empty());
            assertEquals(List.of(), lookup.lookup(List.of(plate)));
        }

        @Test
        void withoutAnAreaTheClueIsForTheCity() {
            List<Clue> found = lookup.lookup(List.of(landmark("Faisal Mosque")));
            assertEquals(1, found.size());
            assertEquals(Optional.of("Islamabad"), found.get(0).place());
            assertEquals(Optional.of(Level.CITY), found.get(0).level());
        }
    }

    @Nested
    class SeveralCities {
        @Test
        void nameInThreeCitiesGivesThreeWeakClues() {
            List<Clue> found = lookup.lookup(List.of(sign("HBL")));
            assertEquals(Map.of("Lahore", 0.95 / 3, "Saddar, Rawalpindi", 0.95 / 3, "Clifton", 0.95 / 3),
                    byPlace(found));
            assertEquals(OptionalDouble.empty(), found.get(0).dataAgeYears());
        }

        @Test
        void nameInMoreCitiesThanTheLimitSaysNothing() {
            List<Feature> jazz = List.of(SmallData.feature("Jazz", "Lahore"), SmallData.feature("Jazz", "Rawalpindi"),
                    SmallData.feature("Jazz", "Karachi"), SmallData.feature("Jazz", "Islamabad"));
            NationwideLookup l = new NationwideLookup(new FeatureIndex(jazz, SmallData.tree()), SmallData.CLOCK);
            assertEquals(4, NationwideLookup.MAX_CITIES + 1);
            assertEquals(List.of(), l.lookup(List.of(sign("Jazz"))));
        }

        @Test
        void bestMatchPerCity() {
            // "Gourmet Bakery" matches Gourmet Bakery (1.0, DHA) and Gourmet Bakers (0.92, Gulberg),
            // both in Lahore: one clue, for the better one
            List<Clue> found = lookup.lookup(List.of(sign("Gourmet Bakery")));
            assertEquals(1, found.size());
            assertEquals(Optional.of("DHA"), found.get(0).place());
        }
    }

    @Nested
    class Nothing {
        @Test
        void noMatch() {
            assertEquals(List.of(), lookup.lookup(List.of(sign("Nowhere Mart"))));
        }

        @Test
        void noSignClues() {
            assertEquals(List.of(), lookup.lookup(List.of()));
        }

        @Test
        void featureInACityTheTreeDoesNotKnowIsSkipped() {
            FeatureIndex index = new FeatureIndex(List.of(SmallData.feature("Lost Bakers", "Atlantis")),
                    SmallData.tree());
            assertEquals(List.of(), new NationwideLookup(index, SmallData.CLOCK).lookup(List.of(sign("Lost Bakers"))));
        }

        @Test
        void sameSignTwiceCountsOnce() {
            assertEquals(1, lookup.lookup(List.of(sign("Gourmet Bakers"), sign("GOURMET BAKERS"))).size());
        }
    }

    @Nested
    class NotLookedUp {
        @Test
        void aSignWithNoLettersIsNotLookedUp() {
            FeatureIndex index = new FeatureIndex(List.of(SmallData.feature("232", "Lahore")), SmallData.tree());
            assertEquals(List.of(), new NationwideLookup(index, SmallData.CLOCK).lookup(List.of(sign("232"))));
        }

        @Test
        void aNationwideBrandIsNotLookedUp() {
            NationwideLookup withBrands = new NationwideLookup(SmallData.index(), SmallData.CLOCK, Set.of("jazz"));
            assertEquals(List.of(), withBrands.lookup(List.of(sign("Jazz"))));
            assertEquals(List.of(), withBrands.lookup(List.of(sign("JAZZ Franchise"))));
            assertEquals(1, withBrands.lookup(List.of(sign("Gourmet Bakers"))).size());
        }

        @Test
        void brandsAreComparedAfterNormalising() {
            NationwideLookup withBrands = new NationwideLookup(SmallData.index(), SmallData.CLOCK, Set.of("H.B.L."));
            assertEquals(List.of(), withBrands.lookup(List.of(sign("hbl"))));
        }
    }

    @Test
    void theTreeIsAskedOncePerCityNotOncePerFeatureAndSign() {
        CountingPlaceTree tree = new CountingPlaceTree();
        List<Feature> features = java.util.stream.IntStream.range(0, 50)
                .mapToObj(i -> SmallData.feature("Shop Number " + i, i % 2 == 0 ? "Lahore" : "Karachi")).toList();
        NationwideLookup many = new NationwideLookup(new FeatureIndex(features, tree), SmallData.CLOCK);
        tree.asks.set(0);
        many.lookup(List.of(sign("Gourmet Bakers"), sign("Faisal Mosque"), sign("Clifton Books")));
        assertEquals(2, tree.asks.get());
    }

    @Test
    void nullsAreRejected() {
        assertThrows(NullPointerException.class, () -> new NationwideLookup(null, SmallData.CLOCK));
        assertThrows(NullPointerException.class, () -> new NationwideLookup(SmallData.index(), null));
        assertThrows(NullPointerException.class, () -> lookup.lookup(null));
    }
}
