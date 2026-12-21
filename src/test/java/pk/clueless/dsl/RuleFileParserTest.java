package pk.clueless.dsl;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.file.Path;
import java.util.List;

import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;

import pk.clueless.dsl.ast.Action;
import pk.clueless.dsl.ast.Condition;
import pk.clueless.dsl.ast.Level;
import pk.clueless.dsl.ast.Rule;

/**
 * Tests for the rule language, grouped by input partition.
 *
 * Partitions:
 *   empty input | only comments/whitespace | valid rules (each condition and action type)
 *   | several conditions joined by "and" | syntax errors | meaning errors (boundary values)
 *   | mix of good and bad rules (recovery) | immutability of the result
 */
class RuleFileParserTest {

    private static Rule onlyRule(String source) {
        ParseResult r = RuleFileParser.parse(source);
        assertFalse(r.hasErrors(), () -> "unexpected errors: " + r.errors());
        assertEquals(1, r.rules().size());
        return r.rules().get(0);
    }

    @Nested
    class EmptyInput {
        @Test
        void emptyTextGivesNoRulesAndNoErrors() {
            ParseResult r = RuleFileParser.parse("");
            assertTrue(r.rules().isEmpty());
            assertFalse(r.hasErrors());
        }

        @Test
        void commentsAndBlankLinesOnlyGiveNoRules() {
            ParseResult r = RuleFileParser.parse("# just a comment\n\n   \n# another\n");
            assertTrue(r.rules().isEmpty());
            assertFalse(r.hasErrors());
        }
    }

    @Nested
    class ValidRules {
        @Test
        void coreRuleFileParsesAllTwelveRules() throws IOException {
            // the LESCO and 042 rules moved to the generated rules/reference.rules
            ParseResult r = RuleFileParser.parse(Path.of("rules", "core.rules"));
            assertFalse(r.hasErrors(), () -> "unexpected errors: " + r.errors());
            assertEquals(12, r.rules().size());
        }

        @Test
        void boostWithQuotedConditionAndBarePlace() {
            Rule rule = onlyRule("when sign shows \"LESCO\" then boost city Lahore by 0.9");
            assertEquals(List.of(new Condition.SignShows("LESCO")), rule.conditions());
            assertEquals(new Action.Boost(Level.CITY, "Lahore", 0.9), rule.action());
            assertEquals(1, rule.line());
        }

        @Test
        void restrictToSeveralPlaces() {
            Rule rule = onlyRule("when sign shows \"SSGC\" then restrict province to Sindh, Balochistan");
            assertEquals(new Action.Restrict(Level.PROVINCE, List.of("Sindh", "Balochistan")), rule.action());
        }

        @Test
        void lowerDisagreeingClues() {
            Rule rule = onlyRule("when strong clues disagree at province then lower disagreeing clues by 0.3");
            assertEquals(new Condition.CluesDisagree(Level.PROVINCE), rule.conditions().get(0));
            assertEquals(new Action.Lower(Action.LowerTarget.DISAGREEING_CLUES, 0.3), rule.action());
        }

        @Test
        void stopAndRefuseActions() {
            assertEquals(new Action.StopAt(Level.PROVINCE),
                    onlyRule("when agreeing evidence < 2 at city then stop at province").action());
            assertEquals(new Action.Refuse(),
                    onlyRule("when scene is private_house then refuse").action());
        }

        @Test
        void quotedPlaceWithSpaces() {
            Rule rule = onlyRule("when sign shows \"DG Khan\" then boost city \"Dera Ghazi Khan\" by 0.7");
            assertEquals(new Action.Boost(Level.CITY, "Dera Ghazi Khan", 0.7), rule.action());
        }

        @Test
        void severalConditionsJoinedByAnd() {
            Rule rule = onlyRule("when scene shows \"canal\" and scene shows \"wheat field\" "
                    + "then boost province Punjab by 0.5");
            assertEquals(List.of(new Condition.SceneShows("canal"), new Condition.SceneShows("wheat field")),
                    rule.conditions());
        }

        @Test
        void ruleCanSpanSeveralLines() {
            Rule rule = onlyRule("\n\nwhen sign has code \"042\"\n  then boost city Lahore\n  by 0.8");
            assertEquals(3, rule.line());
        }
    }

    @Nested
    class SyntaxErrors {
        @Test
        void missingThenIsReportedWithItsLine() {
            ParseResult r = RuleFileParser.parse("when sign shows \"LESCO\" boost city Lahore by 0.9");
            assertTrue(r.hasErrors());
            assertEquals(RuleError.Kind.SYNTAX, r.errors().get(0).kind());
            assertEquals(1, r.errors().get(0).line());
            assertTrue(r.rules().isEmpty());
        }

        @Test
        void unquotedTextIsAnError() {
            ParseResult r = RuleFileParser.parse("when sign shows LESCO then boost city Lahore by 0.9");
            assertTrue(r.hasErrors());
        }

        @Test
        void strayCharacterIsAnError() {
            ParseResult r = RuleFileParser.parse("when sign shows \"LESCO\" then boost city Lahore by 0.9 @");
            assertTrue(r.hasErrors());
        }

        @Test
        void unfinishedRuleAtEndOfFileIsAnError() {
            ParseResult r = RuleFileParser.parse("when sign shows \"LESCO\" then");
            assertTrue(r.hasErrors());
            assertTrue(r.rules().isEmpty());
        }
    }

    @Nested
    class MeaningErrorsAndBoundaries {
        @Test
        void boostOfOneOrMoreIsRejected() {
            ParseResult r = RuleFileParser.parse("when sign shows \"X\" then boost city Lahore by 1");
            assertEquals(RuleError.Kind.MEANING, r.errors().get(0).kind());
            assertTrue(r.rules().isEmpty());
        }

        @Test
        void boostOfZeroIsRejected() {
            assertTrue(RuleFileParser.parse("when sign shows \"X\" then boost city Lahore by 0").hasErrors());
        }

        @Test
        void boostJustBelowOneIsAllowed() {
            assertEquals(0.99, ((Action.Boost) onlyRule(
                    "when sign shows \"X\" then boost city Lahore by 0.99").action()).strength());
        }

        @Test
        void lowerByOneIsRejected() {
            assertTrue(RuleFileParser.parse("when match age > 3 years then lower match by 1").hasErrors());
        }

        @Test
        void fractionalYearsAreRejected() {
            ParseResult r = RuleFileParser.parse("when match age > 3.5 years then lower match by 0.5");
            assertEquals(RuleError.Kind.MEANING, r.errors().get(0).kind());
        }

        @Test
        void zeroAgreeingEvidenceIsRejected() {
            assertTrue(RuleFileParser.parse("when agreeing evidence < 0 at city then stop at province").hasErrors());
        }

        @Test
        void brokenRegexIsRejected() {
            ParseResult r = RuleFileParser.parse("when sign matches pattern \"[A-I\" then boost city Islamabad by 0.9");
            assertEquals(RuleError.Kind.MEANING, r.errors().get(0).kind());
        }
    }

    @Nested
    class Recovery {
        @Test
        void badRuleInTheMiddleDoesNotStopTheOthers() {
            String source = String.join("\n",
                    "when sign shows \"LESCO\" then boost city Lahore by 0.9",
                    "when sign shows \"CDA\" boost city Islamabad by 0.8",
                    "when sign has code \"042\" then boost city Lahore by 0.8");
            ParseResult r = RuleFileParser.parse(source);
            assertEquals(2, r.rules().size());
            assertEquals(1, r.rules().get(0).line());
            assertEquals(3, r.rules().get(1).line());
            assertTrue(r.errors().stream().allMatch(e -> e.line() == 2), () -> "errors: " + r.errors());
        }

        @Test
        void meaningErrorDoesNotStopTheOthers() {
            String source = "when sign shows \"A\" then boost city Lahore by 1.5\n"
                    + "when sign shows \"B\" then boost city Karachi by 0.5";
            ParseResult r = RuleFileParser.parse(source);
            assertEquals(1, r.rules().size());
            assertEquals(1, r.errors().size());
            assertEquals(1, r.errors().get(0).line());
        }
    }

    @Nested
    class Immutability {
        @Test
        void ruleConditionsCannotBeChanged() {
            Rule rule = onlyRule("when sign shows \"LESCO\" then boost city Lahore by 0.9");
            assertThrows(UnsupportedOperationException.class,
                    () -> rule.conditions().add(new Condition.SignShows("X")));
        }

        @Test
        void resultListsCannotBeChanged() {
            ParseResult r = RuleFileParser.parse("when scene is private_house then refuse");
            assertThrows(UnsupportedOperationException.class, () -> r.rules().clear());
            assertThrows(UnsupportedOperationException.class, () -> r.errors().clear());
        }

        @Test
        void restrictCopiesTheListItWasGiven() {
            List<String> places = new java.util.ArrayList<>(List.of("Sindh"));
            Action.Restrict restrict = new Action.Restrict(Level.PROVINCE, places);
            places.add("Punjab");
            assertEquals(List.of("Sindh"), restrict.places());
            assertInstanceOf(List.class, restrict.places());
        }
    }
}
