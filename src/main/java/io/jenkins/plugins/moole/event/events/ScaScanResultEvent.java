package io.jenkins.plugins.moole.event.events;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import io.jenkins.plugins.moole.model.ScaResultData;

/**
 * SSE name: {@code repoScaScanResult}.
 * Carries the SCA scan findings (severities, hash, build file, etc.).
 */
@JsonIgnoreProperties(ignoreUnknown = true)
public record ScaScanResultEvent(
        String repoId,
        String repoUrl,
        ScaResultData scanResult
) implements ScanEvent {

    public static final String NAME = "repoScaScanResult";

    @Override
    public String eventName() { return NAME; }
}