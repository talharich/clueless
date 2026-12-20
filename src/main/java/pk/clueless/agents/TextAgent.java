package pk.clueless.agents;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Optional;
import java.util.OptionalDouble;
import java.util.Set;

import pk.clueless.dto.Clue;
import pk.clueless.dto.ClueKind;
import pk.clueless.dto.EvidenceType;
import pk.clueless.dto.Photo;
import pk.clueless.ml.ModelServerClient;
import pk.clueless.ml.SignReading;

/**
 * The text agent: asks the model server to read the signs in a photo and turns the reply into
 * TEXT clues. None of its clues name a place; the rules decide what the text means.
 * <ul>
 *   <li>each sign: a SIGN_TEXT clue with the Latin text, and another with the original text if
 *       it is different (so both "LESCO" and "لیسکو" can match a rule);</li>
 *   <li>each plate city: a SIGN_TEXT clue (the server has already removed plate numbers);</li>
 *   <li>each script: a SCRIPT clue; each area code: PHONE_CODE; each landmark: LANDMARK.</li>
 * </ul>
 * Every clue has strength {@value #STRENGTH}. Blank values are skipped, and a value repeated
 * within one kind (ignoring case and surrounding spaces) is kept once.
 *
 * <p>Thread safety: the only field is a final, thread-safe {@link ModelServerClient}, so one
 * agent can read several photos at once.
 */
public final class TextAgent implements Agent {

    /** The strength of every clue this agent makes. */
    public static final double STRENGTH = 0.9;

    private final ModelServerClient client;

    /**
     * Makes a text agent.
     *
     * @param client the model server client; not null
     * @throws NullPointerException if client is null
     */
    public TextAgent(ModelServerClient client) {
        this.client = Objects.requireNonNull(client, "client must not be null");
    }

    /** @return {@link EvidenceType#TEXT} */
    @Override
    public EvidenceType type() {
        return EvidenceType.TEXT;
    }

    /**
     * Reads the photo's signs.
     *
     * @param photo the photo; not null
     * @return the TEXT clues described in the class comment, in this order: sign texts, plate
     *         cities, scripts, phone codes, landmarks; never null
     * @throws pk.clueless.ml.ModelServerException if the model server fails
     */
    @Override
    public List<Clue> read(Photo photo) throws Exception {
        Objects.requireNonNull(photo, "photo must not be null");
        SignReading reading = client.readSigns(photo.file());
        Builder out = new Builder();
        for (SignReading.Sign s : reading.signs()) {
            out.add(ClueKind.SIGN_TEXT, s.textLatin());
            out.add(ClueKind.SIGN_TEXT, s.textOriginal());
        }
        reading.plateCities().forEach(c -> out.add(ClueKind.SIGN_TEXT, c));
        reading.signs().forEach(s -> out.add(ClueKind.SCRIPT, s.script()));
        reading.phoneCodes().forEach(c -> out.add(ClueKind.PHONE_CODE, c));
        reading.landmarks().forEach(l -> out.add(ClueKind.LANDMARK, l));
        return List.copyOf(out.clues);
    }

    /** Collects clues, skipping blanks and repeats within a kind. */
    private static final class Builder {
        private final List<Clue> clues = new ArrayList<>();
        private final Set<String> seen = new HashSet<>();

        void add(ClueKind kind, String value) {
            String v = value == null ? "" : value.strip();
            if (v.isEmpty() || !seen.add(kind + "|" + v.toLowerCase(Locale.ROOT))) {
                return;
            }
            clues.add(new Clue(EvidenceType.TEXT, kind, v, Optional.empty(), Optional.empty(), STRENGTH,
                    OptionalDouble.empty()));
        }
    }
}
