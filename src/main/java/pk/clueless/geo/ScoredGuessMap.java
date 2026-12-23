package pk.clueless.geo;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.Comparator;
import java.util.Deque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeSet;
import java.util.concurrent.locks.ReentrantReadWriteLock;

import pk.clueless.dsl.ast.Level;

/**
 * The guess map for one photo, over a fixed place tree: Pakistan, then provinces, cities and
 * areas. Mutable and thread safe.
 *
 * <h2>Representation</h2>
 * Each place below the root has a <i>log-weight</i>. Every log-weight starts at 0. A boost of
 * strength w adds {@code log(1 / (1 - w))} to the place and to each of its ancestors below the
 * root, which is the doc's boost factor (0.5 gives &times;2, 0.8 gives &times;5, 0.9 gives
 * &times;10) in log form. A ruled-out place has log-weight negative infinity, and adding to
 * negative infinity leaves it there. Shares are not stored. They are worked out on each read
 * by normalising a group of brothers with log-sum-exp (subtract the largest weight before
 * {@code exp}).
 *
 * <p>Why: every update is just an addition, or a move to negative infinity, so any order of
 * the same updates gives the same weights, up to floating point rounding. That keeps
 * concurrent updates easy to reason about. Log space also means thousands of strong boosts
 * never overflow, where multiplying raw weights would.
 *
 * <h2>Abstraction function</h2>
 * AF(parent, levelOf, children, logWeight) = the guess map where place p (any key of levelOf)
 * is at level levelOf(p) under parent(p), and
 * <pre>
 *   share(p) = 0                                             if logWeight(q) = -inf for p or any ancestor q of p
 *            = exp(logWeight(p) - m) / sum over brothers b of exp(logWeight(b) - m)    otherwise,
 * </pre>
 * where the brothers are children(parent(p)), including p, and m is their largest log-weight.
 *
 * <h2>Rep invariant</h2>
 * <ul>
 *   <li>levelOf, parent and logWeight have exactly the same keys: every place below the root.
 *       The root is not a key.</li>
 *   <li>Every log-weight is a number or negative infinity: never NaN and never positive
 *       infinity.</li>
 *   <li>children maps the root and every place with children to a non-empty list, and each
 *       child's parent and level agree with its position (root's children are PROVINCE, theirs
 *       CITY, theirs AREA).</li>
 * </ul>
 *
 * <h2>Safety from rep exposure</h2>
 * All fields are private and final. parent, levelOf and children (and the lists inside it) are
 * unmodifiable copies made in the constructor. logWeight is never returned. Every method
 * returns a new unmodifiable list or map, or a primitive.
 *
 * <h2>Thread safety</h2>
 * The tree structure (parent, levelOf, children) is unmodifiable and is set in final fields
 * in the constructor, so every thread sees it complete and can read it without locking. The
 * only mutable state is logWeight. It is changed only while holding the write lock of
 * {@code lock}, and read only while holding the read lock. So a boost or restrict (check
 * arguments, then update several weights) is never interleaved with another update. A reader
 * never sees a half-done update, such as a city boosted but its province not yet. Locks are
 * not held while calling out to other objects, so there is no lock-ordering risk.
 */
public final class ScoredGuessMap implements GuessMap {

    private static final List<Level> LEVEL_BY_DEPTH = List.of(Level.PROVINCE, Level.CITY, Level.AREA);

    private final String root;
    private final Map<String, String> parent;
    private final Map<String, Level> levelOf;
    private final Map<String, List<String>> children;
    private final Map<String, Double> logWeight; // guarded by lock
    private final ReentrantReadWriteLock lock = new ReentrantReadWriteLock();

    /**
     * Makes a map over a place tree, with every group of brothers equal. Walks the tree once from
     * the root "Pakistan" using {@link PlaceTree#childrenOf}, and copies what it needs, so later
     * changes to the tree object do not affect this map.
     *
     * @param tree the place hierarchy; not null. Its root's children are provinces, theirs
     *             cities, theirs areas.
     * @throws NullPointerException     if tree is null
     * @throws IllegalArgumentException if a place name appears more than once in the tree (the
     *                                  message lists the repeated names), or the tree goes
     *                                  deeper than AREA
     */
    public ScoredGuessMap(PlaceTree tree) {
        Objects.requireNonNull(tree, "tree must not be null");
        this.root = "Pakistan";
        Map<String, String> parents = new HashMap<>();
        Map<String, Level> levels = new HashMap<>();
        Map<String, List<String>> kids = new HashMap<>();
        Set<String> repeated = new TreeSet<>();

        Deque<String> todo = new ArrayDeque<>(List.of(root));
        Map<String, Integer> depth = new HashMap<>(Map.of(root, 0));
        while (!todo.isEmpty()) {
            String place = todo.removeFirst();
            List<String> placeKids = List.copyOf(tree.childrenOf(place));
            if (placeKids.isEmpty()) {
                continue;
            }
            int kidDepth = depth.get(place);
            if (kidDepth >= LEVEL_BY_DEPTH.size()) {
                throw new IllegalArgumentException("the tree goes deeper than area under " + place);
            }
            kids.put(place, placeKids);
            for (String kid : placeKids) {
                if (kid.equals(root) || levels.containsKey(kid)) {
                    repeated.add(kid);
                    continue; // don't walk a repeated name twice
                }
                parents.put(kid, place);
                levels.put(kid, LEVEL_BY_DEPTH.get(kidDepth));
                depth.put(kid, kidDepth + 1);
                todo.addLast(kid);
            }
        }
        if (!repeated.isEmpty()) {
            throw new IllegalArgumentException("place names must be unique, but these appear more than once: "
                    + String.join(", ", repeated));
        }
        this.parent = Map.copyOf(parents);
        this.levelOf = Map.copyOf(levels);
        this.children = Map.copyOf(kids);
        Map<String, Double> weights = new HashMap<>();
        levels.keySet().forEach(p -> weights.put(p, 0.0));
        this.logWeight = weights;
        checkRep();
    }

    /** Checks the rep invariant with assert, so it costs nothing unless assertions are on (tests run with -ea). */
    private void checkRep() {
        assert levelOf.keySet().equals(parent.keySet()) : "levelOf and parent disagree";
        assert levelOf.keySet().equals(logWeight.keySet()) : "levelOf and logWeight disagree";
        assert !levelOf.containsKey(root) : "root has a level";
        for (Map.Entry<String, Double> e : logWeight.entrySet()) {
            double w = e.getValue();
            assert !Double.isNaN(w) && w != Double.POSITIVE_INFINITY : e.getKey() + " has weight " + w;
        }
        for (Map.Entry<String, List<String>> e : children.entrySet()) {
            assert !e.getValue().isEmpty() : e.getKey() + " has an empty child list";
            int expected = e.getKey().equals(root) ? 0 : LEVEL_BY_DEPTH.indexOf(levelOf.get(e.getKey())) + 1;
            for (String kid : e.getValue()) {
                assert e.getKey().equals(parent.get(kid)) : kid + " has the wrong parent";
                assert levelOf.get(kid) == LEVEL_BY_DEPTH.get(expected) : kid + " has the wrong level";
            }
        }
    }

    @Override
    public void boost(Level level, String place, double strength) {
        Objects.requireNonNull(level, "level must not be null");
        Objects.requireNonNull(place, "place must not be null");
        if (!(strength > 0.0 && strength < 1.0)) {
            throw new IllegalArgumentException("strength must be in (0, 1), got " + strength);
        }
        requireAt(level, place);
        double add = -Math.log1p(-strength); // log(1 / (1 - strength)), accurate for small strengths
        lock.writeLock().lock();
        try {
            checkRep();
            for (String p = place; !p.equals(root); p = parent.get(p)) {
                logWeight.put(p, logWeight.get(p) + add);
            }
            checkRep();
        } finally {
            lock.writeLock().unlock();
        }
    }

    @Override
    public void restrict(Level level, Collection<String> allowedPlaces) {
        Objects.requireNonNull(level, "level must not be null");
        Objects.requireNonNull(allowedPlaces, "allowedPlaces must not be null");
        Set<String> allowed = new HashSet<>();
        for (String p : allowedPlaces) {
            allowed.add(Objects.requireNonNull(p, "allowedPlaces must not contain null"));
        }
        if (level == Level.ROUTE) {
            throw new IllegalArgumentException("routes are not part of the guess map");
        }
        if (allowed.isEmpty()) {
            throw new IllegalArgumentException("restrict needs at least one allowed place");
        }
        Set<String> keep = new HashSet<>(); // allowed places and all their ancestors
        for (String p : allowed) {
            requireAt(level, p);
            for (String q = p; !q.equals(root); q = parent.get(q)) {
                keep.add(q);
            }
        }
        int depth = LEVEL_BY_DEPTH.indexOf(level);
        lock.writeLock().lock();
        try {
            checkRep();
            for (Map.Entry<String, Level> e : levelOf.entrySet()) {
                if (LEVEL_BY_DEPTH.indexOf(e.getValue()) <= depth && !keep.contains(e.getKey())) {
                    logWeight.put(e.getKey(), Double.NEGATIVE_INFINITY);
                }
            }
            checkRep();
        } finally {
            lock.writeLock().unlock();
        }
    }

    @Override
    public double score(Level level, String place) {
        Objects.requireNonNull(level, "level must not be null");
        Objects.requireNonNull(place, "place must not be null");
        if (levelOf.get(place) != level) {
            return 0.0; // unknown, the root, the wrong level, or ROUTE
        }
        lock.readLock().lock();
        try {
            checkRep();
            double share = isRuledOut(place) ? 0.0 : shares(parent.get(place)).get(place);
            checkRep();
            return share;
        } finally {
            lock.readLock().unlock();
        }
    }

    @Override
    public List<ScoredPlace> topPath() {
        lock.readLock().lock();
        try {
            checkRep();
            List<ScoredPlace> path = new ArrayList<>();
            String at = root;
            while (children.containsKey(at)) {
                Map.Entry<String, Double> best = sorted(shares(at)).entrySet().iterator().next();
                if (best.getValue() == 0.0) {
                    break; // every child is ruled out
                }
                at = best.getKey();
                path.add(new ScoredPlace(at, levelOf.get(at), best.getValue()));
            }
            checkRep();
            return Collections.unmodifiableList(path);
        } finally {
            lock.readLock().unlock();
        }
    }

    @Override
    public Map<String, Double> childShares(String parentPlace) {
        Objects.requireNonNull(parentPlace, "parent must not be null");
        if (!parentPlace.equals(root) && !levelOf.containsKey(parentPlace)) {
            throw new IllegalArgumentException(parentPlace + " is not in the tree");
        }
        lock.readLock().lock();
        try {
            checkRep();
            Map<String, Double> result;
            if (!children.containsKey(parentPlace)) {
                result = Map.of();
            } else if (!parentPlace.equals(root) && isRuledOut(parentPlace)) {
                Map<String, Double> zeros = new HashMap<>();
                children.get(parentPlace).forEach(k -> zeros.put(k, 0.0));
                result = sorted(zeros);
            } else {
                result = sorted(shares(parentPlace));
            }
            checkRep();
            return result;
        } finally {
            lock.readLock().unlock();
        }
    }

    /** Throws IllegalArgumentException unless place is in the tree at exactly this level. */
    private void requireAt(Level level, String place) {
        if (level == Level.ROUTE) {
            throw new IllegalArgumentException("routes are not part of the guess map");
        }
        Level actual = levelOf.get(place);
        if (actual == null) {
            throw new IllegalArgumentException(place + " is not a place in the tree below the root");
        }
        if (actual != level) {
            throw new IllegalArgumentException(place + " is a " + actual.name().toLowerCase(Locale.ROOT)
                    + ", not a " + level.name().toLowerCase(Locale.ROOT));
        }
    }

    /** True if the place or one of its ancestors is ruled out. Caller holds a lock. */
    private boolean isRuledOut(String place) {
        for (String p = place; !p.equals(root); p = parent.get(p)) {
            if (logWeight.get(p) == Double.NEGATIVE_INFINITY) {
                return true;
            }
        }
        return false;
    }

    /**
     * Each child's share among its brothers, ignoring whether the parent itself is ruled out.
     * All 0 if every child is ruled out. Caller holds a lock; parentPlace has children.
     */
    private Map<String, Double> shares(String parentPlace) {
        List<String> kids = children.get(parentPlace);
        double max = Double.NEGATIVE_INFINITY;
        for (String k : kids) {
            max = Math.max(max, logWeight.get(k));
        }
        Map<String, Double> out = new HashMap<>();
        if (max == Double.NEGATIVE_INFINITY) {
            kids.forEach(k -> out.put(k, 0.0));
            return out;
        }
        double sum = 0.0;
        for (String k : kids) {
            sum += Math.exp(logWeight.get(k) - max); // exp(-inf) is 0 for ruled-out brothers
        }
        for (String k : kids) {
            out.put(k, Math.exp(logWeight.get(k) - max) / sum);
        }
        return out;
    }

    /** A new unmodifiable map, highest share first, ties by name. */
    private static Map<String, Double> sorted(Map<String, Double> shares) {
        Map<String, Double> out = new LinkedHashMap<>();
        shares.entrySet().stream()
                .sorted(Map.Entry.<String, Double>comparingByValue(Comparator.reverseOrder())
                        .thenComparing(Map.Entry.comparingByKey()))
                .forEach(e -> out.put(e.getKey(), e.getValue()));
        return Collections.unmodifiableMap(out);
    }
}
