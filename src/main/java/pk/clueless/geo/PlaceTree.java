package pk.clueless.geo;

import java.util.List;
import java.util.Optional;

import pk.clueless.dsl.ast.Level;

/**
 * The place hierarchy, read only: Pakistan, then provinces and territories, then cities
 * and towns, then areas. "Pakistan" is the root and has no {@link Level}; every other
 * place is at exactly one of PROVINCE, CITY or AREA. Routes (like the M-2) are not part
 * of the tree.
 *
 * Place names are unique across the whole tree and are compared exactly (case matters).
 *
 * Implementations must be immutable after construction, so they are safe to share
 * between threads.
 */
public interface PlaceTree {

    /**
     * Says whether a place is in the tree.
     *
     * @param place a place name; not null
     * @return true if the place is in the tree (including the root "Pakistan")
     * @throws NullPointerException if place is null
     */
    boolean exists(String place);

    /**
     * Finds the place at a given level on the path from the root to {@code place}.
     * For example "Lahore" at PROVINCE gives "Punjab", and "Lahore" at CITY gives "Lahore".
     *
     * @param place a place name; not null
     * @param level the level wanted; not null
     * @return the place itself if it is at {@code level}, its ancestor at {@code level} if it is
     *         deeper, or empty if the place is unknown, is the root, is shallower than
     *         {@code level}, or {@code level} is ROUTE
     * @throws NullPointerException if place or level is null
     */
    Optional<String> ancestorAt(String place, Level level);

    /**
     * Lists the places directly under a place.
     *
     * @param place a place name; not null
     * @return the children in a fixed order, as an unmodifiable list; empty if the place has
     *         no children or is unknown
     * @throws NullPointerException if place is null
     */
    List<String> childrenOf(String place);
}
