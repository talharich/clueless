package pk.clueless.engine;

import java.util.List;
import java.util.function.Supplier;

import pk.clueless.dsl.ast.Rule;
import pk.clueless.dto.Clue;
import pk.clueless.geo.GuessMap;
import pk.clueless.geo.PlaceTree;

/**
 * Recursive zoom-in search.
 */
public final class ZoomSearch {

    public static final int MAX_DEPTH = 3;
    public static final int TOP_K = 2;
    public static final double MIN_SHARE = 0.3;

    public ZoomSearch(RuleEngine engine, PlaceTree places, Supplier<GuessMap> mapFactory) {
    }

    public SearchResult search(List<Rule> rules, List<Clue> photoClues, CandidateChecker checker) {
        throw new UnsupportedOperationException("not written yet");
    }
}
