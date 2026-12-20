package pk.clueless.dto;

/**
 * The three kinds of evidence. The verdict lock needs at least two of them to agree.
 */
public enum EvidenceType {
    /** Text read from signs: words, phone codes, script. */
    TEXT,
    /** What the scene looks like: terrain, buildings, landmarks. */
    LOOK,
    /** Matches against real map data. */
    MAP
}
