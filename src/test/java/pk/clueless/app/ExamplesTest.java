package pk.clueless.app;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Optional;

import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Tests for the demo's example photos. The photo files are a few bytes, not photos.
 *
 * Partitions: list (several, Urdu text, none) | bad list (no file, not JSON, a missing or blank field, a
 * listed photo that is not there, the same photo twice, a file outside the folder, not a photo name) |
 * file lookup (listed, not listed, outside the folder)
 */
class ExamplesTest {

    @TempDir
    Path dir;

    private void photo(String name) throws IOException {
        Files.write(dir.resolve(name), new byte[] {(byte) 0xff, (byte) 0xd8, 1});
    }

    private void list(String json) throws IOException {
        Files.writeString(dir.resolve(Examples.LIST_FILE), json, StandardCharsets.UTF_8);
    }

    private static String entry(String file) {
        return "{\"file\":\"" + file + "\",\"title\":\"T\",\"shows\":\"S\",\"truth\":\"Lahore\"}";
    }

    @Nested
    class Loading {
        @Test
        void readsTheListInOrder() throws IOException {
            photo("b.jpg");
            photo("a.png");
            list("[{\"file\":\"b.jpg\",\"title\":\"لاہور\",\"shows\":\"a lock\",\"truth\":\"Lahore, Punjab\"},"
                    + entry("a.png") + "]");
            assertEquals(List.of(new Examples.Example("b.jpg", "لاہور", "a lock", "Lahore, Punjab"),
                    new Examples.Example("a.png", "T", "S", "Lahore")), Examples.load(dir).all());
        }

        @Test
        void anEmptyListIsNoExamples() throws IOException {
            list("[]");
            assertEquals(List.of(), Examples.load(dir).all());
            assertEquals(List.of(), Examples.none().all());
        }

        @Test
        void aMissingOrBrokenListSaysWhichFile() throws IOException {
            assertTrue(assertThrows(IllegalArgumentException.class, () -> Examples.load(dir)).getMessage()
                    .contains(Examples.LIST_FILE));
            list("not json");
            assertThrows(IllegalArgumentException.class, () -> Examples.load(dir));
        }

        @Test
        void badEntriesAreRejected() throws IOException {
            photo("a.jpg");
            photo("notes.txt");
            Files.write(dir.resolveSibling("outside.jpg"), new byte[] {1});
            for (String bad : List.of("{\"file\":\"a.jpg\",\"title\":\"T\",\"shows\":\"S\"}",
                    "{\"file\":\"a.jpg\",\"title\":\" \",\"shows\":\"S\",\"truth\":\"L\"}",
                    entry("gone.jpg"), entry("a.jpg") + "," + entry("a.jpg"), entry("../outside.jpg"),
                    entry("notes.txt"))) {
                list("[" + bad + "]");
                assertThrows(IllegalArgumentException.class, () -> Examples.load(dir), bad);
            }
        }
    }

    @Nested
    class Files_ {
        @Test
        void onlyListedPhotosAreFound() throws IOException {
            photo("a.jpg");
            photo("secret.jpg");
            list("[" + entry("a.jpg") + "]");
            Examples e = Examples.load(dir);
            assertEquals(Optional.of(dir.resolve("a.jpg")), e.file("a.jpg"));
            assertFalse(e.file("secret.jpg").isPresent());
            assertFalse(e.file("../a.jpg").isPresent());
            assertFalse(e.file(Examples.LIST_FILE).isPresent());
        }
    }
}
