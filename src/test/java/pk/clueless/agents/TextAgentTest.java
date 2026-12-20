package pk.clueless.agents;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.Optional;
import java.util.OptionalDouble;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import pk.clueless.dto.Clue;
import pk.clueless.dto.ClueKind;
import pk.clueless.dto.EvidenceType;
import pk.clueless.dto.Photo;
import pk.clueless.ml.ModelServerClient;
import pk.clueless.ml.ModelServerException;
import pk.clueless.testsupport.FakeModelServer;
import pk.clueless.testsupport.FakeModelServer.Reply;

/** Tests for TextAgent. Partitions: each reply field mapped | original vs Latin text | duplicates and blanks | server failure. */
class TextAgentTest {

    @TempDir
    Path dir;

    private FakeModelServer server;
    private Photo photo;
    private TextAgent agent;

    @BeforeEach
    void setUp() throws IOException {
        server = new FakeModelServer();
        Path file = dir.resolve("p.bin");
        Files.write(file, new byte[] {7});
        photo = new Photo("p001", file);
        agent = new TextAgent(new ModelServerClient(server.uri(), Duration.ofSeconds(5)));
    }

    @AfterEach
    void tearDown() {
        server.close();
    }

    private static Clue text(ClueKind kind, String value) {
        return new Clue(EvidenceType.TEXT, kind, value, Optional.empty(), Optional.empty(), TextAgent.STRENGTH,
                OptionalDouble.empty());
    }

    @Nested
    class Mapping {
        @Test
        void everyFieldBecomesTheRightClue() throws Exception {
            server.on("/read-signs", Reply.ok("""
                    {"signs":[{"text_original":"لیسکو","text_latin":"LESCO","script":"Urdu"},
                              {"text_original":"Liberty Market","text_latin":"Liberty Market","script":"English"}],
                     "phone_codes":["042"],"landmarks":["Minar-e-Pakistan"],"plate_cities":["Lahore"]}"""));
            assertEquals(List.of(
                    text(ClueKind.SIGN_TEXT, "LESCO"),
                    text(ClueKind.SIGN_TEXT, "لیسکو"),
                    text(ClueKind.SIGN_TEXT, "Liberty Market"),
                    text(ClueKind.SIGN_TEXT, "Lahore"),
                    text(ClueKind.SCRIPT, "Urdu"),
                    text(ClueKind.SCRIPT, "English"),
                    text(ClueKind.PHONE_CODE, "042"),
                    text(ClueKind.LANDMARK, "Minar-e-Pakistan")), agent.read(photo));
        }

        @Test
        void agentIsTextAndStrengthIsPointNine() {
            assertEquals(EvidenceType.TEXT, agent.type());
            assertEquals(0.9, TextAgent.STRENGTH);
        }

        @Test
        void nothingFoundGivesNoClues() throws Exception {
            server.on("/read-signs", Reply.ok("{\"signs\":[],\"phone_codes\":[],\"landmarks\":[],\"plate_cities\":[]}"));
            assertEquals(List.of(), agent.read(photo));
        }
    }

    @Nested
    class Cleanup {
        @Test
        void duplicatesAndBlanksAreSkipped() throws Exception {
            server.on("/read-signs", Reply.ok("""
                    {"signs":[{"text_original":"LESCO","text_latin":"LESCO","script":"English"},
                              {"text_original":"lesco ","text_latin":" ","script":"English"},
                              {"text_original":"","text_latin":"","script":""}],
                     "phone_codes":["042","042"],"landmarks":[" "],"plate_cities":[]}"""));
            assertEquals(List.of(
                    text(ClueKind.SIGN_TEXT, "LESCO"),
                    text(ClueKind.SCRIPT, "English"),
                    text(ClueKind.PHONE_CODE, "042")), agent.read(photo));
        }
    }

    @Nested
    class Failures {
        @Test
        void serverErrorIsThrown() {
            server.on("/read-signs", new Reply(503, "{\"detail\":\"GEMINI_API_KEY is not set\"}", 0));
            assertThrows(ModelServerException.class, () -> agent.read(photo));
        }

        @Test
        void nullClientIsRejected() {
            assertThrows(NullPointerException.class, () -> new TextAgent(null));
        }
    }
}
