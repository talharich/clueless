package pk.clueless.dsl.ast;

import java.util.List;
import java.util.Objects;

/**
 * One parsed rule: when all conditions hold, do the action.
 *
 * @param conditions the conditions, joined by "and"; never empty, never changes after creation
 * @param action     what to do when every condition holds
 * @param line       the line in the rule file where the rule starts (1 or more), for error messages
 */
public record Rule(List<Condition> conditions, Action action, int line) {

    public Rule {
        conditions = List.copyOf(conditions); // defensive copy, unmodifiable
        if (conditions.isEmpty()) {
            throw new IllegalArgumentException("a rule needs at least one condition");
        }
        Objects.requireNonNull(action, "action");
        if (line < 1) {
            throw new IllegalArgumentException("line must be >= 1, got " + line);
        }
    }
}
