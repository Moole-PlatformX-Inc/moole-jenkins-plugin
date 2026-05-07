package io.jenkins.plugins.moole.api.dto;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.annotation.JsonProperty;

/**
 * Parsed body of the 202 response from {@code POST /cli/cicd}.
 *
 * <p>Matches the backend {@code CiCdScanSubmitResponse} shape. {@code eventsUrl}
 * is optional — if absent, the client constructs it from {@code baseUrl + /cli/scan/{scanId}/events}.
 */
@JsonIgnoreProperties(ignoreUnknown = true)
public record ScanSubmitResponse(
        @JsonProperty("scanId") String scanId,
        @JsonProperty("expiresAt") String expiresAt
) {}