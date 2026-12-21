package pk.clueless.app;

import java.io.IOException;
import java.io.PrintStream;
import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.stream.Stream;

import pk.clueless.dto.Photo;
import pk.clueless.stream.PhotoResult;
import pk.clueless.verdict.EvidenceReport;

/**
 * The command line.
 * <pre>
 * clueless run PHOTO|FOLDER... [options]   locate photos and print each evidence report
 * clueless serve [--port 8080] [options]   start the demo page on http://127.0.0.1:PORT/
 * options: --data DIR  --rules DIR  --model-server URL  --workers N
 * </pre>
 * Exit codes: 0 done, 1 the system could not start or run, 2 the command line was wrong.
 */
public final class Main {

    static final String USAGE = """
            usage: clueless <command> [options]
              run PHOTO|FOLDER...   locate photos (.jpg, .jpeg, .png) and print each evidence report
              serve [--port N]      start the demo page on http://127.0.0.1:N/ (default 8080)
            options:
              --data DIR            folder with places.json and features.jsonl (default data)
              --rules DIR           folder whose .rules files are loaded (default rules)
              --model-server URL    the Python model server (default http://localhost:8765)
              --workers N           photos processed at once (default 2)
            """;

    private Main() {
    }

    /**
     * Runs the command line and exits with its code.
     *
     * @param args the arguments, as described in the class comment
     */
    public static void main(String[] args) {
        int code = run(args, System.out, System.err);
        if (code != 0) {
            System.exit(code);
        }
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
        List<String> rest = new ArrayList<>();
        try {
            for (int i = 1; i < args.length; i++) {
                String a = args[i];
                switch (a) {
                    case "--data" -> settings = settings.with(Path.of(value(args, ++i, a)), null, null, null);
                    case "--rules" -> settings = settings.with(null, Path.of(value(args, ++i, a)), null, null);
                    case "--model-server" -> settings = settings.with(null, null, URI.create(value(args, ++i, a)), null);
                    case "--workers" -> settings = settings.with(null, null, null, number(value(args, ++i, a), a));
                    case "--port" -> port = number(value(args, ++i, a), a);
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
                return serve(settings, port, out, err);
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

    private static int serve(Settings settings, int port, PrintStream out, PrintStream err) {
        Clueless c = startOrReport(settings, out, err);
        if (c == null) {
            return 1;
        }
        CountDownLatch stopped = new CountDownLatch(1);
        try (DemoServer server = DemoServer.start(photo -> c.locate(List.of(photo)).get(0), c.places(), port,
                DemoServer.DEFAULT_MAX_UPLOAD)) {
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
