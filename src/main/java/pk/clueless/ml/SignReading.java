package pk.clueless.ml;

import java.util.List;

import com.fasterxml.jackson.annotation.JsonProperty;

/**
 * The model server's /read-signs answer. Immutable; missing lists become empty lists.
 *
 * @param signs       the signs read, in the order given; not null
 * @param phoneCodes  landline area codes seen, such as "042"; not null
 * @param landmarks   known public landmarks seen; not null
 * @param plateCities the city or region part of number plates (never the plate number); not null
 */
public record SignReading(List<Sign> signs,
                          @JsonProperty("phone_codes") List<String> phoneCodes,
                          List<String> landmarks,
                          @JsonProperty("plate_cities") List<String> plateCities) {

    /** Copies the lists; a missing (null) list becomes empty. */
    public SignReading {
        signs = signs == null ? List.of() : List.copyOf(signs);
        phoneCodes = phoneCodes == null ? List.of() : List.copyOf(phoneCodes);
        landmarks = landmarks == null ? List.of() : List.copyOf(landmarks);
        plateCities = plateCities == null ? List.of() : List.copyOf(plateCities);
    }

    /**
     * One sign. Missing text becomes an empty string.
     *
     * @param textOriginal the text as written; not null
     * @param textLatin    the same text in Latin letters; not null
     * @param script       the script it is written in, such as Urdu; not null
     */
    public record Sign(@JsonProperty("text_original") String textOriginal,
                       @JsonProperty("text_latin") String textLatin,
                       String script) {

        /** Turns missing fields into empty strings. */
        public Sign {
            textOriginal = textOriginal == null ? "" : textOriginal;
            textLatin = textLatin == null ? "" : textLatin;
            script = script == null ? "" : script;
        }
    }
}
