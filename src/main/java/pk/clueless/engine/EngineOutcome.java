package pk.clueless.engine;

import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;

import pk.clueless.dsl.ast.Level;

/**
 * What the rule engine decided for one photo, apart from the score changes it made to the
 * guess map. Immutable: the collections are copied when the outcome is made.
 *
 * @param refused       true if a refuse rule fired; the guess map was then not touched
 * @param stopAt        the deepest level the answer may reach, if a stop rule fired; not null
 * @param allowedRoutes the routes the photo may be on; empty means no route restriction; not null
 * @param fired         the rules that fired, in the order they were applied; not null
 * @param warnings      problems that were skipped over (for example a rule naming an unknown
 *                      place); not null
 * @param support       every boost made on the guess map, in the order made, with the sign texts
 *                      behind it; empty when refused; not null
 */
public record EngineOutcome(boolean refused, Optional<Level> stopAt, Set<String> allowedRoutes,
                            List<FiredRule> fired, List<String> warnings, List<Support> support) {

    /**
     * Makes an outcome, copying the collections.
     *
     * @throws NullPointerException     if any argument or collection element is null
     * @throws IllegalArgumentException if refused is true but a stop level, route restriction
     *                                  or support is also given
     */
    public EngineOutcome {
        Objects.requireNonNull(stopAt, "stopAt must not be null (use Optional.empty())");
        allowedRoutes = Set.copyOf(Objects.requireNonNull(allowedRoutes, "allowedRoutes must not be null"));
        fired = List.copyOf(Objects.requireNonNull(fired, "fired must not be null"));
        warnings = List.copyOf(Objects.requireNonNull(warnings, "warnings must not be null"));
        support = List.copyOf(Objects.requireNonNull(support, "support must not be null"));
        if (refused && (stopAt.isPresent() || !allowedRoutes.isEmpty() || !support.isEmpty())) {
            throw new IllegalArgumentException("a refused outcome has no stop level, routes or support");
        }
    }

    /**
     * Makes an outcome that records no boosts.
     *
     * @throws NullPointerException     if any argument or collection element is null
     * @throws IllegalArgumentException if refused is true but a stop level or route
     *                                  restriction is also given
     */
    public EngineOutcome(boolean refused, Optional<Level> stopAt, Set<String> allowedRoutes,
                         List<FiredRule> fired, List<String> warnings) {
        this(refused, stopAt, allowedRoutes, fired, warnings, List.of());
    }
}
