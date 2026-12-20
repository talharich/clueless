package pk.clueless.verdict;

import java.util.List;
import java.util.function.Supplier;

import pk.clueless.dsl.ast.Rule;
import pk.clueless.engine.RuleEngine;
import pk.clueless.engine.SearchResult;
import pk.clueless.geo.GuessMap;
import pk.clueless.geo.PlaceTree;

/** The 2-of-3 vote. */
public final class Voter {

    public Voter(RuleEngine engine, PlaceTree places) {
    }

    public Verdict vote(SearchResult result, List<Rule> rules, Supplier<GuessMap> mapFactory) {
        throw new UnsupportedOperationException("not written yet");
    }
}
