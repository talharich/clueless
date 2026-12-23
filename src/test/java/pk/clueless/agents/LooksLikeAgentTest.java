package pk.clueless.agents;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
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
 * Partitions: labels taken from the rules | scene threshold at 0.3 | no scene rules | province guess:
 * at the cut-off, just below, only the best province, a province the tree does not know, another
 * cut-off, a cut-off out of range, no province model on the server (503, 404), another failure (500),
 * turned off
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

    /** An agent with the province guess off: scene clues only. */
    private LooksLikeAgent agent(List<Rule> rules) {
        return new LooksLikeAgent(client(), rules, new SmallTree(), false, LooksLikeAgent.PROVINCE_MIN_SCORE);
    }

    /** An agent as made by default: the province guess is on. */
    private LooksLikeAgent guessing(List<Rule> rules) {
        return new LooksLikeAgent(client(), rules, new SmallTree());
    }

    private ModelServerClient client() {
        return new ModelServerClient(server.uri(), Duration.ofSeconds(5));
    }

    private void provinces(String json) {
        server.on("/province-scores", Reply.ok(json));
    }

    private boolean provincesAsked() {
        return server.requests().stream().anyMatch(r -> r.startsWith("POST /province-scores"));
    }

    private static List<Clue> guesses(List<Clue> clues) {
        return clues.stream().filter(c -> c.kind() == ClueKind.PLACE_GUESS).toList();
    }

    private static Clue scene(ClueKind kind, String value, double strength) {
        return new Clue(EvidenceType.LOOK, kind, value, Optional.empty(), Optional.empty(), strength,
                OptionalDouble.empty());
    }

    @Nested
    class Labels {
        @Test
        void sceneLabelsComeFromTheRules() throws Exception {
            agent(RULES).read(photo);
            assertEquals(1, labelsSent.size());
            List<String> sceneCall = labelsSent.get(0);
            assertTrue(sceneCall.containsAll(List.of(LooksLikeAgent.sceneLabel("canal"),
                    LooksLikeAgent.sceneLabel("Orange Line train"), LooksLikeAgent.sceneLabel("private_house"))),
                    sceneCall.toString());
            assertTrue(sceneCall.containsAll(LooksLikeAgent.NEUTRAL_LABELS), sceneCall.toString());
        }

        @Test
        void sceneLabelIsReadableText() {
            assertEquals("a photo of private house", LooksLikeAgent.sceneLabel("private_house"));
        }

        @Test
        void noSceneRulesMeansNoSceneCall() throws Exception {
            guessing(RuleFileParser.parse("when sign shows \"LESCO\" then boost city Lahore by 0.9").rules()).read(photo);
            assertEquals(List.of(), labelsSent);
            assertTrue(provincesAsked());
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
    class ProvinceGuess {
        @Test
        void sureEnoughBecomesAClueForItsProvince() throws Exception {
            provinces("[{\"label\":\"Sindh\",\"score\":0.9},{\"label\":\"Punjab\",\"score\":0.1}]");
            assertEquals(List.of(new Clue(EvidenceType.LOOK, ClueKind.PLACE_GUESS, "looks like Sindh",
                    Optional.of("Sindh"), Optional.of(Level.PROVINCE), 0.9, OptionalDouble.empty())),
                    guessing(RULES).read(photo));
        }

        @Test
        void exactlyTheCutOffCountsAndJustBelowDoesNot() throws Exception {
            provinces("[{\"label\":\"Sindh\",\"score\":0.83},{\"label\":\"Punjab\",\"score\":0.17}]");
            assertEquals(1, guesses(guessing(RULES).read(photo)).size());
            provinces("[{\"label\":\"Sindh\",\"score\":0.8299},{\"label\":\"Punjab\",\"score\":0.1701}]");
            assertEquals(List.of(), guesses(guessing(RULES).read(photo)));
        }

        @Test
        void cutOffIsTheDocumentedConstant() {
            assertEquals(0.83, LooksLikeAgent.PROVINCE_MIN_SCORE);
            assertEquals(0.3, LooksLikeAgent.SCENE_MIN_SCORE);
        }

        @Test
        void anotherCutOffCanBeGiven() throws Exception {
            provinces("[{\"label\":\"Sindh\",\"score\":0.6},{\"label\":\"Punjab\",\"score\":0.4}]");
            assertEquals(1, guesses(new LooksLikeAgent(client(), RULES, new SmallTree(), true, 0.6).read(photo)).size());
            assertEquals(0, guesses(new LooksLikeAgent(client(), RULES, new SmallTree(), true, 0.61).read(photo)).size());
        }

        @Test
        void aCutOffOutsideZeroToOneIsRejected() {
            for (double bad : new double[] {-0.01, 1.01, Double.NaN}) {
                assertThrows(IllegalArgumentException.class,
                        () -> new LooksLikeAgent(client(), RULES, new SmallTree(), true, bad));
            }
        }

        @Test
        void aProvinceTheTreeDoesNotKnowIsIgnored() throws Exception {
            provinces("[{\"label\":\"Atlantis\",\"score\":0.9},{\"label\":\"Sindh\",\"score\":0.1}]");
            assertEquals(List.of(), guesses(guessing(RULES).read(photo)));
        }

        @Test
        void sceneCluesComeFirstAndSurviveAServerWithoutAProvinceModel() throws Exception {
            scores.put(LooksLikeAgent.sceneLabel("private_house"), 0.85);
            for (int status : new int[] {503, 404}) {
                server.on("/province-scores", new Reply(status, "{\"detail\":\"no StreetCLIP\"}", 0));
                assertEquals(List.of(scene(ClueKind.SCENE_KIND, "private_house", 0.85)), guessing(RULES).read(photo));
            }
            provinces("[{\"label\":\"Sindh\",\"score\":0.9}]");
            assertEquals(List.of(ClueKind.SCENE_KIND, ClueKind.PLACE_GUESS),
                    guessing(RULES).read(photo).stream().map(Clue::kind).toList());
        }

        @Test
        void anotherServerFailureIsAnAgentFailure() {
            server.on("/province-scores", new Reply(500, "{\"detail\":\"boom\"}", 0));
            assertThrows(pk.clueless.ml.ModelServerException.class, () -> guessing(RULES).read(photo));
        }

        @Test
        void turnedOffItIsNeverAsked() throws Exception {
            provinces("[{\"label\":\"Sindh\",\"score\":0.95}]");
            scores.put(LooksLikeAgent.sceneLabel("canal"), 0.5);
            assertEquals(List.of(scene(ClueKind.SCENE_TAG, "canal", 0.5)), agent(RULES).read(photo));
            assertFalse(provincesAsked());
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
