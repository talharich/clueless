package pk.clueless.engine;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Collectors;

import pk.clueless.dsl.ast.Action;
import pk.clueless.dsl.ast.Condition;
import pk.clueless.dsl.ast.Level;
import pk.clueless.dsl.ast.Rule;
import pk.clueless.dto.Clue;
import pk.clueless.dto.ClueKind;
import pk.clueless.geo.GuessMap;
import pk.clueless.geo.PlaceTree;

/**
 * Applies parsed rules to the clues found for one photo, in this fixed order:
 *
 * <ol>
 *   <li><b>Refuse.</b> If a refuse rule holds, stop at once; the guess map is not touched.</li>
 *   <li><b>Lower.</b> Lower rules weaken clues ({@code new = old * (1 - amount)}); several lower
 *       rules on one clue multiply. Their conditions are checked against the clues as found,
 *       so the order of lower rules in the file does not matter.</li>
 *   <li><b>Clue contributions.</b> Every clue that names a place boosts that place with its
 *       (lowered) strength, capped at {@value #MAX_STRENGTH}. Clues at strength 0 are skipped.</li>
 *   <li><b>Boost and restrict rules.</b> Their conditions see the lowered clues. A route
 *       restriction is recorded in the outcome instead of changing the map.</li>
 *   <li><b>Stop rules.</b> Also see the lowered clues. If several hold, the shallowest level wins.</li>
 * </ol>
 *
 * <p>Every boost made on the map, by a clue or a rule, is also listed in the outcome as a
 * {@link Support} with the sign texts behind it: for a clue, its source text; for a rule, the
 * source texts of the clues that made its conditions true. A boost or restrict rule's
 * explanation ends with those signs, e.g. {@code (from sign "LESCO Office")}, so the evidence
 * report can trace every boost to the sign it came from.
 *
 * <p>A rule or clue that names a place the {@link PlaceTree} doesn't know at the level it gives
 * (for example "boost city Punjab", since Punjab is a province) is skipped with a
 * warning in the outcome; nothing here throws because of rule or clue content.
 *
 * <p>Thread safety: a RuleEngine has no fields at all, and {@link #apply} keeps all of its
 * working state in local variables, so one engine can be shared by any number of threads.
 * The only shared thing it changes is the {@link GuessMap} it is given, and the GuessMap
 * contract makes every call on it atomic. Since this class has no rep, there is no
 * abstraction function, rep invariant or checkRep.
 */
public final class RuleEngine {

    /** Highest strength passed to the guess map for one clue, so the boost factor stays finite. */
    static final double MAX_STRENGTH = 0.99;

    /** Makes a rule engine. It holds no state, so one instance can be reused for every photo. */
    public RuleEngine() {
    }

    /**
     * Applies rules to the clues for one photo, updating its guess map.
     *
     * @param rules  the parsed rules, in file order; not null, no null elements. Not modified.
     * @param clues  the clues found for the photo; not null, no null elements. Not modified
     *               (lowering makes new clues).
     * @param map    the photo's guess map; not null. Gets boost and restrict calls, unless a
     *               refuse rule holds, in which case it gets no calls at all.
     * @param places the place hierarchy, used to check place names and map places to a level;
     *               not null
     * @return what happened: whether the photo was refused, the stop level if any, the allowed
     *         routes (empty means no restriction), every rule that fired with its explanation, and
     *         warnings for rules or clues that were skipped. Never null.
     * @throws NullPointerException if any argument is null or a list holds a null element; the
     *                              map is untouched when this is thrown
     */
    public EngineOutcome apply(List<Rule> rules, List<Clue> clues, GuessMap map, PlaceTree places) {
        List<Rule> ruleList = copyWithoutNulls(rules, "rules");
        List<Clue> found = copyWithoutNulls(clues, "clues");
        Objects.requireNonNull(map, "map must not be null");
        Objects.requireNonNull(places, "places must not be null");

        // 1. Refuse: checked before anything touches the map.
        for (Rule rule : ruleList) {
            if (rule.action() instanceof Action.Refuse && allHold(rule, found, places)) {
                return new EngineOutcome(true, Optional.empty(), Set.of(),
                        List.of(new FiredRule(rule, Explain.rule(rule), textsBehind(rule, found))), List.of());
            }
        }

        List<FiredRule> fired = new ArrayList<>();
        List<String> warnings = new ArrayList<>();
        List<Support> support = new ArrayList<>();

        // 2. Lower.
        List<Clue> lowered = lower(ruleList, found, places, fired);

        // 3. Each clue's own evidence.
        for (Clue clue : lowered) {
            addContribution(clue, map, places, warnings, support);
        }

        // 4. Boost and restrict rules.
        Set<String> routes = new LinkedHashSet<>();
        for (Rule rule : ruleList) {
            if (rule.action() instanceof Action.Boost boost && allHold(rule, lowered, places)) {
                applyBoost(rule, boost, signsBehind(rule, lowered), textsBehind(rule, lowered), map, places, fired,
                        warnings, support);
            } else if (rule.action() instanceof Action.Restrict restrict && allHold(rule, lowered, places)) {
                applyRestrict(rule, restrict, signsBehind(rule, lowered), textsBehind(rule, lowered), map, places,
                        routes, fired, warnings);
            }
        }

        // 5. Stop rules: the shallowest level wins.
        Optional<Level> stopAt = Optional.empty();
        for (Rule rule : ruleList) {
            if (rule.action() instanceof Action.StopAt stop && allHold(rule, lowered, places)) {
                fired.add(new FiredRule(rule, Explain.rule(rule), textsBehind(rule, lowered)));
                if (stopAt.isEmpty() || stop.level().ordinal() < stopAt.get().ordinal()) {
                    stopAt = Optional.of(stop.level());
                }
            }
        }

        return new EngineOutcome(false, stopAt, routes, fired, warnings, support);
    }

    /**
     * The source texts of the clues that make the rule's clue conditions true, in clue order.
     * Clues with no source text add nothing.
     */
    private static Set<String> signsBehind(Rule rule, List<Clue> clues) {
        Set<String> signs = new LinkedHashSet<>();
        for (Condition c : rule.conditions()) {
            ConditionCheck.clueTest(c).ifPresent(test -> clues.stream().filter(test)
                    .forEach(clue -> clue.sourceText().ifPresent(signs::add)));
        }
        return signs;
    }

    /**
     * The texts of the clues that make the rule's clue conditions true, in clue order: a clue's
     * source text if it has one, else its own value. Reports show only sign text found here or
     * in a map match.
     */
    private static Set<String> textsBehind(Rule rule, List<Clue> clues) {
        Set<String> texts = new LinkedHashSet<>();
        for (Condition c : rule.conditions()) {
            ConditionCheck.clueTest(c).ifPresent(test -> clues.stream().filter(test)
                    .forEach(clue -> texts.add(clue.sourceText().orElse(clue.value()))));
        }
        return texts;
    }

    /** "" for no signs, else " (from sign "A")" or " (from signs "A", "B")". */
    private static String fromSigns(Set<String> signs) {
        if (signs.isEmpty()) {
            return "";
        }
        return signs.stream().map(t -> "\"" + t + "\"")
                .collect(Collectors.joining(", ",
                        signs.size() == 1 ? " (from sign " : " (from signs ", ")"));
    }

    /** Returns new clues with every lower rule that holds applied; the input is not changed. */
    private static List<Clue> lower(List<Rule> rules, List<Clue> found, PlaceTree places, List<FiredRule> fired) {
        double[] keep = new double[found.size()];
        Arrays.fill(keep, 1.0);
        for (Rule rule : rules) {
            if (rule.action() instanceof Action.Lower lower && allHold(rule, found, places)) {
                int count = 0;
                for (int i = 0; i < found.size(); i++) {
                    if (isLowerTarget(rule, lower, found.get(i), found, places)) {
                        keep[i] *= 1.0 - lower.amount();
                        count++;
                    }
                }
                fired.add(new FiredRule(rule, Explain.rule(rule) + " (" + count + (count == 1 ? " clue)" : " clues)"),
                        textsBehind(rule, found)));
            }
        }
        List<Clue> result = new ArrayList<>(found.size());
        for (int i = 0; i < found.size(); i++) {
            Clue clue = found.get(i);
            result.add(keep[i] == 1.0 ? clue : clue.withStrength(clue.strength() * keep[i]));
        }
        return result;
    }

    /**
     * Whether a lower rule weakens this clue.
     * "lower match": map matches, only the old ones if the rule has a match age condition.
     * "lower disagreeing clues": strong clues that map to a place at the rule's disagree level
     * (province if it has none), when strong clues there point to at least two places.
     */
    private static boolean isLowerTarget(Rule rule, Action.Lower lower, Clue clue, List<Clue> found,
                                         PlaceTree places) {
        if (lower.target() == Action.LowerTarget.MATCH) {
            if (clue.kind() != ClueKind.MAP_MATCH) {
                return false;
            }
            for (Condition c : rule.conditions()) {
                if (c instanceof Condition.MatchAgeOver age && !ConditionCheck.isOlderMatch(clue, age.years())) {
                    return false;
                }
            }
            return true;
        }
        Level level = rule.conditions().stream()
                .filter(c -> c instanceof Condition.CluesDisagree)
                .map(c -> ((Condition.CluesDisagree) c).level())
                .findFirst()
                .orElse(Level.PROVINCE);
        return ConditionCheck.isStrong(clue)
                && ConditionCheck.placeAt(clue, level, places).isPresent()
                && ConditionCheck.strongPlaces(found, level, places).size() >= 2;
    }

    private static void addContribution(Clue clue, GuessMap map, PlaceTree places, List<String> warnings,
                                        List<Support> support) {
        if (clue.place().isEmpty() || clue.strength() == 0.0) {
            return;
        }
        String place = clue.place().get();
        Level level = clue.level().orElseThrow(); // Clue guarantees place and level come together
        String which = "clue \"" + clue.value() + "\" (" + clue.type() + ")";
        if (level == Level.ROUTE) {
            warnings.add(which + " skipped: routes are not scored on the guess map");
        } else if (!isAt(place, level, places)) {
            warnings.add(which + " skipped: " + place + " is not a known " + Explain.level(level));
        } else {
            double strength = Math.min(clue.strength(), MAX_STRENGTH);
            map.boost(level, place, strength);
            support.add(new Support(level, place, strength, clue.sourceText().map(Set::of).orElse(Set.of())));
        }
    }

    private static void applyBoost(Rule rule, Action.Boost boost, Set<String> signs, Set<String> texts, GuessMap map,
                                   PlaceTree places, List<FiredRule> fired, List<String> warnings,
                                   List<Support> support) {
        if (boost.level() == Level.ROUTE) {
            warnings.add(Explain.rule(rule) + " skipped: routes can only be restricted, not boosted");
        } else if (!isAt(boost.place(), boost.level(), places)) {
            warnings.add(Explain.rule(rule) + " skipped: " + boost.place() + " is not a known "
                    + Explain.level(boost.level()));
        } else {
            map.boost(boost.level(), boost.place(), boost.strength());
            fired.add(new FiredRule(rule, Explain.rule(rule) + fromSigns(signs), texts));
            support.add(new Support(boost.level(), boost.place(), boost.strength(), signs));
        }
    }

    private static void applyRestrict(Rule rule, Action.Restrict restrict, Set<String> signs, Set<String> texts,
                                      GuessMap map, PlaceTree places, Set<String> routes, List<FiredRule> fired,
                                      List<String> warnings) {
        if (restrict.level() == Level.ROUTE) {
            routes.addAll(restrict.places()); // routes live outside the tree, so no existence check
            fired.add(new FiredRule(rule, Explain.rule(rule) + fromSigns(signs), texts));
            return;
        }
        List<String> unknown = restrict.places().stream().filter(p -> !isAt(p, restrict.level(), places)).toList();
        if (!unknown.isEmpty()) {
            warnings.add(Explain.rule(rule) + " skipped: no " + Explain.level(restrict.level()) + " called "
                    + String.join(" or ", unknown) + " is known");
            return;
        }
        map.restrict(restrict.level(), restrict.places());
        fired.add(new FiredRule(rule, Explain.rule(rule) + fromSigns(signs), texts));
    }

    /** True if the place is in the tree at exactly this level (the guess map rejects anything else). */
    private static boolean isAt(String place, Level level, PlaceTree places) {
        return places.ancestorAt(place, level).filter(place::equals).isPresent();
    }

    private static boolean allHold(Rule rule, List<Clue> clues, PlaceTree places) {
        for (Condition c : rule.conditions()) {
            if (!ConditionCheck.holds(c, clues, places)) {
                return false;
            }
        }
        return true;
    }

    private static <T> List<T> copyWithoutNulls(List<T> list, String name) {
        Objects.requireNonNull(list, name + " must not be null");
        for (T item : list) {
            Objects.requireNonNull(item, name + " must not contain null");
        }
        return List.copyOf(list);
    }
}
