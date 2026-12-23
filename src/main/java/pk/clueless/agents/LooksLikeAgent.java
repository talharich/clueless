package pk.clueless.agents;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.OptionalDouble;

import pk.clueless.dsl.ast.Condition;
import pk.clueless.dsl.ast.Level;
import pk.clueless.dsl.ast.Rule;
import pk.clueless.dto.Clue;
import pk.clueless.dto.ClueKind;
import pk.clueless.dto.EvidenceType;
import pk.clueless.dto.Photo;
import pk.clueless.geo.PlaceTree;
import pk.clueless.ml.LabelScore;
import pk.clueless.ml.ModelServerClient;

/**
 * The looks-like agent: asks the model server's zero-shot CLIP model what the scene looks like,
 * and turns the answers into LOOK clues. It makes two calls per photo, because CLIP's scores are
 * shared out (softmax) among the labels sent together:
 * <ol>
 *   <li><b>Scene:</b> one label per "scene shows" and "scene is" value in the rules (for example
 *       "a photo of private house"), plus a few {@link #NEUTRAL_LABELS} so that a scene showing
 *       none of them doesn't hand all the score to one rule label. A rule label scoring at least
 *       {@value #SCENE_MIN_SCORE} becomes a SCENE_TAG ("scene shows") or SCENE_KIND ("scene is")
 *       clue with the rule's own value and strength = score. Skipped if the rules have no such
 *       conditions.</li>
 *   <li><b>Province, only when turned on</b> ({@code --look-province}; off by default, because on
 *       photos from uploaders it had never seen, the classifier's sure guesses were right on 8 of
 *       93): if the server has a trained province classifier ({@code /province-scores},
 *       trained on the training photos), its best province becomes a PLACE_GUESS clue at PROVINCE
 *       level with strength = probability, but only if it is at least {@value #CLASSIFIER_MIN_SCORE}.
 *       Without one (503 or 404), the old zero-shot way: one label per province ("a street in
 *       Punjab, Pakistan"), and the best becomes a clue if it scores at least
 *       {@value #PROVINCE_MIN_SCORE}. On the training photos the zero-shot way was right 29% of the
 *       time, below the 47% of always answering the most common province; the classifier 62%.</li>
 * </ol>
 * The thresholds are first guesses and need tuning on the training photos (never the test set).
 *
 * <p>Thread safety: all fields are final; the labels are worked out once in the constructor and
 * kept in unmodifiable collections, and the client is thread safe. So one agent can read several
 * photos at once.
 */
public final class LooksLikeAgent implements Agent {

    /** A scene label needs at least this score to become a clue. */
    public static final double SCENE_MIN_SCORE = 0.3;

    /** The best province label needs at least this score to become a clue. */
    public static final double PROVINCE_MIN_SCORE = 0.4;

    /**
     * With the server's trained province classifier, the best province needs at least this
     * probability to become a clue. On held-back training photos the classifier was right 93% of
     * the time at or above it (62% overall).
     */
    public static final double CLASSIFIER_MIN_SCORE = 0.7;

    /** Labels sent with the scene labels as a baseline; they never become clues. */
    public static final List<String> NEUTRAL_LABELS = List.of(
            "a photo of an ordinary street", "a photo of the inside of a building", "a photo of open countryside");

    private final ModelServerClient client;
    /** scene label sent -> (rule value, clue kind); in rule order */
    private final Map<String, List<Map.Entry<String, ClueKind>>> sceneLabels;
    /** province label sent -> province name; in tree order */
    private final Map<String, String> provinceLabels;
    /** whether to guess the province at all (trained classifier, else zero-shot labels) */
    private final boolean guessProvince;

    /**
     * Makes a looks-like agent that gives scene clues only: the province guess is off.
     *
     * @param client the model server client; not null
     * @param rules  the parsed rules, read once for their "scene shows" and "scene is" values;
     *               not null, no null elements
     * @param places the place hierarchy, read once for the provinces; not null
     * @throws NullPointerException if an argument is null
     */
    public LooksLikeAgent(ModelServerClient client, List<Rule> rules, PlaceTree places) {
        this(client, rules, places, false);
    }

    /**
     * Makes a looks-like agent.
     *
     * @param client        the model server client; not null
     * @param rules         the parsed rules, read once for their "scene shows" and "scene is"
     *                      values; not null, no null elements
     * @param places        the place hierarchy, read once for the provinces; not null
     * @param guessProvince whether to guess the province (trained classifier, else zero-shot
     *                      labels). Off by default: on photos from uploaders it had never seen,
     *                      the trained classifier's sure guesses were right on 8 of 93. When off,
     *                      no province call is made at all.
     * @throws NullPointerException if an argument is null
     */
    public LooksLikeAgent(ModelServerClient client, List<Rule> rules, PlaceTree places, boolean guessProvince) {
        this.guessProvince = guessProvince;
        this.client = Objects.requireNonNull(client, "client must not be null");
        Objects.requireNonNull(rules, "rules must not be null");
        Objects.requireNonNull(places, "places must not be null");
        Map<String, List<Map.Entry<String, ClueKind>>> scene = new LinkedHashMap<>();
        for (Rule rule : rules) {
            for (Condition c : rule.conditions()) {
                if (c instanceof Condition.SceneShows s) {
                    addScene(scene, s.thing(), ClueKind.SCENE_TAG);
                } else if (c instanceof Condition.SceneIs s) {
                    addScene(scene, s.kind(), ClueKind.SCENE_KIND);
                }
            }
        }
        scene.replaceAll((k, v) -> List.copyOf(v));
        this.sceneLabels = java.util.Collections.unmodifiableMap(scene);
        Map<String, String> provinces = new LinkedHashMap<>();
        for (String p : places.childrenOf("Pakistan")) {
            provinces.put("a street in " + p + ", Pakistan", p);
        }
        this.provinceLabels = java.util.Collections.unmodifiableMap(provinces);
    }

    /**
     * The trained classifier's province scores, or empty if the server has none (503) or is too
     * old to have it (404); then the zero-shot labels are used instead.
     */
    private Optional<List<LabelScore>> trainedScores(Photo photo) throws pk.clueless.ml.ModelServerException {
        try {
            return Optional.of(client.provinceScores(photo.file()));
        } catch (pk.clueless.ml.ModelServerException e) {
            if (e.status() == 503 || e.status() == 404) {
                return Optional.empty();
            }
            throw e;
        }
    }

    private static void addScene(Map<String, List<Map.Entry<String, ClueKind>>> scene, String value, ClueKind kind) {
        List<Map.Entry<String, ClueKind>> uses = scene.computeIfAbsent(sceneLabel(value), k -> new ArrayList<>());
        Map.Entry<String, ClueKind> use = Map.entry(value, kind);
        if (!uses.contains(use)) {
            uses.add(use);
        }
    }

    /**
     * The label sent to CLIP for a rule's scene value: readable words, underscores as spaces.
     *
     * @param value a "scene shows" or "scene is" value from a rule; not null
     * @return for example "a photo of private house" for "private_house"
     */
    public static String sceneLabel(String value) {
        return "a photo of " + value.replace('_', ' ').strip();
    }

    /** @return {@link EvidenceType#LOOK} */
    @Override
    public EvidenceType type() {
        return EvidenceType.LOOK;
    }

    /**
     * Looks at the photo.
     *
     * @param photo the photo; not null
     * @return the scene clues (in rule order), then, only if the province guess is on, at most one
     *         province clue; never null
     * @throws pk.clueless.ml.ModelServerException if the model server fails
     */
    @Override
    public List<Clue> read(Photo photo) throws Exception {
        Objects.requireNonNull(photo, "photo must not be null");
        List<Clue> out = new ArrayList<>();
        if (!sceneLabels.isEmpty()) {
            List<String> labels = new ArrayList<>(sceneLabels.keySet());
            labels.addAll(NEUTRAL_LABELS);
            for (LabelScore s : client.looksLike(photo.file(), labels)) {
                List<Map.Entry<String, ClueKind>> uses = sceneLabels.get(s.label());
                if (uses == null || s.score() < SCENE_MIN_SCORE) {
                    continue; // a neutral label, an unknown label, or too weak
                }
                for (Map.Entry<String, ClueKind> use : uses) {
                    out.add(new Clue(EvidenceType.LOOK, use.getValue(), use.getKey(), Optional.empty(),
                            Optional.empty(), s.score(), OptionalDouble.empty()));
                }
            }
        }
        if (!guessProvince) {
            return List.copyOf(out);
        }
        Optional<List<LabelScore>> trained = trainedScores(photo);
        if (trained.isPresent()) {
            LabelScore best = null;
            for (LabelScore s : trained.get()) {
                if (provinceLabels.containsValue(s.label()) && (best == null || s.score() > best.score())) {
                    best = s;
                }
            }
            if (best != null && best.score() >= CLASSIFIER_MIN_SCORE) {
                out.add(new Clue(EvidenceType.LOOK, ClueKind.PLACE_GUESS, "trained classifier: " + best.label(),
                        Optional.of(best.label()), Optional.of(Level.PROVINCE), best.score(), OptionalDouble.empty()));
            }
        } else if (!provinceLabels.isEmpty()) {
            LabelScore best = null;
            for (LabelScore s : client.looksLike(photo.file(), List.copyOf(provinceLabels.keySet()))) {
                if (provinceLabels.containsKey(s.label()) && (best == null || s.score() > best.score())) {
                    best = s;
                }
            }
            if (best != null && best.score() >= PROVINCE_MIN_SCORE) {
                out.add(new Clue(EvidenceType.LOOK, ClueKind.PLACE_GUESS, best.label(),
                        Optional.of(provinceLabels.get(best.label())), Optional.of(Level.PROVINCE), best.score(),
                        OptionalDouble.empty()));
            }
        }
        return List.copyOf(out);
    }
}
