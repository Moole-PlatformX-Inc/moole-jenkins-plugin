package io.jenkins.plugins.moole.event.events;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.annotation.JsonProperty;
import io.jenkins.plugins.moole.model.DockerResultData;

@JsonIgnoreProperties(ignoreUnknown = true)
public record DockerScanResultEvent(
        @JsonProperty("repoId") String repoId,
        @JsonProperty("repoUrl") String repoUrl,
        @JsonProperty("dockerResult") DockerResultData dockerResult
) implements ScanEvent {

    public static final String NAME = "repoDockerScanResult";

    @Override
    public String eventName() {
        return NAME;
    }
}