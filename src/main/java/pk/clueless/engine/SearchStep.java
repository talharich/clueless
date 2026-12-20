package pk.clueless.engine;

import java.util.Objects;

import pk.clueless.dsl.ast.Level;

/**
 * One candidate the zoom search checked. Immutable.
 *
 * @param place     the candidate; not null or blank
 * @param level     its level: PROVINCE, CITY or AREA; not null
 * @param share     its share among its brothers when it was picked, in [0, 1]
 * @param clueCount how many clues the checker returned for it, 0 or more (0 if the checker failed)
 */
public record SearchStep(String place, Level level, double share, int clueCount) {

    /**
     * Makes a search step.
     *
     * @throws NullPointerException     if place or level is null
     * @throws IllegalArgumentException if place is blank, level is ROUTE, share is outside [0, 1]
     *                                  or NaN, or clueCount is negative
     */
    public SearchStep {
        Objects.requireNonNull(place, "place must not be null");
        Objects.requireNonNull(level, "level must not be null");
        if (place.isBlank()) {
            throw new IllegalArgumentException("place must not be blank");
        }
        if (level == Level.ROUTE) {
            throw new IllegalArgumentException("routes are not searched");
        }
        if (!(share >= 0.0 && share <= 1.0)) {
            throw new IllegalArgumentException("share must be in [0, 1], got " + share);
        }
        if (clueCount < 0) {
            throw new IllegalArgumentException("clueCount must be >= 0, got " + clueCount);
        }
    }
}
