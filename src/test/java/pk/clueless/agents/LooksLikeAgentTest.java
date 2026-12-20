package pk.clueless.agents;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.OptionalDouble;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;

import pk.clueless.dsl.RuleFileParser;
import pk.clueless.dsl.ast.Level;
import pk.clueless.dsl.ast.Rule;
import pk.clueless.dto.Clue;
import pk.clueless.dto.ClueKind;
import pk.clueless.dto.EvidenceType;
import pk.clueless.dto.Photo;
import pk.clueless.ml.ModelServerClient;
import pk.clueless.testsupport.FakeModelServer;
import pk.clueless.testsupport.FakeModelServer.Reply;
import pk.clueless.testsupport.SmallTree;

/**
 * Tests for LooksLikeAgent. The fake server scores each label it is sent from a table.
 *
 * Partitions: labels taken from the rules and provinces | scene threshold at 0.3 | province
 * threshold at 0.4 | only the best province | no scene rules
 */
class LooksLikeAgentTest {

    private static final ObjectMapper JSON = new ObjectMapper();
    private static final List<Rule> RULES = RuleFileParser.parse("""
            when scene shows "canal" then boost province Punjab by 0.5
            when scene shows "Orange Line train" then boost city Lahore by 0.95
            when scene is private_house then refuse
            when sign shows "LESCO" then boost city Lahore by 0.9
            """).rules();

    @TempDir
    Path dir;

    private FakeModelServer server;
    private Photo photo;
    private final Map<String, Double> scores = new HashMap<>();
    private final List<List<String>> labelsSent = new ArrayList<>();

    @BeforeEach
    void setUp() throws IOException {
        server = new FakeModelServer().on("/looks-like", body -> {
            try {
                JsonNode req = JSON.readTree(body);
                List<String> labels = new ArrayList<>();
                ArrayNode out = JSON.createArrayNode();
                for (JsonNode l : req.get("labels")) {
                    labels.add(l.asText());
                    out.addObject().put("label", l.asText()).put("score", scores.getOrDefault(l.asText(), 0.0));
                }
                labelsSent.add(labels);
                return Reply.ok(out.toString());
            } catch (IOException e) {
                return new Reply(400, "{}", 0);
            }
        });
        Path file = dir.resolve("p.bin");
        Files.write(file, new byte[] {3});
        photo = new Photo("p001", file);
    }

    @AfterEach
    void tearDown() {
        server.close();
    }

    private LooksLikeAgent agent(List<Rule> rules) {
        return new LooksLikeAgent(new ModelServerClient(server.uri(), Duration.ofSeconds(5)), rules, new SmallTree());
    }

    private static Clue scene(ClueKind kind, String value, double strength) {
        return new Clue(EvidenceType.LOOK, kind, value, Optional.empty(), Optional.empty(), strength,
                OptionalDouble.empty());
    }

    @Nested
    class Labels {
        @Test
        void sceneLabelsComeFromTheRulesAndProvinceLabelsFromTheTree() throws Exception {
            agent(RULES).read(photo);
            assertEquals(2, labelsSent.size());
            List<String> sceneCall = labelsSent.get(0);
            assertTrue(sceneCall.containsAll(List.of(LooksLikeAgent.sceneLabel("canal"),
                    LooksLikeAgent.sceneLabel("Orange Line train"), LooksLikeAgent.sceneLabel("private_house"))),
                    sceneCall.toString());
            assertTrue(sceneCall.containsAll(LooksLikeAgent.NEUTRAL_LABELS), sceneCall.toString());
            assertEquals(List.of("a street in Punjab, Pakistan", "a street in Sindh, Pakistan",
                    "a street in Islamabad Capital Territory, Pakistan"), labelsSent.get(1));
        }

        @Test
        void sceneLabelIsReadableText() {
            assertEquals("a photo of private house", LooksLikeAgent.sceneLabel("private_house"));
        }

        @Test
        void noSceneRulesMeansOnlyTheProvinceCall() throws Exception {
            agent(RuleFileParser.parse("when sign shows \"LESCO\" then boost city Lahore by 0.9").rules()).read(photo);
            assertEquals(1, labelsSent.size());
        }
    }

    @Nested
    class SceneThreshold {
        @Test
        void exactlyPointThreeCountsAndJustBelowDoesNot() throws Exception {
            scores.put(LooksLikeAgent.sceneLabel("canal"), 0.3);
            scores.put(LooksLikeAgent.sceneLabel("private_house"), 0.2999);
            assertEquals(List.of(scene(ClueKind.SCENE_TAG, "canal", 0.3)), agent(RULES).read(photo));
        }

        @Test
        void sceneIsBecomesSceneKind() throws Exception {
            scores.put(LooksLikeAgent.sceneLabel("private_house"), 0.85);
            assertEquals(List.of(scene(ClueKind.SCENE_KIND, "private_house", 0.85)), agent(RULES).read(photo));
        }

        @Test
        void neutralLabelsNeverBecomeClues() throws Exception {
            LooksLikeAgent.NEUTRAL_LABELS.forEach(l -> scores.put(l, 0.9));
            assertEquals(List.of(), agent(RULES).read(photo));
        }
    }

    @Nested
    class ProvinceThreshold {
        @Test
        void exactlyPointFourCounts() throws Exception {
            scores.put("a street in Sindh, Pakistan", 0.4);
            assertEquals(List.of(new Clue(EvidenceType.LOOK, ClueKind.PLACE_GUESS, "a street in Sindh, Pakistan",
                    Optional.of("Sindh"), Optional.of(Level.PROVINCE), 0.4, OptionalDouble.empty())),
                    agent(RULES).read(photo));
        }

        @Test
        void justBelowPointFourDoesNotCount() throws Exception {
            scores.put("a street in Sindh, Pakistan", 0.3999);
            assertEquals(List.of(), agent(RULES).read(photo));
        }

        @Test
        void onlyTheBestProvinceIsUsed() throws Exception {
            scores.put("a street in Punjab, Pakistan", 0.45);
            scores.put("a street in Sindh, Pakistan", 0.41);
            List<Clue> clues = agent(RULES).read(photo);
            assertEquals(1, clues.size());
            assertEquals(Optional.of("Punjab"), clues.get(0).place());
        }

        @Test
        void thresholdsAreTheDocumentedConstants() {
            assertEquals(0.3, LooksLikeAgent.SCENE_MIN_SCORE);
            assertEquals(0.4, LooksLikeAgent.PROVINCE_MIN_SCORE);
        }
    }

    @Nested
    class Basics {
        @Test
        void agentIsLook() {
            assertEquals(EvidenceType.LOOK, agent(RULES).type());
        }

        @Test
        void nullsAreRejected() {
            ModelServerClient c = new ModelServerClient(server.uri(), Duration.ofSeconds(1));
            assertThrows(NullPointerException.class, () -> new LooksLikeAgent(null, RULES, new SmallTree()));
            assertThrows(NullPointerException.class, () -> new LooksLikeAgent(c, null, new SmallTree()));
            assertThrows(NullPointerException.class, () -> new LooksLikeAgent(c, RULES, null));
        }
    }
}
