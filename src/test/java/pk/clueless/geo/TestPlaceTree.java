package pk.clueless.geo;

import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;

import pk.clueless.dsl.ast.Level;

/**
 * A hand-written place tree for the guess map tests, built from parent-to-children lists.
 * Levels follow depth: the root's children are provinces, theirs are cities, theirs areas.
 * It does not check for repeated names, so tests can hand the guess map a broken tree.
 */
final class TestPlaceTree implements PlaceTree {

    static final String ROOT = "Pakistan";

    private static final List<Level> BY_DEPTH = List.of(Level.PROVINCE, Level.CITY, Level.AREA);

    private final Map<String, List<String>> children;
    private final Map<String, String> parent = new HashMap<>();
    private final Map<String, Level> levelOf = new HashMap<>();

    /**
     * The standard test tree:
     * Pakistan > Punjab > Lahore > Gulberg, DHA; Punjab > Rawalpindi;
     * Pakistan > Sindh > Karachi > Clifton; Pakistan > Islamabad Capital Territory > Islamabad.
     */
    static TestPlaceTree standard() {
        Map<String, List<String>> kids = new LinkedHashMap<>();
        kids.put(ROOT, List.of("Punjab", "Sindh", "Islamabad Capital Territory"));
        kids.put("Punjab", List.of("Lahore", "Rawalpindi"));
        kids.put("Sindh", List.of("Karachi"));
        kids.put("Islamabad Capital Territory", List.of("Islamabad"));
        kids.put("Lahore", List.of("Gulberg", "DHA"));
        kids.put("Karachi", List.of("Clifton"));
        return new TestPlaceTree(kids);
    }

    TestPlaceTree(Map<String, List<String>> children) {
        this.children = Map.copyOf(children);
        label(ROOT, 0);
    }

    private void label(String place, int depth) {
        for (String kid : children.getOrDefault(place, List.of())) {
            parent.put(kid, place);
            levelOf.put(kid, BY_DEPTH.get(Math.min(depth, BY_DEPTH.size() - 1)));
            label(kid, depth + 1);
        }
    }

    @Override
    public boolean exists(String place) {
        Objects.requireNonNull(place, "place");
        return ROOT.equals(place) || levelOf.containsKey(place);
    }

    @Override
    public Optional<String> ancestorAt(String place, Level level) {
        Objects.requireNonNull(place, "place");
        Objects.requireNonNull(level, "level");
        for (String cur = place; cur != null && levelOf.containsKey(cur); cur = parent.get(cur)) {
            if (levelOf.get(cur) == level) {
                return Optional.of(cur);
            }
        }
        return Optional.empty();
    }

    @Override
    public List<String> childrenOf(String place) {
        Objects.requireNonNull(place, "place");
        return children.getOrDefault(place, List.of());
    }
}
