package pk.clueless.agents;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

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

    /** A TEXT clue at the agent's strength, read from the sign (or other text) {@code from}. */
    private static Clue text(ClueKind kind, String value, String from) {
        return new Clue(EvidenceType.TEXT, kind, value, Optional.empty(), Optional.empty(), TextAgent.STRENGTH,
                OptionalDouble.empty(), Optional.of(from));
    }

    private static Clue plate(String city) {
        return new Clue(EvidenceType.TEXT, ClueKind.PLATE_CITY, city, Optional.empty(), Optional.empty(),
                TextAgent.PLATE_CITY_STRENGTH, OptionalDouble.empty());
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
                    text(ClueKind.SIGN_TEXT, "LESCO", "LESCO"),
                    text(ClueKind.SIGN_TEXT, "لیسکو", "LESCO"),
                    text(ClueKind.SIGN_TEXT, "Liberty Market", "Liberty Market"),
                    plate("Lahore"),
                    text(ClueKind.SCRIPT, "Urdu", "LESCO"),
                    text(ClueKind.SCRIPT, "English", "Liberty Market"),
                    text(ClueKind.PHONE_CODE, "042", "042"),
                    text(ClueKind.LANDMARK, "Minar-e-Pakistan", "Minar-e-Pakistan")), agent.read(photo));
        }

        @Test
        void agentIsTextAndStrengthIsPointNine() {
            assertEquals(EvidenceType.TEXT, agent.type());
            assertEquals(0.9, TextAgent.STRENGTH);
        }

        @Test
        void plateCityStrengthIsPointThree() {
            assertEquals(0.3, TextAgent.PLATE_CITY_STRENGTH);
        }

        @Test
        void nothingFoundGivesNoClues() throws Exception {
            server.on("/read-signs", Reply.ok("{\"signs\":[],\"phone_codes\":[],\"landmarks\":[],\"plate_cities\":[]}"));
            assertEquals(List.of(), agent.read(photo));
        }
    }

    /** Plate cities: one alone, one that is also on a sign. */
    @Nested
    class PlateCities {
        @Test
        void plateCityIsAWeakPlateCityClueAndNeverSignText() throws Exception {
            server.on("/read-signs", Reply.ok(
                    "{\"signs\":[],\"phone_codes\":[],\"landmarks\":[],\"plate_cities\":[\"Lahore\"]}"));
            List<Clue> clues = agent.read(photo);
            assertEquals(List.of(plate("Lahore")), clues);
            assertTrue(clues.stream().noneMatch(c -> c.kind() == ClueKind.SIGN_TEXT));
        }

        @Test
        void plateCityThatIsAlsoOnASignGivesBoth() throws Exception {
            server.on("/read-signs", Reply.ok("""
                    {"signs":[{"text_original":"Lahore","text_latin":"Lahore","script":"English"}],
                     "phone_codes":[],"landmarks":[],"plate_cities":["Lahore"]}"""));
            assertEquals(List.of(
                    text(ClueKind.SIGN_TEXT, "Lahore", "Lahore"),
                    plate("Lahore"),
                    text(ClueKind.SCRIPT, "English", "Lahore")), agent.read(photo));
        }
    }

    /** Which sign a clue came from: both texts of one sign, a sign with only its original text. */
    @Nested
    class SourceSign {
        @Test
        void bothTextsOfOneSignShareItsLatinText() throws Exception {
            server.on("/read-signs", Reply.ok("""
                    {"signs":[{"text_original":"ملتان سویٹس","text_latin":"Multan Sweets","script":"Urdu"}],
                     "phone_codes":[],"landmarks":[],"plate_cities":[]}"""));
            assertEquals(List.of(
                    text(ClueKind.SIGN_TEXT, "Multan Sweets", "Multan Sweets"),
                    text(ClueKind.SIGN_TEXT, "ملتان سویٹس", "Multan Sweets"),
                    text(ClueKind.SCRIPT, "Urdu", "Multan Sweets")), agent.read(photo));
        }

        @Test
        void signWithNoLatinTextIsKnownByItsOriginal() throws Exception {
            server.on("/read-signs", Reply.ok("""
                    {"signs":[{"text_original":"ملتان سویٹس","text_latin":" ","script":"Urdu"}],
                     "phone_codes":[],"landmarks":[],"plate_cities":[]}"""));
            assertEquals(List.of(
                    text(ClueKind.SIGN_TEXT, "ملتان سویٹس", "ملتان سویٹس"),
                    text(ClueKind.SCRIPT, "Urdu", "ملتان سویٹس")), agent.read(photo));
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
                    text(ClueKind.SIGN_TEXT, "LESCO", "LESCO"),
                    text(ClueKind.SCRIPT, "English", "LESCO"),
                    text(ClueKind.PHONE_CODE, "042", "042")), agent.read(photo));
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
