package pk.clueless.engine;

import java.net.URISyntaxException;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Optional;

import pk.clueless.geo.FilePlaceTree;

/**
 * The small hand-written places.json and features.jsonl in src/test/resources/places, and a
 * fixed clock, for the map-matching tests.
 *
 * <pre>
 * Pakistan
 *   Punjab       Lahore (Gulberg, DHA, Saddar Lahore, Pindi Gate), Rawalpindi (Saddar Rawalpindi)
 *   Sindh        Karachi (Clifton)
 *   Islamabad Capital Territory   Islamabad
 * </pre>
 * Features: Gourmet Bakers (Lahore, Gulberg, edited 2021-01-01), Gourmet Bakery (Lahore, DHA, no
 * date), Al-Fatah Store (Pvt.) Ltd (Lahore, Gulberg), HBL in Lahore (no area), Rawalpindi and
 * Karachi, Jazz Franchise (brand Jazz, Karachi, Clifton), Faisal Mosque (Islamabad, 2016-03-01).
 */
final class SmallData {

    /** 2026-01-01T00:00:00Z, five years after the Gourmet Bakers edit. */
    static final Instant NOW = Instant.parse("2026-01-01T00:00:00Z");
    static final Clock CLOCK = Clock.fixed(NOW, ZoneOffset.UTC);

    private SmallData() {
    }

    static Path resource(String name) {
        try {
            return Path.of(SmallData.class.getResource("/places/" + name).toURI());
        } catch (URISyntaxException e) {
            throw new IllegalStateException(e);
        }
    }

    static FilePlaceTree tree() {
        return FilePlaceTree.load(resource("small-places.json"));
    }

    static FeatureIndex index() {
        return FeatureIndex.load(resource("small-features.jsonl"), tree());
    }

    /** A feature with no Urdu name, brand, date or area. */
    static Feature feature(String name, String city) {
        return new Feature(name, Optional.empty(), Optional.empty(), "shop=yes", 31.5, 74.3, Optional.empty(), city,
                Optional.empty());
    }
}
