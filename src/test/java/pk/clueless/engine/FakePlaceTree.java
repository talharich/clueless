package pk.clueless.engine;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;

import pk.clueless.dsl.ast.Level;
import pk.clueless.geo.PlaceTree;

/**
 * A small hand-written place tree for tests, with a few real places:
 *
 * <pre>
 * Pakistan
 *   Punjab                          Lahore (Gulberg), Rawalpindi
 *   Sindh                           Karachi
 *   Balochistan
 *   Islamabad Capital Territory     Islamabad
 * </pre>
 */
final class FakePlaceTree implements PlaceTree {

    static final String ROOT = "Pakistan";

    private final Map<String, String> parent = new HashMap<>();
    private final Map<String, Level> levelOf = new HashMap<>();
    private final Map<String, List<String>> children = new LinkedHashMap<>();

    FakePlaceTree() {
        add("Punjab", ROOT, Level.PROVINCE);
        add("Sindh", ROOT, Level.PROVINCE);
        add("Balochistan", ROOT, Level.PROVINCE);
        add("Islamabad Capital Territory", ROOT, Level.PROVINCE);
        add("Lahore", "Punjab", Level.CITY);
        add("Rawalpindi", "Punjab", Level.CITY);
        add("Karachi", "Sindh", Level.CITY);
        add("Islamabad", "Islamabad Capital Territory", Level.CITY);
        add("Gulberg", "Lahore", Level.AREA);
    }

    /**
     * A made-up tree for search limits only: {@code width} provinces P1, P2, ..., each with
     * {@code width} cities P1C1, ..., each with {@code width} areas P1C1A1, ...
     */
    static FakePlaceTree wide(int width) {
        return new FakePlaceTree(width);
    }

    private FakePlaceTree(int width) {
        for (int p = 1; p <= width; p++) {
            String province = "P" + p;
            add(province, ROOT, Level.PROVINCE);
            for (int c = 1; c <= width; c++) {
                String city = province + "C" + c;
                add(city, province, Level.CITY);
                for (int a = 1; a <= width; a++) {
                    add(city + "A" + a, city, Level.AREA);
                }
            }
        }
    }

    private void add(String place, String parentPlace, Level level) {
        parent.put(place, parentPlace);
        levelOf.put(place, level);
        children.computeIfAbsent(parentPlace, k -> new ArrayList<>()).add(place);
    }

    /** The parent of a place, or null for the root and unknown places. Test helper only. */
    String parentOf(String place) {
        return parent.get(place);
    }

    @Override
    public boolean exists(String place) {
        Objects.requireNonNull(place, "place");
        return ROOT.equals(place) || parent.containsKey(place);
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
        return List.copyOf(children.getOrDefault(place, List.of()));
    }
}
