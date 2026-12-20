package pk.clueless.engine;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.function.Supplier;

import pk.clueless.dsl.ast.Level;
import pk.clueless.dsl.ast.Rule;
import pk.clueless.dto.Clue;
import pk.clueless.geo.GuessMap;
import pk.clueless.geo.PlaceTree;

/**
 * The recursive zoom-in search: starts at Pakistan and goes one level deeper per call,
 * checking the most likely candidates with a {@link CandidateChecker} (which is shown the photo's
 * own clues) and adding what it finds to the evidence.
 *
 * <h2>How it works</h2>
 * The search keeps a growing list of all clues, starting with the photo's own. To <i>rebuild</i>
 * is to make a fresh map from the map factory and run the {@link RuleEngine} on every clue so
 * far. The search always rebuilds instead of applying new clues on top of the old map, so no
 * clue is ever counted twice.
 * <ol>
 *   <li>Rebuild with the photo's clues. If that refuses, return a refused result at once.</li>
 *   <li>{@code zoom(node, depth)}, starting from ("Pakistan", 0):
 *     <ul>
 *       <li>Stop if {@code depth == MAX_DEPTH}, or if the latest outcome has a stop level and
 *           this node's children would be deeper than it.</li>
 *       <li>The candidates are the top {@link #TOP_K} children by current share whose share is
 *           at least {@link #MIN_SHARE} (ties by name).</li>
 *       <li>For each candidate: ask the checker, add the clues it returns, rebuild. If the
 *           rebuild refuses, the whole search stops and returns a refused result.</li>
 *       <li>After all candidates are checked, decide once which of them still have a share of at
 *           least MIN_SHARE, then recurse into each of those, in candidate order.</li>
 *     </ul></li>
 *   <li>Return the result from the last rebuild.</li>
 * </ol>
 * If the checker throws or returns null, that counts as no clues: a warning naming the place is
 * added and the search carries on.
 *
 * <h2>Why it always stops</h2>
 * Each recursive call has depth exactly one more than its caller, and a call at
 * {@code MAX_DEPTH} returns at once, so no path of calls is longer than {@code MAX_DEPTH = 3}
 * expansions. Each call recurses into at most {@code TOP_K = 2} children. The place tree has no
 * cycles (each place has one parent), so no node is visited twice on one path. So at most
 * 1 + 2 + 4 = 7 nodes are expanded (at depths 0, 1 and 2), and since each expanded node checks
 * at most 2 candidates, there are at most 2 + 4 + 8 = 14 checker calls. Every loop inside a call
 * runs over at most TOP_K candidates, so each call also finishes.
 *
 * <h2>Thread safety</h2>
 * A ZoomSearch has only final fields set in the constructor and never changes them. Each call to
 * {@link #search} keeps its working state (clues, map, outcome, steps) in a private object that
 * only that call can see. So one ZoomSearch can be shared by several threads, provided the
 * engine (stateless), the place tree (immutable by contract) and the map factory are safe to
 * share. Each search's maps are private to it, so they are never shared between threads. There is
 * no rep to check, so no abstraction function, rep invariant or checkRep.
 */
public final class ZoomSearch {

    /** Deepest recursion: provinces at depth 0, cities at 1, areas at 2. */
    public static final int MAX_DEPTH = 3;

    /** How many children of a node are checked at most. */
    public static final int TOP_K = 2;

    /** Smallest share a child needs to be checked or entered. */
    public static final double MIN_SHARE = 0.3;

    private static final String ROOT = "Pakistan";
    private static final List<Level> CHILD_LEVEL_AT_DEPTH = List.of(Level.PROVINCE, Level.CITY, Level.AREA);

    private final RuleEngine engine;
    private final PlaceTree places;
    private final Supplier<GuessMap> mapFactory;

    /**
     * Makes a zoom search.
     *
     * @param engine     the rule engine to rebuild with; not null
     * @param places     the place hierarchy; not null
     * @param mapFactory makes a new, fresh guess map over {@code places} on every call; not null.
     *                   It must never return the same map twice, or clues would be counted twice.
     * @throws NullPointerException if any argument is null
     */
    public ZoomSearch(RuleEngine engine, PlaceTree places, Supplier<GuessMap> mapFactory) {
        this.engine = Objects.requireNonNull(engine, "engine must not be null");
        this.places = Objects.requireNonNull(places, "places must not be null");
        this.mapFactory = Objects.requireNonNull(mapFactory, "mapFactory must not be null");
    }

    /**
     * Searches for where one photo was taken.
     *
     * @param rules      the parsed rules; not null, no null elements. Not modified.
     * @param photoClues the clues the agents found in the photo; not null, no null elements.
     *                   Not modified.
     * @param checker    checks candidate places; not null. Called at most 14 times, only with a
     *                   place at its own level, and always given an unmodifiable copy of
     *                   {@code photoClues} (not the clues earlier checks found). If it throws a
     *                   RuntimeException or returns null, that counts as no clues and a warning is
     *                   added.
     * @return the result: refused or not, the engine outcome and top path from the last rebuild,
     *         every candidate checked, and warnings from the search itself. Never null.
     * @throws NullPointerException if any argument is null, a list holds a null element, or the
     *                              map factory returns null
     */
    public SearchResult search(List<Rule> rules, List<Clue> photoClues, CandidateChecker checker) {
        Objects.requireNonNull(rules, "rules must not be null");
        Objects.requireNonNull(photoClues, "photoClues must not be null");
        Objects.requireNonNull(checker, "checker must not be null");
        for (Clue clue : photoClues) {
            Objects.requireNonNull(clue, "photoClues must not contain null");
        }
        Run run = new Run(List.copyOf(rules), List.copyOf(photoClues), checker);
        run.clues.addAll(run.photoClues);
        run.rebuild();
        if (!run.outcome.refused()) {
            run.zoom(ROOT, 0);
        }
        return run.result();
    }

    /** The working state of one search. Only the thread running that search ever sees it. */
    private final class Run {
        private final List<Rule> rules;
        private final List<Clue> photoClues;
        private final CandidateChecker checker;
        private final List<Clue> clues = new ArrayList<>();
        private final List<SearchStep> steps = new ArrayList<>();
        private final List<String> warnings = new ArrayList<>();
        private GuessMap map;
        private EngineOutcome outcome;

        Run(List<Rule> rules, List<Clue> photoClues, CandidateChecker checker) {
            this.rules = rules;
            this.photoClues = photoClues;
            this.checker = checker;
        }

        /** A fresh map with every clue so far. */
        void rebuild() {
            map = Objects.requireNonNull(mapFactory.get(), "mapFactory returned null");
            outcome = engine.apply(rules, clues, map, places);
        }

        /** Expands one node. Returns false if the search was refused and must stop. */
        boolean zoom(String node, int depth) {
            if (depth >= MAX_DEPTH) {
                return true;
            }
            Level childLevel = CHILD_LEVEL_AT_DEPTH.get(depth);
            if (outcome.stopAt().isPresent() && childLevel.ordinal() > outcome.stopAt().get().ordinal()) {
                return true;
            }
            // childShares is already sorted: highest share first, ties by name
            List<Map.Entry<String, Double>> candidates = map.childShares(node).entrySet().stream()
                    .filter(e -> e.getValue() >= MIN_SHARE)
                    .limit(TOP_K)
                    .toList();
            for (Map.Entry<String, Double> candidate : candidates) {
                List<Clue> found = ask(candidate.getKey(), childLevel);
                steps.add(new SearchStep(candidate.getKey(), childLevel, candidate.getValue(), found.size()));
                clues.addAll(found);
                rebuild();
                if (outcome.refused()) {
                    return false;
                }
            }
            List<String> stillLikely = candidates.stream()
                    .map(Map.Entry::getKey)
                    .filter(c -> map.score(childLevel, c) >= MIN_SHARE)
                    .toList();
            for (String child : stillLikely) {
                if (!zoom(child, depth + 1)) {
                    return false;
                }
            }
            return true;
        }

        /** Calls the checker; any failure becomes a warning and no clues. */
        private List<Clue> ask(String place, Level level) {
            List<Clue> answer;
            try {
                answer = checker.check(place, level, photoClues);
            } catch (RuntimeException e) {
                warnings.add("checking " + Explain.level(level) + " " + place + " failed: " + e.getMessage());
                return List.of();
            }
            if (answer == null) {
                warnings.add("checking " + Explain.level(level) + " " + place + " returned nothing (null)");
                return List.of();
            }
            List<Clue> good = new ArrayList<>();
            for (Clue c : answer) {
                if (c == null) {
                    warnings.add("checking " + Explain.level(level) + " " + place + " returned a null clue; skipped");
                } else {
                    good.add(c);
                }
            }
            return good;
        }

        SearchResult result() {
            if (outcome.refused()) {
                return new SearchResult(true, outcome, List.of(), steps, steps.size(), warnings, clues);
            }
            return new SearchResult(false, outcome, map.topPath(), steps, steps.size(), warnings, clues);
        }
    }
}
