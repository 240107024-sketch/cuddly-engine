import com.sun.net.httpserver.*;
import java.io.*;
import java.net.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.sql.SQLException;
import java.util.*;
import java.util.concurrent.Executors;

public final class Main {
    private static final boolean PUBLIC_DEMO = Boolean.parseBoolean(System.getenv("INVENTORY_PUBLIC_DEMO"));
    private static final int MAX_UPLOAD = 16 * 1024 * 1024;
    private static final Set<String> FORM_ENDPOINTS = Set.of("/api/import", "/api/correct", "/api/demo");
    private static final Map<String, String> WEB_FILES = Map.of(
            "/", "index.html", "/style.css", "style.css", "/app.js", "app.js");

    public static void main(String[] args) throws Exception {
        String url = env("INVENTORY_DB_URL", "jdbc:sqlite:inventory.db");
        boolean sqlite = url.startsWith("jdbc:sqlite:");
        if (!sqlite && !url.startsWith("jdbc:postgresql:")) {
            throw new IllegalArgumentException("Use a SQLite or PostgreSQL JDBC URL.");
        }
        try {
            Class.forName(sqlite ? "org.sqlite.JDBC" : "org.postgresql.Driver");
        } catch (ClassNotFoundException error) {
            throw new IllegalStateException("JDBC driver missing from lib/. See README.md.", error);
        }
        var store = new Store(url, env("INVENTORY_DB_USER", ""), env("INVENTORY_DB_PASSWORD", ""));
        if (PUBLIC_DEMO && store.snapshot().isEmpty()) {
            try (var catalog = Files.newBufferedReader(Path.of("data/uci-products.csv"));
                 var operations = Files.newBufferedReader(Path.of("data/uci-activity.csv"))) {
                store.importCsv(catalog, true);
                store.importCsv(operations, false);
            }
        }
        int port = Integer.parseInt(env("PORT", env("INVENTORY_PORT", "8080")));
        var server = HttpServer.create(new InetSocketAddress(PUBLIC_DEMO ? "0.0.0.0" : "127.0.0.1", port), 0);
        server.setExecutor(Executors.newVirtualThreadPerTaskExecutor());
        server.createContext("/", exchange -> handle(exchange, store, sqlite ? "SQLite" : "PostgreSQL"));
        Runtime.getRuntime().addShutdownHook(new Thread(() -> {
            server.stop(1);
            try {
                store.close();
            } catch (SQLException error) {
                error.printStackTrace();
            }
        }));
        server.start();
        System.out.println("Inventory Activity Analyzer — http://127.0.0.1:" + server.getAddress().getPort());
    }

    private static String env(String key, String fallback) {
        return System.getenv().getOrDefault(key, fallback);
    }

    private static void handle(HttpExchange ex, Store store, String database) throws IOException {
        try {
            route(ex, store, database);
        } catch (IllegalArgumentException error) {
            reply(ex, 400, Map.of("error", Objects.toString(error.getMessage(), "Invalid request.")));
        } catch (Exception error) {
            error.printStackTrace();
            reply(ex, 500, Map.of("error", "The request failed. Check the Java console."));
        } finally {
            ex.close();
        }
    }

    private static void route(HttpExchange ex, Store store, String database) throws Exception {
        String path = ex.getRequestURI().getPath();
        boolean post = FORM_ENDPOINTS.contains(path);
        if (!ex.getRequestMethod().equals(post ? "POST" : "GET")) {
            reply(ex, 405, Map.of("error", "Method not allowed."));
            return;
        }
        if (PUBLIC_DEMO && (post || path.equals("/api/benchmark"))) {
            reply(ex, 403, Map.of("error", "Use the local version for imports, corrections and benchmarks."));
            return;
        }
        if (post && !"inventory-dashboard".equals(ex.getRequestHeaders().getFirst("X-Inventory-Request"))) {
            reply(ex, 403, Map.of("error", "Open the local dashboard to submit changes."));
            return;
        }
        Map<String, String> p = params(ex.getRequestURI().getRawQuery());
        switch (path) {
            case "/api/meta" -> {
                var result = new HashMap<>(store.metadata());
                result.put("database", database);
                result.put("publicDemo", PUBLIC_DEMO);
                reply(ex, 200, result);
            }
            case "/api/dashboard" -> reply(ex, 200, store.dashboard(
                    p.getOrDefault("sku", ""), p.getOrDefault("zone", ""),
                    Store.date(required(p, "start")), Store.date(required(p, "end")),
                    Store.date(required(p, "previousStart")), Store.date(required(p, "previousEnd"))));
            case "/api/benchmark" -> reply(ex, 200, Benchmark.run(store.snapshot()));
            case "/api/correct" -> {
                int quantity = Integer.parseInt(required(p, "quantity"));
                store.correct(required(p, "id"), quantity);
                reply(ex, 200, Map.of("updated", true));
            }
            case "/api/import" -> {
                String type = required(p, "type");
                if (!Set.of("catalog", "activity").contains(type)) throw new IllegalArgumentException("Unknown import.");
                byte[] data = ex.getRequestBody().readNBytes(MAX_UPLOAD + 1);
                if (data.length > MAX_UPLOAD) throw new IllegalArgumentException("Maximum CSV size is 16 MiB.");
                String csv;
                try {
                    csv = StandardCharsets.UTF_8.newDecoder().decode(java.nio.ByteBuffer.wrap(data)).toString();
                } catch (java.nio.charset.CharacterCodingException error) {
                    throw new IllegalArgumentException("Save the CSV as UTF-8 and try again.");
                }
                reply(ex, 200, store.importCsv(new StringReader(csv), type.equals("catalog")));
            }
            case "/api/demo" -> {
                try (var products = Files.newBufferedReader(Path.of("data/uci-products.csv"));
                     var events = Files.newBufferedReader(Path.of("data/uci-activity.csv"))) {
                    reply(ex, 200, Map.of("catalog", store.importCsv(products, true),
                            "activity", store.importCsv(events, false)));
                }
            }
            case "/data/catalog-template.csv", "/data/activity-template.csv" ->
                    file(ex, Path.of(path.substring(1)), "text/csv; charset=utf-8");
            default -> {
                String name = WEB_FILES.get(path);
                if (name == null) {
                    reply(ex, 404, Map.of("error", "Page not found."));
                    return;
                }
                String mime = name.endsWith(".html") ? "text/html"
                        : name.endsWith(".css") ? "text/css" : "text/javascript";
                file(ex, Path.of("web", name), mime + "; charset=utf-8");
            }
        }
    }

    private static void file(HttpExchange ex, Path path, String type) throws IOException {
        send(ex, 200, type, Files.readAllBytes(path));
    }

    private static Map<String, String> params(String query) {
        var result = new HashMap<String, String>();
        if (query != null) {
            for (String pair : query.split("&")) {
                String[] parts = pair.split("=", 2);
                result.put(URLDecoder.decode(parts[0], StandardCharsets.UTF_8),
                        URLDecoder.decode(parts.length == 2 ? parts[1] : "", StandardCharsets.UTF_8));
            }
        }
        return result;
    }

    private static String required(Map<String, String> parameters, String name) {
        String value = parameters.get(name);
        if (value == null || value.isBlank()) throw new IllegalArgumentException("Missing " + name + ".");
        return value;
    }

    private static void reply(HttpExchange ex, int status, Object value) throws IOException {
        send(ex, status, "application/json; charset=utf-8", Json.encode(value).getBytes(StandardCharsets.UTF_8));
    }

    private static void send(HttpExchange ex, int status, String type, byte[] bytes) throws IOException {
        Headers headers = ex.getResponseHeaders();
        headers.set("Content-Type", type);
        headers.set("Cache-Control", "no-store");
        headers.set("X-Content-Type-Options", "nosniff");
        headers.set("Content-Security-Policy", "default-src 'self'; style-src 'self'; script-src 'self'; object-src 'none'; frame-ancestors 'none'");
        ex.sendResponseHeaders(status, bytes.length);
        ex.getResponseBody().write(bytes);
    }
}
