package pk.clueless.dsl;

import java.util.ArrayList;
import java.util.List;

import org.antlr.v4.runtime.Token;
import org.antlr.v4.runtime.tree.TerminalNode;

import pk.clueless.dsl.ast.Action;
import pk.clueless.dsl.ast.Condition;
import pk.clueless.dsl.ast.Level;
import pk.clueless.dsl.ast.Rule;

/**
 * Turns one parse tree rule (made by the ANTLR parser) into an immutable {@link Rule}.
 *
 * It only accepts trees with no syntax errors in them. Problems with meaning
 * (a boost of 1.5, a broken regex, "3.5 years") are reported as {@link MeaningException}.
 */
final class AstBuilder {

    /** A rule that follows the grammar but makes no sense. Carries where it happened. */
    static final class MeaningException extends Exception {
        private final int line;
        private final int column;

        MeaningException(Token at, String message) {
            super(message);
            this.line = at.getLine();
            this.column = at.getCharPositionInLine();
        }

        int line() {
            return line;
        }

        int column() {
            return column;
        }
    }

    private AstBuilder() {
    }

    /**
     * Builds a rule from its parse tree.
     *
     * @param ctx a rule parse tree with no syntax errors in it; not null
     * @return the rule, never null
     * @throws MeaningException if the rule parses but one of its values is not allowed
     */
    static Rule buildRule(RulesParser.Rule_Context ctx) throws MeaningException {
        List<Condition> conditions = new ArrayList<>();
        for (RulesParser.ConditionContext c : ctx.condition()) {
            conditions.add(buildCondition(c));
        }
        Action action = buildAction(ctx.action());
        try {
            return new Rule(conditions, action, ctx.getStart().getLine());
        } catch (IllegalArgumentException e) {
            throw new MeaningException(ctx.getStart(), e.getMessage());
        }
    }

    private static Condition buildCondition(RulesParser.ConditionContext c) throws MeaningException {
        try {
            if (c instanceof RulesParser.SignShowsContext x) {
                return new Condition.SignShows(text(x.STRING()));
            }
            if (c instanceof RulesParser.SignMatchesContext x) {
                return new Condition.SignMatches(text(x.STRING()));
            }
            if (c instanceof RulesParser.SignHasCodeContext x) {
                return new Condition.SignHasCode(text(x.STRING()));
            }
            if (c instanceof RulesParser.ScriptIsContext x) {
                return new Condition.ScriptIs(x.IDENT().getText());
            }
            if (c instanceof RulesParser.LandmarkIsContext x) {
                return new Condition.LandmarkIs(text(x.STRING()));
            }
            if (c instanceof RulesParser.SceneShowsContext x) {
                return new Condition.SceneShows(text(x.STRING()));
            }
            if (c instanceof RulesParser.SceneIsContext x) {
                return new Condition.SceneIs(x.IDENT().getText());
            }
            if (c instanceof RulesParser.MatchAgeOverContext x) {
                return new Condition.MatchAgeOver(wholeNumber(x.NUMBER(), "years"));
            }
            if (c instanceof RulesParser.AgreeingEvidenceBelowContext x) {
                return new Condition.AgreeingEvidenceBelow(wholeNumber(x.NUMBER(), "evidence count"), level(x.level()));
            }
            if (c instanceof RulesParser.CluesDisagreeContext x) {
                return new Condition.CluesDisagree(level(x.level()));
            }
        } catch (IllegalArgumentException e) {
            // covers bad regexes (PatternSyntaxException) and out-of-range values
            throw new MeaningException(c.getStart(), e.getMessage());
        }
        throw new IllegalStateException("grammar has a condition the builder doesn't handle: " + c.getText());
    }

    private static Action buildAction(RulesParser.ActionContext a) throws MeaningException {
        try {
            if (a instanceof RulesParser.BoostContext x) {
                return new Action.Boost(level(x.level()), place(x.place()), decimal(x.NUMBER()));
            }
            if (a instanceof RulesParser.RestrictContext x) {
                List<String> places = new ArrayList<>();
                for (RulesParser.PlaceContext p : x.place()) {
                    places.add(place(p));
                }
                return new Action.Restrict(level(x.level()), places);
            }
            if (a instanceof RulesParser.LowerContext x) {
                return new Action.Lower(lowerTarget(x.lowerTarget()), decimal(x.NUMBER()));
            }
            if (a instanceof RulesParser.StopAtContext x) {
                return new Action.StopAt(level(x.level()));
            }
            if (a instanceof RulesParser.RefuseContext) {
                return new Action.Refuse();
            }
        } catch (IllegalArgumentException e) {
            throw new MeaningException(a.getStart(), e.getMessage());
        }
        throw new IllegalStateException("grammar has an action the builder doesn't handle: " + a.getText());
    }

    private static Level level(RulesParser.LevelContext l) {
        if (l.PROVINCE() != null) {
            return Level.PROVINCE;
        }
        if (l.CITY() != null) {
            return Level.CITY;
        }
        if (l.AREA() != null) {
            return Level.AREA;
        }
        return Level.ROUTE;
    }

    private static Action.LowerTarget lowerTarget(RulesParser.LowerTargetContext t) {
        if (t instanceof RulesParser.LowerDisagreeingCluesContext) {
            return Action.LowerTarget.DISAGREEING_CLUES;
        }
        return Action.LowerTarget.MATCH;
    }

    private static String place(RulesParser.PlaceContext p) {
        return p.STRING() != null ? text(p.STRING()) : p.IDENT().getText();
    }

    /** Removes the surrounding quotes and undoes backslash escapes. */
    private static String text(TerminalNode string) {
        String raw = string.getText();
        String inner = raw.substring(1, raw.length() - 1);
        StringBuilder out = new StringBuilder(inner.length());
        for (int i = 0; i < inner.length(); i++) {
            char ch = inner.charAt(i);
            if (ch == '\\' && i + 1 < inner.length()) {
                i++;
                ch = inner.charAt(i);
            }
            out.append(ch);
        }
        return out.toString();
    }

    private static double decimal(TerminalNode number) {
        return Double.parseDouble(number.getText());
    }

    private static int wholeNumber(TerminalNode number, String what) throws MeaningException {
        String s = number.getText();
        if (s.contains(".")) {
            throw new MeaningException(number.getSymbol(), what + " must be a whole number, got " + s);
        }
        try {
            return Integer.parseInt(s);
        } catch (NumberFormatException e) {
            throw new MeaningException(number.getSymbol(), what + " is too large: " + s);
        }
    }
}
