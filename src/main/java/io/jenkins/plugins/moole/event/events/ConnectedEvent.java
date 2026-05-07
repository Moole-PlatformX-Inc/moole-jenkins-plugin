package io.jenkins.plugins.moole.event.events;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;

/**
 * SSE name: {@code connected}.
 * Sent by the backend immediately on subscribe to confirm the stream is live.
 */
@JsonIgnoreProperties(ignoreUnknown = true)
public record ConnectedEvent(String scanId) implements ScanEvent {

    public static final String NAME = "connected";

    @Override
    public String eventName() { return NAME; }
}