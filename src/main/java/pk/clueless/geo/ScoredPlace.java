package pk.clueless.geo;

import java.util.Objects;

import pk.clueless.dsl.ast.Level;

/**
 * A place with its share among its brothers, as read from a {@link GuessMap}. Immutable.
 *
 * @param place the place name; not null or blank
 * @param level the place's level: PROVINCE, CITY or AREA; not null
 * @param share the place's share among its brothers, in [0, 1]
 */
public record ScoredPlace(String place, Level level, double share) {

    /**
     * Makes a scored place.
     *
     * @throws NullPointerException     if place or level is null
     * @throws IllegalArgumentException if place is blank, level is ROUTE, or share is outside
     *                                  [0, 1] or NaN
     */
    public ScoredPlace {
        Objects.requireNonNull(place, "place must not be null");
        Objects.requireNonNull(level, "level must not be null");
        if (place.isBlank()) {
            throw new IllegalArgumentException("place must not be blank");
        }
        if (level == Level.ROUTE) {
            throw new IllegalArgumentException("routes are not scored");
        }
        if (!(share >= 0.0 && share <= 1.0)) {
            throw new IllegalArgumentException("share must be in [0, 1], got " + share);
        }
    }
}
