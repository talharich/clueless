package pk.clueless.engine;

import java.time.Clock;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;

import pk.clueless.dsl.ast.Level;
import pk.clueless.dto.Clue;
import pk.clueless.dto.ClueKind;
import pk.clueless.geo.PlaceTree;

/**
 * Go-fetch against OpenStreetMap data: compares the photo's sign and landmark texts with the
 * names, Urdu names and brands of the shops, banks, landmarks and named buildings in a candidate
 * place, read from a local {@link FeatureIndex}. Never calls an online service.
 *
 * <p>For each distinct sign or landmark text (see {@link TextMatch} for normalising and
 * similarity), the best matching feature in the place is found, best meaning the highest
 * strength, where strength = similarity * (1 / number of cities in Pakistan with that name) *
 * 0.95, capped at 0.95. So "HBL", found in many cities, says little, and a unique bakery name says
 * a lot. Each best match gives one MAP_MATCH clue (type MAP) for the candidate place, with the age
 * of the map entry from the injected clock (no age if the entry has no edit time).
 *
 * <p>A best match that the photo's clues already hold, that is a MAP_MATCH clue with the same
 * text for a place inside this candidate (normally from {@link NationwideLookup}), is not
 * returned again, so the same evidence is not counted twice.
 *
 * <h2>Thread safety</h2>
 * The only fields are a final reference to the feature index (thread safe, see its comment) and
 * a final clock (java.time clocks are immutable). Each call keeps its working state in local
 * variables. So one checker can be shared by every pipeline worker. There is no other state, so
 * no abstraction function, rep invariant or checkRep.
 */
public final class OsmCandidateChecker implements CandidateChecker {

    private final FeatureIndex index;
    private final Clock clock;
    private final List<List<String>> brands;

    /**
     * Makes a checker.
     *
     * @param index the map features; not null
     * @param clock gives "now", for the age of map entries; not null
     * @throws NullPointerException if an argument is null
     */
    public OsmCandidateChecker(FeatureIndex index, Clock clock) {
        this(index, clock, Set.of());
    }

    /**
     * Makes a checker that ignores signs naming a nationwide brand.
     *
     * @param index  the map features; not null
     * @param clock  gives "now", for the age of map entries; not null
     * @param brands names of brands found all over Pakistan ("Jazz", "HBL"); a sign naming one is
     *               not matched, since it says nothing about where the photo was taken. Not null,
     *               no null elements; compared after normalising (see {@link TextMatch}). Copied.
     * @throws NullPointerException if an argument or brand is null
     */
    public OsmCandidateChecker(FeatureIndex index, Clock clock, Set<String> brands) {
        this.index = Objects.requireNonNull(index, "index must not be null");
        this.clock = Objects.requireNonNull(clock, "clock must not be null");
        this.brands = MapMatch.brandTokens(Set.copyOf(Objects.requireNonNull(brands, "brands must not be null")));
    }

    /**
     * Looks for the photo's sign and landmark texts among the features of one place.
     *
     * @param place      a place name; not null. An unknown place, or one not at {@code level},
     *                   has no features and gives no clues.
     * @param level      PROVINCE, CITY or AREA; not null. ROUTE gives no clues.
     * @param photoClues the photo's clues; not null, no null elements. Only SIGN_TEXT and LANDMARK
     *                   clues are looked up; MAP_MATCH clues are used to skip matches already found.
     * @return at most one MAP_MATCH clue per distinct sign text, for {@code place} at {@code level},
     *         as an unmodifiable list in the order the signs first appear; empty if nothing matches
     * @throws NullPointerException if an argument is null or photoClues holds null
     */
    @Override
    public List<Clue> check(String place, Level level, List<Clue> photoClues) {
        Objects.requireNonNull(place, "place must not be null");
        Objects.requireNonNull(level, "level must not be null");
        Objects.requireNonNull(photoClues, "photoClues must not be null");
        photoClues.forEach(c -> Objects.requireNonNull(c, "photoClues must not contain null"));

        List<MapMatch.Sign> signs = MapMatch.signs(photoClues, brands);
        if (signs.isEmpty()) {
            return List.of();
        }
        List<Clue> out = new ArrayList<>();
        for (MapMatch.Match m : MapMatch.bestPerSign(signs, index.indexedIn(place, level), index)) {
            if (!alreadyFound(MapMatch.describe(m), place, level, photoClues)) {
                out.add(MapMatch.clue(m, place, level, clock));
            }
        }
        return List.copyOf(out);
    }

    /** True if a MAP_MATCH clue with this text already points somewhere inside {@code place}. */
    private boolean alreadyFound(String value, String place, Level level, List<Clue> clues) {
        PlaceTree places = index.places();
        for (Clue c : clues) {
            if (c.kind() == ClueKind.MAP_MATCH && c.value().equals(value) && c.place().isPresent()) {
                Optional<String> at = places.ancestorAt(c.place().get(), level);
                if (at.isPresent() && at.get().equals(place)) {
                    return true;
                }
            }
        }
        return false;
    }
}
