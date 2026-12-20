package pk.clueless.geo;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

import pk.clueless.dsl.ast.Level;

/**
 * The real place tree, loaded from the {@code places.json} that tools/build_data.py writes:
 * a JSON array of {@code {name, level, parent, lat, lon, aliases}}. The root is "Pakistan" at
 * level COUNTRY with parent null; below it come PROVINCE, CITY (districts) and AREA places.
 *
 * <p>Besides the {@link PlaceTree} queries it can give a place's centroid and turn free text
 * (a name or alias in any case, spacing or punctuation) into a place name.
 *
 * <h2>Abstraction function</h2>
 * AF(parent, depth, children, centre, byName, byAlias) = the tree whose places are the keys of
 * {@code depth}; the root is {@value #ROOT} (depth 0), every other place p sits under
 * parent(p) at level {@code LEVELS[depth(p)]} with centroid centre(p) = (lat, lon). A text whose
 * normalised form is k names the places in byName(k), or failing that those in byAlias(k).
 *
 * <h2>Rep invariant</h2>
 * <ul>
 *   <li>depth and centre have the same keys; ROOT is one of them with depth 0, and parent has
 *       exactly the other keys;</li>
 *   <li>for every non-root p: parent(p) is a place and depth(p) = depth(parent(p)) + 1 &le; 3;</li>
 *   <li>children(q) lists exactly the places whose parent is q, each once, and no list is empty;</li>
 *   <li>every centre is {lat, lon} with lat in [-90, 90] and lon in [-180, 180];</li>
 *   <li>every place named in byName or byAlias is a place, and every list there is non-empty.</li>
 * </ul>
 * Uniqueness of names holds by construction: they are map keys.
 *
 * <h2>Safety from rep exposure</h2>
 * All fields are private and final and hold unmodifiable maps of unmodifiable lists. The
 * centroid arrays are copied before they are returned.
 *
 * <h2>Thread safety</h2>
 * Immutable after loading: every field is final, set once in the constructor and never
 * changed, and nothing mutable escapes. Final fields are safely published, so a FilePlaceTree
 * can be shared by any number of threads without locking.
 */
public final class FilePlaceTree implements PlaceTree {

    /** The name the root must have. */
    public static final String ROOT = "Pakistan";

    private static final List<String> LEVELS = List.of("COUNTRY", "PROVINCE", "CITY", "AREA");
    private static final ObjectMapper JSON = new ObjectMapper();

    private final Map<String, String> parent;
    private final Map<String, Integer> depth;
    private final Map<String, List<String>> children;
    private final Map<String, double[]> centre;
    private final Map<String, List<String>> byName;
    private final Map<String, List<String>> byAlias;

    /** One entry of the file, checked field by field. */
    private record Entry(String name, int depth, String parent, double lat, double lon, List<String> aliases) {
    }

    private FilePlaceTree(List<Entry> entries) {
        Map<String, Entry> byKey = new LinkedHashMap<>();
        for (Entry e : entries) {
            if (byKey.putIfAbsent(e.name(), e) != null) {
                throw new IllegalArgumentException("the name \"" + e.name() + "\" is used more than once");
            }
        }
        List<Entry> roots = entries.stream().filter(e -> e.parent() == null).toList();
        if (roots.size() != 1) {
            throw new IllegalArgumentException("there must be exactly one root (a place with parent null), found "
                    + roots.size() + (roots.isEmpty() ? "" : ": " + roots.stream().map(Entry::name).toList()));
        }
        Entry root = roots.get(0);
        if (!root.name().equals(ROOT) || root.depth() != 0) {
            throw new IllegalArgumentException("the root must be \"" + ROOT + "\" at level COUNTRY, found \""
                    + root.name() + "\" at level " + LEVELS.get(root.depth()));
        }

        Map<String, String> parents = new HashMap<>();
        Map<String, Integer> depths = new HashMap<>();
        Map<String, List<String>> kids = new LinkedHashMap<>();
        Map<String, double[]> centres = new HashMap<>();
        Map<String, List<String>> names = new HashMap<>();
        Map<String, List<String>> aliases = new HashMap<>();
        for (Entry e : entries) {
            if (e.parent() != null) {
                Entry up = byKey.get(e.parent());
                if (up == null) {
                    throw new IllegalArgumentException("\"" + e.name() + "\" has parent \"" + e.parent()
                            + "\", which is not in the file");
                }
                if (e.depth() != up.depth() + 1) {
                    throw new IllegalArgumentException("\"" + e.name() + "\" is at level " + LEVELS.get(e.depth())
                            + " but its parent \"" + up.name() + "\" is at level " + LEVELS.get(up.depth())
                            + "; each level must be one step below its parent's");
                }
                parents.put(e.name(), e.parent());
                kids.computeIfAbsent(e.parent(), k -> new ArrayList<>()).add(e.name());
            } else if (e.depth() != 0) {
                throw new IllegalArgumentException("\"" + e.name() + "\" has no parent but is not the root");
            }
            depths.put(e.name(), e.depth());
            centres.put(e.name(), new double[] {e.lat(), e.lon()});
            addKey(names, normalise(e.name()), e.name());
            for (String alias : e.aliases()) {
                addKey(aliases, normalise(alias), e.name());
            }
        }
        this.parent = Map.copyOf(parents);
        this.depth = Map.copyOf(depths);
        this.centre = Map.copyOf(centres);
        this.children = freeze(kids);
        this.byName = freeze(names);
        this.byAlias = freeze(aliases);
        checkRep();
    }

    /**
     * Loads and checks a places file.
     *
     * @param file the places.json to read, UTF-8; not null
     * @return the tree, never null
     * @throws NullPointerException     if file is null
     * @throws UncheckedIOException     if the file cannot be read
     * @throws IllegalArgumentException if the file is not a JSON array of places, or an entry has a
     *                                  missing or bad field (name, level, parent, lat, lon,
     *                                  aliases), or there is not exactly one root, the root is not
     *                                  "Pakistan" at COUNTRY, a parent is missing, a level is not
     *                                  one step below its parent's, or a name is used twice. The
     *                                  message names the problem and the place.
     */
    public static FilePlaceTree load(Path file) {
        Objects.requireNonNull(file, "file must not be null");
        JsonNode root;
        try {
            root = JSON.readTree(file.toFile());
        } catch (JsonProcessingException e) {
            throw new IllegalArgumentException(file + " is not valid JSON: " + e.getOriginalMessage(), e);
        } catch (IOException e) {
            throw new UncheckedIOException("cannot read " + file, e);
        }
        if (root == null || !root.isArray()) {
            throw new IllegalArgumentException(file + " must hold a JSON array of places");
        }
        List<Entry> entries = new ArrayList<>();
        for (int i = 0; i < root.size(); i++) {
            entries.add(entry(root.get(i), i));
        }
        return new FilePlaceTree(entries);
    }

    private static Entry entry(JsonNode n, int index) {
        String where = "entry " + index;
        if (!n.isObject()) {
            throw new IllegalArgumentException(where + " is not a JSON object");
        }
        JsonNode nameNode = n.get("name");
        if (nameNode == null || !nameNode.isTextual() || nameNode.asText().isBlank()) {
            throw new IllegalArgumentException(where + " has no name (a non-blank string)");
        }
        String name = nameNode.asText();
        where = "\"" + name + "\"";
        JsonNode levelNode = n.get("level");
        if (levelNode == null || !levelNode.isTextual() || !LEVELS.contains(levelNode.asText())) {
            throw new IllegalArgumentException(where + " has level " + levelNode + "; it must be one of " + LEVELS);
        }
        JsonNode parentNode = n.get("parent");
        if (parentNode != null && !parentNode.isNull() && !(parentNode.isTextual() && !parentNode.asText().isBlank())) {
            throw new IllegalArgumentException(where + " has parent " + parentNode + "; it must be a name or null");
        }
        String parentName = parentNode == null || parentNode.isNull() ? null : parentNode.asText();
        double lat = number(n, "lat", where, 90);
        double lon = number(n, "lon", where, 180);
        List<String> aliases = new ArrayList<>();
        JsonNode aliasNode = n.get("aliases");
        if (aliasNode != null && !aliasNode.isNull()) {
            if (!aliasNode.isArray()) {
                throw new IllegalArgumentException(where + " has aliases that are not an array");
            }
            for (JsonNode a : aliasNode) {
                if (!a.isTextual()) {
                    throw new IllegalArgumentException(where + " has an alias that is not a string: " + a);
                }
                aliases.add(a.asText());
            }
        }
        return new Entry(name, LEVELS.indexOf(levelNode.asText()), parentName, lat, lon, aliases);
    }

    private static double number(JsonNode n, String field, String where, double limit) {
        JsonNode v = n.get(field);
        if (v == null || !v.isNumber()) {
            throw new IllegalArgumentException(where + " has no " + field + " (a number)");
        }
        double d = v.asDouble();
        if (!(d >= -limit && d <= limit)) {
            throw new IllegalArgumentException(where + " has " + field + " " + d + ", outside [-" + limit + ", "
                    + limit + "]");
        }
        return d;
    }

    private static void addKey(Map<String, List<String>> index, String key, String place) {
        if (key.isEmpty()) {
            return;
        }
        List<String> list = index.computeIfAbsent(key, k -> new ArrayList<>());
        if (!list.contains(place)) {
            list.add(place);
        }
    }

    private static Map<String, List<String>> freeze(Map<String, List<String>> m) {
        Map<String, List<String>> out = new LinkedHashMap<>();
        m.forEach((k, v) -> out.put(k, List.copyOf(v)));
        return Collections.unmodifiableMap(out);
    }

    /** Lower case, with everything but letters, marks and digits removed. */
    private static String normalise(String text) {
        return text.toLowerCase(Locale.ROOT).replaceAll("[^\\p{L}\\p{M}\\p{N}]+", "");
    }

    private void checkRep() {
        assert depth.keySet().equals(centre.keySet()) : "depth and centre disagree";
        assert Integer.valueOf(0).equals(depth.get(ROOT)) : "root missing or not at depth 0";
        assert parent.size() == depth.size() - 1 && !parent.containsKey(ROOT) : "parent keys wrong";
        int listed = 0;
        for (Map.Entry<String, List<String>> e : children.entrySet()) {
            assert !e.getValue().isEmpty() : e.getKey() + " has an empty child list";
            for (String kid : e.getValue()) {
                assert e.getKey().equals(parent.get(kid)) : kid + " is listed under the wrong parent";
                assert depth.get(kid) == depth.get(e.getKey()) + 1 && depth.get(kid) <= 3 : kid + " has a bad level";
                listed++;
            }
        }
        assert listed == parent.size() : "children lists do not cover every place exactly once";
        for (double[] c : centre.values()) {
            assert c.length == 2 && c[0] >= -90 && c[0] <= 90 && c[1] >= -180 && c[1] <= 180 : "bad centroid";
        }
        for (Map<String, List<String>> index : List.of(byName, byAlias)) {
            for (List<String> places : index.values()) {
                assert !places.isEmpty() && depth.keySet().containsAll(places) : "text index names unknown places";
            }
        }
    }

    /**
     * {@inheritDoc}
     */
    @Override
    public boolean exists(String place) {
        checkRep();
        Objects.requireNonNull(place, "place must not be null");
        boolean result = depth.containsKey(place);
        checkRep();
        return result;
    }

    /**
     * {@inheritDoc}
     */
    @Override
    public Optional<String> ancestorAt(String place, Level level) {
        checkRep();
        Objects.requireNonNull(place, "place must not be null");
        Objects.requireNonNull(level, "level must not be null");
        Optional<String> result = Optional.empty();
        int wanted = LEVELS.indexOf(level.name()); // -1 for ROUTE, never matched
        Integer d = depth.get(place);
        if (d != null && wanted >= 1 && d >= wanted) {
            String cur = place;
            for (int i = d; i > wanted; i--) {
                cur = parent.get(cur);
            }
            result = Optional.of(cur);
        }
        checkRep();
        return result;
    }

    /**
     * {@inheritDoc} The order is the order of the places file.
     */
    @Override
    public List<String> childrenOf(String place) {
        checkRep();
        Objects.requireNonNull(place, "place must not be null");
        List<String> result = children.getOrDefault(place, List.of());
        checkRep();
        return result;
    }

    /**
     * Gives a place's level.
     *
     * @param place a place name; not null
     * @return PROVINCE, CITY or AREA; empty for the root and for unknown places
     * @throws NullPointerException if place is null
     */
    public Optional<Level> levelOf(String place) {
        checkRep();
        Objects.requireNonNull(place, "place must not be null");
        Integer d = depth.get(place);
        Optional<Level> result = d == null || d == 0 ? Optional.empty() : Optional.of(Level.valueOf(LEVELS.get(d)));
        checkRep();
        return result;
    }

    /**
     * Counts the places, root included.
     *
     * @return the number of places, at least 1
     */
    public int size() {
        checkRep();
        int result = depth.size();
        checkRep();
        return result;
    }

    /**
     * Gives a place's centroid from the places file.
     *
     * @param place a place name, compared exactly; not null
     * @return a new array {lat, lon} in degrees, which the caller may change freely; empty if the
     *         place is unknown
     * @throws NullPointerException if place is null
     */
    public Optional<double[]> centroid(String place) {
        checkRep();
        Objects.requireNonNull(place, "place must not be null");
        double[] c = centre.get(place);
        Optional<double[]> result = c == null ? Optional.empty() : Optional.of(c.clone());
        checkRep();
        return result;
    }

    /**
     * Turns free text into a place name. Tried in order, stopping at the first that gives a place:
     * <ol>
     *   <li>the text is exactly a place name;</li>
     *   <li>the text equals a place name once both are lower-cased and stripped of everything but
     *       letters and digits ("  LAHORE ", "saddar lahore" for "Saddar, Lahore");</li>
     *   <li>the text equals one of a place's aliases, compared the same way ("لاہور").</li>
     * </ol>
     * If step 2 or 3 matches several places, the shallowest one wins; if several share the
     * shallowest level, the text is ambiguous and nothing is returned.
     *
     * @param text what to look up; not null; may be blank
     * @return the place's exact name, or empty if nothing matches, the match is ambiguous, or the
     *         text has no letters or digits
     * @throws NullPointerException if text is null
     */
    public Optional<String> resolve(String text) {
        checkRep();
        Objects.requireNonNull(text, "text must not be null");
        Optional<String> result;
        if (depth.containsKey(text)) {
            result = Optional.of(text);
        } else {
            String key = normalise(text);
            List<String> found = byName.getOrDefault(key, List.of());
            if (found.isEmpty()) {
                found = byAlias.getOrDefault(key, List.of());
            }
            result = shallowestUnique(found);
        }
        checkRep();
        return result;
    }

    private Optional<String> shallowestUnique(List<String> places) {
        int best = places.stream().mapToInt(depth::get).min().orElse(-1);
        List<String> top = places.stream().filter(p -> depth.get(p) == best).toList();
        return top.size() == 1 ? Optional.of(top.get(0)) : Optional.empty();
    }
}
