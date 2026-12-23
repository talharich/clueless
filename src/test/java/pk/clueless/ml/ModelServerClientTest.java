package pk.clueless.ml;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.Base64;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

import pk.clueless.testsupport.FakeModelServer;
import pk.clueless.testsupport.FakeModelServer.Reply;

/**
 * Tests for the model server client against a local fake server.
 *
 * Partitions: each endpoint parsed | request body sent | server error | connection refused
 * | timeout | unreadable photo file | bad arguments
 */
class ModelServerClientTest {

    @TempDir
    Path dir;

    private FakeModelServer server;
    private Path photo;
    private ModelServerClient client;

    @BeforeEach
    void setUp() throws IOException {
        server = new FakeModelServer();
        photo = dir.resolve("photo.bin");
        Files.write(photo, new byte[] {1, 2, 3, 4, 5}); // the fake server never looks at the bytes
        client = new ModelServerClient(server.uri(), Duration.ofSeconds(5));
    }

    @AfterEach
    void tearDown() {
        server.close();
    }

    @Nested
    class Endpoints {
        @Test
        void provinceScoresAreParsed() throws Exception {
            server.on("/province-scores", Reply.ok("[{\"label\":\"Sindh\",\"score\":0.8},{\"label\":\"Punjab\",\"score\":0.2}]"));
            List<LabelScore> s = client.provinceScores(photo);
            assertEquals(List.of(new LabelScore("Sindh", 0.8), new LabelScore("Punjab", 0.2)), s);
            assertTrue(server.requests().get(0).startsWith("POST /province-scores "));
        }

        @Test
        void healthIsParsed() throws Exception {
            server.on("/health", Reply.ok("{\"status\":\"ok\",\"models\":{\"clip\":true,\"gemini\":false}}"));
            assertEquals(new ServerHealth("ok", Map.of("clip", true, "gemini", false)), client.health());
        }

        @Test
        void privateHouseIsParsedAndSendsTheImageAsBase64() throws Exception {
            server.on("/private-house", Reply.ok("{\"private_house_score\":0.73}"));
            assertEquals(new PrivateHouseResult(0.73), client.privateHouse(photo));
            String sent = server.requests().get(0);
            assertTrue(sent.startsWith("POST /private-house "), sent);
            assertTrue(sent.contains(Base64.getEncoder().encodeToString(new byte[] {1, 2, 3, 4, 5})), sent);
        }

        @Test
        void readSignsIsParsed() throws Exception {
            server.on("/read-signs", Reply.ok("""
                    {"signs":[{"text_original":"لیسکو","text_latin":"LESCO","script":"Urdu"}],
                     "phone_codes":["042"],"landmarks":["Minar-e-Pakistan"],"plate_cities":["Lahore"],
                     "something_new":1}"""));
            SignReading r = client.readSigns(photo);
            assertEquals(List.of(new SignReading.Sign("لیسکو", "LESCO", "Urdu")), r.signs());
            assertEquals(List.of("042"), r.phoneCodes());
            assertEquals(List.of("Minar-e-Pakistan"), r.landmarks());
            assertEquals(List.of("Lahore"), r.plateCities());
        }

        @Test
        void looksLikeIsParsedAndSendsTheLabels() throws Exception {
            server.on("/looks-like", Reply.ok("[{\"label\":\"canal\",\"score\":0.8},{\"label\":\"desert\",\"score\":0.2}]"));
            List<LabelScore> scores = client.looksLike(photo, List.of("canal", "desert"));
            assertEquals(List.of(new LabelScore("canal", 0.8), new LabelScore("desert", 0.2)), scores);
            assertTrue(server.requests().get(0).contains("\"labels\":[\"canal\",\"desert\"]"), server.requests().get(0));
        }
    }

    @Nested
    class Failures {
        @Test
        void theHttpStatusIsKept() {
            server.on("/province-scores", new Reply(503, "{\"detail\":\"no province classifier\"}", 0));
            ModelServerException e = assertThrows(ModelServerException.class, () -> client.provinceScores(photo));
            assertEquals(503, e.status());
        }

        @Test
        void noHttpAnswerHasStatusZero() {
            URI gone = server.uri();
            server.close();
            ModelServerException e = assertThrows(ModelServerException.class,
                    () -> new ModelServerClient(gone, Duration.ofSeconds(2)).provinceScores(photo));
            assertEquals(0, e.status());
        }

        @Test
        void serverErrorBecomesModelServerException() {
            server.on("/private-house", new Reply(500, "{\"detail\":\"boom\"}", 0));
            ModelServerException e = assertThrows(ModelServerException.class, () -> client.privateHouse(photo));
            assertTrue(e.getMessage().contains("500"), e.getMessage());
        }

        @Test
        void badGatewayFromGeminiBecomesModelServerException() {
            server.on("/read-signs", new Reply(502, "{\"detail\":\"bad JSON\"}", 0));
            assertThrows(ModelServerException.class, () -> client.readSigns(photo));
        }

        @Test
        void replyInTheWrongShapeBecomesModelServerException() {
            server.on("/private-house", Reply.ok("[1, 2, 3]"));
            assertThrows(ModelServerException.class, () -> client.privateHouse(photo));
        }

        @Test
        void connectionRefusedBecomesModelServerException() {
            URI gone = server.uri();
            server.close();
            ModelServerClient lonely = new ModelServerClient(gone, Duration.ofSeconds(2));
            ModelServerException e = assertThrows(ModelServerException.class, lonely::health);
            assertTrue(e.getMessage().contains(gone.toString()), e.getMessage());
        }

        @Test
        @Timeout(10)
        void slowServerTimesOut() {
            server.on("/read-signs", new Reply(200, "{}", 3_000));
            ModelServerClient impatient = new ModelServerClient(server.uri(), Duration.ofMillis(300));
            ModelServerException e = assertThrows(ModelServerException.class, () -> impatient.readSigns(photo));
            assertTrue(e.getMessage().contains("timed out"), e.getMessage());
        }

        @Test
        void missingPhotoFileBecomesModelServerException() {
            assertThrows(ModelServerException.class, () -> client.privateHouse(dir.resolve("nope.jpg")));
            assertEquals(List.of(), server.requests());
        }
    }

    @Nested
    class Arguments {
        @Test
        void badArgumentsAreRejected() {
            assertThrows(NullPointerException.class, () -> new ModelServerClient(null, Duration.ofSeconds(1)));
            assertThrows(IllegalArgumentException.class, () -> new ModelServerClient(server.uri(), Duration.ZERO));
            assertThrows(NullPointerException.class, () -> client.privateHouse(null));
            assertThrows(IllegalArgumentException.class, () -> client.looksLike(photo, List.of()));
        }

        @Test
        void defaultsAreLocalhostAndTwentySeconds() {
            assertEquals(URI.create("http://localhost:8765"), ModelServerClient.DEFAULT_BASE_URL);
            assertEquals(Duration.ofSeconds(20), ModelServerClient.DEFAULT_TIMEOUT);
        }
    }
}
