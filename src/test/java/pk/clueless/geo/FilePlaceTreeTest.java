package pk.clueless.geo;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.net.URISyntaxException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Optional;

import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import pk.clueless.dsl.ast.Level;

/**
 * Tests for FilePlaceTree.
 *
 * Partitions: good file | broken file (not JSON, missing field, bad value, no root, two roots,
 * missing parent, skipped level, repeated name) | tree queries per level | resolve (exact name,
 * case and spacing, punctuation, alias, ambiguous alias, unknown, blank) | centroid | nulls
 */
class FilePlaceTreeTest {

    static Path resource(String name) {
        try {
            return Path.of(FilePlaceTreeTest.class.getResource("/places/" + name).toURI());
        } catch (URISyntaxException e) {
            throw new IllegalStateException(e);
        }
    }

    static FilePlaceTree small() {
        return FilePlaceTree.load(resource("small-places.json"));
    }

    @TempDir
    Path dir;

    private FilePlaceTree loadText(String json) throws IOException {
        Path file = dir.resolve("places.json");
        Files.writeString(file, json, StandardCharsets.UTF_8);
        return FilePlaceTree.load(file);
    }

    private static String entry(String name, String level, String parent) {
        String p = parent == null ? "null" : "\"" + parent + "\"";
        return "{\"name\": \"" + name + "\", \"level\": \"" + level + "\", \"parent\": " + p
                + ", \"lat\": 30.0, \"lon\": 70.0, \"aliases\": []}";
    }

    private static final String ROOT = entry("Pakistan", "COUNTRY", null);

    /** Asserts loading fails with an IllegalArgumentException whose message holds every fragment. */
    private void assertRejected(String json, String... fragments) {
        IllegalArgumentException e = assertThrows(IllegalArgumentException.class, () -> loadText(json));
        for (String f : fragments) {
            assertTrue(e.getMessage().contains(f), "message \"" + e.getMessage() + "\" should mention " + f);
        }
    }

    @Nested
    class Loading {
        @Test
        void goodFileLoads() {
            FilePlaceTree tree = small();
            assertTrue(tree.exists("Pakistan"));
            assertTrue(tree.exists("Saddar, Lahore"));
            assertEquals(14, tree.size());
        }

        @Test
        void aliasesAreOptional() throws IOException {
            FilePlaceTree tree = loadText("[{\"name\": \"Pakistan\", \"level\": \"COUNTRY\", \"parent\": null,"
                    + " \"lat\": 30, \"lon\": 70}]");
            assertEquals(1, tree.size());
        }

        @Test
        void missingFileIsAnIoProblem() {
            assertThrows(UncheckedIOException.class, () -> FilePlaceTree.load(dir.resolve("nope.json")));
        }

        @Test
        void nullPathIsRejected() {
            assertThrows(NullPointerException.class, () -> FilePlaceTree.load(null));
        }
    }

    @Nested
    class Validation {
        @Test
        void notJson() {
            assertRejected("this is not json", "JSON");
        }

        @Test
        void notAnArray() {
            assertRejected("{\"name\": \"Pakistan\"}", "array");
        }

        @Test
        void missingField() {
            assertRejected("[{\"name\": \"Pakistan\", \"level\": \"COUNTRY\", \"parent\": null, \"lat\": 30}]",
                    "lon", "Pakistan");
        }

        @Test
        void unknownLevel() {
            assertRejected("[" + ROOT + "," + entry("Punjab", "STATE", "Pakistan") + "]", "STATE", "Punjab");
        }

        @Test
        void latitudeOutOfRange() {
            assertRejected("[{\"name\": \"Pakistan\", \"level\": \"COUNTRY\", \"parent\": null,"
                    + " \"lat\": 91, \"lon\": 70}]", "lat", "Pakistan");
        }

        @Test
        void blankName() {
            assertRejected("[" + ROOT + "," + entry(" ", "PROVINCE", "Pakistan") + "]", "name");
        }

        @Test
        void noRoot() {
            assertRejected("[" + entry("Punjab", "PROVINCE", "Pakistan") + "]", "root");
        }

        @Test
        void emptyFileHasNoRoot() {
            assertRejected("[]", "root");
        }

        @Test
        void twoRoots() {
            assertRejected("[" + ROOT + "," + entry("Pakistan 2", "COUNTRY", null) + "]", "root");
        }

        @Test
        void rootMustBePakistan() {
            assertRejected("[" + entry("Pakland", "COUNTRY", null) + "]", "Pakistan");
        }

        @Test
        void missingParent() {
            assertRejected("[" + ROOT + "," + entry("Lahore", "CITY", "Punjab") + "]", "Lahore", "Punjab");
        }

        @Test
        void levelSkipped() {
            assertRejected("[" + ROOT + "," + entry("Lahore", "CITY", "Pakistan") + "]", "Lahore", "level");
        }

        @Test
        void levelGoesUp() {
            assertRejected("[" + ROOT + "," + entry("Punjab", "PROVINCE", "Pakistan") + ","
                    + entry("Lahore", "CITY", "Punjab") + "," + entry("Up", "PROVINCE", "Lahore") + "]", "Up", "level");
        }

        @Test
        void repeatedName() {
            assertRejected("[" + ROOT + "," + entry("Punjab", "PROVINCE", "Pakistan") + ","
                    + entry("Punjab", "PROVINCE", "Pakistan") + "]", "Punjab", "more than once");
        }
    }

    @Nested
    class TreeQueries {
        private final FilePlaceTree tree = small();

        @Test
        void childrenInFileOrder() {
            assertEquals(List.of("Punjab", "Sindh", "Islamabad Capital Territory"), tree.childrenOf("Pakistan"));
            assertEquals(List.of("Gulberg", "DHA", "Saddar, Lahore", "Pindi Gate"), tree.childrenOf("Lahore"));
            assertEquals(List.of(), tree.childrenOf("Clifton"));
            assertEquals(List.of(), tree.childrenOf("Atlantis"));
        }

        @Test
        void childrenListCannotBeChanged() {
            assertThrows(UnsupportedOperationException.class, () -> tree.childrenOf("Pakistan").add("Mars"));
        }

        @Test
        void ancestorAtEachLevel() {
            assertEquals(Optional.of("Punjab"), tree.ancestorAt("Gulberg", Level.PROVINCE));
            assertEquals(Optional.of("Lahore"), tree.ancestorAt("Gulberg", Level.CITY));
            assertEquals(Optional.of("Gulberg"), tree.ancestorAt("Gulberg", Level.AREA));
            assertEquals(Optional.of("Sindh"), tree.ancestorAt("Sindh", Level.PROVINCE));
        }

        @Test
        void ancestorAtEmptyCases() {
            assertEquals(Optional.empty(), tree.ancestorAt("Lahore", Level.AREA));   // shallower than asked
            assertEquals(Optional.empty(), tree.ancestorAt("Pakistan", Level.PROVINCE)); // root
            assertEquals(Optional.empty(), tree.ancestorAt("Atlantis", Level.CITY)); // unknown
            assertEquals(Optional.empty(), tree.ancestorAt("Lahore", Level.ROUTE));
        }

        @Test
        void existsIsExact() {
            assertTrue(tree.exists("Lahore"));
            assertFalse(tree.exists("lahore"));
            assertFalse(tree.exists("Atlantis"));
        }

        @Test
        void levelOfEachPlace() {
            assertEquals(Optional.empty(), tree.levelOf("Pakistan"));
            assertEquals(Optional.of(Level.PROVINCE), tree.levelOf("Sindh"));
            assertEquals(Optional.of(Level.AREA), tree.levelOf("Clifton"));
            assertEquals(Optional.empty(), tree.levelOf("Atlantis"));
        }

        @Test
        void nullsAreRejected() {
            assertThrows(NullPointerException.class, () -> tree.exists(null));
            assertThrows(NullPointerException.class, () -> tree.childrenOf(null));
            assertThrows(NullPointerException.class, () -> tree.ancestorAt(null, Level.CITY));
            assertThrows(NullPointerException.class, () -> tree.ancestorAt("Lahore", null));
            assertThrows(NullPointerException.class, () -> tree.resolve(null));
            assertThrows(NullPointerException.class, () -> tree.centroid(null));
        }
    }

    @Nested
    class Resolve {
        private final FilePlaceTree tree = small();

        @Test
        void exactName() {
            assertEquals(Optional.of("Lahore"), tree.resolve("Lahore"));
        }

        @Test
        void caseAndSpacingIgnored() {
            assertEquals(Optional.of("Lahore"), tree.resolve("lahore"));
            assertEquals(Optional.of("Lahore"), tree.resolve("  LAHORE \t"));
            assertEquals(Optional.of("Islamabad Capital Territory"), tree.resolve("islamabad   capital territory"));
            assertEquals(Optional.of("Islamabad Capital Territory"), tree.resolve("IslamabadCapitalTerritory"));
        }

        @Test
        void punctuationIgnored() {
            assertEquals(Optional.of("Saddar, Lahore"), tree.resolve("saddar lahore"));
            assertEquals(Optional.of("DHA"), tree.resolve("D.H.A."));
        }

        @Test
        void alias() {
            assertEquals(Optional.of("Lahore"), tree.resolve("لاہور"));
            assertEquals(Optional.of("Lahore"), tree.resolve("lahore district"));
            assertEquals(Optional.of("DHA"), tree.resolve("defence"));
        }

        @Test
        void nameBeatsAlias() {
            // "Punjab" is a name; no alias may take it over
            assertEquals(Optional.of("Punjab"), tree.resolve("punjab"));
        }

        @Test
        void ambiguousAliasPrefersTheShallowerPlace() {
            // "Pindi" is an alias of the city Rawalpindi and of the area Pindi Gate
            assertEquals(Optional.of("Rawalpindi"), tree.resolve("pindi"));
        }

        @Test
        void ambiguousAliasAtOneLevelResolvesToNothing() {
            // "Saddar" is an alias of two areas
            assertEquals(Optional.empty(), tree.resolve("Saddar"));
        }

        @Test
        void unknownAndBlank() {
            assertEquals(Optional.empty(), tree.resolve("Atlantis"));
            assertEquals(Optional.empty(), tree.resolve(""));
            assertEquals(Optional.empty(), tree.resolve(" ,. "));
        }
    }

    @Nested
    class Centroid {
        private final FilePlaceTree tree = small();

        @Test
        void knownPlace() {
            assertArrayEquals(new double[] {31.52, 74.36}, tree.centroid("Lahore").orElseThrow());
        }

        @Test
        void unknownPlace() {
            assertEquals(Optional.empty(), tree.centroid("Atlantis"));
        }

        @Test
        void changingTheReturnedArrayChangesNothing() {
            tree.centroid("Lahore").orElseThrow()[0] = 0.0;
            assertArrayEquals(new double[] {31.52, 74.36}, tree.centroid("Lahore").orElseThrow());
        }
    }
}
