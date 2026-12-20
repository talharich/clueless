package pk.clueless.safety;

import pk.clueless.dto.Photo;
import pk.clueless.ml.ModelServerClient;

/** Privacy gate backed by the model server. */
public final class ModelPrivacyGate implements PrivacyGate {

    public static final double BLOCK_AT = 0.5;

    public ModelPrivacyGate(ModelServerClient client) {
    }

    @Override
    public GateResult check(Photo photo) {
        throw new UnsupportedOperationException("not written yet");
    }
}
