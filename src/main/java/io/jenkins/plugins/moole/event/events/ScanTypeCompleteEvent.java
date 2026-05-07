package io.jenkins.plugins.moole.event.events;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;

/**
 * Shared payload for {@code scaScanComplete} and {@code sastScanComplete}.
 *
 * <p>These are informational — the terminal event is {@link ScanCompleteEvent}.
 */
@JsonIgnoreProperties(ignoreUnknown = true)
public record ScanTypeCompleteEvent(
        String eventName,
        String repoId,
        String message
) implements ScanEvent {

    public static final String SCA  = "scaScanComplete";
    public static final String SAST = "sastScanComplete";

    public boolean isSca()  { return SCA.equals(eventName); }
    public boolean isSast() { return SAST.equals(eventName); }
}