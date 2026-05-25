package io.jenkins.plugins.moole.event.events;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;

/**
 * SSE name: {@code scanComplete}.
 *
 * <p>Terminal event. When received, the client closes the stream and evaluates
 * thresholds against the per-scan-type statuses.
 */

import com.fasterxml.jackson.annotation.JsonProperty;

@JsonIgnoreProperties(ignoreUnknown = true)
public record ScanCompleteEvent(
        @JsonProperty("scanId") String scanId,
        @JsonProperty("repoId") String repoId,
        @JsonProperty("repoName") String repoName,
        @JsonProperty("scaStatus") String scaStatus,
        @JsonProperty("sastStatus") String sastStatus,
        @JsonProperty("dockerStatus") String dockerStatus,   // ← NEW
        @JsonProperty("reportUrl") String reportUrl
) implements ScanEvent {

    public static final String NAME = "scanComplete";

    @Override
    public String eventName() {
        return NAME;
    }
}