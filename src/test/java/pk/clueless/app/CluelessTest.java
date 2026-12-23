package pk.clueless.app;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.net.URI;
import java.net.URISyntaxException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;

import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

import pk.clueless.dto.ClueKind;
import pk.clueless.dto.EvidenceType;
import pk.clueless.dto.Photo;
import pk.clueless.stream.PhotoResult;
import pk.clueless.testsupport.FakeModelServer;
import pk.clueless.verdict.Verdict;

/**
 * Tests for Clueless, the whole system wired together, on the small test data and a fake model
 * server.
 *
 * Partitions: startup (fine, no places file, no features file, rule syntax error, rule names an
 * unknown place, no rule files) | a photo (all three agents work and agree, model server down)
 */
class CluelessTest {

    private static final ObjectMapper JSON = new ObjectMapper();
    private static final Clock CLOCK = Clock.fixed(Instant.parse("2026-01-01T00:00:00Z"), ZoneOffset.UTC);

    @TempDir
    Path dir;

    private static Path resource(String name) {
        try {
            return Path.of(CluelessTest.class.getResource("/places/" + name).toURI());
        } catch (URISyntaxException e) {
            throw new IllegalStateException(e);
        }
    }

    private Settings settings(String rules, URI modelServer) throws IOException {
        Path data = Files.createDirectories(dir.resolve("data"));
        Path rulesDir = Files.createDirectories(dir.resolve("rules"));
        Files.copy(resource("small-places.json"), data.resolve("places.json"));
        Files.copy(resource("small-features.jsonl"), data.resolve("features.jsonl"));
        Files.writeString(rulesDir.resolve("test.rules"), rules);
        return new Settings(data, rulesDir, modelServer, 1, Duration.ofSeconds(5), CLOCK);
    }

    private static final String RULES = """
            when sign has code "042" then boost city Lahore by 0.8
            when scene is private_house then refuse
            """;

    @Nested
    class Startup {
        @Test
        void loadsEveryRuleFile() throws IOException {
            Settings s = settings(RULES, URI.create("http://127.0.0.1:9"));
            Files.writeString(s.rulesDir().resolve("more.rules"), "when sign shows \"CDA\" then boost city Islamabad by 0.8\n");
            Clueless c = Clueless.start(s);
            assertEquals(List.of("more.rules: 1 rule", "test.rules: 2 rules"), c.rulesLoaded());
            assertTrue(c.places().exists("Lahore"));
        }

        @Test
        void missingPlacesFileSaysHowToMakeIt() throws IOException {
            Settings s = settings(RULES, URI.create("http://127.0.0.1:9"));
            Files.delete(s.dataDir().resolve("places.json"));
            IllegalStateException e = assertThrows(IllegalStateException.class, () -> Clueless.start(s));
            assertTrue(e.getMessage().contains("places.json") && e.getMessage().contains("build_data.py"),
                    e.getMessage());
        }

        @Test
        void missingFeaturesFileSaysHowToMakeIt() throws IOException {
            Settings s = settings(RULES, URI.create("http://127.0.0.1:9"));
            Files.delete(s.dataDir().resolve("features.jsonl"));
            IllegalStateException e = assertThrows(IllegalStateException.class, () -> Clueless.start(s));
            assertTrue(e.getMessage().contains("features.jsonl") && e.getMessage().contains("build_data.py"),
                    e.getMessage());
        }

        @Test
        void ruleSyntaxErrorNamesTheFileAndLine() throws IOException {
            Settings s = settings("when sign shows then boost\n", URI.create("http://127.0.0.1:9"));
            IllegalStateException e = assertThrows(IllegalStateException.class, () -> Clueless.start(s));
            assertTrue(e.getMessage().contains("test.rules") && e.getMessage().contains("line 1"), e.getMessage());
        }

        @Test
        void ruleNamingAnUnknownPlaceStopsStartup() throws IOException {
            Settings s = settings("when sign shows \"X\" then boost city Atlantis by 0.5\n",
                    URI.create("http://127.0.0.1:9"));
            IllegalStateException e = assertThrows(IllegalStateException.class, () -> Clueless.start(s));
            assertTrue(e.getMessage().contains("test.rules line 1: city Atlantis is not in the place tree"),
                    e.getMessage());
        }

        @Test
        void nationwideBrandsAreReadFromTheRulesFolder() throws IOException {
            Settings s = settings(RULES, URI.create("http://127.0.0.1:9"));
            Files.writeString(s.rulesDir().resolve("national-brands.csv"), "# reviewed\nname,why\nJazz,telecom\n");
            assertEquals(java.util.Set.of("jazz"), Clueless.start(s).nationalBrands());
        }

        @Test
        void noRuleFilesStopsStartup() throws IOException {
            Settings s = settings(RULES, URI.create("http://127.0.0.1:9"));
            Files.delete(s.rulesDir().resolve("test.rules"));
            assertThrows(IllegalStateException.class, () -> Clueless.start(s));
        }
    }

    /** Answers the province labels with Punjab first, whatever labels are sent. */
    private static FakeModelServer.Reply looksLike(String body) {
        try {
            List<String> parts = new ArrayList<>();
            for (JsonNode label : JSON.readTree(body).get("labels")) {
                String l = label.asText();
                double score = l.contains("Punjab") ? 0.9 : 0.1 / 3;
                parts.add("{\"label\":" + JSON.writeValueAsString(l) + ",\"score\":" + score + "}");
            }
            return FakeModelServer.Reply.ok("[" + String.join(",", parts) + "]");
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
    }

    @Nested
    class OnePhoto {
        @Test
        @Timeout(20)
        void signPhoneCodeAndLooksAgreeOnLahore() throws IOException {
            try (FakeModelServer server = new FakeModelServer()) {
                server.on("/private-house", FakeModelServer.Reply.ok("{\"private_house_score\":0.01}"))
                        .on("/read-signs", FakeModelServer.Reply.ok("""
                                {"signs":[{"text_original":"Gourmet Bakers","text_latin":"Gourmet Bakers",
                                "script":"English"}],"phone_codes":["042"],"landmarks":[],"plate_cities":[]}"""))
                        .on("/looks-like", CluelessTest::looksLike);
                Clueless c = Clueless.start(settings(RULES, server.uri()));
                Path photo = Files.write(dir.resolve("p.jpg"), new byte[] {(byte) 0xff, (byte) 0xd8, 1, 2, 3});

                PhotoResult r = c.locate(List.of(new Photo("p1", photo))).get(0);

                assertEquals(Verdict.Status.LOCKED, r.verdict().status(), r.toString());
                assertEquals("Lahore", r.verdict().lockedPath().get(1).place());
                assertTrue(r.verdict().agreeing().containsAll(List.of(EvidenceType.TEXT, EvidenceType.MAP)));
                assertTrue(r.clues().stream().anyMatch(cl -> cl.kind() == ClueKind.MAP_MATCH));
            }
        }

        @Test
        @Timeout(20)
        void modelServerDownMeansRefusedNotACrash() throws IOException {
            Clueless c = Clueless.start(settings(RULES, URI.create("http://127.0.0.1:9")));
            Path photo = Files.write(dir.resolve("p.jpg"), new byte[] {1, 2, 3});
            PhotoResult r = c.locate(List.of(new Photo("p1", photo))).get(0);
            assertEquals(Verdict.Status.REFUSED, r.verdict().status());
        }
    }

    @Test
    void timeoutCanBeChanged() {
        Settings s = Settings.defaults().withTimeout(Duration.ofSeconds(90));
        assertEquals(Duration.ofSeconds(90), s.agentTimeout());
        assertThrows(IllegalArgumentException.class, () -> Settings.defaults().withTimeout(Duration.ZERO));
    }

    @Test
    void defaultsPointAtTheProjectFolders() {
        Settings d = Settings.defaults();
        assertEquals(Path.of("data"), d.dataDir());
        assertEquals(Path.of("rules"), d.rulesDir());
    }
}
