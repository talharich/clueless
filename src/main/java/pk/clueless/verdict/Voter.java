package pk.clueless.verdict;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.EnumMap;
import java.util.EnumSet;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.TreeSet;
import java.util.function.Supplier;
import java.util.stream.Collectors;

import pk.clueless.dsl.ast.Level;
import pk.clueless.dsl.ast.Rule;
import pk.clueless.dto.Clue;
import pk.clueless.dto.EvidenceType;
import pk.clueless.engine.EngineOutcome;
import pk.clueless.engine.RuleEngine;
import pk.clueless.engine.SearchResult;
import pk.clueless.engine.Support;
import pk.clueless.engine.TextMatch;
import pk.clueless.geo.GuessMap;
import pk.clueless.geo.PlaceTree;
import pk.clueless.geo.ScoredPlace;

/**
 * The 2-of-3 vote: decides how deep the answer for one photo can go.
 *
 * <ul>
 *   <li>Each evidence type gets its own fresh map, rebuilt with the rule engine from only that
 *       type's clues.</li>
 *   <li><b>What a type supports.</b> Level by level, among the children of each place it supported
 *       one level up (the provinces, at first), a type supports either
 *       <ul>
 *         <li>the top child, if its share is at least {@value #VOTE_SHARE} or at least
 *             {@value #VOTE_LEAD} times the next child's (it clearly stands out); or</li>
 *         <li>the top two children, if they tie (equal shares) and together stand out: together
 *             at least {@value #VOTE_SHARE}, or each at least {@value #VOTE_LEAD} times the next
 *             child's. Code 051, for example, serves Rawalpindi and Islamabad alike. A three-way
 *             tie supports nothing.</li>
 *       </ul>
 *       Every supported place needs a clue behind it: some boost of strength at least
 *       {@value #VOTE_MIN_STRENGTH} on that type's map, for the place itself or a place inside it
 *       (a strong Lahore boost backs Punjab too). Restricts alone back nothing. A type that would
 *       support more than {@value #MAX_PLACES_PER_LEVEL} places at a level, or none, supports
 *       nothing there or below.</li>
 *   <li><b>Counting.</b> Votes for one place are counted per type, except that TEXT and MAP count
 *       as one vote when one sign is behind both. TEXT reads the signs and MAP looks the same signs
 *       up on the map, so a single "Multan Sweets" sign would otherwise be two agreeing types on
 *       its own. The engine lists, for each boost, the sign texts behind it
 *       ({@link Support#signs()}). Taking only the boosts that back the place, TEXT and MAP are two
 *       votes if their signs together are at least two different texts (letter case and punctuation
 *       don't count, since one board may be read both as a sign and as a landmark), so that some sign
 *       drives TEXT and a different one drives MAP; or if a backing boost of either came from no sign at
 *       all. Otherwise they are one vote. LOOK never reads signs, so it always counts on its own.</li>
 *   <li><b>Locking.</b> Level by level, among the places inside the place agreed one level up, a
 *       level is agreed only if exactly one place gets at least two votes; two such places (the
 *       same tie in two types) agree on nothing. The answer locks at the deepest agreed level,
 *       never deeper than the engine's stop level.</li>
 *   <li><b>A province with one city.</b> If a province is agreed, no city in it is, and it has only
 *       one city in the place tree (Islamabad), the answer is that city: it could be no other. A
 *       "city" that is only a placeholder named after the province ("Azad Kashmir, Azad Kashmir") is
 *       not named.</li>
 *   <li>Status, as in the architecture doc: LOCKED if that level is city or area, PARTIAL if it
 *       is province, UNKNOWN if no level agrees, REFUSED if the search refused.</li>
 *   <li>When TEXT and MAP vote for the same place, the explanation line says either "agreeing
 *       because of different signs" or "only one sign behind this", with the signs. A type that
 *       also supports a tied place is named ("TEXT also supports ...").</li>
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

    /**
     * A type votes for a place only if a boost at least this strong backs it. Without it a single
     * weak boost can win a level where the map is flat (two districts, one with x1.4) and vote.
     */
    public static final double VOTE_MIN_STRENGTH = 0.5;

    /** The most places one type may support at one level: a single place or a tied pair. */
    public static final int MAX_PLACES_PER_LEVEL = 2;

    private static final String ROOT = "Pakistan";
    private static final double EPS = 1e-9;
    /** Two shares tie if they differ by at most this fraction of the larger one (rounding only). */
    private static final double TIE_TOLERANCE = 1e-9;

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
     *         or UNKNOWN as described above, with the places each type supports (shallowest
     *         first; a tied pair at one level is listed by share, then name) and plain
     *         explanation lines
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

        Map<EvidenceType, TypeVotes> byType = new EnumMap<>(EvidenceType.class);
        Map<EvidenceType, List<ScoredPlace>> votes = new EnumMap<>(EvidenceType.class);
        for (EvidenceType type : EvidenceType.values()) {
            TypeVotes tv = votesOf(type, result.allClues(), rules, mapFactory);
            byType.put(type, tv);
            votes.put(type, tv.flat());
        }

        int deepestAllowed = result.outcome().stopAt()
                .map(l -> Math.min(SCORED.size() - 1, l.ordinal()))
                .orElse(SCORED.size() - 1);
        List<String> explanation = new ArrayList<>();
        List<String> agreedPath = new ArrayList<>();
        Set<EvidenceType> agreeing = Set.of();
        String parent = ROOT;
        for (int depth = 0; depth <= deepestAllowed; depth++) {
            Map<String, Set<EvidenceType>> byPlace = new LinkedHashMap<>();
            for (Map.Entry<EvidenceType, TypeVotes> e : byType.entrySet()) {
                for (ScoredPlace p : e.getValue().at(depth)) {
                    if (isInside(p.place(), depth, parent)) {
                        byPlace.computeIfAbsent(p.place(), k -> EnumSet.noneOf(EvidenceType.class)).add(e.getKey());
                    }
                }
            }
            String level = SCORED.get(depth).name().toLowerCase(Locale.ROOT);
            List<String> agreed = byPlace.entrySet().stream()
                    .filter(e -> voteCount(e.getValue(), byType, e.getKey()) >= 2)
                    .map(Map.Entry::getKey).toList();
            Optional<String> onlyCity = agreed.isEmpty() && depth == SCORED.indexOf(Level.CITY)
                    ? onlyCityIn(parent) : Optional.empty();
            if (onlyCity.isPresent()) {
                explanation.add(level + " " + onlyCity.get() + ": the only city in " + parent);
                agreedPath.add(onlyCity.get()); // the types that agreed on the province stand behind it
                parent = onlyCity.get();
                continue;
            }
            if (agreed.isEmpty()) {
                explanation.add(level + ": no two evidence types agree" + describe(byPlace, byType));
                break; // deeper levels can't agree if this one doesn't
            }
            if (agreed.size() > 1) {
                explanation.add(level + ": more than one place has two agreeing evidence types"
                        + describe(byPlace, byType));
                break;
            }
            String place = agreed.get(0);
            Set<EvidenceType> types = byPlace.get(place);
            explanation.add(level + " " + place + ": " + joinTypes(types) + " agree" + signNote(types, byType, place)
                    + tieNote(types, byType, depth, place));
            agreedPath.add(place);
            agreeing = types;
            parent = place;
        }
        int lockDepth = agreedPath.size() - 1;
        if (deepestAllowed < SCORED.size() - 1 && lockDepth == deepestAllowed) {
            explanation.add("stopped at " + SCORED.get(deepestAllowed).name().toLowerCase(Locale.ROOT)
                    + " by a stop rule");
        }
        if (lockDepth < 0) {
            return new Verdict(Verdict.Status.UNKNOWN, List.of(), votes, Set.of(), explanation);
        }

        GuessMap combined = Objects.requireNonNull(mapFactory.get(), "mapFactory returned null");
        engine.apply(rules, result.allClues(), combined, places);
        List<ScoredPlace> lockedPath = new ArrayList<>();
        for (int depth = 0; depth <= lockDepth; depth++) {
            Level level = SCORED.get(depth);
            lockedPath.add(new ScoredPlace(agreedPath.get(depth), level, combined.score(level, agreedPath.get(depth))));
        }
        Verdict.Status status = lockDepth >= SCORED.indexOf(Level.CITY) ? Verdict.Status.LOCKED : Verdict.Status.PARTIAL;
        return new Verdict(status, lockedPath, votes, agreeing, explanation);
    }

    /**
     * The most likely provinces and districts for a photo, from the combined map (every clue and
     * rule), for showing when the vote does not lock. Only places with evidence behind them are
     * listed: some boost, of any strength, for the place or a place inside it. So an even spread
     * over untouched districts never shows up as a guess.
     *
     * @param result     the zoom search result; not null
     * @param rules      the rules to rebuild the combined map with; not null, no null elements
     * @param mapFactory makes a fresh guess map over the same place tree; not null
     * @return up to {@value BestGuess#TOP} provinces and districts, most likely first (a district's
     *         share is its province's share times its own within the province); empty if the
     *         search refused or no clue or rule boosted any place
     * @throws NullPointerException if an argument is null or the factory returns null
     */
    public Optional<BestGuess> bestGuess(SearchResult result, List<Rule> rules, Supplier<GuessMap> mapFactory) {
        Objects.requireNonNull(result, "result must not be null");
        Objects.requireNonNull(rules, "rules must not be null");
        Objects.requireNonNull(mapFactory, "mapFactory must not be null");
        if (result.refused()) {
            return Optional.empty();
        }
        GuessMap combined = Objects.requireNonNull(mapFactory.get(), "mapFactory returned null");
        EngineOutcome outcome = engine.apply(rules, result.allClues(), combined, places);
        if (outcome.refused() || outcome.support().isEmpty()) {
            return Optional.empty();
        }
        Set<String> provincesWithEvidence = new TreeSet<>();
        Set<String> districtsWithEvidence = new TreeSet<>();
        for (Support s : outcome.support()) {
            places.ancestorAt(s.place(), Level.PROVINCE).ifPresent(provincesWithEvidence::add);
            places.ancestorAt(s.place(), Level.CITY).ifPresent(districtsWithEvidence::add);
        }
        Map<String, Double> provinceShares = combined.childShares(ROOT);
        List<ScoredPlace> provinces = new ArrayList<>();
        List<ScoredPlace> districts = new ArrayList<>();
        for (String province : provincesWithEvidence) {
            double share = provinceShares.getOrDefault(province, 0.0);
            provinces.add(new ScoredPlace(province, Level.PROVINCE, share));
            for (Map.Entry<String, Double> d : combined.childShares(province).entrySet()) {
                if (districtsWithEvidence.contains(d.getKey())) {
                    districts.add(new ScoredPlace(d.getKey(), Level.CITY, share * d.getValue()));
                }
            }
        }
        Comparator<ScoredPlace> best = Comparator.comparingDouble(ScoredPlace::share).reversed()
                .thenComparing(ScoredPlace::place);
        provinces.sort(best);
        districts.sort(best);
        if (provinces.isEmpty()) {
            return Optional.empty();
        }
        return Optional.of(new BestGuess(provinces.subList(0, Math.min(BestGuess.TOP, provinces.size())),
                districts.subList(0, Math.min(BestGuess.TOP, districts.size()))));
    }

    /** The province's city if it has exactly one in the tree and that isn't a placeholder named after it. */
    private Optional<String> onlyCityIn(String province) {
        List<String> cities = places.childrenOf(province);
        return cities.size() == 1 && !cities.get(0).startsWith(province) ? Optional.of(cities.get(0))
                : Optional.empty();
    }

    /** True if a place at this depth lies inside parent (every province lies inside the root). */
    private boolean isInside(String place, int depth, String parent) {
        return depth == 0 || places.ancestorAt(place, SCORED.get(depth - 1)).filter(parent::equals).isPresent();
    }

    /**
     * One type's supported places, level by level (each level's list ordered by share, then name),
     * and what backs each one.
     */
    private record TypeVotes(List<List<ScoredPlace>> byDepth, Map<String, Backing> backing) {
        List<ScoredPlace> at(int depth) {
            return depth < byDepth.size() ? byDepth.get(depth) : List.of();
        }

        List<ScoredPlace> flat() {
            return byDepth.stream().flatMap(List::stream).toList();
        }
    }

    /**
     * The sign texts of the strong boosts behind one supported place (sorted), and whether one of
     * those boosts came from no sign at all.
     */
    private record Backing(Set<String> signs, boolean fromNoSign) {
    }

    private TypeVotes votesOf(EvidenceType type, List<Clue> all, List<Rule> rules,
                              Supplier<GuessMap> mapFactory) {
        List<Clue> mine = all.stream().filter(c -> c.type() == type).toList();
        GuessMap map = Objects.requireNonNull(mapFactory.get(), "mapFactory returned null");
        EngineOutcome outcome = engine.apply(rules, mine, map, places);
        List<List<ScoredPlace>> byDepth = new ArrayList<>();
        Map<String, Backing> backing = new HashMap<>();
        if (outcome.refused()) {
            return new TypeVotes(byDepth, backing);
        }
        List<String> parents = List.of(ROOT);
        for (Level level : SCORED) {
            List<ScoredPlace> here = new ArrayList<>();
            for (String parent : parents) {
                here.addAll(supportedChildren(map, outcome.support(), parent, level, backing));
            }
            if (here.isEmpty() || here.size() > MAX_PLACES_PER_LEVEL) {
                break;
            }
            here.sort(Comparator.comparingDouble(ScoredPlace::share).reversed().thenComparing(ScoredPlace::place));
            byDepth.add(List.copyOf(here));
            parents = here.stream().map(ScoredPlace::place).toList();
        }
        return new TypeVotes(byDepth, backing);
    }

    /**
     * The children of parent that a type supports (see the class comment): its top child, a tied
     * top pair, or none. Each one's backing is put in backingOut.
     */
    private List<ScoredPlace> supportedChildren(GuessMap map, List<Support> support, String parent, Level level,
                                                Map<String, Backing> backingOut) {
        List<Map.Entry<String, Double>> kids = new ArrayList<>(map.childShares(parent).entrySet());
        kids.sort(Map.Entry.<String, Double>comparingByValue().reversed().thenComparing(Map.Entry::getKey));
        if (kids.isEmpty() || kids.get(0).getValue() <= 0) {
            return List.of();
        }
        double s1 = kids.get(0).getValue();
        double s2 = kids.size() > 1 ? kids.get(1).getValue() : 0.0;
        double s3 = kids.size() > 2 ? kids.get(2).getValue() : 0.0;
        List<Map.Entry<String, Double>> chosen;
        boolean standsOut;
        if (tied(s1, s2)) {
            if (tied(s2, s3)) {
                return List.of(); // three or more tie for top
            }
            chosen = kids.subList(0, 2);
            standsOut = s1 + s2 >= VOTE_SHARE - EPS || s2 >= VOTE_LEAD * s3 - EPS;
        } else {
            chosen = kids.subList(0, 1);
            standsOut = s1 >= VOTE_SHARE || s1 >= VOTE_LEAD * s2 - EPS;
        }
        if (!standsOut) {
            return List.of();
        }
        List<ScoredPlace> out = new ArrayList<>();
        for (Map.Entry<String, Double> kid : chosen) {
            Backing b = backingOf(support, kid.getKey(), level);
            if (b == null) {
                return List.of();
            }
            backingOut.put(kid.getKey(), b);
            out.add(new ScoredPlace(kid.getKey(), level, kid.getValue()));
        }
        return out;
    }

    /** True if both shares are above zero and equal up to rounding. */
    private static boolean tied(double a, double b) {
        return a > 0 && b > 0 && Math.abs(a - b) <= TIE_TOLERANCE * Math.max(a, b);
    }

    /**
     * What backs support for a place: the boosts of strength at least VOTE_MIN_STRENGTH for it or
     * a place inside it. Null if there are none, so the place gets no support.
     */
    private Backing backingOf(List<Support> support, String place, Level level) {
        Set<String> signs = new TreeSet<>();
        boolean any = false;
        boolean fromNoSign = false;
        for (Support s : support) {
            if (s.strength() >= VOTE_MIN_STRENGTH
                    && places.ancestorAt(s.place(), level).filter(place::equals).isPresent()) {
                any = true;
                fromNoSign |= s.signs().isEmpty();
                signs.addAll(s.signs());
            }
        }
        return any ? new Backing(signs, fromNoSign) : null;
    }

    /**
     * True if TEXT and MAP both vote for this place from a single sign: no backing boost of
     * either is from no sign, and together they name fewer than two sign texts, compared normalised.
     */
    private static boolean oneSign(Set<EvidenceType> types, Map<EvidenceType, TypeVotes> byType, String place) {
        if (!types.contains(EvidenceType.TEXT) || !types.contains(EvidenceType.MAP)) {
            return false;
        }
        Backing text = byType.get(EvidenceType.TEXT).backing().get(place);
        Backing map = byType.get(EvidenceType.MAP).backing().get(place);
        return !text.fromNoSign() && !map.fromNoSign()
                && signsOf(text, map).stream().map(TextMatch::key).distinct().count() < 2;
    }

    /** The number of votes a place gets: its types, with TEXT and MAP as one if one sign is behind both. */
    private static int voteCount(Set<EvidenceType> types, Map<EvidenceType, TypeVotes> byType, String place) {
        return types.size() - (oneSign(types, byType, place) ? 1 : 0);
    }

    private static Set<String> signsOf(Backing a, Backing b) {
        Set<String> all = new TreeSet<>(a.signs());
        all.addAll(b.signs());
        return all;
    }

    /**
     * When TEXT and MAP both vote for the agreed place, why they count as two votes or one;
     * "" otherwise.
     */
    private static String signNote(Set<EvidenceType> types, Map<EvidenceType, TypeVotes> byType, String place) {
        if (!types.contains(EvidenceType.TEXT) || !types.contains(EvidenceType.MAP)) {
            return "";
        }
        Backing text = byType.get(EvidenceType.TEXT).backing().get(place);
        Backing map = byType.get(EvidenceType.MAP).backing().get(place);
        String signs = quoted(signsOf(text, map));
        if (oneSign(types, byType, place)) {
            return "; TEXT and MAP count as one vote, only one sign behind this (" + signs + ")";
        }
        if (text.fromNoSign() || map.fromNoSign()) {
            return ", agreeing because " + (text.fromNoSign() ? "TEXT" : "MAP") + " is not only from signs";
        }
        return ", agreeing because of different signs (" + signs + ")";
    }

    /** " (TEXT also supports X)" for each agreeing type that also supports another place here. */
    private static String tieNote(Set<EvidenceType> types, Map<EvidenceType, TypeVotes> byType, int depth,
                                  String place) {
        List<String> notes = new ArrayList<>();
        for (EvidenceType t : types.stream().sorted().toList()) {
            List<String> others = byType.get(t).at(depth).stream().map(ScoredPlace::place)
                    .filter(p -> !p.equals(place)).toList();
            if (!others.isEmpty()) {
                notes.add(t + " also supports " + String.join(" and ", others));
            }
        }
        return notes.isEmpty() ? "" : " (" + String.join("; ", notes) + ")";
    }

    private static String quoted(Set<String> signs) {
        return signs.stream().map(t -> "\"" + t + "\"").collect(Collectors.joining(", "));
    }

    private static String describe(Map<String, Set<EvidenceType>> byPlace, Map<EvidenceType, TypeVotes> byType) {
        if (byPlace.isEmpty()) {
            return " (no votes)";
        }
        return byPlace.entrySet().stream()
                .map(e -> joinTypes(e.getValue()) + " " + e.getKey() + (oneSign(e.getValue(), byType, e.getKey())
                        ? ", only one sign behind this (" + quoted(signsOf(
                                byType.get(EvidenceType.TEXT).backing().get(e.getKey()),
                                byType.get(EvidenceType.MAP).backing().get(e.getKey()))) + ")"
                        : ""))
                .collect(Collectors.joining("; ", " (", ")"));
    }

    /** "TEXT", "TEXT and MAP", "TEXT, LOOK and MAP". */
    private static String joinTypes(Set<EvidenceType> types) {
        List<String> names = types.stream().sorted().map(Enum::name).toList();
        if (names.size() == 1) {
            return names.get(0);
        }
        return String.join(", ", names.subList(0, names.size() - 1)) + " and " + names.get(names.size() - 1);
    }
}
