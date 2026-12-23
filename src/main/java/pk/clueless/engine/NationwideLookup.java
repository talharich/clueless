package pk.clueless.engine;

import java.time.Clock;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;

import pk.clueless.dsl.ast.Level;
import pk.clueless.dto.Clue;
import pk.clueless.geo.PlaceTree;

/**
 * Searches the whole country for the photo's sign and landmark texts before the zoom starts, so a
 * distinctive shop name can point the zoom at the right city even when the other evidence is
 * weak. Uses only the local {@link FeatureIndex}; never calls an online service.
 *
 * <p>For each distinct sign or landmark text, every feature in Pakistan is scored as in
 * {@link OsmCandidateChecker} (similarity at least 0.85; strength = similarity * specificity *
 * 0.95, capped at 0.95). Features in a city the place tree does not know are skipped. The best
 * match in each city is kept. If matches are spread over more than {@link #MAX_CITIES} cities the
 * text is too common to say anything, and gives no clues. Otherwise each city's best match gives a
 * MAP_MATCH clue for the feature's area if it has one in the tree, else for its city.
 *
 * <h2>Thread safety</h2>
 * The only fields are a final reference to the thread-safe feature index and a final, immutable
 * clock; each call works only on local variables. So one lookup can be shared by every pipeline
 * worker. There is no other state, so no abstraction function, rep invariant or checkRep.
 */
public final class NationwideLookup {

    /** A text matched in more cities than this gives no clues at all. */
    public static final int MAX_CITIES = 3;

    private final FeatureIndex index;
    private final Clock clock;
    private final List<List<String>> brands;

    /**
     * Makes a lookup.
     *
     * @param index the map features for all of Pakistan; not null
     * @param clock gives "now", for the age of map entries; not null
     * @throws NullPointerException if an argument is null
     */
    public NationwideLookup(FeatureIndex index, Clock clock) {
        this(index, clock, Set.of());
    }

    /**
     * Makes a lookup that ignores signs naming a nationwide brand.
     *
     * @param index  the map features; not null
     * @param clock  gives "now", for the age of map entries; not null
     * @param brands names of brands found all over Pakistan ("Jazz", "HBL"); a sign naming one is
     *               not matched, since it says nothing about where the photo was taken. Not null,
     *               no null elements; compared after normalising (see {@link TextMatch}). Copied.
     * @throws NullPointerException if an argument or brand is null
     */
    public NationwideLookup(FeatureIndex index, Clock clock, Set<String> brands) {
        this.index = Objects.requireNonNull(index, "index must not be null");
        this.clock = Objects.requireNonNull(clock, "clock must not be null");
        this.brands = MapMatch.brandTokens(Set.copyOf(Objects.requireNonNull(brands, "brands must not be null")));
    }

    /**
     * Finds where in Pakistan the photo's sign and landmark texts appear on the map.
     *
     * @param photoClues the clues the agents found; not null, no null elements. Only SIGN_TEXT
     *                   and LANDMARK clues are used.
     * @return MAP_MATCH clues (type MAP) at AREA or CITY level: for each distinct text, one per
     *         city it matched in, or none if it matched in more than MAX_CITIES cities. An
     *         unmodifiable list, by text in order of first appearance, then by city in file
     *         order. Empty if nothing matches. Never null.
     * @throws NullPointerException if photoClues is null or holds null
     */
    public List<Clue> lookup(List<Clue> photoClues) {
        Objects.requireNonNull(photoClues, "photoClues must not be null");
        photoClues.forEach(c -> Objects.requireNonNull(c, "photoClues must not contain null"));
        PlaceTree places = index.places();
        // the tree re-checks itself on every question, so ask once per city, not once per feature
        Map<String, Boolean> isCity = new HashMap<>();
        List<Clue> out = new ArrayList<>();
        for (MapMatch.Sign sign : MapMatch.signs(photoClues, brands)) {
            Map<String, MapMatch.Match> bestByCity = new LinkedHashMap<>();
            for (FeatureIndex.Indexed f : index.all()) {
                String city = f.feature().city();
                if (!isCity.computeIfAbsent(city,
                        c -> places.ancestorAt(c, Level.CITY).map(c::equals).orElse(false))) {
                    continue;
                }
                Optional<MapMatch.Match> m = MapMatch.score(sign, f, index);
                if (m.isPresent()) {
                    MapMatch.Match old = bestByCity.get(city);
                    if (old == null || MapMatch.better(m.get(), old)) {
                        bestByCity.put(city, m.get());
                    }
                }
            }
            if (bestByCity.size() > MAX_CITIES) {
                continue;
            }
            for (Map.Entry<String, MapMatch.Match> e : bestByCity.entrySet()) {
                MapMatch.Match m = e.getValue();
                Optional<String> area = m.feature().area()
                        .filter(a -> places.ancestorAt(a, Level.AREA).map(a::equals).orElse(false))
                        .filter(a -> places.ancestorAt(a, Level.CITY).map(e.getKey()::equals).orElse(false));
                out.add(area.isPresent()
                        ? MapMatch.clue(m, area.get(), Level.AREA, clock)
                        : MapMatch.clue(m, e.getKey(), Level.CITY, clock));
            }
        }
        return List.copyOf(out);
    }
}
