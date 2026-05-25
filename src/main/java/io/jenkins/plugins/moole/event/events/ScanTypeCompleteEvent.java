package io.jenkins.plugins.moole.event.events;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.annotation.JsonProperty;

@JsonIgnoreProperties(ignoreUnknown = true)
public record ScanTypeCompleteEvent(
        String eventNameValue,
        @JsonProperty("repoId") String repoId,
        @JsonProperty("message") String message
) implements ScanEvent {

    public static final String SCA    = "scaScanComplete";
    public static final String SAST   = "sastScanComplete";
    public static final String DOCKER = "dockerScanComplete";   // ← NEW

    @Override
    public String eventName() {
        return eventNameValue;
    }

    public boolean isSca()    { return SCA.equals(eventNameValue); }
    public boolean isSast()   { return SAST.equals(eventNameValue); }
    public boolean isDocker() { return DOCKER.equals(eventNameValue); }   // ← NEW
}