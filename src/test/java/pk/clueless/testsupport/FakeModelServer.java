package pk.clueless.testsupport;

import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.Function;

import com.sun.net.httpserver.HttpServer;

/**
 * A local HTTP server for tests that answers each path with a canned reply. Replies can depend
 * on the request body, and every request body is recorded. Close it after use.
 */
public final class FakeModelServer implements AutoCloseable {

    /** A canned reply: status code, JSON body, and an optional delay before answering. */
    public record Reply(int status, String json, long delayMs) {
        public static Reply ok(String json) {
            return new Reply(200, json, 0);
        }
    }

    private final HttpServer server;
    private final Map<String, Function<String, Reply>> routes = new ConcurrentHashMap<>();
    private final List<String> requests = new CopyOnWriteArrayList<>();

    public FakeModelServer() throws IOException {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", exchange -> {
            String path = exchange.getRequestURI().getPath();
            String body = new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
            requests.add(exchange.getRequestMethod() + " " + path + " " + body);
            Function<String, Reply> route = routes.get(path);
            Reply reply = route == null ? new Reply(404, "{\"detail\":\"Not Found\"}", 0) : route.apply(body);
            if (reply.delayMs() > 0) {
                try {
                    Thread.sleep(reply.delayMs());
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
            }
            byte[] out = reply.json().getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().add("Content-Type", "application/json");
            try {
                exchange.sendResponseHeaders(reply.status(), out.length);
                try (OutputStream os = exchange.getResponseBody()) {
                    os.write(out);
                }
            } catch (IOException e) {
                // the client gave up (for example a timeout test); nothing to do
            }
        });
        server.start();
    }

    /** Answers this path with a fixed reply. */
    public FakeModelServer on(String path, Reply reply) {
        routes.put(path, body -> reply);
        return this;
    }

    /** Answers this path with a reply worked out from the request body. */
    public FakeModelServer on(String path, Function<String, Reply> reply) {
        routes.put(path, reply);
        return this;
    }

    public URI uri() {
        return URI.create("http://127.0.0.1:" + server.getAddress().getPort());
    }

    /** Every request so far as "METHOD /path body". */
    public List<String> requests() {
        return List.copyOf(requests);
    }

    @Override
    public void close() {
        server.stop(0);
    }
}
