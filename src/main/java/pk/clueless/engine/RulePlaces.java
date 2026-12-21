package pk.clueless.engine;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

import pk.clueless.dsl.ast.Action;
import pk.clueless.dsl.ast.Level;
import pk.clueless.dsl.ast.Rule;
import pk.clueless.geo.PlaceTree;

/**
 * Checks, before any photo is processed, that every place a rule boosts or restricts to is in the
 * place tree at the level the rule says. The rule engine only skips such a rule with a warning per
 * photo, so without this check a rule that names a missing place would quietly never work.
 *
 * <p>Stateless, so safe to use from any thread.
 */
public final class RulePlaces {

    private static final List<Level> TREE_LEVELS = List.of(Level.PROVINCE, Level.CITY, Level.AREA);

    private RulePlaces() {
    }

    /**
     * Lists the places named in boost and restrict actions that are not in the tree at the rule's
     * level. Routes are not part of the tree and are not checked.
     *
     * @param rules  the parsed rules; not null, no null elements
     * @param places the place tree; not null
     * @return one plain line per problem, e.g. {@code line 3: city Islamabad is not in the place
     *         tree}, in rule order and then in the order the places are written; empty if every
     *         place is fine. Unmodifiable, never null.
     * @throws NullPointerException if an argument or element is null
     */
    public static List<String> problems(List<Rule> rules, PlaceTree places) {
        Objects.requireNonNull(rules, "rules must not be null");
        Objects.requireNonNull(places, "places must not be null");
        List<String> out = new ArrayList<>();
        for (Rule rule : rules) {
            Objects.requireNonNull(rule, "rules must not contain null");
            switch (rule.action()) {
                case Action.Boost b -> check(rule.line(), b.level(), b.place(), places, out);
                case Action.Restrict r -> r.places().forEach(p -> check(rule.line(), r.level(), p, places, out));
                default -> {
                    // no place to check
                }
            }
        }
        return List.copyOf(out);
    }

    private static void check(int line, Level level, String place, PlaceTree places, List<String> out) {
        if (level == Level.ROUTE) {
            return;
        }
        String where = "line " + line + ": ";
        if (!places.exists(place)) {
            out.add(where + Explain.level(level) + " " + place + " is not in the place tree");
            return;
        }
        if (places.ancestorAt(place, level).map(place::equals).orElse(false)) {
            return;
        }
        String actual = TREE_LEVELS.stream()
                .filter(l -> places.ancestorAt(place, l).map(place::equals).orElse(false))
                .map(l -> "a " + Explain.level(l))
                .findFirst()
                .orElse("the whole country");
        out.add(where + place + " is " + actual + ", not a " + Explain.level(level));
    }
}
