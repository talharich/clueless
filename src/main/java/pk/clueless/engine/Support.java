package pk.clueless.engine;

import java.util.Objects;
import java.util.Set;

import pk.clueless.dsl.ast.Level;

/**
 * One boost the rule engine made on a guess map, and the sign texts behind it, so the vote can
 * tell whether two evidence types rest on the same sign. Immutable: the set is copied.
 *
 * <p>A clue's own boost has the clue's {@link pk.clueless.dto.Clue#sourceText() source text} as
 * its only sign (none if the clue has none). A rule's boost has the source texts of the clues
 * that made its conditions true, for example the sign "LESCO Office" behind
 * {@code when sign shows "LESCO"}.
 *
 * @param level    the level boosted: PROVINCE, CITY or AREA; not null
 * @param place    the place boosted; not null or blank
 * @param strength the strength passed to the map, in the open range (0, 1)
 * @param signs    the sign texts behind the boost; empty if it came from no sign (a looks-like
 *                 guess, say). Not null, no null or blank elements.
 */
public record Support(Level level, String place, double strength, Set<String> signs) {

    /**
     * Makes a support entry, copying the signs.
     *
     * @throws NullPointerException     if an argument or sign is null
     * @throws IllegalArgumentException if level is ROUTE, place or a sign is blank, or strength is
     *                                  not inside (0, 1)
     */
    public Support {
        Objects.requireNonNull(level, "level must not be null");
        Objects.requireNonNull(place, "place must not be null");
        signs = Set.copyOf(Objects.requireNonNull(signs, "signs must not be null"));
        if (level == Level.ROUTE) {
            throw new IllegalArgumentException("routes are not boosted");
        }
        if (place.isBlank()) {
            throw new IllegalArgumentException("place must not be blank");
        }
        if (!(strength > 0.0 && strength < 1.0)) {
            throw new IllegalArgumentException("strength must be inside (0, 1), got " + strength);
        }
        if (signs.stream().anyMatch(String::isBlank)) {
            throw new IllegalArgumentException("a sign must not be blank");
        }
    }
}
