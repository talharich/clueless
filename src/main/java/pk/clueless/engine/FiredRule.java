package pk.clueless.engine;

import java.util.Objects;

import pk.clueless.dsl.ast.Rule;

/**
 * A rule whose conditions all held for a photo, with a plain explanation for the
 * evidence report, e.g. "line 8: sign shows LESCO -> boost city Lahore by 0.9". Immutable.
 *
 * @param rule        the rule that fired; not null
 * @param explanation what it did, starting with the rule's line number; not null or blank
 */
public record FiredRule(Rule rule, String explanation) {

    /**
     * Makes a fired rule.
     *
     * @throws NullPointerException     if rule or explanation is null
     * @throws IllegalArgumentException if explanation is blank
     */
    public FiredRule {
        Objects.requireNonNull(rule, "rule must not be null");
        Objects.requireNonNull(explanation, "explanation must not be null");
        if (explanation.isBlank()) {
            throw new IllegalArgumentException("explanation must not be blank");
        }
    }
}
