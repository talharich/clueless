package pk.clueless.app;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Tests for the command line. Partitions: help | no command | unknown command | run without
 * photos | bad option value | the looks-like options | data folder missing | console stream encoding (Urdu, English).
 */
class MainTest {

    private final ByteArrayOutputStream out = new ByteArrayOutputStream();
    private final ByteArrayOutputStream err = new ByteArrayOutputStream();

    private int main(String... args) {
        return Main.run(args, new PrintStream(out, true, StandardCharsets.UTF_8),
                new PrintStream(err, true, StandardCharsets.UTF_8));
    }

    private String err() {
        return err.toString(StandardCharsets.UTF_8);
    }

    @Test
    void consoleStreamWritesUrduAsUtf8() {
        java.io.ByteArrayOutputStream bytes = new java.io.ByteArrayOutputStream();
        PrintStream console = Main.utf8(bytes);
        console.print("لیسکو LESCO");
        console.flush();
        assertTrue(java.util.Arrays.equals("لیسکو LESCO".getBytes(StandardCharsets.UTF_8), bytes.toByteArray()));
    }

    @Test
    void helpNamesTheLookProvinceOptions() {
        assertEquals(0, main("--help"));
        String help = out.toString(StandardCharsets.UTF_8);
        assertTrue(help.contains("--look-province") && help.contains("--no-look-province")
                && help.contains("--look-min"), help);
    }

    @Test
    void lookOptionsAreAccepted(@TempDir Path dir) {
        // they get as far as the missing photo list (1), not a usage error (2)
        for (String[] o : new String[][] {{"--look-province"}, {"--no-look-province"}, {"--look-min", "0.5"}}) {
            String[] args = java.util.stream.Stream.concat(
                    java.util.stream.Stream.of("evaluate", "--photos", dir.toString()),
                    java.util.stream.Stream.of(o)).toArray(String[]::new);
            assertEquals(1, main(args), err());
        }
    }

    @Test
    void lookMinMustBeANumberFromZeroToOne() {
        for (String bad : new String[] {"sure", "1.01", "-0.1", "NaN"}) {
            assertEquals(2, main("run", "--look-min", bad, "x.jpg"), bad);
        }
        assertEquals(2, main("run", "x.jpg", "--look-min"));
        assertTrue(err().contains("--look-min"), err());
    }

    @Test
    void helpPrintsUsage() {
        assertEquals(0, main("--help"));
        assertTrue(out.toString(StandardCharsets.UTF_8).contains("serve"));
    }

    @Test
    void noCommandIsAUsageError() {
        assertEquals(2, main());
        assertTrue(err().contains("usage"), err());
    }

    @Test
    void unknownCommand() {
        assertEquals(2, main("fly"));
        assertTrue(err().contains("fly"), err());
    }

    @Test
    void runNeedsPhotos() {
        assertEquals(2, main("run"));
    }

    @Test
    void badPort() {
        assertEquals(2, main("serve", "--port", "abc"));
        assertTrue(err().contains("--port"), err());
    }

    @Test
    void examplesFolderWithoutAListIsReported(@TempDir Path dir) {
        assertEquals(1, main("serve", "--examples", dir.toString()));
        assertTrue(err().contains("examples.json"), err());
    }

    @Test
    void timeoutMustBeAWholeNumberOfSeconds() {
        assertEquals(2, main("run", "--timeout", "soon", "x.jpg"));
        assertTrue(err().contains("--timeout"), err());
        assertEquals(2, main("run", "--timeout", "0", "x.jpg"));
    }

    @Test
    void evaluateNeedsAKnownSplit() {
        assertEquals(2, main("evaluate", "--split", "holdout"));
        assertTrue(err().contains("--split"), err());
    }

    @Test
    void evaluateWithoutPhotosIsReported(@TempDir Path dir) {
        assertEquals(1, main("evaluate", "--photos", dir.toString()));
        assertTrue(err().contains("photos.csv") && err().contains("fetch_photos.py"), err());
    }

    @Test
    void missingDataFolderIsReportedNotThrown(@TempDir Path dir) {
        assertEquals(1, main("run", "--data", dir.resolve("none").toString(), dir.resolve("x.jpg").toString()));
        assertTrue(err().contains("places.json"), err());
    }
}
