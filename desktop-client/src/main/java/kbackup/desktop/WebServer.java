package kbackup.desktop;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import kbackup.common.client.ControlConnection;
import kbackup.common.client.LogLevel;
import kbackup.common.model.Target;

import java.io.*;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.Executors;
import java.util.stream.Stream;

/**
 * Local web UI + JSON API. Bound to 127.0.0.1 only. Defences against a hostile web page in the user's browser:
 * Host header must be localhost/127.0.0.1 (DNS rebinding) and every non-GET request needs the custom header
 * {@code X-KBackup} (forces a CORS preflight that is never granted).
 */
public final class WebServer {
    private final AppConfig config;
    private final RunManager runs;
    private final LocalLog log;
    private HttpServer http;

    public WebServer(AppConfig config, RunManager runs, LocalLog log) {
        this.config = config; this.runs = runs; this.log = log;
    }

    public int start(int port) throws IOException {
        http = HttpServer.create(new InetSocketAddress(InetAddress.getByName("127.0.0.1"), port), 0);
        http.createContext("/", this::dispatch);
        http.setExecutor(Executors.newFixedThreadPool(6, r -> { Thread t = new Thread(r, "kbackup-web"); t.setDaemon(true); return t; }));
        http.start();
        return http.getAddress().getPort();
    }

    public void stop() { if (http != null) http.stop(0); }

    static final class HttpError extends RuntimeException {
        final int code;
        HttpError(int code, String m) { super(m); this.code = code; }
    }

    private void dispatch(HttpExchange ex) throws IOException {
        try {
            String host = ex.getRequestHeaders().getFirst("Host");
            if (host == null || !(host.startsWith("127.0.0.1:") || host.startsWith("localhost:") || host.equals("127.0.0.1") || host.equals("localhost")))
                throw new HttpError(403, "bad host");
            String method = ex.getRequestMethod();
            String path = ex.getRequestURI().getPath();
            if (!path.startsWith("/api/")) {
                if (!method.equals("GET")) throw new HttpError(405, "method not allowed");
                serveStatic(ex, path);
                return;
            }
            if (!method.equals("GET") && ex.getRequestHeaders().getFirst("X-KBackup") == null) throw new HttpError(403, "missing X-KBackup header");
            Map<String, String> q = query(ex.getRequestURI().getRawQuery());
            Map<String, Object> body = Map.of();
            if (method.equals("POST") || method.equals("PUT")) {
                byte[] b = ex.getRequestBody().readNBytes(1_000_000);
                if (b.length > 0) body = Json.parseObject(new String(b, StandardCharsets.UTF_8));
            }
            Object res = api(method, path.substring(5).split("/"), q, body);
            send(ex, 200, "application/json", Json.write(res).getBytes(StandardCharsets.UTF_8));
        } catch (HttpError e) {
            send(ex, e.code, "application/json", Json.write(Map.of("error", e.getMessage())).getBytes(StandardCharsets.UTF_8));
        } catch (IllegalArgumentException e) {
            send(ex, 400, "application/json", Json.write(Map.of("error", String.valueOf(e.getMessage()))).getBytes(StandardCharsets.UTF_8));
        } catch (Throwable e) {
            log.log(LogLevel.ERROR, null, "Web request failed: " + e);
            send(ex, 500, "application/json", Json.write(Map.of("error", String.valueOf(e))).getBytes(StandardCharsets.UTF_8));
        }
    }

    private static Map<String, String> query(String raw) {
        Map<String, String> m = new HashMap<>();
        if (raw == null) return m;
        for (String kv : raw.split("&")) {
            int i = kv.indexOf('=');
            String k = i < 0 ? kv : kv.substring(0, i);
            String v = i < 0 ? "" : kv.substring(i + 1);
            m.put(java.net.URLDecoder.decode(k, StandardCharsets.UTF_8), java.net.URLDecoder.decode(v, StandardCharsets.UTF_8));
        }
        return m;
    }

    private static void send(HttpExchange ex, int code, String type, byte[] data) throws IOException {
        ex.getResponseHeaders().set("Content-Type", type + (type.startsWith("text/") || type.contains("json") || type.contains("javascript") ? "; charset=utf-8" : ""));
        ex.getResponseHeaders().set("Cache-Control", "no-store");
        ex.getResponseHeaders().set("X-Content-Type-Options", "nosniff");
        ex.getResponseHeaders().set("X-Frame-Options", "DENY");
        ex.sendResponseHeaders(code, data.length == 0 ? -1 : data.length);
        if (data.length > 0) try (OutputStream o = ex.getResponseBody()) { o.write(data); }
        ex.close();
    }

    private void serveStatic(HttpExchange ex, String path) throws IOException {
        if (path.equals("/")) path = "/index.html";
        if (path.contains("..") || path.contains("\\")) throw new HttpError(404, "not found");
        try (InputStream in = WebServer.class.getResourceAsStream("/web" + path)) {
            if (in == null) throw new HttpError(404, "not found");
            String type = path.endsWith(".html") ? "text/html" : path.endsWith(".js") ? "text/javascript"
                    : path.endsWith(".css") ? "text/css" : "application/octet-stream";
            send(ex, 200, type, in.readAllBytes());
        }
    }

    // ---- API ----

    private Object api(String method, String[] p, Map<String, String> q, Map<String, Object> body) throws Exception {
        String r = p[0];
        switch (r) {
            case "state": return state();
            case "config":
                if (method.equals("PUT")) { updateConfig(body); return state(); }
                break;
            case "targets": return targets();
            case "fs": return browse(q.get("path"));
            case "logs": {
                int limit = (int) Math.min(2000, Math.max(1, Long.parseLong(q.getOrDefault("limit", "300"))));
                LogLevel min = q.containsKey("level") && !q.get("level").isEmpty() ? LogLevel.valueOf(q.get("level")) : null;
                return Map.of("logs", log.recent(limit, q.get("job"), min));
            }
            case "jobs": return jobs(method, p, body);
            case "runs": return runsApi(method, p, body);
            default: break;
        }
        throw new HttpError(404, "unknown endpoint");
    }

    private Map<String, Object> state() {
        Map<String, Object> m = config.toMap(false);
        m.put("os", Platform.OS);
        m.put("dataDir", Platform.dataDir().toString());
        List<Object> act = new ArrayList<>();
        for (RunManager.Run r : runs.activeRuns()) act.add(r.toMap());
        List<Object> rec = new ArrayList<>();
        for (RunManager.Run r : runs.recentRuns()) rec.add(r.toMap());
        m.put("active", act);
        m.put("recent", rec);
        return m;
    }

    private void updateConfig(Map<String, Object> b) throws IOException {
        synchronized (config) {
            if (b.containsKey("serverHost")) {
                String h = Json.str(b, "serverHost", "").trim();
                if (h.isEmpty()) throw new IllegalArgumentException("server address required");
                config.serverHost = h;
            }
            if (b.containsKey("serverPort")) {
                long port = Json.lng(b, "serverPort", 0);
                if (port < 1 || port > 65535) throw new IllegalArgumentException("bad port");
                config.serverPort = (int) port;
            }
            if (b.containsKey("user")) config.user = Json.str(b, "user", "").trim();
            String pw = Json.str(b, "password", "");
            if (!pw.isEmpty()) config.password = pw;
            if (b.containsKey("deviceId")) {
                String d = Json.str(b, "deviceId", "").trim();
                if (d.isEmpty()) throw new IllegalArgumentException("device ID required");
                config.deviceId = d;
            }
            if (b.containsKey("parallelism")) config.parallelism = (int) Math.min(16, Math.max(1, Json.lng(b, "parallelism", 4)));
        }
        config.save();
    }

    private Object targets() {
        try (ControlConnection c = ControlConnection.open(config.client())) {
            List<Object> l = new ArrayList<>();
            for (Target t : c.listTargets()) l.add(Map.of("name", t.name(), "description", t.description()));
            return Map.of("targets", l);
        } catch (Exception e) {
            throw new HttpError(502, "Server connection failed: " + e.getMessage());
        }
    }

    private Object browse(String path) throws IOException {
        List<Object> dirs = new ArrayList<>();
        Map<String, Object> m = new LinkedHashMap<>();
        if ((path == null || path.isEmpty()) && Platform.WINDOWS) {
            for (Path root : FileSystems.getDefault().getRootDirectories()) dirs.add(Map.of("name", root.toString(), "path", root.toString()));
            m.put("path", ""); m.put("parent", null); m.put("dirs", dirs);
            return m;
        }
        Path p = (path == null || path.isEmpty()) ? Paths.get(System.getProperty("user.home")) : Paths.get(path);
        p = p.toAbsolutePath().normalize();
        if (!Files.isDirectory(p)) throw new IllegalArgumentException("not a folder: " + p);
        try (Stream<Path> s = Files.list(p)) {
            s.filter(Files::isDirectory).sorted(Comparator.comparing(x -> x.getFileName().toString().toLowerCase()))
                    .forEach(d -> dirs.add(Map.of("name", d.getFileName().toString(), "path", d.toString())));
        } catch (AccessDeniedException ignored) { }
        m.put("path", p.toString());
        m.put("parent", p.getParent() == null ? (Platform.WINDOWS ? "" : null) : p.getParent().toString());
        m.put("dirs", dirs);
        return m;
    }

    private Object jobs(String method, String[] p, Map<String, Object> body) throws IOException {
        if (p.length == 1) {
            if (method.equals("POST")) {
                JobConfig j = JobConfig.fromMap(body, null);
                j.id = UUID.randomUUID().toString().substring(0, 8);
                j.createdMs = System.currentTimeMillis();
                j.lastStartMs = 0; j.lastOutcome = ""; j.lastMessage = "";
                j.validate();
                synchronized (config) { config.jobs.add(j); }
                config.save();
                return j.toMap();
            }
            throw new HttpError(405, "method not allowed");
        }
        JobConfig j = config.job(p[1]);
        if (j == null) throw new HttpError(404, "no such job");
        if (p.length == 2) {
            if (method.equals("PUT")) {
                if (runs.isRunning(j.id)) throw new HttpError(409, "job is running");
                synchronized (config) {
                    // validate on a copy so a bad request leaves the job untouched
                    Map<String, Object> merged = new LinkedHashMap<>(j.toMap());
                    for (String k : List.of("name", "sourcePath", "target", "type", "forceDeletions", "enabled", "schedule"))
                        if (body.containsKey(k)) merged.put(k, body.get(k));
                    JobConfig n = JobConfig.fromMap(merged, null);
                    n.id = j.id;
                    n.validate();
                    int i = config.jobs.indexOf(j);
                    config.jobs.set(i, n);
                    j = n;
                }
                config.save();
                return j.toMap();
            }
            if (method.equals("DELETE")) {
                if (runs.isRunning(j.id)) throw new HttpError(409, "job is running");
                synchronized (config) { config.jobs.remove(j); }
                config.save();
                return Map.of("ok", true);
            }
            throw new HttpError(405, "method not allowed");
        }
        if (!method.equals("POST")) throw new HttpError(405, "method not allowed");
        switch (p[2]) {
            case "run": {
                RunManager.Run r = runs.startBackup(j, Json.bool(body, "force", false));
                if (r == null) throw new HttpError(409, "job already running");
                return r.toMap();
            }
            case "restore": {
                if (!Json.bool(body, "confirmed", false)) {
                    Map<String, Object> m = new LinkedHashMap<>();
                    m.put("error", j.type == kbackup.common.model.BackupType.MIRROR
                            ? "Mirror restore deletes local files that are not on the server; confirmation required"
                            : "Restore overwrites local files; confirmation required");
                    m.put("needsConfirmation", true);
                    throw new HttpError(409, Json.str(m, "error", ""));
                }
                RunManager.Run r = runs.startRestore(j, Json.bool(body, "overrideGuard", false));
                if (r == null) throw new HttpError(409, "job already running");
                return r.toMap();
            }
            default: throw new HttpError(404, "unknown endpoint");
        }
    }

    private Object runsApi(String method, String[] p, Map<String, Object> body) {
        if (p.length == 3 && method.equals("POST")) {
            switch (p[2]) {
                case "cancel": return Map.of("ok", runs.cancel(p[1]));
                case "answer": return Map.of("ok", runs.answer(p[1], Json.bool(body, "yes", false)));
                default: break;
            }
        }
        throw new HttpError(404, "unknown endpoint");
    }
}
