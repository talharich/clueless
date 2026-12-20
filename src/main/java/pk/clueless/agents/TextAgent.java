package pk.clueless.agents;

import java.util.List;

import pk.clueless.dto.Clue;
import pk.clueless.dto.EvidenceType;
import pk.clueless.dto.Photo;
import pk.clueless.ml.ModelServerClient;

/** Reads signs. */
public final class TextAgent implements Agent {

    public static final double STRENGTH = 0.9;

    public TextAgent(ModelServerClient client) {
    }

    @Override
    public EvidenceType type() {
        return EvidenceType.TEXT;
    }

    @Override
    public List<Clue> read(Photo photo) throws Exception {
        throw new UnsupportedOperationException("not written yet");
    }
}
