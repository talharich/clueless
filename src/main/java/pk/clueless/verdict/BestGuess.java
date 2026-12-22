package pk.clueless.verdict;

import java.util.List;
import java.util.Objects;

import pk.clueless.dsl.ast.Level;
import pk.clueless.geo.ScoredPlace;

/**
 * The most likely provinces and districts for a photo, from the combined guess map, for when the
 * vote does not lock. It is never an answer: reports show it only for PARTIAL and UNKNOWN
 * verdicts, labelled {@value #LABEL}. Immutable: the lists are copied.
 *
 * @param provinces up to {@value #TOP} provinces that have evidence behind them, most likely
 *                  first; share = the province's share of the country. Not null, not empty.
 * @param districts up to {@value #TOP} districts (CITY level) that have evidence behind them, most
 *                  likely first; share = the province's share times the district's share within
 *                  it. Empty when no evidence reaches district level. Not null.
 */
public record BestGuess(List<ScoredPlace> provinces, List<ScoredPlace> districts) {

    /** The most places listed at each level. */
    public static final int TOP = 3;

    /** How a best guess is labelled wherever it is shown. */
    public static final String LABEL = "best guess, not confirmed";

    /**
     * Makes a best guess, copying the lists.
     *
     * @throws NullPointerException     if a list or element is null
     * @throws IllegalArgumentException if there is no province, a list has more than TOP places,
     *                                  a place is at the wrong level, or a list is not sorted by
     *                                  share, highest first
     */
    public BestGuess {
        provinces = List.copyOf(Objects.requireNonNull(provinces, "provinces must not be null"));
        districts = List.copyOf(Objects.requireNonNull(districts, "districts must not be null"));
        if (provinces.isEmpty()) {
            throw new IllegalArgumentException("a best guess needs at least one province");
        }
        check(provinces, Level.PROVINCE, "provinces");
        check(districts, Level.CITY, "districts");
    }

    private static void check(List<ScoredPlace> places, Level level, String name) {
        if (places.size() > TOP) {
            throw new IllegalArgumentException(name + ": at most " + TOP + ", got " + places.size());
        }
        for (int i = 0; i < places.size(); i++) {
            if (places.get(i).level() != level) {
                throw new IllegalArgumentException(name + ": " + places.get(i).place() + " is not at " + level);
            }
            if (i > 0 && places.get(i).share() > places.get(i - 1).share()) {
                throw new IllegalArgumentException(name + " must be sorted by share, highest first");
            }
        }
    }
}
