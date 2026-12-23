package pk.clueless.app;

import java.io.FileDescriptor;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.io.PrintStream;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.stream.Stream;

import pk.clueless.dto.Photo;
import pk.clueless.eval.Evaluation;
import pk.clueless.eval.Evaluator;
import pk.clueless.eval.GroundTruth;
import pk.clueless.eval.PhotoSet;
import pk.clueless.stream.PhotoResult;
import pk.clueless.verdict.EvidenceReport;

/**
 * The command line.
 * <pre>
 * clueless run PHOTO|FOLDER... [options]   locate photos and print each evidence report
 * clueless serve [--port 8080] [--examples DIR] [options]
 *                                          start the demo page on http://127.0.0.1:PORT/
 * clueless evaluate [--split train] [--limit N] [--photos DIR] [options]
 *                                          score the system on fetched photos
 * options: --data DIR  --rules DIR  --model-server URL  --workers N  --timeout S  --no-look-province
 *          --look-min P
 * </pre>
 * Exit codes: 0 done, 1 the system could not start or run, 2 the command line was wrong.
 */
public final class Main {

    static final String USAGE = """
            usage: clueless <command> [options]
              run PHOTO|FOLDER...   locate photos (.jpg, .jpeg, .png) and print each evidence report
              serve [--port N]      start the demo page on http://127.0.0.1:N/ (default 8080)
                --examples DIR      photos to click on, listed in DIR/examples.json
              evaluate              score the system on the photos from tools/fetch_photos.py
                --split S           train (default: the photos to develop on), test (final run only)
                                    or sign-label (places read off the photo's own sign, scored apart)
                --limit N           only the first N photos of the split (by id)
                --photos DIR        folder with photos.csv and ground-truth.csv (default data/photos)
            options:
              --data DIR            folder with places.json and features.jsonl (default data)
              --rules DIR           folder whose .rules files are loaded (default rules)
              --model-server URL    the Python model server (default http://localhost:8765)
              --workers N           photos processed at once (default 2)
              --timeout S           seconds the agents get per photo, and per model server call
                                    (default 20; with Groq use --workers 1 --timeout 90)
              --look-province       let the looks-like agent guess the province (the default)
              --no-look-province    don't: it then gives scene clues only
              --look-min P          how sure that guess must be to count, 0 to 1 (default 0.83)
            """;

    private Main() {
    }

    /**
     * Runs the command line and exits with its code. Output and errors are written as UTF-8, so
     * Urdu sign text is not turned into "?" by the console's own code page (show it with a UTF-8
     * terminal such as Git Bash, or run {@code chcp 65001} first in cmd or PowerShell).
     *
     * @param args the arguments, as described in the class comment
     */
    public static void main(String[] args) {
        int code = run(args, utf8(new FileOutputStream(FileDescriptor.out)),
                utf8(new FileOutputStream(FileDescriptor.err)));
        if (code != 0) {
            System.exit(code);
        }
    }

    /**
     * A print stream that writes UTF-8 to a byte stream and flushes on every line.
     *
     * @param bytes where the bytes go; not null
     * @return the stream; never null
     * @throws NullPointerException if bytes is null
     */
    static PrintStream utf8(OutputStream bytes) {
        return new PrintStream(Objects.requireNonNull(bytes, "bytes must not be null"), true,
                StandardCharsets.UTF_8);
    }

    /**
     * Runs the command line. For {@code serve} it returns only when the server is stopped (Ctrl+C).
     *
     * @param args the arguments; not null
     * @param out  where results go; not null
     * @param err  where errors and usage go; not null
     * @return 0 done, 1 the system could not start or run, 2 the command line was wrong
     */
    static int run(String[] args, PrintStream out, PrintStream err) {
        if (args.length == 1 && (args[0].equals("--help") || args[0].equals("-h"))) {
            out.print(USAGE);
            return 0;
        }
        if (args.length == 0) {
            err.print(USAGE);
            return 2;
        }
        String command = args[0];
        Settings settings = Settings.defaults();
        int port = 8080;
        String split = "train";
        int limit = Integer.MAX_VALUE;
        Path examplesDir = null;
        Path photosDir = Path.of("data", "photos");
        List<String> rest = new ArrayList<>();
        try {
            for (int i = 1; i < args.length; i++) {
                String a = args[i];
                switch (a) {
                    case "--data" -> settings = settings.with(Path.of(value(args, ++i, a)), null, null, null);
                    case "--rules" -> settings = settings.with(null, Path.of(value(args, ++i, a)), null, null);
                    case "--model-server" -> settings = settings.with(null, null, URI.create(value(args, ++i, a)), null);
                    case "--workers" -> settings = settings.with(null, null, null, number(value(args, ++i, a), a));
                    case "--timeout" -> {
                        int seconds = number(value(args, ++i, a), a);
                        if (seconds < 1) {
                            throw new IllegalArgumentException("--timeout needs at least 1 second");
                        }
                        settings = settings.withTimeout(java.time.Duration.ofSeconds(seconds));
                    }
                    case "--look-province" -> settings = settings.withLookProvince(true);
                    case "--no-look-province" -> settings = settings.withLookProvince(false);
                    case "--look-min" -> {
                        String p = value(args, ++i, a);
                        try {
                            settings = settings.withLookMinScore(Double.parseDouble(p));
                        } catch (IllegalArgumentException e) {
                            throw new IllegalArgumentException(a + " needs a number from 0 to 1, got " + p);
                        }
                    }
                    case "--port" -> port = number(value(args, ++i, a), a);
                    case "--split" -> {
                        split = value(args, ++i, a);
                        if (!PhotoSet.SPLITS.contains(split)) {
                            throw new IllegalArgumentException("--split must be one of " + PhotoSet.SPLITS);
                        }
                    }
                    case "--limit" -> limit = number(value(args, ++i, a), a);
                    case "--examples" -> examplesDir = Path.of(value(args, ++i, a));
                    case "--photos" -> photosDir = Path.of(value(args, ++i, a));
                    default -> {
                        if (a.startsWith("--")) {
                            throw new IllegalArgumentException("unknown option " + a);
                        }
                        rest.add(a);
                    }
                }
            }
        } catch (IllegalArgumentException e) {
            err.println(e.getMessage());
            err.print(USAGE);
            return 2;
        }

        switch (command) {
            case "run" -> {
                if (rest.isEmpty()) {
                    err.println("run needs at least one photo or folder");
                    err.print(USAGE);
                    return 2;
                }
                return locate(settings, rest, out, err);
            }
            case "serve" -> {
                return serve(settings, port, examplesDir, out, err);
            }
            case "evaluate" -> {
                return evaluate(settings, photosDir, split, limit, out, err);
            }
            default -> {
                err.println("unknown command: " + command);
                err.print(USAGE);
                return 2;
            }
        }
    }

    private static String value(String[] args, int i, String option) {
        if (i >= args.length) {
            throw new IllegalArgumentException(option + " needs a value");
        }
        return args[i];
    }

    private static int number(String s, String option) {
        try {
            return Integer.parseInt(s);
        } catch (NumberFormatException e) {
            throw new IllegalArgumentException(option + " needs a whole number, got " + s);
        }
    }

    private static Clueless startOrReport(Settings settings, PrintStream out, PrintStream err) {
        try {
            Clueless c = Clueless.start(settings);
            out.println("rules: " + String.join(", ", c.rulesLoaded()));
            return c;
        } catch (IllegalStateException | IllegalArgumentException e) {
            err.println("cannot start: " + e.getMessage());
            return null;
        }
    }

    private static int locate(Settings settings, List<String> paths, PrintStream out, PrintStream err) {
        Clueless c = startOrReport(settings, out, err);
        if (c == null) {
            return 1;
        }
        List<Photo> photos;
        try {
            photos = photos(paths);
        } catch (IOException | IllegalArgumentException e) {
            err.println(e.getMessage());
            return 2;
        }
        if (photos.isEmpty()) {
            err.println("no .jpg, .jpeg or .png photos found");
            return 2;
        }
        try {
            for (PhotoResult r : c.locate(photos)) {
                out.println("== " + r.photoId());
                EvidenceReport.of(r).lines().forEach(out::println);
                out.println();
            }
            return 0;
        } catch (IllegalStateException e) {
            err.println("failed: " + e.getMessage());
            return 1;
        }
    }

    /** The photos named, with folders expanded; ids are file names, made unique if they repeat. */
    private static List<Photo> photos(List<String> paths) throws IOException {
        List<Path> files = new ArrayList<>();
        for (String p : paths) {
            Path path = Path.of(p);
            if (Files.isDirectory(path)) {
                try (Stream<Path> s = Files.list(path)) {
                    s.filter(Main::isPhoto).sorted().forEach(files::add);
                }
            } else if (Files.isRegularFile(path)) {
                files.add(path);
            } else {
                throw new IllegalArgumentException("no such photo or folder: " + p);
            }
        }
        List<Photo> photos = new ArrayList<>();
        Set<String> ids = new HashSet<>();
        for (Path f : files) {
            String id = f.getFileName().toString();
            for (int n = 2; !ids.add(id); n++) {
                id = f.getFileName() + "#" + n;
            }
            photos.add(new Photo(id, f));
        }
        return photos;
    }

    private static boolean isPhoto(Path p) {
        String n = p.getFileName().toString().toLowerCase(Locale.ROOT);
        return Files.isRegularFile(p) && (n.endsWith(".jpg") || n.endsWith(".jpeg") || n.endsWith(".png"));
    }

    /** How many photos are located before a progress line is printed. */
    private static final int EVAL_BATCH = 10;

    private static int evaluate(Settings settings, Path photosDir, String split, int limit, PrintStream out,
                                PrintStream err) {
        PhotoSet set;
        java.util.Map<String, GroundTruth> truth;
        try {
            set = PhotoSet.load(photosDir.resolve("photos.csv"));
            truth = GroundTruth.load(photosDir.resolve("ground-truth.csv"));
        } catch (IllegalArgumentException e) {
            err.println(e.getMessage() + " (fetch photos first with tools/fetch_photos.py, see tools/README.md)");
            return 1;
        }
        List<Photo> photos = set.photos(split, limit);
        if (photos.isEmpty()) {
            err.println("no " + split + " photos in " + photosDir.resolve("photos.csv"));
            return 1;
        }
        Clueless c = startOrReport(settings, out, err);
        if (c == null) {
            return 1;
        }
        if (settings.lookProvince() && split.equals("train")) {
            out.println("note: the default cut-off of the looks-like province guess was chosen on these photos; "
                    + "tools/evaluate_folds.py scores each fold with a cut-off chosen on the others");
        }
        out.println("evaluating " + photos.size() + " " + split + " photos");
        List<PhotoResult> results = new ArrayList<>();
        try {
            for (int i = 0; i < photos.size(); i += EVAL_BATCH) {
                results.addAll(c.locate(photos.subList(i, Math.min(photos.size(), i + EVAL_BATCH))));
                out.println("  " + results.size() + " / " + photos.size());
            }
        } catch (IllegalStateException e) {
            err.println("failed: " + e.getMessage());
            return 1;
        }
        Evaluation e;
        try {
            e = new Evaluator(c.places()).score(results, truth);
        } catch (IllegalArgumentException ex) {
            err.println(ex.getMessage());
            return 1;
        }
        e.summary(set.uploaders()).forEach(out::println);
        Path file = settings.dataDir().resolve("eval").resolve(split + "-results.csv");
        try {
            EvaluationFile.write(file, e, set);
            out.println("per-photo results: " + file);
        } catch (IOException ex) {
            err.println("could not write " + file + ": " + ex.getMessage());
            return 1;
        }
        return 0;
    }

    private static int serve(Settings settings, int port, Path examplesDir, PrintStream out, PrintStream err) {
        Examples examples;
        try {
            examples = examplesDir == null ? Examples.none() : Examples.load(examplesDir);
        } catch (IllegalArgumentException e) {
            err.println(e.getMessage());
            return 1;
        }
        Clueless c = startOrReport(settings, out, err);
        if (c == null) {
            return 1;
        }
        CountDownLatch stopped = new CountDownLatch(1);
        try (DemoServer server = DemoServer.start(photo -> c.locate(List.of(photo)).get(0), c.places(), port,
                DemoServer.DEFAULT_MAX_UPLOAD, examples, c::featureOf)) {
            Runtime.getRuntime().addShutdownHook(new Thread(stopped::countDown, "clueless-shutdown"));
            out.println("demo page: " + server.uri() + "  (model server: " + settings.modelServer()
                    + "; Ctrl+C to stop)");
            stopped.await();
            return 0;
        } catch (IOException | IllegalArgumentException e) {
            err.println("cannot start the web server: " + e.getMessage());
            return 1;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return 0;
        }
    }
}
