package pk.clueless.engine;

import java.util.List;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicInteger;

import pk.clueless.dsl.ast.Level;
import pk.clueless.geo.PlaceTree;

/** The small test tree, counting how often ancestorAt is asked (each ask re-checks the whole tree). */
final class CountingPlaceTree implements PlaceTree {

    final AtomicInteger asks = new AtomicInteger();
    private final PlaceTree tree = SmallData.tree();

    @Override
    public boolean exists(String place) {
        return tree.exists(place);
    }

    @Override
    public Optional<String> ancestorAt(String place, Level level) {
        asks.incrementAndGet();
        return tree.ancestorAt(place, level);
    }

    @Override
    public List<String> childrenOf(String place) {
        return tree.childrenOf(place);
    }
}
