package io.jenkins.plugins.moole.event.events;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;

/**
 * SSE name: {@code scanComplete}.
 *
 * <p>Terminal event. When received, the client closes the stream and evaluates
 * thresholds against the per-scan-type statuses.
 */
@JsonIgnoreProperties(ignoreUnknown = true)
public record ScanCompleteEvent(
        String scanId,
        String repoId,
        String repoName,
        String scaStatus,
        String sastStatus,
        String iacStatus,
        String reportUrl
) implements ScanEvent {

    public static final String NAME = "scanComplete";

    @Override
    public String eventName() { return NAME; }
}