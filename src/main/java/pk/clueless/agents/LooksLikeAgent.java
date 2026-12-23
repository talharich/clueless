package pk.clueless.agents;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.OptionalDouble;
import java.util.Set;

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
import pk.clueless.ml.ModelServerException;

/**
 * The looks-like agent: asks the model server what the scene looks like and which province it looks
 * like, and turns the answers into LOOK clues. It makes two calls per photo:
 * <ol>
 *   <li><b>Scene</b> ({@code /looks-like}, zero-shot CLIP): one label per "scene shows" and "scene
 *       is" value in the rules (for example "a photo of private house"), plus a few
 *       {@link #NEUTRAL_LABELS} so that a scene showing none of them doesn't hand all the score to
 *       one rule label. A rule label scoring at least {@value #SCENE_MIN_SCORE} becomes a SCENE_TAG
 *       ("scene shows") or SCENE_KIND ("scene is") clue with the rule's own value and strength =
 *       score. Skipped if the rules have no such conditions.</li>
 *   <li><b>Province</b> ({@code /province-scores}, zero-shot StreetCLIP), on unless turned off: its
 *       best province becomes a PLACE_GUESS clue at PROVINCE level with strength = its probability,
 *       but only if that is at least the cut-off, {@value #PROVINCE_MIN_SCORE} by default. A server
 *       without StreetCLIP (503 or 404) gives no province clue; the scene clues still count.</li>
 * </ol>
 *
 * <p>Thread safety: all fields are final; the labels are worked out once in the constructor and
 * kept in unmodifiable collections, and the client is thread safe. So one agent can read several
 * photos at once.
 */
public final class LooksLikeAgent implements Agent {

    /** A scene label needs at least this score to become a clue. */
    public static final double SCENE_MIN_SCORE = 0.3;

    /**
     * How sure StreetCLIP must be of its best province for it to become a clue. Chosen on the
     * non-test photos so that about 80% of such guesses are right: cross-validated with uploaders
     * kept apart, 75 of 95 were (model-server/tools/choose_province_cutoff.py).
     */
    public static final double PROVINCE_MIN_SCORE = 0.83;

    /** Labels sent with the scene labels as a baseline; they never become clues. */
    public static final List<String> NEUTRAL_LABELS = List.of(
            "a photo of an ordinary street", "a photo of the inside of a building", "a photo of open countryside");

    private final ModelServerClient client;
    /** scene label sent -> (rule value, clue kind); in rule order */
    private final Map<String, List<Map.Entry<String, ClueKind>>> sceneLabels;
    /** the provinces of the place tree; a guess for anything else is ignored */
    private final Set<String> provinces;
    private final boolean guessProvince;
    private final double provinceMinScore;

    /**
     * Makes a looks-like agent that also guesses the province, with the default cut-off.
     *
     * @param client the model server client; not null
     * @param rules  the parsed rules, read once for their "scene shows" and "scene is" values;
     *               not null, no null elements
     * @param places the place hierarchy, read once for the provinces; not null
     * @throws NullPointerException if an argument is null
     */
    public LooksLikeAgent(ModelServerClient client, List<Rule> rules, PlaceTree places) {
        this(client, rules, places, true, PROVINCE_MIN_SCORE);
    }

    /**
     * Makes a looks-like agent.
     *
     * @param client           the model server client; not null
     * @param rules            the parsed rules, read once for their "scene shows" and "scene is"
     *                         values; not null, no null elements
     * @param places           the place hierarchy, read once for the provinces; not null
     * @param guessProvince    whether to guess the province; when off, the server is never asked
     * @param provinceMinScore how sure the guess must be to become a clue, 0 to 1
     * @throws NullPointerException     if an argument is null
     * @throws IllegalArgumentException if provinceMinScore is not from 0 to 1
     */
    public LooksLikeAgent(ModelServerClient client, List<Rule> rules, PlaceTree places, boolean guessProvince,
                          double provinceMinScore) {
        if (!(provinceMinScore >= 0 && provinceMinScore <= 1)) {
            throw new IllegalArgumentException("provinceMinScore must be from 0 to 1, got " + provinceMinScore);
        }
        this.guessProvince = guessProvince;
        this.provinceMinScore = provinceMinScore;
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
        this.provinces = Set.copyOf(places.childrenOf("Pakistan"));
    }

    /** The server's province scores, or none if it has no province model (503) or is too old to (404). */
    private List<LabelScore> provinceScores(Photo photo) throws ModelServerException {
        try {
            return client.provinceScores(photo.file());
        } catch (ModelServerException e) {
            if (e.status() == 503 || e.status() == 404) {
                return List.of();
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
     * @return the scene clues (in rule order), then at most one province clue; never null
     * @throws ModelServerException if the model server fails (having no province model is not a failure)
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
        if (guessProvince) {
            provinceScores(photo).stream().filter(s -> provinces.contains(s.label()))
                    .max(Comparator.comparingDouble(LabelScore::score))
                    .filter(best -> best.score() >= provinceMinScore)
                    .ifPresent(best -> out.add(new Clue(EvidenceType.LOOK, ClueKind.PLACE_GUESS,
                            "looks like " + best.label(), Optional.of(best.label()), Optional.of(Level.PROVINCE),
                            best.score(), OptionalDouble.empty())));
        }
        return List.copyOf(out);
    }
}
