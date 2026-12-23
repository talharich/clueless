package pk.clueless.engine;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

import pk.clueless.dsl.ast.Level;
import pk.clueless.dto.Clue;
import pk.clueless.dto.ClueKind;
import pk.clueless.geo.PlaceTree;

/**
 * Every map feature from features.jsonl, read once, with fast answers to "what is in this place?"
 * and "in how many cities does this name appear?".
 *
 * <p>What is in a place does not depend on the photo, so answers to {@link #featuresIn} are
 * cached per (place, level) for the life of the index and shared by every photo and thread.
 *
 * <h2>Abstraction function</h2>
 * AF(places, all, citiesByKey, cache) = the set of features {@code all[i].feature()} over the place
 * tree {@code places}, where a name with normalised form k (see {@link TextMatch#key}) appears in
 * citiesByKey(k) different cities. The cache holds answers already worked out and does not
 * change what the index means.
 *
 * <h2>Rep invariant</h2>
 * <ul>
 *   <li>places, all, citiesByKey, cache and loads are not null; all has no null entries;</li>
 *   <li>each {@code all[i]} holds the tokens and key of each of its feature's texts, in order;</li>
 *   <li>every value in citiesByKey is at least 1, and no key is empty;</li>
 *   <li>every cached list is unmodifiable and holds only entries of all;</li>
 *   <li>loads is at least the number of cached (place, level) pairs.</li>
 * </ul>
 *
 * <h2>Safety from rep exposure</h2>
 * Fields are private and final. all and citiesByKey are unmodifiable; cached lists are
 * unmodifiable and hold immutable records; featuresIn returns a new unmodifiable list.
 *
 * <h2>Thread safety</h2>
 * Everything but the cache and the load counter is set in the constructor and never changed.
 * The cache is the only shared mutable state, and it is a ConcurrentHashMap changed only through
 * {@code computeIfAbsent}: for one key, the map runs the loading function at most once, under its
 * own lock for that key, and every other thread asking for the same key waits for that result. So
 * eight threads asking about Punjab cause one load, and no thread sees a half-built list. The
 * load counter is an AtomicInteger. The place tree must be immutable, as {@link PlaceTree} says.
 */
public final class FeatureIndex {

    /** One feature with its texts already normalised, so matching does not redo it. */
    record Indexed(Feature feature, List<List<String>> tokens, List<String> keys) {
        Indexed {
            tokens = List.copyOf(tokens);
            keys = List.copyOf(keys);
        }

        static Indexed of(Feature f) {
            List<List<String>> tokens = new ArrayList<>();
            List<String> keys = new ArrayList<>();
            for (String text : f.texts()) {
                List<String> t = TextMatch.tokens(text);
                tokens.add(t);
                keys.add(String.join(" ", t));
            }
            return new Indexed(f, tokens, keys);
        }
    }

    private record Key(String place, Level level) {
    }

    private static final ObjectMapper JSON = new ObjectMapper();

    private final PlaceTree places;
    private final List<Indexed> all;
    private final Map<String, Integer> citiesByKey;
    private final ConcurrentHashMap<Key, List<Indexed>> cache = new ConcurrentHashMap<>();
    private final AtomicInteger loads = new AtomicInteger();

    /**
     * Makes an index over a list of features.
     *
     * @param features the features; not null, no null elements. Copied.
     * @param places   the place tree the features' city and area names belong to; not null
     * @throws NullPointerException if an argument or element is null
     */
    public FeatureIndex(List<Feature> features, PlaceTree places) {
        Objects.requireNonNull(features, "features must not be null");
        this.places = Objects.requireNonNull(places, "places must not be null");
        List<Indexed> indexed = new ArrayList<>();
        Map<String, Set<String>> cities = new HashMap<>();
        for (Feature f : features) {
            Indexed i = Indexed.of(Objects.requireNonNull(f, "features must not contain null"));
            indexed.add(i);
            for (String k : i.keys()) {
                if (!k.isEmpty()) {
                    cities.computeIfAbsent(k, x -> new HashSet<>()).add(f.city());
                }
            }
        }
        this.all = List.copyOf(indexed);
        Map<String, Integer> counts = new HashMap<>();
        cities.forEach((k, v) -> counts.put(k, v.size()));
        this.citiesByKey = Map.copyOf(counts);
        checkRep();
    }

    /**
     * Reads a features.jsonl file: one JSON object per line with name, name_ur, brand, category,
     * lat, lon, timestamp (ISO-8601 instant or null), city and area (or null). Blank lines are
     * skipped.
     *
     * @param file   the file, UTF-8; not null
     * @param places the place tree the city and area names belong to; not null
     * @return the index, never null
     * @throws NullPointerException     if an argument is null
     * @throws UncheckedIOException     if the file cannot be read
     * @throws IllegalArgumentException if a line is not a JSON object or has a missing or bad
     *                                  field; the message gives the line number and the field
     */
    public static FeatureIndex load(Path file, PlaceTree places) {
        Objects.requireNonNull(file, "file must not be null");
        Objects.requireNonNull(places, "places must not be null");
        List<Feature> features = new ArrayList<>();
        try (BufferedReader in = Files.newBufferedReader(file, StandardCharsets.UTF_8)) {
            String line;
            int number = 0;
            while ((line = in.readLine()) != null) {
                number++;
                if (!line.isBlank()) {
                    features.add(parse(line, "line " + number + " of " + file.getFileName()));
                }
            }
        } catch (IOException e) {
            throw new UncheckedIOException("cannot read " + file, e);
        }
        return new FeatureIndex(features, places);
    }

    private static Feature parse(String line, String where) {
        JsonNode n;
        try {
            n = JSON.readTree(line);
        } catch (JsonProcessingException e) {
            throw new IllegalArgumentException(where + " is not valid JSON: " + e.getOriginalMessage(), e);
        }
        if (n == null || !n.isObject()) {
            throw new IllegalArgumentException(where + " is not a JSON object");
        }
        Optional<Instant> timestamp = optionalText(n, "timestamp", where).map(t -> {
            try {
                return Instant.parse(t);
            } catch (DateTimeParseException e) {
                throw new IllegalArgumentException(where + " has a bad timestamp: " + t, e);
            }
        });
        try {
            return new Feature(text(n, "name", where), optionalText(n, "name_ur", where),
                    optionalText(n, "brand", where), text(n, "category", where), number(n, "lat", where),
                    number(n, "lon", where), timestamp, text(n, "city", where), optionalText(n, "area", where));
        } catch (IllegalArgumentException e) {
            throw new IllegalArgumentException(where + ": " + e.getMessage(), e);
        }
    }

    private static String text(JsonNode n, String field, String where) {
        JsonNode v = n.get(field);
        if (v == null || !v.isTextual()) {
            throw new IllegalArgumentException(where + " has no " + field + " (a string)");
        }
        return v.asText();
    }

    private static Optional<String> optionalText(JsonNode n, String field, String where) {
        JsonNode v = n.get(field);
        if (v == null || v.isNull()) {
            return Optional.empty();
        }
        if (!v.isTextual()) {
            throw new IllegalArgumentException(where + " has a " + field + " that is not a string or null");
        }
        return Optional.of(v.asText());
    }

    private static double number(JsonNode n, String field, String where) {
        JsonNode v = n.get(field);
        if (v == null || !v.isNumber()) {
            throw new IllegalArgumentException(where + " has no " + field + " (a number)");
        }
        return v.asDouble();
    }

    private void checkRep() {
        assert places != null && all != null && citiesByKey != null && cache != null && loads != null : "null field";
        for (Indexed i : all) {
            assert i != null && i.tokens().size() == i.feature().texts().size()
                    && i.keys().size() == i.tokens().size() : "badly indexed feature";
        }
        for (Map.Entry<String, Integer> e : citiesByKey.entrySet()) {
            assert !e.getKey().isEmpty() && e.getValue() >= 1 : "bad city count for " + e.getKey();
        }
        assert loads.get() >= cache.size() : "more cached answers than loads";
    }

    /**
     * Lists the features in a place, from the cache after the first ask.
     *
     * @param place a place name; not null
     * @param level how to read {@code place}: PROVINCE (features in any of its cities), CITY
     *              (features whose city it is) or AREA (features whose area it is); not null
     * @return the features in file order, as an unmodifiable list; empty for an unknown place, a
     *         place not at {@code level}, or ROUTE
     * @throws NullPointerException if an argument is null
     */
    public List<Feature> featuresIn(String place, Level level) {
        checkRep();
        List<Feature> result = indexedIn(place, level).stream().map(Indexed::feature).toList();
        checkRep();
        return result;
    }

    /** Like featuresIn, with each feature's normalised texts. */
    List<Indexed> indexedIn(String place, Level level) {
        Objects.requireNonNull(place, "place must not be null");
        Objects.requireNonNull(level, "level must not be null");
        if (level == Level.ROUTE) {
            return List.of();
        }
        return cache.computeIfAbsent(new Key(place, level), k -> {
            loads.incrementAndGet();
            // the tree re-checks itself on every question, so ask once per city, not once per feature
            Map<String, Boolean> cityInside = new HashMap<>();
            return all.stream().filter(i -> switch (level) {
                case CITY -> i.feature().city().equals(place);
                case AREA -> i.feature().area().map(place::equals).orElse(false);
                case PROVINCE -> cityInside.computeIfAbsent(i.feature().city(),
                        c -> places.ancestorAt(c, Level.PROVINCE).map(place::equals).orElse(false));
                case ROUTE -> false;
            }).toList();
        });
    }

    /**
     * Finds the feature a map match is about, for showing where it is.
     *
     * @param clue a clue; not null
     * @return the feature, if the clue is a map match and exactly one feature in the clue's place has
     *         the matched name and category; empty otherwise, since between two branches of one shop
     *         the clue does not say which it meant
     * @throws NullPointerException if clue is null
     */
    public Optional<Feature> matched(Clue clue) {
        checkRep();
        Objects.requireNonNull(clue, "clue must not be null");
        if (clue.kind() != ClueKind.MAP_MATCH || clue.place().isEmpty()) {
            return Optional.empty();
        }
        List<Indexed> found = indexedIn(clue.place().get(), clue.level().orElseThrow()).stream()
                .filter(i -> MapMatch.isAbout(clue, i.feature())).limit(2).toList();
        checkRep();
        return found.size() == 1 ? Optional.of(found.get(0).feature()) : Optional.empty();
    }

    /** Every feature with its normalised texts, in file order. */
    List<Indexed> all() {
        return all;
    }

    /** The place tree the features belong to. */
    PlaceTree places() {
        return places;
    }

    /**
     * Counts the different cities where a feature has this name, Urdu name or brand.
     *
     * @param text a name, compared after normalising (see {@link TextMatch}); not null
     * @return the number of cities, 0 if no feature has that name or the text normalises to nothing
     * @throws NullPointerException if text is null
     */
    public int citiesWithName(String text) {
        checkRep();
        Objects.requireNonNull(text, "text must not be null");
        int result = citiesWithKey(TextMatch.key(text));
        checkRep();
        return result;
    }

    /** Cities for an already normalised key. */
    int citiesWithKey(String key) {
        return citiesByKey.getOrDefault(key, 0);
    }

    /**
     * Counts the features.
     *
     * @return the number of features, 0 or more
     */
    public int size() {
        checkRep();
        int result = all.size();
        checkRep();
        return result;
    }

    /** How many (place, level) answers have been worked out so far; for tests. */
    int placeLoads() {
        return loads.get();
    }
}
