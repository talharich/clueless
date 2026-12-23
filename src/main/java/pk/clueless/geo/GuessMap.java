package pk.clueless.geo;

import java.util.Collection;
import java.util.List;
import java.util.Map;

import pk.clueless.dsl.ast.Level;

/**
 * The scores for where one photo was taken, over the place hierarchy of a {@link PlaceTree}.
 *
 * <p>Every place below the root has a share in [0, 1]: its part of the total among its
 * brothers (places with the same parent). The shares of brothers that are still possible add
 * up to 1. A share is conditional on the parent: "Punjab 0.6, Lahore 0.7" means 60% sure it
 * is Punjab and, if it is Punjab, 70% sure it is Lahore, so Lahore overall is
 * 0.6 &times; 0.7 = 0.42. A place is <i>ruled out</i> when a restrict removed it or one of
 * its ancestors; a ruled-out place has share 0 and no boost can bring it back. A new map starts
 * with every group of brothers equal (seven provinces start at 1/7 each).
 *
 * <p>Thread safety: several clue agents change the same map at once, so implementations
 * must make every method atomic. Boosts multiply and rescale, so the final shares do not
 * depend on the order the changes arrive in.
 *
 * <p>Only PROVINCE, CITY and AREA are scored; routes are not part of the map.
 */
public interface GuessMap {

    /**
     * Pushes the guess toward a place.
     *
     * <p>The strength becomes a multiplier {@code factor = 1 / (1 - strength)}, so 0.5 gives
     * &times;2, 0.8 gives &times;5 and 0.9 gives &times;10. The place's weight and the weight of
     * each of its ancestors below the root are multiplied by that factor, and the brothers of
     * each are rescaled so they add up to 1 again. Example: seven provinces at 1/7, a boost of
     * 0.9 on Lahore makes Punjab 10 / (10 + 6) = 0.63. A ruled-out place stays ruled out.
     *
     * @param level    the level of {@code place}: PROVINCE, CITY or AREA; not null
     * @param place    a place in the tree at exactly {@code level}; not null
     * @param strength how strong the push is, in the open range (0, 1)
     * @throws NullPointerException     if level or place is null
     * @throws IllegalArgumentException if strength is not in (0, 1), level is ROUTE, or the
     *                                  place is not in the tree at exactly {@code level}; the
     *                                  map is unchanged when this is thrown
     */
    void boost(Level level, String place, double strength);

    /**
     * Rules out every place at a level except the allowed ones.
     *
     * <p>Every place at {@code level} not in {@code allowedPlaces} is ruled out, and so is every
     * place at a shallower level that is not an ancestor of an allowed place (so "restrict city
     * to Lahore" also rules out every province except Punjab). The shares of the brothers that
     * are left are rescaled to add up to 1. Places already ruled out stay ruled out.
     *
     * @param level         PROVINCE, CITY or AREA; not null
     * @param allowedPlaces the places to keep, each in the tree at exactly {@code level}; not
     *                      null, not empty, no null elements. Not modified.
     * @throws NullPointerException     if level, allowedPlaces or one of its elements is null
     * @throws IllegalArgumentException if level is ROUTE, allowedPlaces is empty, or one of the
     *                                  allowed places is not in the tree at exactly
     *                                  {@code level}; the map is unchanged when this is thrown
     */
    void restrict(Level level, Collection<String> allowedPlaces);

    /**
     * Reads one place's share among its brothers.
     *
     * @param level the level to look at; not null
     * @param place a place name; not null
     * @return the share in [0, 1]; 0 if the place or one of its ancestors is ruled out, the
     *         place is unknown, it is not at exactly {@code level}, or {@code level} is ROUTE
     * @throws NullPointerException if level or place is null
     */
    double score(Level level, String place);

    /**
     * Follows the most likely path down the tree: starting at the root, repeatedly takes the
     * child with the highest share (ties go to the name that sorts first), down to the deepest
     * level. Stops early at a place with no children or whose children are all ruled out.
     *
     * @return the path below the root, shallowest first, as an unmodifiable list; each entry
     *         has the place, its level and its share. Empty if every province is ruled out.
     */
    List<ScoredPlace> topPath();

    /**
     * Lists every child of a place with its share.
     *
     * @param parent a place in the tree, or the root "Pakistan"; not null
     * @return an unmodifiable map from child name to share, iterating highest share first
     *         (ties by name); empty if the place has no children. If any child is not ruled
     *         out, the shares add up to 1; otherwise they are all 0.
     * @throws NullPointerException     if parent is null
     * @throws IllegalArgumentException if parent is not in the tree
     */
    Map<String, Double> childShares(String parent);
}
