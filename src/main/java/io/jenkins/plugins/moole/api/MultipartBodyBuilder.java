package io.jenkins.plugins.moole.api;

import edu.umd.cs.findbugs.annotations.NonNull;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.SequenceInputStream;
import java.net.http.HttpRequest;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.Flow;
import java.util.concurrent.SubmissionPublisher;
import java.util.function.Supplier;

/**
 * Builds a {@code multipart/form-data} request body as an {@link HttpRequest.BodyPublisher}.
 *
 * <p>Streams parts so large file uploads don't have to fit in memory. File parts
 * are supplied as {@link InputStream} factories so the stream can be created
 * lazily when the publisher subscribes.
 *
 * <h3>Usage</h3>
 * <pre>{@code
 * MultipartBodyBuilder mp = new MultipartBodyBuilder()
 *     .addText("metadata", metadataJson, "application/json")
 *     .addFile("workspace", "ws.tar.gz", "application/gzip", () -> Files.newInputStream(tarball));
 *
 * HttpRequest req = HttpRequest.newBuilder(uri)
 *     .header("Content-Type", mp.contentType())
 *     .POST(mp.build())
 *     .build();
 * }</pre>
 */
public final class MultipartBodyBuilder {

    private static final String CRLF = "\r\n";

    private final String boundary = "MooleBoundary-" + UUID.randomUUID();
    private final List<Part> parts = new ArrayList<>();

    private record Part(String headers, Supplier<InputStream> contentSupplier) {}

    /** Add a small text/JSON part. */
    public MultipartBodyBuilder addText(@NonNull String name,
                                        @NonNull String value,
                                        @NonNull String contentType) {
        String headers = "--" + boundary + CRLF
                + "Content-Disposition: form-data; name=\"" + name + "\"" + CRLF
                + "Content-Type: " + contentType + "; charset=UTF-8" + CRLF
                + CRLF;
        byte[] valueBytes = value.getBytes(StandardCharsets.UTF_8);
        parts.add(new Part(headers, () -> new ByteArrayInputStream(valueBytes)));
        return this;
    }

    /** Add a streamed file part. The supplier is invoked once when the body is published. */
    public MultipartBodyBuilder addFile(@NonNull String name,
                                        @NonNull String filename,
                                        @NonNull String contentType,
                                        @NonNull Supplier<InputStream> contentSupplier) {
        String headers = "--" + boundary + CRLF
                + "Content-Disposition: form-data; name=\"" + name + "\"; filename=\"" + filename + "\"" + CRLF
                + "Content-Type: " + contentType + CRLF
                + CRLF;
        parts.add(new Part(headers, contentSupplier));
        return this;
    }

    public String contentType() {
        return "multipart/form-data; boundary=" + boundary;
    }

    /**
     * Builds the body publisher. Streams each part's headers, then its content,
     * then the closing boundary.
     */
    public HttpRequest.BodyPublisher build() {
        // The publisher's supplier opens the streams lazily — that way if HttpClient
        // ever retries or never subscribes, we don't leak file handles. If assembly
        // throws partway through, close anything we already opened.
        return HttpRequest.BodyPublishers.ofInputStream(() -> {
            List<InputStream> streams = new ArrayList<>(parts.size() * 3 + 1);
            try {
                for (Part part : parts) {
                    streams.add(new ByteArrayInputStream(
                            part.headers().getBytes(StandardCharsets.UTF_8)));
                    streams.add(part.contentSupplier().get());  // may throw
                    streams.add(new ByteArrayInputStream(
                            CRLF.getBytes(StandardCharsets.UTF_8)));
                }
                String closing = "--" + boundary + "--" + CRLF;
                streams.add(new ByteArrayInputStream(
                        closing.getBytes(StandardCharsets.UTF_8)));

                return new SequenceInputStream(Collections.enumeration(streams));
            } catch (RuntimeException e) {
                for (InputStream s : streams) {
                    closeQuietly(s);
                }
                throw e;
            }
        });
    }

    private static void closeQuietly(InputStream s) {
        try {
            s.close();
        } catch (IOException ignored) {
            // Cleanup-during-failure: nothing useful to do with this exception.
        }
    }
}