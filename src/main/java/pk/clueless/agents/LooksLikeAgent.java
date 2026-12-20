package pk.clueless.agents;

import java.util.List;

import pk.clueless.dsl.ast.Rule;
import pk.clueless.dto.Clue;
import pk.clueless.dto.EvidenceType;
import pk.clueless.dto.Photo;
import pk.clueless.geo.PlaceTree;
import pk.clueless.ml.ModelServerClient;

/** Looks at the scene. */
public final class LooksLikeAgent implements Agent {

    public static final double SCENE_MIN_SCORE = 0.3;
    public static final double PROVINCE_MIN_SCORE = 0.4;
    public static final List<String> NEUTRAL_LABELS = List.of();

    public LooksLikeAgent(ModelServerClient client, List<Rule> rules, PlaceTree places) {
    }

    public static String sceneLabel(String value) {
        return value;
    }

    @Override
    public EvidenceType type() {
        return EvidenceType.LOOK;
    }

    @Override
    public List<Clue> read(Photo photo) throws Exception {
        throw new UnsupportedOperationException("not written yet");
    }
}
