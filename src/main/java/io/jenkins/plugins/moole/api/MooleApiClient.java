package io.jenkins.plugins.moole.api;

import com.fasterxml.jackson.databind.ObjectMapper;
import edu.umd.cs.findbugs.annotations.NonNull;
import edu.umd.cs.findbugs.annotations.Nullable;
import hudson.FilePath;
import hudson.ProxyConfiguration;
import io.jenkins.plugins.moole.api.dto.ScanSubmitRequest;
import io.jenkins.plugins.moole.api.dto.ScanSubmitResponse;
import io.jenkins.plugins.moole.config.MooleProperties;
import io.jenkins.plugins.moole.event.ConsoleEventHandler;
import io.jenkins.plugins.moole.event.EventDeserializer;
import io.jenkins.plugins.moole.event.ScanState;

import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.logging.Logger;

/**
 * Client for the Moole CI/CD scan API.
 *
 * <p>Two operations:
 * <ol>
 *   <li>{@link #submitScan} — multipart POST of metadata + workspace tarball.</li>
 *   <li>{@link #streamEvents} — opens an SSE connection, dispatches events to
 *       a {@link ConsoleEventHandler} that mutates {@link ScanState}.</li>
 * </ol>
 */
public final class MooleApiClient {

    private static final Logger LOG = Logger.getLogger(MooleApiClient.class.getName());
    private static final ObjectMapper MAPPER = new ObjectMapper();
    public static final String API_TOKEN_HEADER = "X-Api-Token";

    private final HttpClient http;
    private final Duration readTimeout;
    private final Duration streamTimeout;

    public MooleApiClient(@NonNull Duration connectTimeout,
                          @NonNull Duration readTimeout,
                          @NonNull Duration streamTimeout) {
        // Honour Manage Jenkins » System » HTTP Proxy, as users behind corporate proxies need.
        this.http = ProxyConfiguration.newHttpClientBuilder().connectTimeout(connectTimeout).build();
        this.readTimeout = readTimeout;
        this.streamTimeout = streamTimeout;
    }

    // ============================================================
    // submitScan
    // ============================================================

    public ScanSubmitResponse submitScan(@NonNull URI scanUri,
                                         @NonNull ScanSubmitRequest request,
                                         @NonNull String apiToken,
                                         @NonNull FilePath tarball)
            throws MooleApiException, InterruptedException {

        String metadataJson;
        try {
            metadataJson = MAPPER.writeValueAsString(request);
        } catch (IOException e) {
            throw new MooleApiException("Failed to serialize scan metadata", e);
        }

        MultipartBodyBuilder mp = new MultipartBodyBuilder()
                .addText("metadata", metadataJson, "application/json")
                .addFile("workspace", safeFilename(tarball), "application/gzip",
                        () -> openTarball(tarball));

        HttpRequest httpRequest = HttpRequest.newBuilder(scanUri)
                .timeout(readTimeout)
                .header("Content-Type", mp.contentType())
                .header(API_TOKEN_HEADER, apiToken)
                .header("User-Agent", "moole-jenkins-plugin")
                .POST(mp.build())
                .build();

        HttpResponse<String> resp;
        try {
            resp = http.send(httpRequest, HttpResponse.BodyHandlers.ofString());
        } catch (IOException e) {
            throw new MooleApiException("Scan submission failed: " + e.getMessage(), e);
        }

        int status = resp.statusCode();
        if (status < 200 || status >= 300) {
            throw new MooleApiException(status, truncate(resp.body(), 512));
        }

        try {
            ScanSubmitResponse parsed = MAPPER.readValue(resp.body(), ScanSubmitResponse.class);
            if (parsed.scanId() == null || parsed.scanId().isBlank()) {
                throw new MooleApiException(
                        "Scan submission succeeded but response missing scanId: "
                                + truncate(resp.body(), 256));
            }
            return parsed;
        } catch (IOException e) {
            throw new MooleApiException("Failed to parse 202 response: "
                    + truncate(resp.body(), 256), e);
        }
    }

    public static URI defaultEventsUri(@NonNull String scanId) {
        String base = MooleProperties.getRequired("baseUrl");
        String scanPath = MooleProperties.getRequired("scanPath");
        return URI.create(base + scanPath + "/" + scanId + "/events");
    }

    // ============================================================
    // streamEvents
    // ============================================================

    /**
     * Opens an SSE connection to {@code eventsUri} and dispatches events to the
     * provided handler. Blocks until the terminal {@code scanComplete} event is
     * received or the stream errors.
     *
     * <p>Reconnect on connection drop is NOT yet implemented — single attempt.
     * The backend's replay buffer means a single reconnect is straightforward
     * to add later (track {@code lastEventId} from {@link SseLineSubscriber}
     * and send as {@code Last-Event-ID} header on retry).
     */
    public void streamEvents(@NonNull URI eventsUri,
                             @NonNull String apiToken,
                             @NonNull ConsoleEventHandler handler,
                             @NonNull ScanState state)
            throws MooleApiException, InterruptedException {

        EventDeserializer deserializer = new EventDeserializer();
        SseLineSubscriber subscriber = new SseLineSubscriber(deserializer, handler::handle);

        HttpRequest streamRequest = HttpRequest.newBuilder(eventsUri)
                .timeout(streamTimeout)
                .header("Accept", "text/event-stream")
                .header(API_TOKEN_HEADER, apiToken)
                .header("Cache-Control", "no-cache")
                .header("User-Agent", "moole-jenkins-plugin")
                .GET()
                .build();

        java.util.concurrent.CompletableFuture<HttpResponse<Void>> future = http.sendAsync(
                streamRequest, HttpResponse.BodyHandlers.fromLineSubscriber(subscriber));

        // Wait until either:
        //  - the subscriber processed a terminal event (scanComplete), OR
        //  - the underlying HTTP exchange completed (clean close or error), OR
        //  - we hit the streamTimeout wall-clock cap.
        long deadline = System.nanoTime() + streamTimeout.toNanos();
        try {
            while (!subscriber.isTerminated() && !future.isDone()) {
                if (System.nanoTime() > deadline) {
                    future.cancel(true);
                    throw new MooleApiException(
                            "SSE stream timed out after " + streamTimeout
                                    + " without receiving scanComplete (last event ID: "
                                    + subscriber.getLastEventId() + ")");
                }
                try {
                    future.get(200, java.util.concurrent.TimeUnit.MILLISECONDS);
                } catch (java.util.concurrent.TimeoutException ignored) {
                    // Still in progress — loop and re-check terminal state.
                }
            }
        } catch (java.util.concurrent.ExecutionException e) {
            Throwable cause = e.getCause();
            if (subscriber.isTerminated()) {
                // Terminal event was processed; downstream connection drop is fine.
                return;
            }
            throw new MooleApiException(
                    "SSE stream failed: " + (cause != null ? cause.getMessage() : e.getMessage()),
                    cause != null ? cause : e);
        } finally {
            // If we exited because of a terminal event, the server may not have closed yet.
            // Forcibly cancel the in-flight request so http.sendAsync releases its resources.
            if (!future.isDone()) {
                future.cancel(true);
            }
        }

        // If we got here via subscriber.isTerminated() (the happy path), we're done.
        if (subscriber.isTerminated()) {
            return;
        }

        // Otherwise the future completed before the subscriber saw a terminal event.
        // Inspect what happened.
        HttpResponse<Void> resp;
        try {
            resp = future.getNow(null);
            if (resp == null) {
                throw new MooleApiException(
                        "SSE stream ended without terminal event and no HTTP response captured");
            }
        } catch (java.util.concurrent.CancellationException e) {
            throw new MooleApiException("SSE stream cancelled before terminal event", e);
        }

        int status = resp.statusCode();
        if (status == 410) {
            throw new MooleApiException(410, "Scan ID expired or unknown to backend");
        }
        if (status < 200 || status >= 300) {
            throw new MooleApiException(status, "SSE subscribe rejected");
        }

        Throwable streamError = subscriber.getError();
        if (streamError != null) {
            throw new MooleApiException("SSE stream interrupted: "
                    + streamError.getMessage(), streamError);
        }

        if (!state.isTerminated()) {
            throw new MooleApiException(
                    "SSE stream ended without receiving terminal scanComplete event "
                            + "(last event ID: " + subscriber.getLastEventId() + ")");
        }
    }

    // ---- helpers ----

    private static InputStream openTarball(FilePath tarball) {
        try {
            return tarball.read();
        } catch (IOException | InterruptedException e) {
            throw new RuntimeException("Failed to open workspace tarball: "
                    + e.getMessage(), e);
        }
    }

    private static String safeFilename(FilePath tarball) {
        String name = tarball.getName();
        return (name == null || name.isBlank()) ? "workspace.tar.gz" : name;
    }

    @Nullable
    private static String truncate(String s, int max) {
        if (s == null) return null;
        return s.length() <= max ? s : s.substring(0, max) + "…[truncated]";
    }
}