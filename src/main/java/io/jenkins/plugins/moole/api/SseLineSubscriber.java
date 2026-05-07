package io.jenkins.plugins.moole.api;

import edu.umd.cs.findbugs.annotations.NonNull;
import io.jenkins.plugins.moole.event.EventDeserializer;
import io.jenkins.plugins.moole.event.events.ScanEvent;

import java.util.concurrent.Flow;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Predicate;
import java.util.logging.Level;
import java.util.logging.Logger;

/**
 * Parses Server-Sent Events line-by-line from a streaming HTTP response body.
 *
 * <p>Per the WHATWG SSE spec:
 * <ul>
 *   <li>{@code event: NAME} sets the event type for the current event (default {@code message})</li>
 *   <li>{@code data: VALUE} appends to the event's data buffer (joined with {@code \n} on multiple lines)</li>
 *   <li>{@code id: VALUE} updates the last-event ID (used for reconnect resume)</li>
 *   <li>Lines starting with {@code :} are comments (heartbeat) — ignored</li>
 *   <li>A blank line dispatches the accumulated event</li>
 * </ul>
 *
 * <p>The dispatch predicate returns {@code true} when the event is terminal,
 * causing the subscriber to cancel its subscription and close the underlying
 * connection.
 */
public final class SseLineSubscriber implements Flow.Subscriber<String> {

    private static final Logger LOG = Logger.getLogger(SseLineSubscriber.class.getName());

    private final EventDeserializer deserializer;
    /** Returns true when the dispatched event was terminal. */
    private final Predicate<ScanEvent> dispatch;

    private final AtomicReference<Flow.Subscription> subscription = new AtomicReference<>();
    private final AtomicReference<Throwable> error = new AtomicReference<>();
    private volatile String lastEventId;
    private volatile boolean terminated;
    private volatile boolean completed;

    // ---- accumulated event under construction ----
    private String currentEvent = "message";
    private final StringBuilder currentData = new StringBuilder();

    public SseLineSubscriber(@NonNull EventDeserializer deserializer,
                             @NonNull Predicate<ScanEvent> dispatch) {
        this.deserializer = deserializer;
        this.dispatch = dispatch;
    }

    @Override
    public void onSubscribe(Flow.Subscription s) {
        subscription.set(s);
        s.request(Long.MAX_VALUE);
    }

    @Override
    public void onNext(String line) {
        if (line == null) return;

        if (line.isEmpty()) {
            // Blank line — dispatch accumulated event if any.
            dispatchAccumulated();
            return;
        }

        if (line.startsWith(":")) {
            // Comment / heartbeat — ignore.
            return;
        }

        int colon = line.indexOf(':');
        String field;
        String value;
        if (colon < 0) {
            // Per spec: line with no colon → field name = whole line, value = empty.
            field = line;
            value = "";
        } else {
            field = line.substring(0, colon);
            value = line.substring(colon + 1);
            if (!value.isEmpty() && value.charAt(0) == ' ') {
                value = value.substring(1);  // single leading space stripped per spec
            }
        }

        switch (field) {
            case "event" -> currentEvent = value.isEmpty() ? "message" : value;
            case "data"  -> {
                if (currentData.length() > 0) currentData.append('\n');
                currentData.append(value);
            }
            case "id"    -> {
                if (!value.contains("\u0000")) {  // null byte invalidates per spec
                    lastEventId = value;
                }
            }
            case "retry" -> {
                // Spec says clients SHOULD honor; we ignore and use our own backoff.
            }
            default -> {
                // Unknown field — spec says ignore.
            }
        }
    }

    @Override
    public void onError(Throwable t) {
        error.set(t);
        completed = true;
        LOG.log(Level.FINE, "SSE stream errored: " + t.getMessage(), t);
    }

    @Override
    public void onComplete() {
        // Server closed cleanly. If a partial event is buffered, drop it.
        completed = true;
    }

    // ---- public accessors ----

    /** Last-event ID seen. {@code null} until the first {@code id:} field arrives. */
    public String getLastEventId() { return lastEventId; }

    /** True if a terminal event was dispatched. */
    public boolean isTerminated() { return terminated; }

    /** True if the underlying stream has closed (cleanly or with error). */
    public boolean isCompleted() { return completed; }

    /** The error from {@link #onError}, or {@code null}. */
    public Throwable getError() { return error.get(); }

    // ---- internals ----

    private void dispatchAccumulated() {
        if (currentData.length() == 0 && "message".equals(currentEvent)) {
            // Truly empty — nothing to dispatch.
            return;
        }

        String name = currentEvent;
        String data = currentData.toString();
        currentEvent = "message";
        currentData.setLength(0);

        try {
            ScanEvent event = deserializer.deserialize(name, data);
            boolean terminal = dispatch.test(event);
            if (terminal) {
                terminated = true;
                Flow.Subscription s = subscription.get();
                if (s != null) s.cancel();
            }
        } catch (RuntimeException e) {
            LOG.log(Level.WARNING, "SSE event handler threw for '" + name + "'", e);
        }
    }
}