package pk.clueless.engine;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Optional;

/**
 * One named thing on the map (a shop, bank, mosque, office, landmark or named building), as one
 * line of features.jsonl. Immutable.
 *
 * @param name      the name shown on the map (English if OSM has one); not null or blank
 * @param nameUr    the Urdu name, if known; not null
 * @param brand     the brand, if known, e.g. "HBL"; not null
 * @param category  what it is, as an OSM "key=value", e.g. "shop=bakery"; not null or blank
 * @param lat       latitude in [-90, 90]
 * @param lon       longitude in [-180, 180]
 * @param timestamp when the map entry was last edited, if the data says; not null
 * @param city      the district (CITY place) it is in; not null or blank
 * @param area      the nearest area (AREA place) within 2 km in the same district, if any; not null
 */
public record Feature(String name, Optional<String> nameUr, Optional<String> brand, String category, double lat,
                      double lon, Optional<Instant> timestamp, String city, Optional<String> area) {

    /**
     * Makes a feature.
     *
     * @throws NullPointerException     if any argument is null
     * @throws IllegalArgumentException if name, category or city is blank, or lat or lon is out of range
     */
    public Feature {
        Objects.requireNonNull(name, "name must not be null");
        Objects.requireNonNull(nameUr, "nameUr must not be null (use Optional.empty())");
        Objects.requireNonNull(brand, "brand must not be null (use Optional.empty())");
        Objects.requireNonNull(category, "category must not be null");
        Objects.requireNonNull(timestamp, "timestamp must not be null (use Optional.empty())");
        Objects.requireNonNull(city, "city must not be null");
        Objects.requireNonNull(area, "area must not be null (use Optional.empty())");
        if (name.isBlank() || category.isBlank() || city.isBlank()) {
            throw new IllegalArgumentException("name, category and city must not be blank");
        }
        if (!(lat >= -90 && lat <= 90) || !(lon >= -180 && lon <= 180)) {
            throw new IllegalArgumentException("lat/lon out of range: " + lat + ", " + lon);
        }
    }

    /**
     * The texts a sign could show for this feature.
     *
     * @return the name, then the Urdu name and the brand if present, as an unmodifiable list
     */
    public List<String> texts() {
        List<String> out = new ArrayList<>();
        out.add(name);
        nameUr.ifPresent(out::add);
        brand.ifPresent(out::add);
        return List.copyOf(out);
    }
}
