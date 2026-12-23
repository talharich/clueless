package pk.clueless.agents;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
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
 *   <li>each plate city: a PLATE_CITY clue at strength {@value #PLATE_CITY_STRENGTH} (the server
 *       has already removed plate numbers). Never SIGN_TEXT: a car can come from anywhere, so no
 *       "sign shows" or "sign matches" rule and no map match sees it;</li>
 *   <li>each script: a SCRIPT clue; each area code: PHONE_CODE; each landmark: LANDMARK.</li>
 * </ul>
 * Every other clue has strength {@value #STRENGTH}. Blank values are skipped, and a value repeated
 * within one kind (ignoring case and surrounding spaces) is kept once.
 *
 * <p>Each clue records the text it was read from ({@link Clue#sourceText()}), so the vote can
 * tell when TEXT and MAP both rest on one sign: both clues of a sign carry the sign's Latin text
 * (its original text if it has no Latin one); a script carries the first sign written in it; a
 * phone code or landmark carries its own text, since the reader does not say which sign it was
 * on. Plate cities carry none: they are not signs.
 *
 * <p>Thread safety: the only field is a final, thread-safe {@link ModelServerClient}, so one
 * agent can read several photos at once.
 */
public final class TextAgent implements Agent {

    /** The strength of every clue this agent makes, except plate cities. */
    public static final double STRENGTH = 0.9;

    /**
     * The strength of a plate city clue: weak, since a car registered in Lahore can be driven
     * anywhere. Below the vote's minimum clue strength, so a plate alone can never vote.
     */
    public static final double PLATE_CITY_STRENGTH = 0.3;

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
     *         cities, scripts, phone codes, landmarks; each with the text it came from; never null
     * @throws pk.clueless.ml.ModelServerException if the model server fails
     */
    @Override
    public List<Clue> read(Photo photo) throws Exception {
        Objects.requireNonNull(photo, "photo must not be null");
        SignReading reading = client.readSigns(photo.file());
        Builder out = new Builder();
        Map<String, String> scriptSource = new LinkedHashMap<>();
        for (SignReading.Sign s : reading.signs()) {
            String sign = signName(s);
            out.add(ClueKind.SIGN_TEXT, s.textLatin(), STRENGTH, sign);
            out.add(ClueKind.SIGN_TEXT, s.textOriginal(), STRENGTH, sign);
            if (!sign.isEmpty()) {
                scriptSource.putIfAbsent(s.script().strip().toLowerCase(Locale.ROOT), sign);
            }
        }
        reading.plateCities().forEach(c -> out.add(ClueKind.PLATE_CITY, c, PLATE_CITY_STRENGTH, ""));
        reading.signs().forEach(s -> out.add(ClueKind.SCRIPT, s.script(), STRENGTH,
                scriptSource.getOrDefault(s.script().strip().toLowerCase(Locale.ROOT), "")));
        reading.phoneCodes().forEach(c -> out.add(ClueKind.PHONE_CODE, c, STRENGTH, c));
        reading.landmarks().forEach(l -> out.add(ClueKind.LANDMARK, l, STRENGTH, l));
        return List.copyOf(out.clues);
    }

    /** The name a sign is known by: its Latin text, else its original text; "" if both are blank. */
    private static String signName(SignReading.Sign s) {
        String latin = s.textLatin().strip();
        return latin.isEmpty() ? s.textOriginal().strip() : latin;
    }

    /** Collects clues, skipping blanks and repeats within a kind. */
    private static final class Builder {
        private final List<Clue> clues = new ArrayList<>();
        private final Set<String> seen = new HashSet<>();

        /** Adds a clue unless it is blank or a repeat; {@code source} "" (or blank) means none. */
        void add(ClueKind kind, String value, double strength, String source) {
            String v = value == null ? "" : value.strip();
            if (v.isEmpty() || !seen.add(kind + "|" + v.toLowerCase(Locale.ROOT))) {
                return;
            }
            String from = source == null ? "" : source.strip();
            clues.add(new Clue(EvidenceType.TEXT, kind, v, Optional.empty(), Optional.empty(), strength,
                    OptionalDouble.empty(), from.isEmpty() ? Optional.empty() : Optional.of(from)));
        }
    }
}
