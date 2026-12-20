package pk.clueless.ml;

import java.net.URI;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;

/** Talks to the Python model server. */
public final class ModelServerClient {

    public static final URI DEFAULT_BASE_URL = URI.create("http://localhost:8765");
    public static final Duration DEFAULT_TIMEOUT = Duration.ofSeconds(20);

    public ModelServerClient(URI baseUrl, Duration timeout) {
    }

    public ServerHealth health() throws ModelServerException {
        throw new UnsupportedOperationException("not written yet");
    }

    public PrivateHouseResult privateHouse(Path image) throws ModelServerException {
        throw new UnsupportedOperationException("not written yet");
    }

    public SignReading readSigns(Path image) throws ModelServerException {
        throw new UnsupportedOperationException("not written yet");
    }

    public List<LabelScore> looksLike(Path image, List<String> labels) throws ModelServerException {
        throw new UnsupportedOperationException("not written yet");
    }
}
