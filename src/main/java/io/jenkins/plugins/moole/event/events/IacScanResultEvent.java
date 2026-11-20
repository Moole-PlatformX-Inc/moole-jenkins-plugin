package io.jenkins.plugins.moole.event.events;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import io.jenkins.plugins.moole.model.IacResultData;

/**
 * SSE name: {@code repoIacScanResult}.
 * Carries the IaC scan's finding counts and the frameworks they are for.
 */
@JsonIgnoreProperties(ignoreUnknown = true)
public record IacScanResultEvent(
        String repoId,
        String repoUrl,
        IacResultData iacResult
) implements ScanEvent {

    public static final String NAME = "repoIacScanResult";

    @Override
    public String eventName() { return NAME; }
}
