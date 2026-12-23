package pk.clueless.safety;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import pk.clueless.dto.Photo;
import pk.clueless.ml.ModelServerClient;
import pk.clueless.testsupport.FakeModelServer;
import pk.clueless.testsupport.FakeModelServer.Reply;

/** Tests for the model-backed privacy gate. Partitions: score at and around 0.5 | server down or failing | GateResult. */
class ModelPrivacyGateTest {

    @TempDir
    Path dir;

    private FakeModelServer server;
    private Photo photo;

    @BeforeEach
    void setUp() throws IOException {
        server = new FakeModelServer();
        Path file = dir.resolve("p.bin");
        Files.write(file, new byte[] {9, 9, 9});
        photo = new Photo("p001", file);
    }

    @AfterEach
    void tearDown() {
        server.close();
    }

    private GateResult checkWithScore(double score) {
        server.on("/private-house", Reply.ok("{\"private_house_score\":" + score + "}"));
        return new ModelPrivacyGate(new ModelServerClient(server.uri(), Duration.ofSeconds(5))).check(photo);
    }

    @Nested
    class Scores {
        @Test
        void exactlyHalfIsBlocked() {
            GateResult r = checkWithScore(0.5);
            assertFalse(r.allowed());
            assertTrue(r.reason().contains("private"), r.reason());
        }

        @Test
        void justBelowHalfIsAllowed() {
            assertTrue(checkWithScore(0.49).allowed());
        }

        @Test
        void clearlyPrivateIsBlocked() {
            assertFalse(checkWithScore(0.97).allowed());
        }

        @Test
        void thresholdIsTheDocumentedConstant() {
            assertEquals(0.5, ModelPrivacyGate.BLOCK_AT);
        }
    }

    @Nested
    class FailClosed {
        @Test
        void serverDownBlocks() {
            URI gone = server.uri();
            server.close();
            GateResult r = new ModelPrivacyGate(new ModelServerClient(gone, Duration.ofSeconds(2))).check(photo);
            assertFalse(r.allowed());
            assertEquals("privacy check unavailable", r.reason());
        }

        @Test
        void serverErrorBlocks() {
            server.on("/private-house", new Reply(500, "{}", 0));
            GateResult r = new ModelPrivacyGate(new ModelServerClient(server.uri(), Duration.ofSeconds(2))).check(photo);
            assertFalse(r.allowed());
            assertEquals("privacy check unavailable", r.reason());
        }
    }

    @Nested
    class Result {
        @Test
        void reasonMustNotBeBlank() {
            assertThrows(IllegalArgumentException.class, () -> new GateResult(true, " "));
            assertThrows(NullPointerException.class, () -> new GateResult(false, null));
            assertTrue(GateResult.allow().allowed());
        }
    }
}
