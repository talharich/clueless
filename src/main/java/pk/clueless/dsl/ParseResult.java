package pk.clueless.dsl;

import java.util.List;

import pk.clueless.dsl.ast.Rule;

/**
 * What came out of parsing a rule file: the rules that were fine, and the errors for the ones that weren't.
 * A bad rule never stops the good rules around it from loading.
 *
 * @param rules  the rules that parsed and made sense, in file order; unmodifiable
 * @param errors every problem found, in file order; unmodifiable
 */
public record ParseResult(List<Rule> rules, List<RuleError> errors) {

    public ParseResult {
        rules = List.copyOf(rules);
        errors = List.copyOf(errors);
    }

    /** @return true if at least one problem was found */
    public boolean hasErrors() {
        return !errors.isEmpty();
    }
}
