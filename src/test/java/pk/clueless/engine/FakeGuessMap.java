package pk.clueless.engine;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Deque;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.Collections;

import pk.clueless.dsl.ast.Level;
import pk.clueless.geo.GuessMap;
import pk.clueless.geo.ScoredPlace;

/**
 * A hand-written guess map for tests. It records every call in order, and also keeps
 * simple scores using the agreed maths (boost by 1/(1-w) on the place and its ancestors,
 * then rescale brothers) so tests can check that a city boost also raised its province.
 * Not thread safe; tests use it from one thread.
 */
final class FakeGuessMap implements GuessMap {

    /** One recorded call. {@code allowed} is empty for boosts; {@code strength} is 0 for restricts. */
    record Call(String kind, Level level, String place, double strength, List<String> allowed) {
    }

    private final FakePlaceTree tree;
    private final List<Call> calls = new ArrayList<>();
    private final Map<String, Double> scores = new HashMap<>();

    FakeGuessMap(FakePlaceTree tree) {
        this.tree = tree;
        Deque<String> todo = new ArrayDeque<>(List.of(FakePlaceTree.ROOT));
        while (!todo.isEmpty()) {
            List<String> kids = tree.childrenOf(todo.pop());
            for (String kid : kids) {
                scores.put(kid, 1.0 / kids.size());
                todo.push(kid);
            }
        }
    }

    /** Every call, in the order it was made. */
    List<Call> calls() {
        return List.copyOf(calls);
    }

    /** Only the boost calls, in order. */
    List<Call> boosts() {
        return calls.stream().filter(c -> c.kind().equals("boost")).toList();
    }

    /** Only the restrict calls, in order. */
    List<Call> restricts() {
        return calls.stream().filter(c -> c.kind().equals("restrict")).toList();
    }

    @Override
    public void boost(Level level, String place, double strength) {
        calls.add(new Call("boost", level, place, strength, List.of()));
        double factor = 1.0 / (1.0 - strength);
        for (String p = place; p != null && !p.equals(FakePlaceTree.ROOT); p = tree.parentOf(p)) {
            scores.computeIfPresent(p, (k, v) -> v * factor);
            rescale(tree.parentOf(p));
        }
    }

    @Override
    public void restrict(Level level, Collection<String> allowedPlaces) {
        calls.add(new Call("restrict", level, null, 0.0, List.copyOf(allowedPlaces)));
        Set<String> allowed = Set.copyOf(allowedPlaces);
        for (String p : List.copyOf(scores.keySet())) {
            if (isAt(p, level) && !allowed.contains(p)) {
                scores.put(p, 0.0);
                rescale(tree.parentOf(p));
            }
        }
    }

    @Override
    public double score(Level level, String place) {
        return isAt(place, level) ? scores.get(place) : 0.0;
    }

    @Override
    public List<ScoredPlace> topPath() {
        List<ScoredPlace> path = new ArrayList<>();
        String at = FakePlaceTree.ROOT;
        while (true) {
            Map<String, Double> kids = childShares(at);
            if (kids.isEmpty() || kids.values().iterator().next() == 0.0) {
                return List.copyOf(path);
            }
            Map.Entry<String, Double> best = kids.entrySet().iterator().next();
            at = best.getKey();
            path.add(new ScoredPlace(at, levelOf(at), best.getValue()));
        }
    }

    @Override
    public Map<String, Double> childShares(String parent) {
        Map<String, Double> out = new LinkedHashMap<>();
        tree.childrenOf(parent).stream()
                .sorted(Comparator.comparing((String k) -> -scores.get(k)).thenComparing(k -> k))
                .forEach(k -> out.put(k, scores.get(k)));
        return Collections.unmodifiableMap(out);
    }

    private Level levelOf(String place) {
        for (Level level : List.of(Level.PROVINCE, Level.CITY, Level.AREA)) {
            if (isAt(place, level)) {
                return level;
            }
        }
        throw new IllegalArgumentException(place);
    }

    private boolean isAt(String place, Level level) {
        return scores.containsKey(place) && tree.ancestorAt(place, level).filter(place::equals).isPresent();
    }

    private void rescale(String parentPlace) {
        List<String> brothers = tree.childrenOf(parentPlace);
        double sum = brothers.stream().mapToDouble(scores::get).sum();
        if (sum > 0) {
            brothers.forEach(b -> scores.put(b, scores.get(b) / sum));
        }
    }
}
