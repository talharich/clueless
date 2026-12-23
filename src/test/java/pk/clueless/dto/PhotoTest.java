package pk.clueless.dto;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.nio.file.Path;

import org.junit.jupiter.api.Test;

/** Tests for Photo. Partitions: valid | blank id | null fields. */
class PhotoTest {

    @Test
    void validPhotoKeepsItsFields() {
        Photo p = new Photo("img-001", Path.of("photos", "img-001.jpg"));
        assertEquals("img-001", p.id());
        assertEquals(Path.of("photos", "img-001.jpg"), p.file());
    }

    @Test
    void blankIdIsRejected() {
        assertThrows(IllegalArgumentException.class, () -> new Photo("  ", Path.of("a.jpg")));
        assertThrows(IllegalArgumentException.class, () -> new Photo("", Path.of("a.jpg")));
    }

    @Test
    void nullsAreRejected() {
        assertThrows(NullPointerException.class, () -> new Photo(null, Path.of("a.jpg")));
        assertThrows(NullPointerException.class, () -> new Photo("img-001", null));
    }
}
