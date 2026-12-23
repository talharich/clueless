package pk.clueless.engine;

import java.util.Objects;
import java.util.Set;

import pk.clueless.dsl.ast.Rule;

/**
 * A rule whose conditions all held for a photo, with a plain explanation for the
 * evidence report, e.g. "line 8: sign shows LESCO -> boost city Lahore by 0.9". Immutable.
 *
 * @param rule        the rule that fired; not null
 * @param explanation what it did, starting with the rule's line number; not null or blank
 * @param texts       the texts of the clues that made its conditions true: a clue's sign text if
 *                    it has one, else its own value. Empty for a rule about the clues as a whole.
 *                    Reports show only sign text that is here or matched the map. Not null, no
 *                    null or blank elements; copied.
 */
public record FiredRule(Rule rule, String explanation, Set<String> texts) {

    /**
     * Makes a fired rule.
     *
     * @throws NullPointerException     if an argument or text is null
     * @throws IllegalArgumentException if explanation or a text is blank
     */
    public FiredRule {
        Objects.requireNonNull(rule, "rule must not be null");
        Objects.requireNonNull(explanation, "explanation must not be null");
        texts = Set.copyOf(Objects.requireNonNull(texts, "texts must not be null"));
        if (explanation.isBlank()) {
            throw new IllegalArgumentException("explanation must not be blank");
        }
        if (texts.stream().anyMatch(String::isBlank)) {
            throw new IllegalArgumentException("a text must not be blank");
        }
    }

    /**
     * Makes a fired rule with no texts.
     *
     * @throws NullPointerException     if rule or explanation is null
     * @throws IllegalArgumentException if explanation is blank
     */
    public FiredRule(Rule rule, String explanation) {
        this(rule, explanation, Set.of());
    }
}
