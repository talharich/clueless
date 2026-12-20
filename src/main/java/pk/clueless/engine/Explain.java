package pk.clueless.engine;

import java.math.BigDecimal;
import java.util.Locale;
import java.util.stream.Collectors;

import pk.clueless.dsl.ast.Action;
import pk.clueless.dsl.ast.Condition;
import pk.clueless.dsl.ast.Level;
import pk.clueless.dsl.ast.Rule;

/**
 * Writes rules back out as plain text for the evidence report, e.g.
 * "line 8: sign shows LESCO -> boost city Lahore by 0.9". Stateless.
 */
final class Explain {

    private Explain() {
    }

    /** "line N: condition and condition -> action". */
    static String rule(Rule rule) {
        String conditions = rule.conditions().stream().map(Explain::condition).collect(Collectors.joining(" and "));
        return "line " + rule.line() + ": " + conditions + " -> " + action(rule.action());
    }

    static String condition(Condition condition) {
        return switch (condition) {
            case Condition.SignShows c -> "sign shows " + c.text();
            case Condition.SignMatches c -> "sign matches pattern " + c.regex();
            case Condition.SignHasCode c -> "sign has code " + c.code();
            case Condition.ScriptIs c -> "script is " + c.script();
            case Condition.LandmarkIs c -> "landmark is " + c.name();
            case Condition.SceneShows c -> "scene shows " + c.thing();
            case Condition.SceneIs c -> "scene is " + c.kind();
            case Condition.MatchAgeOver c -> "match age > " + c.years() + " years";
            case Condition.AgreeingEvidenceBelow c -> "agreeing evidence < " + c.count() + " at " + level(c.level());
            case Condition.CluesDisagree c -> "strong clues disagree at " + level(c.level());
        };
    }

    static String action(Action action) {
        return switch (action) {
            case Action.Boost a -> "boost " + level(a.level()) + " " + a.place() + " by " + number(a.strength());
            case Action.Restrict a -> "restrict " + level(a.level()) + " to " + String.join(", ", a.places());
            case Action.Lower a -> "lower " + (a.target() == Action.LowerTarget.MATCH ? "match" : "disagreeing clues")
                    + " by " + number(a.amount());
            case Action.StopAt a -> "stop at " + level(a.level());
            case Action.Refuse a -> "refuse";
        };
    }

    static String level(Level level) {
        return level.name().toLowerCase(Locale.ROOT);
    }

    /** 0.9 rather than 0.90000; whole numbers without ".0". */
    static String number(double d) {
        return BigDecimal.valueOf(d).stripTrailingZeros().toPlainString();
    }
}
