package pk.clueless.geo;

import java.util.Collection;
import java.util.List;
import java.util.Map;

import pk.clueless.dsl.ast.Level;

/**
 * The guess map for one photo.
 */
public final class ScoredGuessMap implements GuessMap {

    /**
     * Makes a map over a place tree.
     */
    public ScoredGuessMap(PlaceTree tree) {
    }

    @Override
    public void boost(Level level, String place, double strength) {
        throw new UnsupportedOperationException("not written yet");
    }

    @Override
    public void restrict(Level level, Collection<String> allowedPlaces) {
        throw new UnsupportedOperationException("not written yet");
    }

    @Override
    public double score(Level level, String place) {
        throw new UnsupportedOperationException("not written yet");
    }

    @Override
    public List<ScoredPlace> topPath() {
        throw new UnsupportedOperationException("not written yet");
    }

    @Override
    public Map<String, Double> childShares(String parent) {
        throw new UnsupportedOperationException("not written yet");
    }
}
