package pk.clueless.dto;

/**
 * What sort of thing a clue is. The rule engine uses this to decide which
 * conditions a clue can make true.
 */
public enum ClueKind {
    /** Text read from a sign, e.g. "LESCO". */
    SIGN_TEXT,
    /** A phone code seen on a sign, e.g. "042". */
    PHONE_CODE,
    /** The script used on signs, e.g. "Sindhi". */
    SCRIPT,
    /** A known landmark, e.g. "Faisal Mosque". */
    LANDMARK,
    /** One thing seen in the scene, e.g. "canal". */
    SCENE_TAG,
    /** The kind of scene as a whole, e.g. "private_house". */
    SCENE_KIND,
    /** A match against map data, which may be out of date. */
    MAP_MATCH,
    /** A direct guess of a place, e.g. from the looks-like model. */
    PLACE_GUESS
}
