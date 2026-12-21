package pk.clueless.dsl;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.stream.Stream;

import org.junit.jupiter.api.Test;

/**
 * Every rule file shipped in rules/ must parse without errors, including the generated
 * reference.rules. Partitions: hand-written file | generated file.
 */
class RuleFilesTest {

    private static List<Path> ruleFiles() throws IOException {
        try (Stream<Path> files = Files.list(Path.of("rules"))) {
            return files.filter(p -> p.toString().endsWith(".rules")).sorted().toList();
        }
    }

    @Test
    void everyRuleFileParsesWithoutErrors() throws IOException {
        List<Path> files = ruleFiles();
        assertFalse(files.isEmpty());
        for (Path f : files) {
            ParseResult r = RuleFileParser.parse(f);
            assertEquals(List.of(), r.errors(), f.toString());
            assertFalse(r.rules().isEmpty(), f + " has no rules");
        }
    }

    @Test
    void generatedReferenceRulesAreThere() throws IOException {
        ParseResult r = RuleFileParser.parse(Path.of("rules", "reference.rules"));
        assertTrue(r.rules().size() > 100, "only " + r.rules().size() + " reference rules");
    }
}
