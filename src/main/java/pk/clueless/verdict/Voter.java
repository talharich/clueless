package pk.clueless.verdict;

import java.util.ArrayList;
import java.util.Collection;
import java.util.EnumMap;
import java.util.EnumSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.function.Supplier;
import java.util.stream.Collectors;

import pk.clueless.dsl.ast.Level;
import pk.clueless.dsl.ast.Rule;
import pk.clueless.dto.Clue;
import pk.clueless.dto.EvidenceType;
import pk.clueless.engine.EngineOutcome;
import pk.clueless.engine.RuleEngine;
import pk.clueless.engine.SearchResult;
import pk.clueless.geo.GuessMap;
import pk.clueless.geo.PlaceTree;
import pk.clueless.geo.ScoredPlace;

/**
 * The 2-of-3 vote: decides how deep the answer for one photo can go.
 *
 * <ul>
 *   <li>Each evidence type gets its own fresh map, rebuilt with the rule engine from only that
 *       type's clues.</li>
 *   <li>Going down that map's top path, a type votes for each place whose share is at least
 *       {@value #VOTE_SHARE}, or at least {@value #VOTE_LEAD} times its best sibling's share (it
 *       clearly stands out), but only at levels where it has evidence: some boost or restrict
 *       reached its map at that level or deeper. Once a type misses a level, it has no vote
 *       below it either.</li>
 *   <li>The answer locks at the deepest level where at least two types vote for the same place,
 *       never deeper than the engine's stop level.</li>
 *   <li>Status, as in the architecture doc: LOCKED if that level is city or area, PARTIAL if it
 *       is province, UNKNOWN if no level agrees, REFUSED if the search refused.</li>
 * </ul>
 *
 * <p>Thread safety: a Voter's only fields are final references to the stateless engine and the
 * immutable place tree. Each call makes its own maps, so one Voter can be shared by many threads.
 */
public final class Voter {

    /** A share in a type's own map at least this big counts as a vote. */
    public static final double VOTE_SHARE = 0.5;

    /**
     * A place whose share is at least this many times its best sibling's also counts as a vote.
     * Needed on the real map: among seven provinces, or the twenty-odd districts of a province,
     * one clue of strength 0.6 (x2.5) lifts a place to 29% or 11%, never half, yet it clearly
     * points there and nowhere else. Tuned on training photos.
     */
    public static final double VOTE_LEAD = 2.0;

    private static final String ROOT = "Pakistan";
    private static final double EPS = 1e-9;

    private static final List<Level> SCORED = List.of(Level.PROVINCE, Level.CITY, Level.AREA);

    private final RuleEngine engine;
    private final PlaceTree places;

    /**
     * Makes a voter.
     *
     * @param engine the rule engine used to rebuild each type's map; not null
     * @param places the place hierarchy; not null
     * @throws NullPointerException if an argument is null
     */
    public Voter(RuleEngine engine, PlaceTree places) {
        this.engine = Objects.requireNonNull(engine, "engine must not be null");
        this.places = Objects.requireNonNull(places, "places must not be null");
    }

    /**
     * Votes on one photo's search result.
     *
     * @param result     the zoom search result; not null. Its allClues are split by evidence type.
     * @param rules      the rules to rebuild each type's map with; not null, no null elements
     * @param mapFactory makes a fresh guess map over the same place tree on every call; not null
     * @return the verdict, never null: REFUSED if the search refused; otherwise LOCKED, PARTIAL
     *         or UNKNOWN as described above, with each type's votes and plain explanation lines
     * @throws NullPointerException if an argument is null or the factory returns null
     */
    public Verdict vote(SearchResult result, List<Rule> rules, Supplier<GuessMap> mapFactory) {
        Objects.requireNonNull(result, "result must not be null");
        Objects.requireNonNull(rules, "rules must not be null");
        Objects.requireNonNull(mapFactory, "mapFactory must not be null");
        if (result.refused()) {
            List<String> why = new ArrayList<>(List.of("refused: no answer is given for this photo"));
            result.outcome().fired().forEach(f -> why.add(f.explanation()));
            return new Verdict(Verdict.Status.REFUSED, List.of(), Map.of(), Set.of(), why);
        }

        Map<EvidenceType, List<ScoredPlace>> votes = new EnumMap<>(EvidenceType.class);
        for (EvidenceType type : EvidenceType.values()) {
            votes.put(type, votesOf(type, result.allClues(), rules, mapFactory));
        }

        int deepestAllowed = result.outcome().stopAt()
                .map(l -> Math.min(SCORED.size() - 1, l.ordinal()))
                .orElse(SCORED.size() - 1);
        List<String> explanation = new ArrayList<>();
        int lockDepth = -1;
        Set<EvidenceType> agreeing = Set.of();
        String lockPlace = null;
        for (int depth = 0; depth <= deepestAllowed; depth++) {
            Map<String, Set<EvidenceType>> byPlace = new LinkedHashMap<>();
            for (Map.Entry<EvidenceType, List<ScoredPlace>> e : votes.entrySet()) {
                if (e.getValue().size() > depth) {
                    byPlace.computeIfAbsent(e.getValue().get(depth).place(), k -> EnumSet.noneOf(EvidenceType.class))
                            .add(e.getKey());
                }
            }
            String level = SCORED.get(depth).name().toLowerCase(Locale.ROOT);
            Map.Entry<String, Set<EvidenceType>> agreed = byPlace.entrySet().stream()
                    .filter(e -> e.getValue().size() >= 2).findFirst().orElse(null);
            if (agreed == null) {
                explanation.add(level + ": no two evidence types agree" + describe(byPlace));
                break; // deeper levels can't agree if this one doesn't
            }
            explanation.add(level + " " + agreed.getKey() + ": " + joinTypes(agreed.getValue()) + " agree");
            lockDepth = depth;
            lockPlace = agreed.getKey();
            agreeing = agreed.getValue();
        }
        if (deepestAllowed < SCORED.size() - 1 && lockDepth == deepestAllowed) {
            explanation.add("stopped at " + SCORED.get(deepestAllowed).name().toLowerCase(Locale.ROOT)
                    + " by a stop rule");
        }
        if (lockDepth < 0) {
            return new Verdict(Verdict.Status.UNKNOWN, List.of(), votes, Set.of(), explanation);
        }

        GuessMap combined = Objects.requireNonNull(mapFactory.get(), "mapFactory returned null");
        engine.apply(rules, result.allClues(), combined, places);
        EvidenceType witness = agreeing.iterator().next();
        List<ScoredPlace> lockedPath = new ArrayList<>();
        for (int depth = 0; depth <= lockDepth; depth++) {
            String place = votes.get(witness).get(depth).place();
            lockedPath.add(new ScoredPlace(place, SCORED.get(depth), combined.score(SCORED.get(depth), place)));
        }
        assert lockedPath.get(lockDepth).place().equals(lockPlace);
        Verdict.Status status = lockDepth >= SCORED.indexOf(Level.CITY) ? Verdict.Status.LOCKED : Verdict.Status.PARTIAL;
        return new Verdict(status, lockedPath, votes, agreeing, explanation);
    }

    /** One type's votes, shallowest first. */
    private List<ScoredPlace> votesOf(EvidenceType type, List<Clue> all, List<Rule> rules,
                                      Supplier<GuessMap> mapFactory) {
        List<Clue> mine = all.stream().filter(c -> c.type() == type).toList();
        RecordingMap map = new RecordingMap(Objects.requireNonNull(mapFactory.get(), "mapFactory returned null"));
        EngineOutcome outcome = engine.apply(rules, mine, map, places);
        List<ScoredPlace> out = new ArrayList<>();
        if (outcome.refused()) {
            return out;
        }
        String parent = ROOT;
        for (ScoredPlace p : map.topPath()) {
            if (p.level().ordinal() > map.deepestTouched || !standsOut(map, parent, p)) {
                break;
            }
            out.add(p);
            parent = p.place();
        }
        return out;
    }

    /** True if p has at least VOTE_SHARE, or at least VOTE_LEAD times its best sibling's share. */
    private static boolean standsOut(GuessMap map, String parent, ScoredPlace p) {
        if (p.share() >= VOTE_SHARE) {
            return true;
        }
        double next = 0.0;
        for (Map.Entry<String, Double> e : map.childShares(parent).entrySet()) {
            if (!e.getKey().equals(p.place())) {
                next = Math.max(next, e.getValue());
            }
        }
        return p.share() > 0 && p.share() >= VOTE_LEAD * next - EPS;
    }

    private static String describe(Map<String, Set<EvidenceType>> byPlace) {
        if (byPlace.isEmpty()) {
            return " (no votes)";
        }
        return byPlace.entrySet().stream()
                .map(e -> joinTypes(e.getValue()) + " " + e.getKey())
                .collect(Collectors.joining(", ", " (", ")"));
    }

    /** "TEXT", "TEXT and MAP", "TEXT, LOOK and MAP". */
    private static String joinTypes(Set<EvidenceType> types) {
        List<String> names = types.stream().sorted().map(Enum::name).toList();
        if (names.size() == 1) {
            return names.get(0);
        }
        return String.join(", ", names.subList(0, names.size() - 1)) + " and " + names.get(names.size() - 1);
    }

    /**
     * Passes every call through and remembers the deepest level that a boost or restrict
     * reached. Used only by one thread inside one vote.
     */
    private static final class RecordingMap implements GuessMap {
        private final GuessMap inner;
        private int deepestTouched = -1;

        RecordingMap(GuessMap inner) {
            this.inner = inner;
        }

        @Override
        public void boost(Level level, String place, double strength) {
            inner.boost(level, place, strength);
            deepestTouched = Math.max(deepestTouched, level.ordinal());
        }

        @Override
        public void restrict(Level level, Collection<String> allowedPlaces) {
            inner.restrict(level, allowedPlaces);
            deepestTouched = Math.max(deepestTouched, level.ordinal());
        }

        @Override
        public double score(Level level, String place) {
            return inner.score(level, place);
        }

        @Override
        public List<ScoredPlace> topPath() {
            return inner.topPath();
        }

        @Override
        public Map<String, Double> childShares(String parent) {
            return inner.childShares(parent);
        }
    }
}
