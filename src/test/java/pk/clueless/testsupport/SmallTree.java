package pk.clueless.testsupport;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;

import pk.clueless.dsl.ast.Level;
import pk.clueless.geo.PlaceTree;

/**
 * A small hand-written place tree shared by the verdict and stream tests:
 * Pakistan > Punjab > Lahore > Gulberg, DHA; Punjab > Rawalpindi;
 * Pakistan > Sindh > Karachi > Clifton; Pakistan > Islamabad Capital Territory > Islamabad.
 */
public final class SmallTree implements PlaceTree {

    private static final Map<String, List<String>> CHILDREN = Map.of(
            "Pakistan", List.of("Punjab", "Sindh", "Islamabad Capital Territory"),
            "Punjab", List.of("Lahore", "Rawalpindi"),
            "Sindh", List.of("Karachi"),
            "Islamabad Capital Territory", List.of("Islamabad"),
            "Lahore", List.of("Gulberg", "DHA"),
            "Karachi", List.of("Clifton"));
    private static final List<Level> BY_DEPTH = List.of(Level.PROVINCE, Level.CITY, Level.AREA);

    private final Map<String, String> parent = new HashMap<>();
    private final Map<String, Level> levelOf = new HashMap<>();

    public SmallTree() {
        label("Pakistan", 0);
    }

    private void label(String place, int depth) {
        for (String kid : CHILDREN.getOrDefault(place, List.of())) {
            parent.put(kid, place);
            levelOf.put(kid, BY_DEPTH.get(depth));
            label(kid, depth + 1);
        }
    }

    @Override
    public boolean exists(String place) {
        Objects.requireNonNull(place);
        return place.equals("Pakistan") || levelOf.containsKey(place);
    }

    @Override
    public Optional<String> ancestorAt(String place, Level level) {
        Objects.requireNonNull(place);
        Objects.requireNonNull(level);
        for (String cur = place; cur != null && levelOf.containsKey(cur); cur = parent.get(cur)) {
            if (levelOf.get(cur) == level) {
                return Optional.of(cur);
            }
        }
        return Optional.empty();
    }

    @Override
    public List<String> childrenOf(String place) {
        Objects.requireNonNull(place);
        return CHILDREN.getOrDefault(place, List.of());
    }
}
