package io.jenkins.plugins.moole.event.events;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import io.jenkins.plugins.moole.model.SastResultData;

/**
 * SSE name: {@code repoSastScanResult}.
 * Carries the SAST scan findings.
 */
@JsonIgnoreProperties(ignoreUnknown = true)
public record SastScanResultEvent(
        String repoId,
        String repoUrl,
        SastResultData sastResult
) implements ScanEvent {

    public static final String NAME = "repoSastScanResult";

    @Override
    public String eventName() { return NAME; }
}