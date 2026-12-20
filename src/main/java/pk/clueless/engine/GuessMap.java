package pk.clueless.engine;

import java.util.Collection;

import pk.clueless.dsl.ast.Level;

/**
 * The scores for where one photo was taken, over the place hierarchy of a
 * {@link pk.clueless.geo.PlaceTree}.
 *
 * <p>Every place below the root has a score in [0, 1], and the scores of brothers (places with
 * the same parent) always add up to 1. A score is conditional on the parent: "Punjab 0.6,
 * Lahore 0.7" means 60% sure it is Punjab and, if it is Punjab, 70% sure it is Lahore, so
 * Lahore overall is 0.6 &times; 0.7 = 0.42. A new map starts with every group of brothers
 * equal (seven provinces start at 1/7 each).
 *
 * <p>Thread safety: several clue agents change the same map at once, so implementations
 * must make every method atomic (the planned implementation does each change entirely
 * inside one write lock and each read inside a read lock). Boosts multiply and rescale,
 * so the final scores do not depend on the order the changes arrive in.
 *
 * <p>Only PROVINCE, CITY and AREA are scored; routes are not part of the map.
 */
public interface GuessMap {

    /**
     * Pushes the guess toward a place.
     *
     * <p>The strength becomes a multiplier {@code factor = 1 / (1 - strength)}, so 0.5 gives
     * &times;2, 0.8 gives &times;5 and 0.9 gives &times;10. The place's score and the score of
     * each of its ancestors below the root are multiplied by that factor, and then each group of
     * brothers that was touched is rescaled so it adds up to 1 again. Example: seven provinces at
     * 1/7, a boost of 0.9 on Lahore makes Punjab 10 / (10 + 6) = 0.63.
     *
     * @param level    the level of {@code place}; PROVINCE, CITY or AREA; not null
     * @param place    a place in the tree at {@code level}; not null
     * @param strength how strong the push is, in the open range (0, 1)
     * @throws NullPointerException     if level or place is null
     * @throws IllegalArgumentException if strength is not in (0, 1), level is ROUTE, or the
     *                                  place is not in the tree at {@code level}; the map is
     *                                  unchanged when this is thrown
     */
    void boost(Level level, String place, double strength);

    /**
     * Rules out every place at a level except the allowed ones.
     *
     * <p>Every place at {@code level} not in {@code allowedPlaces} gets score 0, and so does every
     * ancestor that has no allowed place under it. Each group of brothers that still has a
     * non-zero score is then rescaled to add up to 1.
     *
     * @param level         PROVINCE, CITY or AREA; not null
     * @param allowedPlaces the places to keep; not null, not empty, no null elements, and at
     *                      least one of them is in the tree at {@code level}. Not modified.
     * @throws NullPointerException     if level, allowedPlaces or one of its elements is null
     * @throws IllegalArgumentException if level is ROUTE, allowedPlaces is empty, or none of the
     *                                  allowed places is at {@code level}; the map is unchanged
     *                                  when this is thrown
     */
    void restrict(Level level, Collection<String> allowedPlaces);

    /**
     * Reads one place's score.
     *
     * @param level the level to look at; not null
     * @param place a place name; not null
     * @return the place's score relative to its brothers, in [0, 1]; 0 if the place is unknown,
     *         is not at {@code level}, or {@code level} is ROUTE
     * @throws NullPointerException if level or place is null
     */
    double score(Level level, String place);
}
