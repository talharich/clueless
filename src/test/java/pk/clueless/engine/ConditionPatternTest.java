package pk.clueless.engine;

import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.regex.Pattern;

import org.junit.jupiter.api.Test;

/**
 * "sign matches pattern" patterns are compiled once and shared, since the place-name rules add
 * over a thousand of them. Partitions: same pattern twice | flags kept.
 */
class ConditionPatternTest {

    @Test
    void samePatternTwiceIsCompiledOnce() {
        assertSame(ConditionCheck.pattern("(?<![a-z])kashmore(?![a-z])"),
                ConditionCheck.pattern("(?<![a-z])kashmore(?![a-z])"));
    }

    @Test
    void caseIsIgnored() {
        Pattern p = ConditionCheck.pattern("(?<![a-z])kashmore(?![a-z])");
        assertTrue(p.matcher("KASHMORE AT KANDHKOT").find());
    }
}
