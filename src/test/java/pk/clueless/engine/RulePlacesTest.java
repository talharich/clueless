package pk.clueless.engine;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.util.List;

import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;

import pk.clueless.dsl.RuleFileParser;
import pk.clueless.dsl.ast.Rule;

/**
 * Tests for RulePlaces, on the small test place tree (Punjab: Lahore, Rawalpindi; Sindh: Karachi;
 * Islamabad Capital Territory: Islamabad).
 *
 * Partitions: action (boost, restrict, route, no place) | place (known at its level, known at
 * another level, unknown) | how many problems (none, one, several in one rule) | nulls
 */
class RulePlacesTest {

    private static List<String> problems(String rules) {
        return RulePlaces.problems(RuleFileParser.parse(rules).rules(), SmallData.tree());
    }

    @Nested
    class Fine {
        @Test
        void knownPlacesAtTheirLevels() {
            assertEquals(List.of(), problems("""
                    when sign shows "LESCO" then boost city Lahore by 0.9
                    when sign shows "SSGC" then restrict province to Sindh, Punjab
                    when sign shows "Liberty" then boost area Gulberg by 0.5
                    """));
        }

        @Test
        void routesAndActionsWithoutPlacesAreNotChecked() {
            assertEquals(List.of(), problems("""
                    when sign shows "M-2" then restrict route to "M-2"
                    when scene is private_house then refuse
                    when agreeing evidence < 2 at city then stop at province
                    when match age > 3 years then lower match by 0.5
                    """));
        }

        @Test
        void quotedNameWithSpaces() {
            assertEquals(List.of(), problems(
                    "when sign shows \"ICT\" then boost province \"Islamabad Capital Territory\" by 0.5"));
        }
    }

    @Nested
    class Problems {
        @Test
        void unknownPlace() {
            assertEquals(List.of("line 1: city Atlantis is not in the place tree"),
                    problems("when sign shows \"X\" then boost city Atlantis by 0.5"));
        }

        @Test
        void placeAtAnotherLevel() {
            assertEquals(List.of("line 2: Lahore is a city, not a province"),
                    problems("\nwhen sign shows \"X\" then boost province Lahore by 0.5"));
        }

        @Test
        void everyBadPlaceInARestrictIsListed() {
            assertEquals(List.of("line 1: Lahore is a city, not a province",
                            "line 1: province Gilgit is not in the place tree"),
                    problems("when sign shows \"X\" then restrict province to Sindh, Lahore, Gilgit"));
        }

        @Test
        void rootIsNotAProvince() {
            assertEquals(List.of("line 1: Pakistan is the whole country, not a province"),
                    problems("when sign shows \"X\" then boost province Pakistan by 0.5"));
        }
    }

    @Test
    void nullsAreRejected() {
        List<Rule> none = List.of();
        assertThrows(NullPointerException.class, () -> RulePlaces.problems(null, SmallData.tree()));
        assertThrows(NullPointerException.class, () -> RulePlaces.problems(none, null));
    }
}
