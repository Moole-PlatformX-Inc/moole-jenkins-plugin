package io.jenkins.plugins.moole;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;

/**
 * In-process stand-in for the Moole backend. Serves the project list (per API token),
 * accepts scan uploads and replays a canned SSE stream. Also works as an HTTP proxy
 * target: a proxied request arrives with an absolute URI and is routed by its path.
 */
final class FakeMooleBackend implements AutoCloseable {

    static final String SCAN_PATH = "/api/cli/cicd/scan";
    static final String PROJECTS_PATH = "/api/cli/cicd/listProjectsAndEnv";
    static final String SCAN_ID = "scan-1";

    private final HttpServer server;
    private final Map<String, String> projectsJsonByToken = new ConcurrentHashMap<>();
    private volatile String sseBody = "";
    /** "METHOD uri" of every request, URI as received (absolute when proxied). */
    final List<String> requests = new CopyOnWriteArrayList<>();

    FakeMooleBackend() throws IOException {
        server = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
        server.createContext("/", this::handle);
        server.start();
    }

    String host() { return server.getAddress().getHostString(); }

    int port() { return server.getAddress().getPort(); }

    String baseUrl() { return "http://" + host() + ":" + port(); }

    /** The project list returned for requests carrying {@code token}. */
    FakeMooleBackend withProject(String token, String projectId, String projectName) {
        projectsJsonByToken.put(token, "{\"Projects\":[{\"projectId\":\"" + projectId
                + "\",\"projectName\":\"" + projectName
                + "\",\"envs\":[{\"envId\":\"env-1\",\"envName\":\"DEV\"}]}]}");
        return this;
    }

    /** SSE events replayed for the scan, as {@code name, json, name, json, ...}. */
    FakeMooleBackend withScanEvents(String... nameJsonPairs) {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < nameJsonPairs.length; i += 2) {
            sb.append("event: ").append(nameJsonPairs[i]).append('\n')
              .append("data: ").append(nameJsonPairs[i + 1]).append("\n\n");
        }
        sseBody = sb.toString();
        return this;
    }

    private void handle(HttpExchange ex) throws IOException {
        requests.add(ex.getRequestMethod() + " " + ex.getRequestURI());
        String path = ex.getRequestURI().getPath();
        String token = ex.getRequestHeaders().getFirst("X-Api-Token");
        try (InputStream in = ex.getRequestBody()) {
            in.transferTo(OutputStream.nullOutputStream());
        }

        if (PROJECTS_PATH.equals(path)) {
            String json = token == null ? null : projectsJsonByToken.get(token);
            if (json == null) {
                respond(ex, 401, "application/json", "{\"error\":\"bad token\"}");
            } else {
                respond(ex, 200, "application/json", json);
            }
        } else if ("POST".equals(ex.getRequestMethod()) && SCAN_PATH.equals(path)) {
            respond(ex, 202, "application/json", "{\"scanId\":\"" + SCAN_ID + "\"}");
        } else if ((SCAN_PATH + "/" + SCAN_ID + "/events").equals(path)) {
            respond(ex, 200, "text/event-stream", sseBody);
        } else {
            respond(ex, 404, "text/plain", "not found");
        }
    }

    private static void respond(HttpExchange ex, int status, String contentType, String body)
            throws IOException {
        byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
        ex.getResponseHeaders().add("Content-Type", contentType);
        ex.sendResponseHeaders(status, bytes.length);
        try (OutputStream out = ex.getResponseBody()) {
            out.write(bytes);
        }
    }

    @Override
    public void close() {
        server.stop(0);
    }
}
